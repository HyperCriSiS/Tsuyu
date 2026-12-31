package moe.shizuku.manager.management

import android.graphics.drawable.InsetDrawable
import android.content.Context
import android.icu.text.DisplayContext
import android.icu.text.RelativeDateTimeFormatter
import android.icu.text.RelativeDateTimeFormatter.AbsoluteUnit
import android.icu.text.RelativeDateTimeFormatter.Direction
import android.icu.text.RelativeDateTimeFormatter.RelativeUnit
import android.icu.util.ULocale
import android.text.format.DateUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.appcompat.content.res.AppCompatResources
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.databinding.AppsFilterBarBinding
import moe.shizuku.manager.databinding.HomeSectionBinding
import rikka.core.content.asActivity
import java.text.DateFormat
import java.util.TimeZone

/** What the apps list knows about an app. The APK path, icon and UID let the stored list show the app without the service. */
data class AppEntry(
    val packageName: String,
    val label: String,
    val granted: Boolean,
    val sourceDir: String = "",
    val icon: Int = 0,
    val uid: Int = 0,
    /** When the app last used its access, 0 if that is not known. */
    val lastUsed: Long = 0,
)

/** The stored names never change. "Allowed" is what the list shows as on. */
enum class AppsSort(val title: Int) {
    NAME(R.string.apps_sort_name),
    ALLOWED_FIRST(R.string.apps_sort_allowed_first),
    DISABLED_FIRST(R.string.apps_sort_disabled_first),
    LAST_USED(R.string.apps_sort_last_used),
}

/** The items whose label or package contains [query], in the order of [sort]. Equal items go by name. */
fun <T> filterApps(items: List<T>, query: String, sort: AppsSort, entry: (T) -> AppEntry): List<T> {
    val q = query.trim()
    return items.map { it to entry(it) }
        .filter { (_, e) -> e.label.contains(q, ignoreCase = true) || e.packageName.contains(q, ignoreCase = true) }
        .sortedWith(
            compareBy<Pair<T, AppEntry>> {
                when (sort) {
                    AppsSort.NAME -> 0
                    AppsSort.ALLOWED_FIRST -> if (it.second.granted) 0 else 1
                    AppsSort.DISABLED_FIRST -> if (it.second.granted) 1 else 0
                    AppsSort.LAST_USED -> -it.second.lastUsed
                }
            }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.second.label }
                .thenBy { it.second.packageName }
        )
        .map { it.first }
}

/**
 * Keeps each app where it is while the list is on screen, also when its access changes or it uses it. A row that jumped
 * to its new place right after a tap would put another app under the finger.
 */
class StableOrder {
    private val whenSorted = HashMap<String, AppEntry>()

    /** The app as it was when the list was sorted. */
    fun sortedAs(app: AppEntry) =
        whenSorted.getOrPut(app.packageName + " " + app.uid) { app }.let { app.copy(granted = it.granted, lastUsed = it.lastUsed) }

    /** Sorts by the present state the next time. */
    fun renew() = whenSorted.clear()
}

/** How many calendar days before [now] the time [then] is, negative if it is after that day. */
internal fun daysAgo(then: Long, now: Long, zone: TimeZone): Long {
    fun day(time: Long) = Math.floorDiv(time + zone.getOffset(time), DateUtils.DAY_IN_MILLIS)
    return day(now) - day(then)
}

/** "Yesterday, 11:41 PM". Null if the time is not known. In the language of the app, which may not be the one of the system. */
private fun lastUsedText(context: Context, time: Long): String? {
    if (time <= 0) return null
    val locale = context.resources.configuration.locales[0]
    val formatter = RelativeDateTimeFormatter.getInstance(ULocale.forLocale(locale), null, RelativeDateTimeFormatter.Style.LONG,
        DisplayContext.CAPITALIZATION_FOR_BEGINNING_OF_SENTENCE)
    fun withTime(day: Direction) = formatter.combineDateAndTime(formatter.format(day, AbsoluteUnit.DAY),
        DateFormat.getTimeInstance(DateFormat.SHORT, locale).format(time))
    return when (val days = daysAgo(time, System.currentTimeMillis(), TimeZone.getDefault())) {
        0L -> withTime(Direction.THIS)
        1L -> withTime(Direction.LAST)
        in 2L..6L -> formatter.format(days.toDouble(), Direction.LAST, RelativeUnit.DAYS)
        else -> DateFormat.getDateInstance(DateFormat.MEDIUM, locale).format(time)
    }
}

