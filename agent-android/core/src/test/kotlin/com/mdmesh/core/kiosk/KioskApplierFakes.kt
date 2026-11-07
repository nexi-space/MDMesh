package com.mdmesh.core.kiosk

import android.content.ComponentName
import com.mdmesh.core.store.InMemoryKioskStateStore
import com.mdmesh.core.store.KioskStateStore
import com.mdmesh.kiosk.KioskController
import com.mdmesh.kiosk.KioskResult
import com.mdmesh.proto.KioskApplyPayload
import kotlinx.coroutines.CompletableDeferred

// The KioskApplier tests' fakes: a controller that records every call, HOME, a journal and a store that can be held.

internal class FakeController(
    private var enterResult: KioskResult,
    var exitResult: KioskResult = KioskResult.Ok,
    var volumeResult: KioskResult = KioskResult.Ok,
) : KioskController {
    var entered: List<String>? = null; var exited = false
    /** Every enter call's allowlist, in order; [failFor] makes an enter with that allowlist fail. */
    val enters = mutableListOf<List<String>>()
    var failFor: List<String>? = null
    /** Every setVolumeLocked call, in order. */
    val volume = mutableListOf<Boolean>()
    /** Every setSafeModeBlocked call, in order. */
    val safeMode = mutableListOf<Boolean>()
    var safeModeResult: KioskResult = KioskResult.Ok
    override fun setSafeModeBlocked(blocked: Boolean): KioskResult { safeMode += blocked; return safeModeResult }
    /** Every setErrorDialogsQuiet call, in order. */
    val quiet = mutableListOf<Boolean>()
    override fun setErrorDialogsQuiet(quiet: Boolean): KioskResult { this.quiet += quiet; return KioskResult.Ok }
    /** Every enter call's lock-task feature flags, in order. */
    val featureFlags = mutableListOf<Int>()
    /** Every enter call's HOME, in order. */
    val homes = mutableListOf<ComponentName>()
    /** Runs before an enter takes effect: a test throws [ProcessDeath] from it to cut the process off there. */
    var beforeEnter: (List<String>) -> Unit = {}
    override fun enter(homeComponent: ComponentName, allowedPackages: List<String>, features: Int): KioskResult {
        beforeEnter(allowedPackages)
        entered = allowedPackages; enters += allowedPackages; featureFlags += features; homes += homeComponent
        allowlist = allowedPackages + "com.mdmesh.agent"
        return if (allowedPackages == failFor) KioskResult.Failed("dpm") else enterResult
    }
    /** The lock-task allowlist now: an enter sets it, an exit empties it unless [exitKeepsAllowlist] (it failed). */
    var allowlist: List<String> = emptyList()
    var exitKeepsAllowlist = false
    /** Runs at each exit, before it takes effect: a test logs the order of calls with it. */
    var onExit: () -> Unit = {}
    override fun exit(): KioskResult {
        onExit()
        exited = true
        if (!exitKeepsAllowlist) allowlist = emptyList()
        return exitResult
    }
    override fun setVolumeLocked(locked: Boolean): KioskResult { volume += locked; return volumeResult }
    override fun isLocked(context: android.content.Context): Boolean = false
    /** The allowlist can't be read now (a DPM call that throws). */
    var allowlistUnreadable = false
    override fun allowedPackages(): List<String>? = if (allowlistUnreadable) null else allowlist
}

/** [homeApps]: the HOME activity each package declares. */
internal class FakeHome(private val homeApps: Map<String, ComponentName> = emptyMap()) : KioskHomeSwitch {
    val log = mutableListOf<String>()
    override fun setClaimEnabled(enabled: Boolean) { log += "claim:$enabled" }
    override fun showLauncher() { log += "launcher" }
    override fun showOemHome() { log += "oem" }
    override fun relaunchCleared(pkg: String) { log += "cleared:$pkg" }
    override fun homeActivityOf(packageName: String): ComponentName? = homeApps[packageName]
    override fun showPinnedHome() { log += "pinned-home" }
}

/** Also records the other launchers being hidden and restored. */
internal class LaunchersHome : KioskHomeSwitch {
    val log = mutableListOf<String>()
    override fun setClaimEnabled(enabled: Boolean) { log += "claim:$enabled" }
    override fun showLauncher() { log += "launcher" }
    override fun showOemHome() { log += "oem" }
    override fun hideOtherLaunchers(keep: Collection<String>) { log += "hide-except:${keep.sorted()}" }
    override fun restoreOtherLaunchers() { log += "restore" }
}

internal class MemJournal : ExitJournal {
    var saved: ExitJournal.Pending? = null
    override fun pending() = saved
    override fun begin(p: ExitJournal.Pending): Boolean { saved = p; return true }
    override fun end(): Boolean { saved = null; return true }
}

/** Delegates to [InMemoryKioskStateStore]; the first load() reads, then holds that value until [gate] completes. */
internal class GatedFirstLoadStore(
    private val inner: KioskStateStore = InMemoryKioskStateStore(),
) : KioskStateStore by inner {
    val gate = CompletableDeferred<Unit>()
    private var loads = 0
    override suspend fun load(): KioskApplyPayload? {
        val v = inner.load()
        if (loads++ == 0) gate.await()
        return v
    }
}
