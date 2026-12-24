package dev.forgesworn.kithmoot.update

import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.SigningInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.protocol.BoundedDigest
import dev.forgesworn.kithmoot.protocol.UpdateManifest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * In-app updates for a copy installed from the downloads page.
 *
 * [UpdateFlow] decides what to trust; this wires it to Android. Checks run
 * shortly after launch, on every return to the screen, and about every 30 minutes while KithMoot is on screen, from
 * in-process timers only (see [UpdateCadence]).
 *
 * A direct install with automatic updates on fetches a new release quietly,
 * over the unmetered network it was found on and with battery saver off, and
 * shows nothing until the file is verified ([QuietPrefetch]). Whether it then
 * installs without being asked is the signed manifest's say: a release flagged
 * `applyWhenIdle` counts down 10 seconds, with Cancel,
 * once KithMoot is on screen and idle ([AutomaticApply], [Busy]). Any other
 * release waits for Install to be pressed.
 *
 * A copy Zapstore installed is Zapstore's to update: the app says a release is
 * out and opens Zapstore, and never downloads one itself.
 *
 * Installing replaces the running app, which ends whatever it was doing, so
 * nothing is handed to the installer while a call is under way: the same gate
 * the desktop's restart prompt has.
 */
class AppUpdates(private val app: Application) {

    sealed interface State {
        data object Idle : State
        data object Checking : State
        /** The last check found nothing newer. */
        data object Current : State
        data class Available(val versionName: String, val viaZapstore: Boolean, val releaseNotes: List<String> = emptyList()) : State
        data class Downloading(val versionName: String, val fraction: Float) : State
        /** Downloaded and verified, waiting for the call to end. */
        data class Ready(val versionName: String) : State
        data class Installing(val versionName: String) : State
        /** [versionName] is set when the failure is about an update the person asked for. */
        data class Failed(val message: String, val versionName: String? = null, val retry: Boolean = false) : State
    }

    private val mutableState = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = mutableState.asStateFlow()

    private val mutableCallActive = MutableStateFlow(false)
    /** True while a call is joined, joining or changing: see [setCallActive]. */
    val callActive: StateFlow<Boolean> = mutableCallActive.asStateFlow()

    /** What stops an automatic install: reported by the screens that hold unsaved work. See [Busy]. */
    val idle = IdleGate()

    private val mutableDismissed = MutableStateFlow<String?>(null)
    /** The version whose home notice the person put off with Later, this run. */
    val dismissed: StateFlow<String?> = mutableDismissed.asStateFlow()

    private val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val dir = File(app.cacheDir, "updates")

    private val debuggable = app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

    /** Debug builds share the production application id but not its key, so an
     *  update could never install over one; they check only when asked. */
    val automaticByDefault = !debuggable && app.packageName == PRODUCTION_ID

    private val mutableAutomatic = MutableStateFlow(prefs.getBoolean(KEY_AUTOMATIC, automaticByDefault))
    val automatic: StateFlow<Boolean> = mutableAutomatic.asStateFlow()

