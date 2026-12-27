package moe.shizuku.manager.utils

import android.content.Context
import android.widget.Toast
import moe.shizuku.manager.R

/**
 * Runs [open], which opens a page or a picker of Android. Not every device has each of them: some TVs have no picker
 * for folders. Then a toast says what is missing. Returns whether it opened.
 */
internal fun Context.tryToOpen(open: () -> Unit): Boolean = runCatching(open).onFailure {
    Toast.makeText(this, "${getString(R.string.error)}: ${it.message}", Toast.LENGTH_LONG).show()
}.isSuccess
