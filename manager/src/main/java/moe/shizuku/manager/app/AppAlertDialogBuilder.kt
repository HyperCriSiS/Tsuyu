package moe.shizuku.manager.app

import android.content.Context
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.shape.MaterialShapeDrawable
import moe.shizuku.manager.R

/**
 * Alert dialog with the border the cards have in the light theme. The Material dialog
 * background takes no stroke from a style, so it is set here.
 */
class AppAlertDialogBuilder(context: Context) : MaterialAlertDialogBuilder(context) {
    init {
        (background as? MaterialShapeDrawable)?.setStroke(
            context.resources.getDimension(R.dimen.card_stroke_width),
            MaterialColors.getColor(context, com.google.android.material.R.attr.colorOutlineVariant, 0)
        )
    }
}
