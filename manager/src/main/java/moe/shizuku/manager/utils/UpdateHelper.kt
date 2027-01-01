package moe.shizuku.manager.utils

import kotlinx.coroutines.launch
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CoroutineScope
import android.annotation.SuppressLint
import android.content.Context
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import android.app.ActivityManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.UserManager
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.home.WhatsNew
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.decodeFromString
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.utils.ApkUtils.*
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException

object UpdateHelper {
    private val app = ShizukuApplication.application
    private val appContext = ShizukuApplication.appContext

    private val client = OkHttpClient()
    private val json = Json { ignoreUnknownKeys = true }

    data class Version(
        val major: Int,
        val minor: Int,
        val patch: Int,
        val commit: Int = 0,
        val beta: Boolean = false,
    ) : Comparable<Version> {
        override fun compareTo(other: Version): Int =
            compareValuesBy(
                this,
                other,
                { it.major },
                { it.minor },
                { it.patch },
                { it.commit },
                // A beta comes before the stable release of the same version.
                { !it.beta },
            )

        override fun toString(): String =
            (if (commit == 0) "$major.$minor.$patch" else "$major.$minor.$patch.r$commit") +
                if (beta) "-beta" else ""

        companion object {
            /** Null when either side is unknown, so "no answer" is never taken for "up to date". */
            fun isNewer(latest: Version?, current: Version?): Boolean? =
                if (latest == null || current == null) null else latest > current

            /** The version that build.gradle made this version code from. */
            fun ofCode(code: Int) = Version(code / 100_000_000, code / 1_000_000 % 100, code / 10_000 % 100, beta = code % 10_000 < 5_000)

            fun parse(tag: String): Version? {
                val regex = Regex("""(\d+)\.(\d+)\.(\d+)(?:\.r(\d+))?(-beta)?""")
                val match = regex.find(tag) ?: return null
                val (major, minor, patch, commit, beta) = match.destructured
                return Version(
                    major.toInt(),
                    minor.toInt(),
                    patch.toInt(),
                    commit.toIntOrNull() ?: 0,
                    beta.isNotEmpty(),
                )
            }
        }
    }

    data class Release(
        val version: Version,
        val filename: String,
        val url: String,
        val digest: String,
        val notes: String
    )

    @Serializable
    data class GitHubRelease(
        val tag_name: String,
        val prerelease: Boolean,
        val assets: List<GitHubAsset>,
        val body: String? = null
    ) {
        /** Tsuyu itself, by its file name: the release may carry another app too, which would not install over this one. */
        fun apk(): GitHubAsset? = assets.firstOrNull { it.name.startsWith("shizuku-") && it.name.endsWith(".apk") }
    }

    @Serializable
    data class GitHubAsset(
        val name: String,
        val browser_download_url: String,
        // Missing for some files. Only an APK that has one is offered.
        val digest: String? = null
    )

    private lateinit var latestRelease: Release

    // Not the scope of a screen: built anew during the download, it would end the update without a word.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** The update to offer. Without one the user hears why. */
    suspend fun findUpdate(): Release? {
        when (checkForUpdate()) {
            true -> return latestRelease
            false -> toast(R.string.update_latest_installed)
            null -> toast(R.string.update_check_failed)
        }
        return null
    }

    /** Installs the last update that was found. */
    fun installFound() = scope.launch { install() }

    /** Whether the user has read the release notes of the installed version before the update. */
    fun hasReadNotes(): Boolean =
        ShizukuSettings.getLocalPreferences().getString(KEY_READ_NOTES, null) == Version.parse(getVersionName())?.toString()

    fun setReadNotes(version: Version) =
        ShizukuSettings.getLocalPreferences().edit().putString(KEY_READ_NOTES, version.toString()).apply()

    private fun toast(text: Int) = Toast.makeText(appContext, text, Toast.LENGTH_SHORT).show()

