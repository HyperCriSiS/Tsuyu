package moe.shizuku.manager.settings

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import androidx.appcompat.content.res.AppCompatResources
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroupAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.R as MaterialR
import com.google.android.material.color.MaterialColors
import moe.shizuku.manager.R

/** Draws the settings of each category as one card, with its title on top and a line between the settings. */
// The adapter of the preference library is the only way to know what stands next to a row that is not on screen.
@SuppressLint("RestrictedApi")
internal class SettingsCards(context: Context) : RecyclerView.ItemDecoration() {

    private val density = context.resources.displayMetrics.density
    private val margin = context.resources.getDimensionPixelSize(R.dimen.margin_horizontal)
    private val edge = context.resources.getDimensionPixelSize(R.dimen.margin_vertical)
    private val radius = 16 * density

    /** How far a card reaches above its title. */
    private val headTop = 4 * density
    private val lineWidth = context.resources.getDimension(R.dimen.card_stroke_width)

    private val fill = Paint().apply {
        isAntiAlias = true
        color = MaterialColors.getColor(context, MaterialR.attr.colorSurfaceContainerLow, 0)
    }
    private val border = Paint().apply {
        isAntiAlias = true
        style = Paint.Style.STROKE
        strokeWidth = lineWidth
        color = AppCompatResources.getColorStateList(context, R.color.card_stroke_color).defaultColor
    }
    private val line = Paint().apply { color = MaterialColors.getColor(context, MaterialR.attr.colorOutlineVariant, 0) }
    private val path = Path()
    private val lineInset = context.resources.getDimension(R.dimen.divider_inset)

    private fun isHead(parent: RecyclerView, position: Int): Boolean {
        val adapter = parent.adapter as? PreferenceGroupAdapter ?: return false
        if (position !in 0 until adapter.itemCount) return false
        val preference = adapter.getItem(position)
        return preference is PreferenceCategory && !preference.title.isNullOrEmpty()
    }

    private fun isRow(parent: RecyclerView, position: Int): Boolean {
        val adapter = parent.adapter as? PreferenceGroupAdapter ?: return false
        if (position !in 0 until adapter.itemCount) return false
        val preference = adapter.getItem(position)
        return preference != null && preference !is PreferenceCategory && preference.parent is PreferenceCategory
    }

    override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
        outRect.left = margin
        outRect.right = margin
        // The first title and the end of the list keep the distance that the cards of the other tabs have.
        val position = parent.getChildAdapterPosition(view)
        // An empty entry may stand before the first title.
        if (position in 0..1 && (0..position).none { isRow(parent, it) }) {
            outRect.top = headTop.toInt() - (view.layoutParams as ViewGroup.MarginLayoutParams).topMargin
        }
        if (position == state.itemCount - 1) outRect.bottom = edge
    }

    override fun onDraw(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        for (i in 0 until parent.childCount) {
            val view = parent.getChildAt(i)
            val position = parent.getChildAdapterPosition(view)
            if (position == RecyclerView.NO_POSITION) continue
            val head = isHead(parent, position)
            if (!head && !isRow(parent, position)) {
                view.clipToOutline = false
                continue
            }
            val afterRow = isRow(parent, position - 1)
            val first = head || !afterRow && !isHead(parent, position - 1)
            val last = !isRow(parent, position + 1)
            clip(view, first, last)

            val left = view.left + view.translationX
            val top = view.top + view.translationY - if (head) headTop else 0f
            val right = left + view.width
            val bottom = view.top + view.translationY + view.height
            // Beyond an open end the rounded corners and the border lie outside of what is drawn.
            path.rewind()
            path.addRoundRect(left, if (first) top else top - 2 * radius, right, if (last) bottom else bottom + 2 * radius,
                radius, radius, Path.Direction.CW)
            canvas.save()
            canvas.clipRect(left - lineWidth, top, right + lineWidth, bottom)
            canvas.drawPath(path, fill)
            canvas.drawPath(path, border)
            // From the text to the end of the switch, as in the list of apps.
            if (!head && afterRow) {
                val start = margin + lineInset
                val rtl = view.layoutDirection == View.LAYOUT_DIRECTION_RTL
                canvas.drawRect(left + if (rtl) margin.toFloat() else start, top, right - if (rtl) start else margin.toFloat(), top + lineWidth, line)
            }
            canvas.restore()
        }
    }

    /** Keeps the highlight of a pressed row inside the corners of the card. */
    private fun clip(view: View, first: Boolean, last: Boolean) {
        val corners = first to last
        if (view.getTag(R.id.settings_card_corners) != corners) {
            view.setTag(R.id.settings_card_corners, corners)
            view.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    val beyond = (2 * radius).toInt()
                    outline.setRoundRect(0, if (first) 0 else -beyond, view.width, view.height + if (last) 0 else beyond, radius)
                }
            }
        }
        view.clipToOutline = first || last
    }
}