/** Whether the title of the list needs the room that the name of a button takes. */
internal fun isNarrow(widthDp: Int, fontScale: Float) = widthDp / fontScale < 320

/** The search field and the sort choice above an apps list. The sort choice is remembered. */
class AppsFilterBar(val binding: AppsFilterBarBinding, onChange: () -> Unit) {

    companion object {
        /** Puts a bar above the rows of a home card. */
        fun attach(section: HomeSectionBinding, onChange: () -> Unit): AppsFilterBar {
            val bar = AppsFilterBarBinding.inflate(LayoutInflater.from(section.root.context), section.root, false)
            // The bar brings a header of its own, with the buttons next to the title.
            section.root.addView(bar.root, 0)
            (section.title.parent as View).isVisible = false
            // From the text on, as in the settings.
            val inset = section.root.resources.getDimensionPixelSize(R.dimen.divider_inset)
            val rtl = section.root.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
            section.rows.dividerDrawable = InsetDrawable(AppCompatResources.getDrawable(section.root.context, R.drawable.divider),
                if (rtl) 0 else inset, 0, if (rtl) inset else 0, 0)
            section.rows.showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
            return AppsFilterBar(bar, onChange)
        }
    }

    var sort: AppsSort
        get() = runCatching { AppsSort.valueOf(ShizukuSettings.getPreferences().getString("apps_sort", null)!!) }
            .getOrDefault(AppsSort.NAME)
        private set(value) = ShizukuSettings.getPreferences().edit().putString("apps_sort", value.name).apply()

    val query get() = if (binding.search.isVisible) binding.search.text.toString() else ""

    private val order = StableOrder()

    init {
        binding.root.context.asActivity<ComponentActivity>().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStop(owner: LifecycleOwner) = order.renew()
        })
        val config = binding.root.resources.configuration
        if (isNarrow(config.smallestScreenWidthDp, config.fontScale)) binding.templates.run {
            contentDescription = text
            text = null
            iconPadding = 0
        }
        showSort()
        val open = { _: Any ->
            PopupMenu(binding.sort.context, binding.sort, Gravity.END).apply {
                AppsSort.values().forEach { menu.add(0, it.ordinal, it.ordinal, it.title).isChecked = it == sort }
                menu.setGroupCheckable(0, true, true)
                setOnMenuItemClickListener { item ->
                    sort = AppsSort.values()[item.itemId]
                    showSort()
                    order.renew()
                    onChange()
                    true
                }
            }.show()
        }
        binding.sort.setOnClickListener(open)
        binding.search.doAfterTextChanged { onChange() }
    }

    private fun showSort() {
        val context = binding.sort.context
        // Next to a title there is no room for the order. The summary names it there, unless it is the usual one.
        binding.sort.iconPadding = 0
        showSummary()
        // A screen reader says what the button is for, not only the order.
        binding.sort.contentDescription = context.getString(R.string.apps_sort) + ": " + context.getString(sort.title)
    }

    /** What the summary under the title says about the apps. */
    var summary = ""
        set(value) {
            field = value
            showSummary()
        }

    private fun showSummary() {
        binding.summary.text = if (sort == AppsSort.NAME || !binding.sort.isVisible) summary
            else summary + "\n" + binding.root.context.getString(sort.title)
    }

    /** Shows what a list of [count] apps needs. The search field follows its setting; hiding it clears the filter. */
    fun show(count: Int) {
        binding.search.isVisible = ShizukuSettings.getAppsSearch()
        if (!binding.search.isVisible && binding.search.length() > 0) binding.search.text?.clear()
        binding.sort.isVisible = count > 1
        showSummary()
    }

    /**
     * Shows the summary of a row. While the list goes by the last use, it also says when that was. The sort button says
     * what the time stands for, a screen reader hears it with each row.
     */
    fun showSummary(view: TextView, text: String?, app: AppEntry) {
        val context = view.context
        val lastUsed = if (sort == AppsSort.LAST_USED) lastUsedText(context, app.lastUsed) else null
        view.text = listOfNotNull(text, lastUsed).joinToString("\n")
        view.contentDescription = lastUsed?.let {
            listOfNotNull(text, context.getString(R.string.apps_sort_last_used) + ": " + it).joinToString("\n")
        }
    }

    fun <T> apply(items: List<T>, entry: (T) -> AppEntry) = filterApps(items, query, sort) { order.sortedAs(entry(it)) }
}