    fun isCheckForUpdatesEnabled(): Boolean = ShizukuSettings.getUpdateMode() != ShizukuSettings.UpdateMode.OFF

    suspend fun isNewUpdateAvailable(): Boolean {
        val lastPromptedVersion =
            Version.parse(ShizukuSettings.getLastPromptedVersion())
                ?: Version.parse(getVersionName())
                ?: return false
        // Nobody asked for this search, so nobody hears that it failed.
        return if (isUpdateAvailable(quiet = true)) latestRelease.version > lastPromptedVersion else false
    }

    /** Null when the check gave no answer: GitHub was not reachable or lists no release to compare with. */
    private suspend fun checkForUpdate(): Boolean? =
        try {
            Version.isNewer(fetchLatestRelease()?.version, Version.parse(getVersionName()))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            null
        }

    suspend fun isUpdateAvailable(quiet: Boolean = false): Boolean {
        val available = checkForUpdate()
        if (available == null && !quiet) toast(R.string.update_check_failed)
        return available == true
    }

    private const val KEY_READ_NOTES = "whats_new_read"
    private const val EXTRA_UPDATE = "update"
    private const val KEY_REQUEST = "update_request"

    /** What Tsuyu itself sends along. Every app can open the home screen, but none may start an update or the service with it, or pair. */
    val requestSecret: String
        get() = ShizukuSettings.getLocalPreferences().run {
            getString(KEY_REQUEST, null) ?: Token.generateToken().also { edit().putString(KEY_REQUEST, it).apply() }
        }

    /** An extra that Tsuyu cannot read makes this throw up to Android 12, and any app can open the screen with one. */
    fun isRequest(intent: Intent, extra: String = EXTRA_UPDATE) =
        runCatching { intent.getStringExtra(extra) }.getOrNull()?.let { it == requestSecret } == true

    private const val CHANNEL = "updates"
    private const val NOTIFICATION_ID = 4

    /**
     * The periodic background check. A new version is logged once and announced by a notification,
     * unless automatic installation is on and Android lets the update install without asking.
     */
    suspend fun backgroundCheck() {
        if (!isUpdateAvailable(quiet = true)) return
        val version = latestRelease.version
        val prefs = ShizukuSettings.getPreferences()
        val handled = Version.parse(prefs.getString(KEY_LAST_BACKGROUND_VERSION, "") ?: "")
            ?: Version.parse(getVersionName()) ?: return
        // Each version is handled once: a failed or interrupted quiet install is not retried on every run.
        if (version <= handled) return
        val name = version.toString()
        // The process ended or Android stopped the work in the middle of the install. So far nobody heard of the version.
        val interrupted = prefs.getString(KEY_STARTED_BACKGROUND_VERSION, null) == name
        if (!interrupted) {
            prefs.edit().putString(KEY_STARTED_BACKGROUND_VERSION, name).apply()
            ActivityLog.add(ActivityLog.Event.UPDATE_FOUND, name)
        }
        val quietly = !interrupted && prefs.getBoolean(KEY_AUTO_INSTALL, false) &&
            (canInstall() || ShizukuStateMachine.isRunning()) && !needsSigningKey()
        if (!quietly || !installQuietly()) notifyUpdate(name)
        prefs.edit().putString(KEY_LAST_BACKGROUND_VERSION, name).apply()
    }

    private const val KEY_STARTED_BACKGROUND_VERSION = "update_started_background_version"
    private const val KEY_LAST_BACKGROUND_VERSION = "update_last_background_version"
    private const val KEY_PENDING_UPDATE = "update_pending"

    const val KEY_AUTO_INSTALL = "update_auto_install"

