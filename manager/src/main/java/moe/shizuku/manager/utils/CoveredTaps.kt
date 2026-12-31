package moe.shizuku.manager.utils

import android.annotation.SuppressLint
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.widget.Toast
import moe.shizuku.manager.R

/** MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED, which Android sets from version 10 on. */
private const val PARTLY = 0x2

/**
 * Whether the window of another app lies over the place of the tap, or with [anywhere] over any part of the window.
 */
internal fun isCovered(flags: Int, anywhere: Boolean) =
    flags and MotionEvent.FLAG_WINDOW_IS_OBSCURED != 0 || (anywhere && flags and PARTLY != 0)

/**
 * Ignores taps while the window of another app lies on top, which could show something else than what is tapped, and
 * says so with [tell], which must not be a toast where [anywhere] counts: Android 10 takes that for a window too. From Android 12 on the system does not let such taps through.
 */
@SuppressLint("ClickableViewAccessibility")
fun View.refuseCoveredTaps(anywhere: Boolean, tell: () -> Unit = { Toast.makeText(context, R.string.covered_tap, Toast.LENGTH_LONG).show() }) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return
    setOnTouchListener { _, event ->
        val covered = isCovered(event.flags, anywhere)
        if (covered && event.actionMasked == MotionEvent.ACTION_DOWN) {
            tell()
        }
        covered
    }
}
