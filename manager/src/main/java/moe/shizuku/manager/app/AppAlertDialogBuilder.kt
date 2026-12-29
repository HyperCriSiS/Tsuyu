package moe.shizuku.manager.app

import android.content.Context
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.shape.MaterialShapeDrawable
import moe.shizuku.manager.R

/**
 * Alert dialog with the border the cards have in the light theme. The Material dialog
 * background takes no stroke from a style, so it is set here.
 *
 * Buttons that do not fit next to each other are stacked. Above them a long text takes the space of all but
 * the first, so the others look cut off and only scroll into view. Here they get the height they need.
 */
class AppAlertDialogBuilder(context: Context) : MaterialAlertDialogBuilder(context) {
    init {
        (background as? MaterialShapeDrawable)?.setStroke(
            context.resources.getDimension(R.dimen.card_stroke_width),
            MaterialColors.getColor(context, com.google.android.material.R.attr.colorOutlineVariant, 0)
        )
    }

    override fun create(): AlertDialog = super.create().apply {
        val decor = window!!.decorView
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
