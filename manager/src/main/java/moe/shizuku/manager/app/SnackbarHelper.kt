package moe.shizuku.manager.app

import android.content.Context
import android.view.View
import com.google.android.material.snackbar.Snackbar
import moe.shizuku.manager.app.ThemeHelper
import moe.shizuku.manager.R

object SnackbarHelper {

    private var snackbar: Snackbar? = null

    fun show(
        context: Context,
        view: View,
        msg: String,
        duration: Int = Snackbar.LENGTH_SHORT,
        actionText: String? = null,
        action: (() -> Unit)? = null,
        onDismiss: ((event: Int) -> Unit)? = null
    ) {
        snackbar = Snackbar.make(view, msg, duration)
            .setDuration(duration)
        if (action != null) {
            snackbar!!.setAction(actionText ?: context.getString(android.R.string.ok)) { action() }
        }
        if (onDismiss != null) {
            snackbar!!.addCallback(object : Snackbar.Callback() {
                override fun onDismissed(transientBottomBar: Snackbar?, event: Int) {
                    onDismiss(event)
                }
            })
        }
        ThemeHelper.applySnackbarTheme(context, snackbar!!)
        // Above the tabs, if the screen has them, or a tap on a tab hits the button of the hint.
        snackbar!!.anchorView = view.rootView.findViewById(R.id.bottom_nav)
        // They may not have their place yet, as while the screen opens, or get another one when the device is turned.
        snackbar!!.isAnchorViewLayoutListenerEnabled = true
        snackbar!!.show()
    }

    fun dismiss() {
        snackbar?.dismiss()
    }

}