    // Returns false when the install failed or needs the user. On success Android replaces
    // this process, so the call usually never returns.
    private suspend fun installQuietly(): Boolean {
        // The user is updating right now.
        if (!installing.tryLock()) return true
        // Any failure returns false, so the caller still posts the notification for this version.
        return try {
            val apk = downloadApk()
            // Nobody asked for it now, but whoever has Tsuyu open gets it back.
            installThroughServer(apk, reopen = isOnScreen()).let {
                if (it != false) return it == true
                if (!canInstall()) {
                    ActivityLog.add(ActivityLog.Event.UPDATE_FAILED, serverRefusal)
                    return false
                }
            }
            withTimeoutOrNull(120_000) {
                suspendCancellableCoroutine { cont ->
                    appContext.installPackage(apk, onUserAction = { if (cont.isActive) cont.resume(false) }) { ok, msg ->
                        if (!ok) ActivityLog.add(ActivityLog.Event.UPDATE_FAILED, msg.orEmpty())
                        if (cont.isActive) cont.resume(ok)
                    }
                }
            } ?: false
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ActivityLog.add(ActivityLog.Event.UPDATE_FAILED, e.message.orEmpty())
            false
        } finally {
            installing.unlock()
        }
    }

    // One at a time: another download would overwrite the file that is being installed.
    private val installing = Mutex()

    /**
     * The running server installs the update, as "adb install" does. That needs no confirmation and no
     * permission to install unknown apps. On success Android ends this process, so what is left to do is part
     * of the command, in the background where it outlives the shell that the server ends with its client.
     * False when no server answers or the manufacturer does not let adb install: then Android has to ask. Null
     * when there was no answer in time: it may still install, so nothing else should.
     */
    private suspend fun installThroughServer(apk: File, reopen: Boolean): Boolean? = withContext(Dispatchers.IO) {
        // One that hangs would take the whole time.
        if (ServerShell.run("true") == null) {
            serverRefusal = "no answer from the server"
            return@withContext false
        }
        val user = UserHandleCompat.myUserId()
        val install = "cmd package install -r -i ${app.packageName} --user $user -S ${apk.length()} <&3"
        // Older Android ends what it finds of the app once more, just after the install. Newer Android opens the
        // app again by itself, and a second screen would cover the first one with the release notes.
        val open = if (reopen) " && sleep 1 && am start --activity-single-top --user $user -n ${app.packageName}/${MainActivity::class.java.name}" else ""
        val output = ServerShell.run("sh", "-c", "exec 3<&0; { $install$open; } 2>&1 & wait",
            input = apk, timeoutSeconds = SERVER_INSTALL_TIMEOUT)
        if (output == null) ActivityLog.add(ActivityLog.Event.UPDATE_FAILED, "no answer from the server")
        else if ("Success" !in output) {
            serverRefusal = output.trim()
            Log.w("UpdateHelper", "install through the server: $serverRefusal")
        }
        output?.contains("Success")
    }

    private const val SERVER_INSTALL_TIMEOUT = 120L

    /** Why the server did not install the last update. */
    private var serverRefusal = ""

