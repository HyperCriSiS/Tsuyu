package moe.shizuku.manager.utils

import android.content.Context
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import moe.shizuku.manager.MainActivity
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
        val digest: String
    )

    @Serializable
    data class GitHubRelease(
        val tag_name: String,
        val prerelease: Boolean,
        val assets: List<GitHubAsset>
    )

    @Serializable
    data class GitHubAsset(
        val name: String,
        val browser_download_url: String,
        val digest: String
    )

    private lateinit var latestRelease: Release

    suspend fun checkAndInstallUpdates() {
        when (checkForUpdate()) {
            true -> update()
            false -> toast(R.string.update_latest_installed)
            null -> toast(R.string.update_check_failed)
        }
    }

    private fun toast(text: Int) = Toast.makeText(appContext, text, Toast.LENGTH_SHORT).show()

    fun isCheckForUpdatesEnabled(): Boolean = ShizukuSettings.getUpdateMode() != ShizukuSettings.UpdateMode.OFF

    suspend fun isNewUpdateAvailable(): Boolean {
        val lastPromptedVersion =
            Version.parse(ShizukuSettings.getLastPromptedVersion())
                ?: Version.parse(getVersionName())
                ?: return false
        return if (isUpdateAvailable()) latestRelease.version > lastPromptedVersion else false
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

    const val EXTRA_UPDATE = "update"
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
        prefs.edit().putString(KEY_LAST_BACKGROUND_VERSION, version.toString()).apply()
        ActivityLog.add(ActivityLog.Event.UPDATE_FOUND, version.toString())
        if (prefs.getBoolean(KEY_AUTO_INSTALL, false) && canInstall() && !needsSigningKey() && installQuietly()) return
        notifyUpdate(version.toString())
    }

    private const val KEY_LAST_BACKGROUND_VERSION = "update_last_background_version"
    private const val KEY_PENDING_UPDATE = "update_pending"

    const val KEY_AUTO_INSTALL = "update_auto_install"

    // Returns false when the install failed or needs the user. On success Android replaces
    // this process, so the call usually never returns.
    private suspend fun installQuietly(): Boolean {
        // Any failure returns false, so the caller still posts the notification for this version.
        return try {
            val apk = downloadApk()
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
        }
    }

    private fun notifyUpdate(version: String) {
        val nm = NotificationManagerCompat.from(appContext)
        nm.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                .setName(appContext.getString(R.string.notification_channel_updates)).build()
        )
        val intent = Intent(appContext, MainActivity::class.java)
            .putExtra(EXTRA_UPDATE, true)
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
            if (app.packageName == apkPackageName) apk else apk.changePackageName(app.packageName)
        }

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

    suspend fun update() {
        if (!::latestRelease.isInitialized && !isUpdateAvailable()) return

        if (!canInstall()) {
            pendingUpdate = true
            appContext.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return
        }

        if (needsSigningKey()) {
            signingKeyRequest?.invoke()
                ?: Toast.makeText(appContext, appContext.getString(R.string.stealth_key_needed, signingKeyFilename()), Toast.LENGTH_LONG).show()
            return
        }

        toast(R.string.update_downloading)

        val apk = try {
            downloadApk()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            toast(R.string.update_download_failed)
            return
        }

        // Staging copies the whole APK into the installer session, so it stays off the main thread.
        try {
            withContext(Dispatchers.IO) {
                appContext.installPackage(apk) { isSuccess, msg ->
                    // The toast has no room for Android's reason, so the activity log keeps it.
                    if (!isSuccess) ActivityLog.add(ActivityLog.Event.UPDATE_FAILED, msg.orEmpty())
                    toast(if (isSuccess) R.string.update_success else R.string.update_failed)
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ActivityLog.add(ActivityLog.Event.UPDATE_FAILED, e.message.orEmpty())
            toast(R.string.update_failed)
        }
    }

    @Serializable
    private data class ReleaseNotes(val body: String? = null)

    /**
     * The release notes of the installed version as Markdown. Null when GitHub has none for it or did not
     * answer in time: the wait ends after [RELEASE_NOTES_TIMEOUT] whatever the network is doing.
     */
    suspend fun fetchReleaseNotes(): String? = withTimeoutOrNull(RELEASE_NOTES_TIMEOUT) {
        suspendCancellableCoroutine { cont ->
            val url = "https://api.github.com/repos/HyperCriSiS/Tsuyu/releases/tags/v${BuildConfig.VERSION_NAME}"
            val call = client.newCall(Request.Builder().url(url).build())
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resume(null)
                }

                override fun onResponse(call: Call, response: Response) {
                    val notes = runCatching {
                        response.use {
                            if (it.isSuccessful) json.decodeFromString<ReleaseNotes>(it.body!!.string()).body else null
                        }
                    }.getOrNull()
                    if (cont.isActive) cont.resume(notes?.takeIf(String::isNotBlank))
                }
            })
        }
    }

    private const val RELEASE_NOTES_TIMEOUT = 5_000L

    private suspend fun fetchLatestRelease(): Release? =
        withContext(Dispatchers.IO) {
            val url = "https://api.github.com/repos/HyperCriSiS/Tsuyu/releases"
            val request = Request.Builder().url(url).build()
            val response = client.newCall(request).execute()
            val body = response.body?.string() ?: throw Exception("Couldn't fetch releases")

            val releases = json.decodeFromString<List<GitHubRelease>>(body)
            val filtered =
                if (ShizukuSettings.getUpdateMode() == ShizukuSettings.UpdateMode.BETA) {
                    releases
                } else {
                    releases.filter { !it.prerelease }
                }

            filtered
                .mapNotNull { release ->
                    val version =
                        Version.parse(release.tag_name)
                            ?: return@mapNotNull null
                    val asset =
                        release.assets.firstOrNull { it.name.endsWith(".apk") }
                            ?: return@mapNotNull null

                    Release(
                        version = version,
                        filename = asset.name,
                        url = asset.browser_download_url,
                        digest = asset.digest
                    )
                }.maxByOrNull { it.version }
                ?.also { latestRelease = it }
        }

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
