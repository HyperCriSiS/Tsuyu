package moe.shizuku.manager.stealth

import android.app.Application
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.utils.ApkSigner
import moe.shizuku.manager.utils.ApkUtils.*
import moe.shizuku.manager.utils.copyVerified
import java.io.File
import java.io.IOException

sealed class UiState {
    data class Idle(
        val action: Action,
    ) : UiState()

    object Loading : UiState()

    /** The copy is written to the chosen folder and read back. */
    object Cloned : UiState()

    /** Android has installed or uninstalled the original. */
    object Done : UiState()

    data class Error(
        val error: Exception,
    ) : UiState()
}

enum class Action {
    HIDE,
    UNHIDE,
    REHIDE
}

enum class ApkType {
    CLONE,
    STUB
}

class StealthTutorialViewModel(
    application: Application,
    private val savedState: SavedStateHandle,
) : AndroidViewModel(application) {
    private val app: Application = getApplication()
    private val appContext = app.applicationContext

    private val _uiState = MutableLiveData<UiState>(UiState.Idle(Action.HIDE))
    val uiState: LiveData<UiState> = _uiState

    // Android may end the process while the folder is chosen.
    private var cloneName: String?
        get() = savedState["package_name"]
        set(value) = savedState.set("package_name", value)

    private fun isShizukuHidden() =
        runCatching {
            appContext.packageManager.getPackageInfo(ORIGINAL_PACKAGE_NAME, 0)
        }.isFailure

    init {
        refresh()
    }

    fun refresh() {
        val action =
            if (isShizukuHidden()) Action.UNHIDE
            else if (app.packageName == ORIGINAL_PACKAGE_NAME) Action.HIDE
            else Action.REHIDE
        _uiState.value = UiState.Idle(action)
    }

    fun setPackageName(packageName: String? = null) {
        cloneName = packageName ?: app.packageName.appendRandomSuffix()
    }

    /** [outDir] is the folder a clone is saved to. It travels with the job, so a rotation cannot lose it. */
    fun createApk(apkType: ApkType, outDir: Uri? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                _uiState.postValue(UiState.Loading)

                when (apkType) {
                    ApkType.CLONE -> {
                        File(app.applicationInfo.sourceDir)
                            .changePackageName(cloneName!!, maybeCreateSigningKey = true)
                            .also {
                                val apkDoc = export(it, outDir!!, "application/vnd.android.package-archive", buildApkFilename())
                                // The copy signs its own updates with this key and asks for the file then.
                                try {
                                    export(ApkSigner.keystoreFile, outDir, "application/octet-stream", signingKeyFilename())
                                } catch (e: Exception) {
                                    // Without its key the APK cannot update itself, so do not leave it behind.
                                    runCatching { DocumentsContract.deleteDocument(app.contentResolver, apkDoc) }
                                    throw e
                                }
                            }
                        _uiState.postValue(UiState.Cloned)
                    }
                    ApkType.STUB -> app.installPackage(createStubApk(ORIGINAL_PACKAGE_NAME), cb = ::onInstallerResult)
                }
            } catch (e: Exception) {
                _uiState.postValue(UiState.Error(e))
                Log.e("StealthTutorialViewModel", "Error creating APK", e)
            }
        }
    }

    fun uninstallOriginal() = app.uninstallPackage(ORIGINAL_PACKAGE_NAME, ::onInstallerResult)

    /** Kept here: the screen may be drawn anew while Android asks. */
    private fun onInstallerResult(isSuccess: Boolean, msg: String?) =
        _uiState.postValue(if (isSuccess) UiState.Done else UiState.Error(Exception(msg ?: "Unknown error")))

    private fun export(file: File, dir: Uri, mimeType: String, name: String): Uri {
        val resolver = app.contentResolver
        val doc = DocumentsContract.createDocument(
            resolver,
            DocumentsContract.buildDocumentUriUsingTree(dir, DocumentsContract.getTreeDocumentId(dir)),
            mimeType,
            name,
        ) ?: throw IOException("Could not create file in selected folder")
        try {
            copyVerified(file::inputStream, { resolver.openOutputStream(doc) }, { resolver.openInputStream(doc) })
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, doc) }
            throw e
        }
        return doc
    }

    override fun onCleared() {
        super.onCleared()
        workDir.deleteRecursively()
    }
}

/** Null for a valid name. Blank input is valid: a name is generated then. Surrounding spaces do not count. */
fun String.validatePackageName(): Int? {
    val name = trim()
    val segments = name.split('.')
    return when {
        name.isEmpty() -> null

        !name.matches(Regex("^[a-zA-Z0-9_.]+$")) ->
            R.string.stealth_error_invalid_characters

        name.endsWith('.') ->
            R.string.stealth_error_ends_with_period

        segments.size < 2 ->
            R.string.stealth_error_needs_two_segments

        // Also true for an empty part, as in ".a" or "a..b".
        segments.any { it.firstOrNull()?.isLetter() != true } ->
            R.string.stealth_error_segment_starts_with_number

        else -> null
    }
}

private fun String.appendRandomSuffix(): String {
    val letters = ('a'..'z')
    val chars = letters + ('0'..'9')

    val first = letters.random()
    val rest = (1..4).map { chars.random() }

    val randomSuffix = (listOf(first) + rest).joinToString("")

    return "$this.$randomSuffix"
}