    /** Whether the user is looking at the app right now, and not only its service runs. */
    private fun isOnScreen() = ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState)
        .importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND

    private fun notifyUpdate(version: String) {
        val nm = NotificationManagerCompat.from(appContext)
        nm.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                .setName(appContext.getString(R.string.notification_channel_updates)).build()
        )
        val intent = Intent(appContext, MainActivity::class.java)
            .putExtra(EXTRA_UPDATE, requestSecret)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        // A request code of its own: with the shared 0, another notification's intent would replace the extra.
        val pi = PendingIntent.getActivity(appContext, NOTIFICATION_ID, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(appContext, CHANNEL)
            .setSmallIcon(R.drawable.ic_system_icon)
            .setContentTitle(appContext.getString(R.string.notification_update_title, version))
            .setContentText(appContext.getString(R.string.notification_update_text))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(NOTIFICATION_ID, notification) }
    }

    private suspend fun downloadApk(): File =
        withContext(Dispatchers.IO) {
            val apk = latestRelease.download()
            val apkPackageName = appContext.packageManager.getPackageArchiveInfo(apk.path, 0)?.packageName
            if (app.packageName == apkPackageName) return@withContext apk
            // Android checks who signed an update. This copy signs it anew, so nobody else would notice.
            if (apk.signers() != listOf(RELEASE_SIGNER)) {
                apk.delete()
                throw SecurityException("The update is not signed with the key of the releases")
            }
            apk.changePackageName(app.packageName)
        }

    /** The old flag, because Android 9 and 10 do not answer the new one for a file. */
    @Suppress("DEPRECATION")
    private fun File.signers(): List<String> =
        appContext.packageManager.getPackageArchiveInfo(path, PackageManager.GET_SIGNATURES)?.signatures.orEmpty().map(Backup::digest)

    /** SHA-256 of the certificate that signs the releases on GitHub. */
    private const val RELEASE_SIGNER = "4afa08986e42abe977e868efb14129d707371497241c498501d964c858183103"

    /** Set by the screen that can ask the user for the key file. */
    var signingKeyRequest: (() -> Unit)? = null

    // A hidden copy signs its own updates. Its key is not part of the APK, the user hands it over once.
    private fun needsSigningKey(): Boolean = app.packageName != ORIGINAL_PACKAGE_NAME && !ApkSigner.canSignUpdates()

    fun updateLastPromptedVersion() = ShizukuSettings.setLastPromptedVersion(latestRelease.version.toString())

    // Kept on disk: some systems (GrapheneOS) kill the app as soon as the permission is granted.
    private var pendingUpdate: Boolean
        get() = ShizukuSettings.getLocalPreferences().getBoolean(KEY_PENDING_UPDATE, false)
        set(value) = ShizukuSettings.getLocalPreferences().edit().putBoolean(KEY_PENDING_UPDATE, value).apply()

    private fun canInstall(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || appContext.packageManager.canRequestPackageInstalls()

    // The system drops the install when it has to ask for the "install unknown apps" permission
    // first. Ask for it before downloading, and continue the update once the user returns, even when
    // the app was restarted in between.
    fun takePendingUpdate(): Boolean {
        if (!pendingUpdate) return false
        pendingUpdate = false
        return canInstall()
    }

    private fun askToInstall() {
        // The switch would be locked, for example by Advanced Protection.
        if (isInstallingBlocked()) return toastFailed()
        pendingUpdate = true
        appContext.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    @SuppressLint("InlinedApi")
    private fun isInstallingBlocked(): Boolean = appContext.getSystemService(UserManager::class.java).run {
        hasUserRestriction(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES) || hasUserRestriction(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY)
    }

    /**
     * Android's installer can refuse what the service may still install, as adb does: under Advanced Protection,
     * and apps that are not registered with Google.
     */
    private fun toastFailed(reason: String? = null) =
        toast(if (ShizukuStateMachine.isRunning() || isCanceled(reason)) R.string.update_failed else R.string.update_failed_start)

    /** INSTALL_FAILED_ABORTED: the user said no. */
    private fun isCanceled(reason: String?) = "ABORTED" in reason.orEmpty()

    /** Checks again, because the offer may be old: another version or another channel may count by now. */
    /** Goes on with an update that the user has agreed to already. */
    fun update() = scope.launch {
        if (isUpdateAvailable()) install()
    }

    private suspend fun install() {
        if (!canInstall() && !ShizukuStateMachine.isRunning()) return askToInstall()

        if (needsSigningKey()) {
            signingKeyRequest?.invoke()
                ?: Toast.makeText(appContext, appContext.getString(R.string.stealth_key_needed, signingKeyFilename()), Toast.LENGTH_LONG).show()
            return
        }

        toast(R.string.update_downloading)
        // A second tap only shows again what is going on.
        if (!installing.tryLock()) return
        try {
            downloadAndInstall()
        } finally {
            installing.unlock()
        }
    }

    private suspend fun downloadAndInstall() {
        val apk = try {
            downloadApk()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ActivityLog.add(ActivityLog.Event.UPDATE_FAILED, e.message.orEmpty())
            // A file that is not the one of the release has nothing to do with the connection. The log has the reason.
            toast(if (e is SecurityException) R.string.update_failed else R.string.update_download_failed)
            return
        }

        // The user asked for the update here, so the new version shows up again in place of the old one.
        when (installThroughServer(apk, reopen = isOnScreen())) {
            true -> return
            null -> return toast(R.string.update_failed)
            false -> Unit
        }
        if (!canInstall()) return askToInstall()

        // Staging copies the whole APK into the installer session, so it stays off the main thread.
        try {
            withContext(Dispatchers.IO) {
                appContext.installPackage(apk) { isSuccess, msg ->
                    // The toast has no room for Android's reason, so the activity log keeps it.
                    if (!isSuccess) ActivityLog.add(ActivityLog.Event.UPDATE_FAILED, msg.orEmpty())
                    if (isSuccess) toast(R.string.update_success) else toastFailed(msg)
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ActivityLog.add(ActivityLog.Event.UPDATE_FAILED, e.message.orEmpty())
            toastFailed()
        }
    }

    /**
     * The release notes as Markdown that an update from version [since] to the installed one brought. Null when
     * GitHub does not list the installed version or did not answer in time: the wait ends after
     * [RELEASE_NOTES_TIMEOUT] whatever the network is doing.
     */
    suspend fun fetchReleaseNotes(since: Version?): String? = withTimeoutOrNull(RELEASE_NOTES_TIMEOUT) {
        try {
            val installed = Version.parse(getVersionName()) ?: return@withTimeoutOrNull null
            val notes = fetchReleases().filter { !it.prerelease || installed.beta || takesBetas() }
                .mapNotNull { release -> Version.parse(release.tag_name)?.let { it to release.body.orEmpty() } }
            if (notes.any { it.first == installed }) WhatsNew.collect(notes, since, installed) else null
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            null
        }
    }

    private const val RELEASE_NOTES_TIMEOUT = 5_000L

    private fun takesBetas() = ShizukuSettings.getUpdateMode() == ShizukuSettings.UpdateMode.BETA

    private suspend fun fetchReleases(): List<GitHubRelease> = suspendCancellableCoroutine { cont ->
        val call = client.newCall(Request.Builder().url("https://api.github.com/repos/HyperCriSiS/Tsuyu/releases").build())
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val releases = runCatching {
                    response.use { json.decodeFromString<List<GitHubRelease>>(it.body!!.string()) }
                }
                if (cont.isActive) cont.resumeWith(releases)
            }
        })
    }

    private suspend fun fetchLatestRelease(): Release? =
        fetchReleases()
            .filter { !it.prerelease || takesBetas() }
            .mapNotNull { release ->
                val asset = release.apk() ?: return@mapNotNull null
                Release(
                    version = Version.parse(release.tag_name) ?: return@mapNotNull null,
                    filename = asset.name,
                    url = asset.browser_download_url,
                    digest = asset.digest ?: return@mapNotNull null,
                    notes = release.body.orEmpty()
                )
            }.let { releases ->
                val latest = releases.maxByOrNull { it.version } ?: return@let null
                // All that the user gets with the update, not only the last step.
                latest.copy(notes = WhatsNew.collect(releases.map { it.version to it.notes }, Version.parse(getVersionName()), latest.version))
            }
            ?.also { latestRelease = it }

    private suspend fun Release.download(): File =
        withContext(Dispatchers.IO) {
            val request = Request.Builder().url(url).build()

            val apkFile = File(appContext.cacheDir, filename)
            client.newCall(request).execute().use { response ->
                apkFile.outputStream().use { out ->
                    response.body?.byteStream()?.copyTo(out)
                }
            }

            val downloadedDigest = "sha256:" + apkFile.inputStream().use { it.sha256() }
            if (downloadedDigest != digest) {
                apkFile.delete()
                throw SecurityException("Digest of downloaded file does not match the one reported by GitHub")
            }

            apkFile
        }

}