    val installedFrom: InstalledFrom by lazy {
        val source = runCatching { app.packageManager.getInstallSourceInfo(app.packageName) }.getOrNull()
        val owner = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) source?.updateOwnerPackageName else null
        if (source?.installingPackageName == ZAPSTORE || owner == ZAPSTORE) InstalledFrom.ZAPSTORE else InstalledFrom.DIRECT
    }

    private val packageInfo by lazy { app.packageManager.getPackageInfo(app.packageName, 0) }
    val versionName: String get() = packageInfo.versionName.orEmpty()

    private fun newFlow(network: UpdateNetwork) = UpdateFlow(network, app.packageName, packageInfo.longVersionCode, installedFrom)

    private val flow by lazy { newFlow(OkHttpUpdateNetwork()) }

    private val connectivity by lazy { app.getSystemService(ConnectivityManager::class.java) }
    private val power by lazy { app.getSystemService(PowerManager::class.java) }

    private val cadence = UpdateCadence()
    private val startedAt = SystemClock.elapsedRealtime()
    private var lastCheck: Long? = null
    private var loop: Job? = null
    private var work: Job? = null
    /** The quiet download of [offered], while it runs: see [startPrefetch]. */
    private var prefetch: Job? = null
    @Volatile private var offered: UpdateManifest.AndroidUpdate? = null
    @Volatile private var apk: File? = null
    /** Install was pressed and sent the person to allow installs from KithMoot. */
    private var awaitingPermission = false

    private val foregroundFlow = MutableStateFlow(false)
    /** The app-level countdown overlay is composed, so a countdown has somewhere to show on any screen. */
    private val surfaceFlow = MutableStateFlow(false)
    private val inlineSources = HashSet<Any>()
    private val mutableInlineCountdown = MutableStateFlow(false)
    /** True while a notice that carries the countdown itself is on screen (Chats, Settings): the overlay then stays out of the way. */
    val inlineCountdown: StateFlow<Boolean> = mutableInlineCountdown.asStateFlow()
    private val snoozeFlow = MutableStateFlow(prefs.getLong(KEY_SNOOZE_UNTIL, 0L))
    private val mutableCountdown = MutableStateFlow<Int?>(null)
    /** Whole seconds left before the update installs on its own, or null when no countdown runs. */
    val countdown: StateFlow<Int?> = mutableCountdown.asStateFlow()
    private val countdownClock = Countdown()
    private var countdownJob: Job? = null
    /** Releases this process has already tried to install on its own: one attempt each, then the notice only. */
    private val attempted = HashSet<Long>()
    /** The installer's confirmation, held until KithMoot is on screen: see [onInstallStatus]. */
    private var pendingConfirm: Intent? = null

    init {
        // Whether a countdown may run is decided afresh whenever anything it depends on changes.
        scope.launch {
            merge(mutableState.map { }, idle.busy.map { }, mutableAutomatic.map { }, foregroundFlow.map { }, surfaceFlow.map { }, snoozeFlow.map { })
                .collect { evaluate() }
        }
        // The built-in call relay carries other people's calls; replacing the app would cut them. Watched
        // from the start, since the connection to its process is only made when something asks for it.
        scope.launch {
            dev.forgesworn.kithmoot.callrelay.BuiltInRelay.get(app).state.collect { relay ->
                idle.report(RELAY_SOURCE, if (relayBlocks(relay?.phase, relay?.wanted == true)) setOf(Busy.RELAY) else emptySet())
            }
        }
        // Prune stale update files and earlier installer sessions, while keeping
        // any valid in-progress .part download for a version newer than this one.
        scope.launch(Dispatchers.IO) {
            pruneStaleUpdateFiles(dir, packageInfo.longVersionCode)
            runCatching {
                val installer = app.packageManager.packageInstaller
                installer.mySessions.forEach { session -> runCatching { installer.abandonSession(session.sessionId) } }
            }
        }
    }

    fun setAutomatic(on: Boolean) {
        prefs.edit().putBoolean(KEY_AUTOMATIC, on).apply()
        mutableAutomatic.value = on
        if (!on) prefetch?.cancel()
        onForeground(foregroundFlow.value)
    }

    /** MainActivity's visibility: checks run only while KithMoot is on screen. */
    fun onForeground(shown: Boolean) {
        foregroundFlow.value = shown
        loop?.cancel()
        loop = null
        if (!shown) return
        if (awaitingPermission && app.packageManager.canRequestPackageInstalls()) {
            awaitingPermission = false
            install()
        }
        // The installer's confirmation waited for the screen: show it now.
        val confirming = showPendingConfirm()
        // Back from the installer's confirmation without an answer from it:
        // the verified file is still there, so Install works again.
        if (!confirming && work?.isActive != true) (mutableState.value as? State.Installing)?.let { if (apk?.isFile == true) mutableState.value = State.Ready(it.versionName) }
        if (!automatic.value) return
        loop = scope.launch {
            var returning = true
            while (isActive) {
                val now = SystemClock.elapsedRealtime()
                delay(cadence.nextDelayMs(now - startedAt, lastCheck?.let { now - it }, returning))
                returning = false
                runCheck()
                // A snooze running out, or a fresh check result, changes no flow: look again.
                evaluate()
            }
        }
    }

    /** Settings' Check for updates. */
    fun checkNow() {
        if (work?.isActive == true) return
        work = scope.launch { runCheck(manual = true) }
    }

    /**
     * One check. A staged update (Ready) is rechecked without taking its
     * notice down: if the manifest has moved to another release, what was
     * staged is dropped and the new release is offered in its place. [manual]
     * is the person's own Check now: it shows what it finds and never
     * downloads quietly.
     */
    private suspend fun runCheck(manual: Boolean = false) {
        when (mutableState.value) {
            is State.Checking, is State.Downloading, is State.Installing -> return
            else -> Unit
        }
        if (prefetch?.isActive == true || work?.isActive == true) return
        lastCheck = SystemClock.elapsedRealtime()
        val before = mutableState.value
        val staged = before as? State.Ready
        if (staged == null) mutableState.value = State.Checking
        val result = try {
            withContext(Dispatchers.IO) { flow.check() }
        } catch (e: CancellationException) {
            if (mutableState.value is State.Checking) mutableState.value = before
            throw e
        } catch (e: UpdateUnverified) {
            Log.w(TAG, "update check refused: ${e.message}")
            // What is staged was verified against an earlier signed manifest;
            // an automatic install re-verifies and fails closed, a manual one
            // is the person's own decision.
            if (staged != null) return
            offered = null
            mutableState.value = State.Failed(UNVERIFIED)
            return
        } catch (e: Exception) {
            Log.w(TAG, "update check failed: $e")
            if (staged != null) return
            // An update already on offer stays on offer through a failed recheck.
            mutableState.value = if (offered != null && (before is State.Available || before is State.Failed)) before else State.Failed(CHECK_FAILED)
            return
        }
        when (result) {
            UpdateFlow.Check.Current -> {
                if (staged != null) forget()
                offered = null
                mutableState.value = State.Current
            }
            is UpdateFlow.Check.Offered -> offer(result, before, staged != null, manual)
        }
    }

    /** What a check found: show it, or start fetching it quietly. */
    private fun offer(result: UpdateFlow.Check.Offered, before: State, wasStaged: Boolean, manual: Boolean) {
        val update = result.update
        val earlier = offered
        if (wasStaged && earlier != null && sameRelease(earlier, update)) {
            offered = update // Same release: pick up any change to its flags.
            return
        }
        // The manifest moved on from what was staged (a newer release, or this one withdrawn).
        if (wasStaged) forget()
        offered = update
        val network = if (result.viaZapstore || manual) null else quietNetwork()
        if (network == null) {
            mutableState.value = State.Available(update.versionName, result.viaZapstore, update.releaseNotes)
            return
        }
        // Quiet path: no banner until Ready. An Available notice already up for this release stays.
        mutableState.value = if (before is State.Available && before.versionName == update.versionName) before else State.Idle
        startPrefetch(update, network)
    }

    private fun sameRelease(a: UpdateManifest.AndroidUpdate, b: UpdateManifest.AndroidUpdate) =
        a.versionCode == b.versionCode && a.apkSha256 == b.apkSha256 && a.apkBytes == b.apkBytes && a.downloadFilename == b.downloadFilename

    /** The network a quiet download may use, or null when the conditions of [QuietPrefetch] do not hold. */
    private fun quietNetwork(): Network? {
        val manager = connectivity
        val network = manager?.activeNetwork
        val capabilities = if (manager != null && network != null) manager.getNetworkCapabilities(network) else null
        val refusal = QuietPrefetch.refusal(QuietPrefetch.Conditions(
            automaticOn = automatic.value,
            debuggable = debuggable,
            productionId = app.packageName == PRODUCTION_ID,
            installedFrom = installedFrom,
            mayInstallPackages = app.packageManager.canRequestPackageInstalls(),
            unmetered = capabilities != null && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                isUnmetered(capabilities),
            batterySaver = power?.isPowerSaveMode == true,
        ))
        if (refusal != null) Log.d(TAG, "no quiet download: $refusal")
        return if (refusal == null) network else null
    }

    private fun isUnmetered(capabilities: NetworkCapabilities) = QuietPrefetch.unmetered(
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_TEMPORARILY_NOT_METERED),
    )

    /**
     * Downloads and verifies [update] over [network] with no notice at all:
     * nothing shows until it is Ready, and a failure is only logged. Cancelled
     * the moment [network] stops being unmetered or goes away.
     */
    private fun startPrefetch(update: UpdateManifest.AndroidUpdate, network: Network) {
        prefetch?.cancel()
        prefetch = scope.launch {
            val me = coroutineContext[Job]
            val manager = connectivity
            val watcher = object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(changed: Network, capabilities: NetworkCapabilities) {
                    if (changed == network && !isUnmetered(capabilities)) me?.cancel()
                }
                override fun onLost(lost: Network) { if (lost == network) me?.cancel() }
            }
            try {
                manager?.registerNetworkCallback(NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), watcher)
                val file = download(update, quiet = true, via = newFlow(OkHttpUpdateNetwork.boundTo(network))) ?: return@launch
                if (offered?.versionCode == update.versionCode) {
                    mutableState.value = State.Ready(update.versionName)
                } else {
                    file.delete()
                    apk = null
                }
            } finally {
                runCatching { manager?.unregisterNetworkCallback(watcher) }
            }
        }
    }

    /** MainActivity: true while a call is joined, joining or changing. A
     *  download that finished during a call waits for Install to be pressed
     *  again, rather than putting the installer up the moment it ends. */
    fun setCallActive(active: Boolean) {
        mutableCallActive.value = active
    }

    fun dismiss(versionName: String) { mutableDismissed.value = versionName }

    // --- Installing on its own, when KithMoot is idle -------------------------------------------------

    /**
     * The countdown overlay over the whole app reports whether it is composed. A countdown
     * only runs while something can show it and offer Cancel, on whichever screen the person is.
     */
    fun setCountdownSurface(mounted: Boolean) { surfaceFlow.value = mounted }

    /** A notice that shows the countdown inline reports itself under its own [source], so the overlay does not repeat it. */
    fun setInlineCountdown(source: Any, mounted: Boolean) {
        synchronized(inlineSources) {
            if (mounted) inlineSources.add(source) else inlineSources.remove(source)
            mutableInlineCountdown.value = inlineSources.isNotEmpty()
        }
    }

    /** Any touch or key press on KithMoot: the countdown starts again from the full 10 seconds. */
    fun onUserTouch() { countdownClock.touch(SystemClock.elapsedRealtime()) }

    /** The countdown's Cancel: nothing installs on its own for an hour. The Install button stays. */
    fun cancelCountdown() {
        val until = System.currentTimeMillis() + AutomaticApply.SNOOZE_MS
        prefs.edit().putLong(KEY_SNOOZE_UNTIL, until).apply()
        snoozeFlow.value = until
        stopCountdown()
    }

    /** The countdown's Update now: the same as pressing Install. */
    fun updateNow() {
        stopCountdown()
        install()
    }

    private fun stopCountdown() {
        countdownJob?.cancel()
        countdownJob = null
        mutableCountdown.value = null
    }

    /** Why no countdown may run now, or null when one may: see [AutomaticApply.refusal]. */
    private fun automaticRefusal(): String? {
        val ready = mutableState.value as? State.Ready
        if (ready == null) return "no verified update is waiting"
        return AutomaticApply.refusal(AutomaticApply.Inputs(
            automaticOn = automatic.value,
            directProduction = !debuggable && app.packageName == PRODUCTION_ID && installedFrom == InstalledFrom.DIRECT,
            ready = apk?.isFile == true,
            update = offered,
            readyVersionCode = offered?.takeIf { it.versionName == ready.versionName }?.versionCode,
            nowMs = System.currentTimeMillis(),
            foreground = foregroundFlow.value,
            surfaceMounted = surfaceFlow.value,
            snoozedUntilMs = snoozeFlow.value,
            attempted = attempted,
            busy = idle.busy.value,
            mayInstallPackages = app.packageManager.canRequestPackageInstalls(),
        ))
    }

    /** What must still hold at the last moment before the installer is handed the file. */
    private fun stillIdle(): Boolean = automatic.value && foregroundFlow.value && surfaceFlow.value && idle.busy.value.isEmpty()

    private fun evaluate() {
        val refusal = automaticRefusal()
        if (refusal != null) {
            if (countdownJob?.isActive == true) Log.d(TAG, "automatic update stopped: $refusal")
            stopCountdown()
            return
        }
        if (countdownJob?.isActive != true) startCountdown()
    }

    private fun startCountdown() {
        val update = offered ?: return
        countdownClock.start(SystemClock.elapsedRealtime())
        mutableCountdown.value = countdownClock.seconds(SystemClock.elapsedRealtime())
        countdownJob = scope.launch {
            while (isActive) {
                delay(COUNTDOWN_TICK_MS)
                // Anything that appears during the countdown stops it: back to the notice.
                if (automaticRefusal() != null) break
                val now = SystemClock.elapsedRealtime()
                mutableCountdown.value = countdownClock.seconds(now)
                if (countdownClock.expired(now)) {
                    mutableCountdown.value = null
                    applyAutomatically(update)
                    return@launch
                }
            }
            mutableCountdown.value = null
        }
    }

    /**
     * The countdown ran out with nothing in the way. This is the one automatic
     * attempt for this release in this run, whatever happens next: the signed
     * manifest is fetched and verified again, the verified file is copied into
     * an installer session, the idle checks are made once more, and only then
     * is the session committed. A second failure never counts down again.
     */
    private fun applyAutomatically(update: UpdateManifest.AndroidUpdate) {
        if (work?.isActive == true || automaticRefusal() != null) return
        val file = apk?.takeIf { it.isFile } ?: return
        attempted += update.versionCode
        work = scope.launch {
            mutableState.value = State.Installing(update.versionName)
            try {
                // Fails closed: a failed fetch or a manifest that does not verify throws, and nothing is installed.
                when (val verdict = withContext(Dispatchers.IO) { flow.confirmAutomatic(update) }) {
                    UpdateFlow.Confirmation.Proceed -> Unit
                    is UpdateFlow.Confirmation.NoticeOnly -> {
                        Log.i(TAG, "the manifest no longer allows an automatic update")
                        offered = verdict.now
                        mutableState.value = State.Ready(update.versionName)
                        return@launch
                    }
                    is UpdateFlow.Confirmation.Moved -> { moved(verdict.now); return@launch }
                }
                withContext(Dispatchers.IO) { commit(update, file, automatic = true, stillAllowed = { stillIdle() }) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: AutomaticAbandoned) {
                Log.i(TAG, "automatic update stopped: KithMoot stopped being idle")
                mutableState.value = State.Ready(update.versionName)
            } catch (e: UpdateUnverified) {
                Log.w(TAG, "update refused at install: ${e.message}")
                forget()
                mutableState.value = State.Failed(UNVERIFIED, update.versionName)
            } catch (e: Exception) {
                // Quietly back to the notice: Install is still there, and this release will not count down again.
                Log.w(TAG, "automatic update failed: $e")
                mutableState.value = State.Ready(update.versionName)
            }
        }
    }

    /** The manifest no longer names what was staged: drop it and take what it names now. */
    private fun moved(now: UpdateFlow.Check) {
        forget()
        when (now) {
            UpdateFlow.Check.Current -> mutableState.value = State.Current
            is UpdateFlow.Check.Offered -> offer(now, State.Idle, wasStaged = false, manual = false)
        }
    }

    /** The marker for the notification after an install that needed no one's answer: the release's version code, or none. */
    private fun markAutomatic(versionCode: Long?) {
        prefs.edit().apply { if (versionCode == null) remove(KEY_AUTO_INSTALL) else putLong(KEY_AUTO_INSTALL, versionCode) }.commit()
    }

    /** Whether Android may install without asking: this app is its own installer of record and nobody else owns its updates. */
    private fun silentInstall(): Boolean {
        val source = runCatching { app.packageManager.getInstallSourceInfo(app.packageName) }.getOrNull() ?: return false
        val owner = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) source.updateOwnerPackageName else null
        return AutomaticApply.silentInstallAllowed(source.installingPackageName, owner, app.packageName)
    }

    /** Shows the installer's held confirmation if there is one. True when it did. */
    private fun showPendingConfirm(): Boolean {
        val confirm = pendingConfirm ?: return false
        pendingConfirm = null
        runCatching { app.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure {
            Log.w(TAG, "could not show the install confirmation: $it")
            mutableState.value = State.Failed(INSTALL_FAILED, offered?.versionName, retry = true)
        }
        return true
    }

    /** An automatic install stopped because something appeared that must not be cut short. */
    private class AutomaticAbandoned : Exception("KithMoot stopped being idle")

    /**
     * The Install button: asks for the unknown-apps permission if it is
     * missing, downloads and verifies the APK if that is not done yet, then
     * hands it to the installer once no call is under way.
     */
    fun install() {
        val update = offered ?: return
        if (installedFrom == InstalledFrom.ZAPSTORE || work?.isActive == true) return
        if (!app.packageManager.canRequestPackageInstalls()) {
            awaitingPermission = true
            val settings = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { app.startActivity(settings) }.onFailure {
                awaitingPermission = false
                mutableState.value = State.Failed(PERMISSION, update.versionName, retry = true)
            }
            return
        }
        work = scope.launch {
            // A quiet download of the same file must be over before this one starts.
            prefetch?.cancelAndJoin()
            val file = apk?.takeIf { it.isFile } ?: download(update) ?: return@launch
            if (callActive.value) { mutableState.value = State.Ready(update.versionName); return@launch }
            mutableState.value = State.Installing(update.versionName)
            try {
                withContext(Dispatchers.IO) { commit(update, file, automatic = false, stillAllowed = { true }) }
            } catch (e: UpdateUnverified) {
                Log.w(TAG, "update refused at install: ${e.message}")
                forget()
                mutableState.value = State.Failed(UNVERIFIED, update.versionName)
            } catch (e: Exception) {
                Log.w(TAG, "update install failed: $e")
                mutableState.value = State.Failed(INSTALL_FAILED, update.versionName, retry = true)
            }
        }
    }

    /** Downloads and verifies [update]. [quiet] shows no progress and no failure: see [startPrefetch]. */
    private suspend fun download(update: UpdateManifest.AndroidUpdate, quiet: Boolean = false, via: UpdateFlow = flow): File? {
        if (!quiet) mutableState.value = State.Downloading(update.versionName, 0f)
        return try {
            val file = withContext(Dispatchers.IO) {
                var shown = 0L
                via.download(update, dir) { bytes ->
                    // A state per percent, not per 64 KiB chunk.
                    if (!quiet && (bytes - shown >= update.apkBytes / 100 || bytes == update.apkBytes)) {
                        shown = bytes
                        mutableState.value = State.Downloading(update.versionName, bytes.toFloat() / update.apkBytes)
                    }
                }
            }
            val refusal = withContext(Dispatchers.IO) { archiveRefusal(inspect(file), app.packageName, update, runningCertificates()) }
            if (refusal != null) {
                file.delete()
                throw UpdateUnverified(refusal)
            }
            apk = file
            file
        } catch (e: CancellationException) {
            // Cancelled (the network went metered, or Install took over): not a failure.
            throw e
        } catch (e: UpdateUnverified) {
            Log.w(TAG, "update download refused: ${e.message}")
            forget()
            if (!quiet) mutableState.value = State.Failed(UNVERIFIED, update.versionName)
            null
        } catch (e: Exception) {
            Log.w(TAG, "update download failed: $e")
            if (!quiet) mutableState.value = State.Failed(DOWNLOAD_FAILED, update.versionName, retry = true)
            null
        }
    }

    /** An update that failed verification is not offered again until a check offers it afresh. */
    private fun forget() {
        offered?.let { File(dir, partFileName(it)).delete() }
        offered = null
        apk?.delete()
        apk = null
    }

    private fun inspect(file: File): ArchiveFacts? {
        val info = app.packageManager.getPackageArchiveInfo(file.path, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
            ?: return null
        val signing = info.signingInfo ?: return null
        return ArchiveFacts(info.packageName, info.longVersionCode, signers(signing), certificates(signing))
    }

    private fun runningCertificates(): Set<String> = runCatching {
        app.packageManager.getPackageInfo(app.packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
            .signingInfo?.let(::signers).orEmpty()
    }.getOrDefault(emptySet())

    private fun signers(signing: SigningInfo): Set<String> = signing.apkContentsSigners.orEmpty().map { sha256(it.toByteArray()) }.toSet()

    private fun certificates(signing: SigningInfo): Set<String> =
        signers(signing) + if (signing.hasMultipleSigners()) emptySet() else signing.signingCertificateHistory.orEmpty().map { sha256(it.toByteArray()) }

    /**
     * Writes [file] into an installer session, hashing it again on the way so
     * the bytes the installer gets are the bytes that were verified, not
     * whatever sits in the cache by now.
     */
    private fun commit(update: UpdateManifest.AndroidUpdate, file: File, automatic: Boolean, stillAllowed: () -> Boolean) {
        val installer = app.packageManager.packageInstaller
        val silent = silentInstall()
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setSize(file.length())
            setInstallReason(PackageManager.INSTALL_REASON_USER)
            // Android installs without asking only when this app is its own installer of record and nobody else owns
            // its updates, and only with UPDATE_PACKAGES_WITHOUT_USER_ACTION declared. Otherwise it asks, and the confirmation
            // is handled below.
            if (silent) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            try {
                val digest = BoundedDigest(update.apkBytes)
                session.openWrite("base.apk", 0, file.length()).use { out ->
                    file.inputStream().use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            digest.update(buffer, 0, read)
                            out.write(buffer, 0, read)
                        }
                    }
                    session.fsync(out)
                }
                if (digest.bytes != update.apkBytes || digest.finish() != update.apkSha256) throw UpdateUnverified("the downloaded file changed before install")
                // The copy took time: a call, a draft or a sign-in may have appeared since the countdown ended.
                if (!stillAllowed()) throw AutomaticAbandoned()
                // Written synchronously, before the commit that ends this process: see UpdatedNotice.
                if (automatic && silent) markAutomatic(update.versionCode)
                // Mutable so the installer can add its status, and explicit,
                // which Android 14 requires of a mutable PendingIntent.
                val status = Intent(app, UpdateInstallReceiver::class.java).setPackage(app.packageName)
                val pending = PendingIntent.getBroadcast(app, id, status, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                session.commit(pending.intentSender)
            } catch (e: Throwable) {
                session.abandon()
                if (automatic) markAutomatic(null)
                if (e is BoundedDigest.TooLong) throw UpdateUnverified("the downloaded file changed before install")
                throw e
            }
        }
    }

    /** The installer's answer, through [UpdateInstallReceiver]. */
    fun onInstallStatus(intent: Intent) {
        val version = offered?.versionName
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                // Android is asking: this install is not one that needed no one's answer.
                markAutomatic(null)
                val confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                if (confirm == null) {
                    mutableState.value = State.Failed(INSTALL_FAILED, version, retry = true)
                    return
                }
                // Only on screen: a confirmation over another app, started by an update the person did not
                // press for, would be a surprise. It waits for the next time KithMoot is shown.
                pendingConfirm = confirm
                if (foregroundFlow.value) showPendingConfirm()
            }
            // Usually never seen: Android stops this process to replace it.
            PackageInstaller.STATUS_SUCCESS -> { forget(); mutableState.value = State.Idle }
            // The person said no. The verified file stays, so Install works again.
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                markAutomatic(null)
                mutableState.value = version?.let { State.Ready(it) } ?: State.Idle
            }
            else -> {
                markAutomatic(null)
                Log.w(TAG, "update install failed: $status ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
                mutableState.value = State.Failed(INSTALL_FAILED, version, retry = true)
            }
        }
    }

    /** Opens Zapstore, or returns false when it cannot be launched. */
    fun openZapstore(): Boolean {
        val launch = app.packageManager.getLaunchIntentForPackage(ZAPSTORE) ?: return false
        return runCatching { app.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

    companion object {
        private const val TAG = "KithMootUpdates"
        const val PRODUCTION_ID = "dev.forgesworn.kithmoot"
        /** Zapstore's application id: `applicationId` in zapstore/zapstore's android/app/build.gradle.kts. */
        const val ZAPSTORE = "dev.zapstore.app"
        private val RELAY_SOURCE = Any()
        internal const val PREFS_NAME = "kithmoot.updates.v1"
        private const val KEY_AUTOMATIC = "automatic"
        private const val KEY_SNOOZE_UNTIL = "snooze_until"
        /** The version code of an update installed on its own with no one's answer; read after the app is replaced. */
        internal const val KEY_AUTO_INSTALL = "auto_install_version_code"
        private const val COUNTDOWN_TICK_MS = 250L

        const val CHECK_FAILED = "Could not check for updates. Try again later."
        const val UNVERIFIED = "An update was offered that KithMoot could not verify, so it was not installed."
        const val DOWNLOAD_FAILED = "The update could not be downloaded. Try again."
        const val INSTALL_FAILED = "The update could not be installed. Try again."
        const val PERMISSION = "Allow KithMoot to install apps in Android settings, then try again."
    }
}

private val PART_FILE_NAME = Regex("^apk-(\\d+)-[0-9a-f]{64}\\.part$")

/** Removes old partial downloads and leftover APKs while preserving partials for versions newer than [currentVersionCode]. */
internal fun pruneStaleUpdateFiles(dir: File, currentVersionCode: Long) {
    if (!dir.isDirectory) return
    dir.listFiles().orEmpty().forEach { entry ->
        val match = PART_FILE_NAME.matchEntire(entry.name)
        val version = match?.groupValues?.get(1)?.toLongOrNull()
        val keep = entry.isFile && version != null && version > currentVersionCode
        if (!keep) entry.deleteRecursively()
    }
}
