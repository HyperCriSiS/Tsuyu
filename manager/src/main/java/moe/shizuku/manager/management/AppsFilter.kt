package moe.shizuku.manager.management

import android.view.LayoutInflater
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.databinding.AppsFilterBarBinding
import moe.shizuku.manager.databinding.HomeSectionBinding

/** What the apps list knows about an app. The APK path, icon and UID let the stored list show the app without the service. */
data class AppEntry(
    val packageName: String,
    val label: String,
    val granted: Boolean,
    val sourceDir: String = "",
    val icon: Int = 0,
    val uid: Int = 0,
)

enum class AppsSort { NAME, ALLOWED_FIRST }

/** The items whose label or package contains [query], in the order of [sort]. Equal items go by name. */
fun <T> filterApps(items: List<T>, query: String, sort: AppsSort, entry: (T) -> AppEntry): List<T> {
    val q = query.trim()
    return items.map { it to entry(it) }
        .filter { (_, e) -> e.label.contains(q, ignoreCase = true) || e.packageName.contains(q, ignoreCase = true) }
        .sortedWith(
            compareBy<Pair<T, AppEntry>> { sort == AppsSort.ALLOWED_FIRST && !it.second.granted }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.second.label }
                .thenBy { it.second.packageName }
        )
        .map { it.first }
}

/** The search field and the sort choice above an apps list. The sort choice is remembered. */
class AppsFilterBar(private val binding: AppsFilterBarBinding, onChange: () -> Unit) {

    companion object {
        /** Puts a bar above the rows of a home card. */
        fun attach(section: HomeSectionBinding, onChange: () -> Unit): AppsFilterBar {
            val bar = AppsFilterBarBinding.inflate(LayoutInflater.from(section.root.context), section.root, false)
            section.root.addView(bar.root, section.root.indexOfChild(section.rows))
            return AppsFilterBar(bar, onChange)
        }
    }

    var sort: AppsSort
        get() = runCatching { AppsSort.valueOf(ShizukuSettings.getPreferences().getString("apps_sort", null)!!) }
            .getOrDefault(AppsSort.NAME)
        private set(value) = ShizukuSettings.getPreferences().edit().putString("apps_sort", value.name).apply()

    val query get() = if (binding.search.isVisible) binding.search.text.toString() else ""

    /** Whether the rows are picked for one action on several apps. Only a list that calls [onSelecting] offers it. */
    var selecting: Boolean
        get() = binding.select.isChecked
        set(value) { binding.select.isChecked = value }

    private var selectable = false

    fun onSelecting(listener: (Boolean) -> Unit) {
        selectable = true
        binding.select.setOnCheckedChangeListener { _, checked -> listener(checked) }
    }

    init {
        binding.sort.check(if (sort == AppsSort.NAME) R.id.sort_name else R.id.sort_allowed_first)
        binding.sort.setOnCheckedStateChangeListener { _, ids ->
            sort = if (R.id.sort_allowed_first in ids) AppsSort.ALLOWED_FIRST else AppsSort.NAME
            onChange()
        }
        binding.search.doAfterTextChanged { onChange() }
    }

    /** Shows what a list of [count] apps needs. The search field follows its setting; hiding it clears the filter. */
    fun show(count: Int) {
        binding.search.isVisible = ShizukuSettings.getAppsSearch()
        if (!binding.search.isVisible && binding.search.length() > 0) binding.search.text?.clear()
        binding.sort.isVisible = count > 1
        binding.select.isVisible = selectable && count > 1
        if (!binding.select.isVisible) selecting = false
    }

    fun <T> apply(items: List<T>, entry: (T) -> AppEntry) = filterApps(items, query, sort, entry)
}
