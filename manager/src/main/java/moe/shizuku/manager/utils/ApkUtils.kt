package moe.shizuku.manager.utils.ApkUtils

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import com.reandroid.apk.AndroidFrameworks
import com.reandroid.apk.ApkModule
import com.reandroid.archive.BlockInputSource
import com.reandroid.archive.ByteInputSource
import com.reandroid.arsc.chunk.TableBlock
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import com.reandroid.arsc.chunk.xml.ResXmlDocument
import com.reandroid.arsc.chunk.xml.ResXmlElement
import com.reandroid.common.Namespace
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.utils.ApkSigner
import moe.shizuku.manager.utils.InstallCallbacks
import java.io.File

private const val TAG = "ApkUtils"

const val ORIGINAL_PACKAGE_NAME = "moe.shizuku.privileged.api"

private val app = ShizukuApplication.application
private val appContext = ShizukuApplication.appContext

val workDir by lazy {
    File(appContext.cacheDir, "patcher").also {
        it.deleteRecursively()
        it.mkdirs()
    }
}

fun File.changePackageName(newPkgName: String, maybeCreateSigningKey: Boolean = false): File {
    Log.i(TAG, "Loading APK")
    val module = ApkModule.loadApkFile(this)
    val manifest = module.androidManifest

    Log.i(TAG, "Changing package name")
    val oldPkgName = manifest.packageName
    manifest.packageName = newPkgName

    Log.i(TAG, "Updating provider authorities")
    val providers =
        manifest
            .getApplicationElement()
            .getElements("provider")
    for (provider in providers) {
        val attr = provider.searchAttribute(Namespace.URI_ANDROID, "authorities")
        val auth = attr?.valueAsString ?: continue

        if (auth.startsWith(oldPkgName)) {
            val newAuth = auth.replace(oldPkgName, newPkgName)
            attr.setValueAsString(newAuth)
        }
    }

    Log.i(TAG, "Updating shortcuts")
    // The library would load resources of Android that this app leaves out.
    module.setLoadDefaultFramework(false)
    val metaData = manifest.getApplicationElement().recursiveElements { it.name == "meta-data" }
    for (element in metaData) {
        if (element.searchAttribute(Namespace.URI_ANDROID, "name")?.valueAsString != "android.app.shortcuts") continue
        // By its ID: a release build shortens the path of the file.
        val id = element.searchAttribute(Namespace.URI_ANDROID, "resource")?.data ?: continue
        for (entry in module.tableBlock.getResource(id)) {
            val path = entry.resValue.valueAsString
            val shortcuts = module.loadResXmlDocument(path)
            for (attr in shortcuts.recursiveAttributes { it.name == "targetPackage" }) attr.setValueAsString(newPkgName)
            module.add(BlockInputSource(path, shortcuts))
        }
    }
    // Only read here, so it stays as it was built.
    module.discardTableBlockChanges()

    // The signing key is not packaged: every app on the device can read an installed APK.
    val outFile = File(workDir, "signed.apk")
    return module.buildAndSign(outFile, maybeCreateSigningKey)
}

fun createStubApk(pkgName: String): File {
    Log.i(TAG, "Initializing APK framework")
    val outFile = File(appContext.filesDir, "stub.apk")

    val tableBlock = TableBlock()
    val manifest = AndroidManifestBlock()
    val dummyDex = ByteInputSource(ByteArray(0), "classes.dex")

    val module =
        ApkModule().apply {
            setTableBlock(tableBlock)
            setManifest(manifest)
            add(dummyDex)
        }

    Log.i(TAG, "Adding APK resources")
    val packageBlock = tableBlock.newPackage(0x7f, pkgName)
    val appName =
        packageBlock.getOrCreate("", "string", "app_name").apply {
            setValueAsString("${getAppLabel()} Stub")
        }
    val appIcon =
        packageBlock.getOrCreate("", "drawable", "ic_launcher").apply {
            setValueAsReference(R.drawable.ic_launcher)
        }

    Log.i(TAG, "Creating manifest")
    manifest.apply {
        setPackageName(pkgName)
        setVersionCode(1)
        setVersionName("1.0.0")
        setApplicationLabel(appName.getResourceId())
        setIconResourceId(appIcon.getResourceId())
        setTargetSdkVersion(app.applicationInfo.targetSdkVersion)
        setMinSdkVersion(app.applicationInfo.minSdkVersion)
    }

    return module.buildAndSign(outFile, maybeCreateSigningKey = true)
}

