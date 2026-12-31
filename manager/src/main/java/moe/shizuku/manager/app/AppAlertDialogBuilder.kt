package moe.shizuku.manager.app

import android.os.Build
import android.content.Context
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.Window
import androidx.appcompat.app.AlertDialog
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.shape.MaterialShapeDrawable
import moe.shizuku.manager.R
import moe.shizuku.manager.utils.isCovered
import moe.shizuku.manager.utils.tellCoveredTap

/**
 * Alert dialog with the border the cards have in the light theme. The Material dialog
 * background takes no stroke from a style, so it is set here.
 *
 * Buttons that do not fit next to each other are stacked. Above them a long text takes the space of all but
 * the first, so the others look cut off and only scroll into view. Here they get the height they need.
 *
 * @param wide for a long text: as wide as the cards behind it, and up to the full height
 */
class AppAlertDialogBuilder @JvmOverloads constructor(context: Context, wide: Boolean = false) :
    MaterialAlertDialogBuilder(context, if (wide) R.style.ThemeOverlay_WideDialog else 0) {
    init {
        if (wide) {
            val side = context.resources.getDimensionPixelSize(R.dimen.margin_horizontal)
            val edge = context.resources.getDimensionPixelSize(R.dimen.margin_vertical)
            setBackgroundInsetStart(side).setBackgroundInsetTop(edge).setBackgroundInsetEnd(side).setBackgroundInsetBottom(edge)
        }
        (background as? MaterialShapeDrawable)?.setStroke(
            context.resources.getDimension(R.dimen.card_stroke_width),
            MaterialColors.getColor(context, com.google.android.material.R.attr.colorOutlineVariant, 0)
        )
    }

    override fun create(): AlertDialog = super.create().apply {
        val decor = window!!.decorView
        // From Android 12 on the system itself keeps taps from going through the window of another app.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            decor.filterTouchesWhenObscured = true
            val callback = window!!.callback
            window!!.callback = object : Window.Callback by callback {
                override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                    if (decor.filterTouchesWhenObscured && event.actionMasked == MotionEvent.ACTION_DOWN && isCovered(event.flags, anywhere = false)) {
                        tellCoveredTap(context)
                    }
                    return callback.dispatchTouchEvent(event)
                }
            }
        }
        decor.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            val panel = findViewById<ViewGroup>(androidx.appcompat.R.id.buttonPanel)
            val buttons = panel?.getChildAt(0) ?: return@addOnLayoutChangeListener
            // After a rotation the buttons may fit next to each other, so their height is measured anew.
            if (right - left != oldRight - oldLeft && panel.minimumHeight > 0) {
                panel.minimumHeight = 0
                panel.post { panel.requestLayout() }
                return@addOnLayoutChangeListener
            }
            // Not more than half of a low window, which has to show some of the text as well.
            val height = minOf(buttons.height, decor.height / 2)
            if (height > panel.height && height > panel.minimumHeight) {
                panel.minimumHeight = height
                // A request during the layout pass would get lost.
                panel.post { panel.requestLayout() }
            }
        }
    }
}
