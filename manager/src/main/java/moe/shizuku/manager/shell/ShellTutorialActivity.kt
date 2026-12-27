package moe.shizuku.manager.shell

import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import java.io.IOException
import kotlin.math.roundToInt
import moe.shizuku.manager.Helps
import moe.shizuku.manager.R
import moe.shizuku.manager.app.AppAlertDialogBuilder
import moe.shizuku.manager.app.AppBarActivity
import moe.shizuku.manager.databinding.TerminalTutorialActivityBinding
import moe.shizuku.manager.ktx.toHtml
import moe.shizuku.manager.utils.CustomTabsHelper
import moe.shizuku.manager.utils.copyVerified
import moe.shizuku.manager.utils.tryToOpen
import rikka.compatibility.DeviceCompatibility
import rikka.html.text.HtmlCompat
import rikka.insets.*

class ShellTutorialActivity : AppBarActivity() {

    companion object {

        private val SH_NAME = "rish"
        private val DEX_NAME = "rish_shizuku.dex"
    }

    private val openDocumentsTree =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree: Uri? ->
            if (tree == null) return@registerForActivityResult

            val cr = contentResolver
            val doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val child =
                DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

            // Files from an earlier export are written over in place. Deleting them first would
            // leave the folder without a working pair if a write fails afterwards.
            val existing = HashMap<String, Uri>()
            val folders = HashSet<String>()
            cr.query(
                child,
                arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE),
                null,
                null,
                null
            )?.use {
                while (it.moveToNext()) {
                    if (it.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) folders += it.getString(1)
                    else existing[it.getString(1)] = DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(0))
                }
            }

            fun writeToDocument(name: String) {
                // It cannot be written over, and replacing it would delete what is in it.
                if (name in folders) throw IOException("The selected folder has a folder named $name. Choose another one.")
                val content = assets.open(name).use { it.readBytes() }.let {
                    if (name == SH_NAME) String(it).replace("MANAGER_PKG", applicationContext.packageName).toByteArray() else it
                }
                fun create() = DocumentsContract.createDocument(cr, doc, "application/octet-stream", name)
                    ?: throw IOException("Could not create $name in the selected folder")
                var target = existing[name] ?: create()
                val openOutput = {
                    try {
                        cr.openOutputStream(target, "wt")
                    } catch (e: Exception) {
                        // Some providers do not support truncating, so replace the existing file instead.
                        if (existing[name] == null) throw e
                        DocumentsContract.deleteDocument(cr, target)
                        target = create()
                        cr.openOutputStream(target)
                    }
                }
                copyVerified(content::inputStream, openOutput, { cr.openInputStream(target) })
            }

            try {
                writeToDocument(SH_NAME)
                writeToDocument(DEX_NAME)
            } catch (e: Exception) {
                AppAlertDialogBuilder(this)
                    .setTitle(R.string.error)
                    .setMessage(e.message)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val binding = TerminalTutorialActivityBinding.inflate(layoutInflater, rootView, true)

        binding.content.apply {
            setInitialPadding(
                initialPaddingLeft,
                initialPaddingTop + (resources.displayMetrics.density * 8).roundToInt(),
                initialPaddingRight,
                initialPaddingBottom
            )
        }

        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        binding.apply {
            if (DeviceCompatibility.isMiui()) {
                miui.isVisible = true
            }

            val shName = "<font face=\"monospace\">$SH_NAME</font>"
            val dexName = "<font face=\"monospace\">$DEX_NAME</font>"

            summary.text = getString(R.string.rish_description, shName)
                .toHtml(HtmlCompat.FROM_HTML_OPTION_TRIM_WHITESPACE)

            text1.text = getString(R.string.terminal_tutorial_1)
            summary1.text = getString(R.string.terminal_tutorial_1_description, shName, dexName)
                .toHtml(HtmlCompat.FROM_HTML_OPTION_TRIM_WHITESPACE)

            text2.text = getString(R.string.terminal_tutorial_2, shName).toHtml()
            command2.text = "cp /sdcard/chosen-folder/* /data/data/terminal.package.name/files"
            summary2.text = getString(R.string.terminal_tutorial_2_description, shName, shName, ".bashrc").toHtml()

            text3.text = getString(R.string.terminal_tutorial_3)
            command3.text = "sh /path/to/$SH_NAME"

            button1.setOnClickListener { tryToOpen { openDocumentsTree.launch(null) } }
            button2.setOnClickListener { v: View -> CustomTabsHelper.launchUrlOrCopy(v.context, Helps.RISH) }
        }
    }
}
