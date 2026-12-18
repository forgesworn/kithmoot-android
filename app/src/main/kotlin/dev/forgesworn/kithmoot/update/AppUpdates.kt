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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * In-app updates for a copy installed from the downloads page.
 *
 * [UpdateFlow] decides what to trust; this wires it to Android. Checks run
 * shortly after launch and then at most every six hours while KithMoot is on
 * screen, never in the background. Nothing downloads until the person presses
 * Install, since an APK is well over a hundred megabytes.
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

    private val prefs = app.getSharedPreferences("kithmoot.updates.v1", Context.MODE_PRIVATE)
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
    private var offered: UpdateManifest.AndroidUpdate? = null
    private var apk: File? = null
    /** Install was pressed and sent the person to allow installs from KithMoot. */
    private var awaitingPermission = false

    init {
        // The built-in call relay carries other people's calls; replacing the app would cut them. Watched
        // from the start, since the connection to its process is only made when something asks for it.
        scope.launch {
            dev.forgesworn.kithmoot.callrelay.BuiltInRelay.get(app).state.collect { relay ->
                idle.report(RELAY_SOURCE, if (relayBlocks(relay?.phase, relay?.wanted == true)) setOf(Busy.RELAY) else emptySet())
            }
        }
        // Whatever an earlier run downloaded is either installed by now or stale,
        // and so is any installer session it left behind (the process can die
        // between creating one and committing it).
        scope.launch(Dispatchers.IO) {
            dir.deleteRecursively()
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
        onForeground(foreground)
    }

    private var foreground = false

    /** MainActivity's visibility: checks run only while KithMoot is on screen. */
    fun onForeground(shown: Boolean) {
        foreground = shown
        loop?.cancel()
        loop = null
        if (!shown) return
        if (awaitingPermission && app.packageManager.canRequestPackageInstalls()) {
            awaitingPermission = false
            install()
        }
        // Back from the installer's confirmation without an answer from it:
        // the verified file is still there, so Install works again.
        (mutableState.value as? State.Installing)?.let { if (apk?.isFile == true) mutableState.value = State.Ready(it.versionName) }
        if (!automatic.value) return
        loop = scope.launch {
            var returning = true
            while (isActive) {
                val now = SystemClock.elapsedRealtime()
                delay(cadence.nextDelayMs(now - startedAt, lastCheck?.let { now - it }, returning))
                returning = false
                runCheck()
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
        lastCheck = SystemClock.elapsedRealtime()
        when (mutableState.value) {
            is State.Checking, is State.Downloading, is State.Installing -> return
            else -> Unit
        }
        if (prefetch?.isActive == true || work?.isActive == true) return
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
                withContext(Dispatchers.IO) { commit(update, file) }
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
    private fun commit(update: UpdateManifest.AndroidUpdate, file: File) {
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setSize(file.length())
            setInstallReason(PackageManager.INSTALL_REASON_USER)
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
                // Mutable so the installer can add its status, and explicit,
                // which Android 14 requires of a mutable PendingIntent.
                val status = Intent(app, UpdateInstallReceiver::class.java).setPackage(app.packageName)
                val pending = PendingIntent.getBroadcast(app, id, status, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                session.commit(pending.intentSender)
            } catch (e: Throwable) {
                session.abandon()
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
                val confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                if (confirm == null) {
                    mutableState.value = State.Failed(INSTALL_FAILED, version, retry = true)
                    return
                }
                runCatching { app.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure {
                    Log.w(TAG, "could not show the install confirmation: $it")
                    mutableState.value = State.Failed(INSTALL_FAILED, version, retry = true)
                }
            }
            // Usually never seen: Android stops this process to replace it.
            PackageInstaller.STATUS_SUCCESS -> { forget(); mutableState.value = State.Idle }
            // The person said no. The verified file stays, so Install works again.
            PackageInstaller.STATUS_FAILURE_ABORTED -> mutableState.value = version?.let { State.Ready(it) } ?: State.Idle
            else -> {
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
        private const val KEY_AUTOMATIC = "automatic"

        const val CHECK_FAILED = "Could not check for updates. Try again later."
        const val UNVERIFIED = "An update was offered that KithMoot could not verify, so it was not installed."
        const val DOWNLOAD_FAILED = "The update could not be downloaded. Try again."
        const val INSTALL_FAILED = "The update could not be installed. Try again."
        const val PERMISSION = "Allow KithMoot to install apps in Android settings, then try again."
    }
}
