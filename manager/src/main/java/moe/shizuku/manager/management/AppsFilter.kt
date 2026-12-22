package moe.shizuku.manager.management

import android.view.LayoutInflater
import androidx.activity.ComponentActivity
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

/** What the apps list knows about an app. The APK path, icon and UID let the stored list show the app without the service. */
data class AppEntry(
    val packageName: String,
    val label: String,
    val granted: Boolean,
    val sourceDir: String = "",
    val icon: Int = 0,
    val uid: Int = 0,
)

/** The stored names never change. "Allowed" is what the list shows as on. */
enum class AppsSort(val title: Int) {
    NAME(R.string.apps_sort_name),
    ALLOWED_FIRST(R.string.apps_sort_allowed_first),
    DISABLED_FIRST(R.string.apps_sort_disabled_first),
}

/** The items whose label or package contains [query], in the order of [sort]. Equal items go by name. */
fun <T> filterApps(items: List<T>, query: String, sort: AppsSort, entry: (T) -> AppEntry): List<T> {
    val q = query.trim()
    return items.map { it to entry(it) }
        .filter { (_, e) -> e.label.contains(q, ignoreCase = true) || e.packageName.contains(q, ignoreCase = true) }
        .sortedWith(
            compareBy<Pair<T, AppEntry>> {
                when (sort) {
                    AppsSort.NAME -> false
                    AppsSort.ALLOWED_FIRST -> !it.second.granted
                    AppsSort.DISABLED_FIRST -> it.second.granted
                }
            }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.second.label }
                .thenBy { it.second.packageName }
        )
        .map { it.first }
}

/**
 * Keeps each app where it is while the list is on screen, also when its access changes. A row that jumped
 * to its new place right after a tap would put another app under the finger.
 */
class StableOrder {
    private val grantedWhenSorted = HashMap<String, Boolean>()

    /** The app as it was when the list was sorted. */
    fun sortedAs(app: AppEntry) =
        app.copy(granted = grantedWhenSorted.getOrPut(app.packageName + " " + app.uid) { app.granted })

    /** Sorts by the present access the next time. */
    fun renew() = grantedWhenSorted.clear()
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

    /** Shows the "Templates" chip. Only a list that calls this offers it. */
    fun onTemplates(listener: () -> Unit) {
        binding.templates.isVisible = true
        binding.templates.setOnClickListener { listener() }
    }

    private val order = StableOrder()

    init {
        binding.root.context.asActivity<ComponentActivity>().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStop(owner: LifecycleOwner) = order.renew()
        })
        showSort()
        val open = { _: Any ->
            PopupMenu(binding.sort.context, binding.sort).apply {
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
        binding.sort.setOnCloseIconClickListener(open)
        binding.search.doAfterTextChanged { onChange() }
    }

    private fun showSort() {
        val context = binding.sort.context
        binding.sort.setText(sort.title)
        // A screen reader says what the chip is for, not only the order.
        binding.sort.contentDescription = context.getString(R.string.apps_sort) + ": " + context.getString(sort.title)
        binding.sort.closeIconContentDescription = binding.sort.contentDescription
    }

    /** Shows what a list of [count] apps needs. The search field follows its setting; hiding it clears the filter. */
    fun show(count: Int) {
        binding.search.isVisible = ShizukuSettings.getAppsSearch()
        if (!binding.search.isVisible && binding.search.length() > 0) binding.search.text?.clear()
        binding.sort.isVisible = count > 1
    }

    fun <T> apply(items: List<T>, entry: (T) -> AppEntry) = filterApps(items, query, sort) { order.sortedAs(entry(it)) }
}