private fun ApkModule.buildAndSign(
    outFile: File,
    maybeCreateSigningKey: Boolean = false
): File {
    Log.i(TAG, "Building new APK")
    val unsignedApk = File(workDir, "unsigned.apk")
    writeApk(unsignedApk)

    Log.i(TAG, "Signing APK")
    val key = ApkSigner.getSigningKey(maybeCreateSigningKey)
    ApkSigner.sign(unsignedApk, outFile, key)

    return outFile
}

fun getAppLabel(): String =
    app
        .applicationInfo
        .loadLabel(appContext.packageManager)
        .toString()

fun getVersionName(): String =
    appContext
        .packageManager
        .getPackageInfo(app.packageName, 0)
        .versionName
        .orEmpty()

fun buildApkFilename(): String {
    val safeLabel =
        getAppLabel()
            .lowercase()
            .replace("[^a-z0-9._-]".toRegex(), "-")

    return "$safeLabel-${getVersionName()}"
}

/** The file the signing key of a hidden copy is saved as, next to its APK. */
fun signingKeyFilename(): String = "${buildApkFilename()}.key"

/** With [onUserAction], the install asks Android to skip the confirmation. If Android insists, the install is dropped and [onUserAction] runs. */
fun Context.installPackage(
    apk: File,
    onUserAction: (() -> Unit)? = null,
    cb: ((Boolean, String?) -> Unit)? = null
) {
    val installer = appContext.packageManager.packageInstaller

    val sessionParams = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
    if (onUserAction != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
        sessionParams.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
    val sessionId = installer.createSession(sessionParams)
    val key = callbacks.add(InstallCallbacks.Entry(cb, onUserAction, sessionId))
    try {
        installer.openSession(sessionId).use { session ->
            apk.inputStream().use { input ->
                session.openWrite("base.apk", 0, apk.length()).use { output ->
                    input.copyTo(output)
                    session.fsync(output)
                }
            }
            session.commit(createInstallerPendingIntent(key).intentSender)
        }
    } catch (e: Exception) {
        // A session that was never committed would otherwise stay behind with the staged APK.
        callbacks.remove(key)
        runCatching { installer.abandonSession(sessionId) }
        throw e
    }
}

fun Context.uninstallPackage(
    pkgName: String,
    cb: ((Boolean, String?) -> Unit)? = null,
) {
    val installer = appContext.packageManager.packageInstaller
    val pendingIntent = createInstallerPendingIntent(callbacks.add(InstallCallbacks.Entry(cb, null)))
    installer.uninstall(pkgName, pendingIntent.intentSender)
}

private const val EXTRA_CALLBACK = "callback"
private val callbacks = InstallCallbacks()

private val installerAction by lazy {
    val action = "${app.packageName}.INSTALLER_RESULT"
    val filter = IntentFilter(action)
    // Registered once for the whole process: results arrive for any operation, whichever screen started it.
    // Before Android 13 a receiver is open to every app unless it asks for a permission. Tsuyu alone has this one, and
    // counts as the sender of the results.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) appContext.registerReceiver(installerReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
    else appContext.registerReceiver(installerReceiver, filter, "moe.shizuku.manager.permission.MANAGER", null)
    action
}

private val installerReceiver =
    object : BroadcastReceiver() {
        override fun onReceive(
            context: Context,
            intent: Intent
        ) {
            val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
            val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
            val key = intent.getIntExtra(EXTRA_CALLBACK, 0)
            val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
            // Every result carries the key of the operation that asked. Without one, nobody waits for it.
            val entry = callbacks.get(key, sessionId) ?: return

            when (status) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    val confirmationIntent = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                    val handler = entry.onUserAction
                    if (handler != null) {
                        callbacks.remove(key)
                        runCatching { context.packageManager.packageInstaller.abandonSession(sessionId) }
                        handler()
                    } else if (confirmationIntent != null) {
                        context.startActivity(confirmationIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }

                else -> callbacks.remove(key, sessionId)?.onResult?.invoke(status == PackageInstaller.STATUS_SUCCESS, msg)
            }
        }
    }

private fun Context.createInstallerPendingIntent(key: Int): PendingIntent {
    val callbackIntent =
        Intent(installerAction).apply {
            setPackage(app.packageName)
            putExtra(EXTRA_CALLBACK, key)
        }

    val flags =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }

    // The key as request code makes this a PendingIntent of its own, with its own extras.
    return PendingIntent.getBroadcast(
        this,
        key,
        callbackIntent,
        flags,
    )
}
