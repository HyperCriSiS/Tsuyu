package moe.shizuku.manager.management

import android.content.pm.PackageInfo
import android.os.Bundle
import android.util.TypedValue
import android.view.MenuItem
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView.AdapterDataObserver
import com.google.android.material.appbar.AppBarLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.Helps
import moe.shizuku.manager.R
import moe.shizuku.manager.app.AppBarActivity
import moe.shizuku.manager.authorization.AuthorizationManager
import moe.shizuku.manager.databinding.AppsActivityBinding
import moe.shizuku.manager.utils.CustomTabsHelper
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.UsageInsight
import rikka.lifecycle.Status
import rikka.recyclerview.addEdgeSpacing
import rikka.recyclerview.fixEdgeEffect
import rikka.shizuku.Shizuku
import java.util.*

class ApplicationManagementActivity : AppBarActivity() {

    private val viewModel: AppsViewModel by viewModels()
    private val adapter = AppsAdapter()
    /** Built once per load: labels and grants cost a call each, typing only filters. */
    private var entries: List<Pair<PackageInfo, AppEntry>> = emptyList()

    private fun isOn(pi: PackageInfo) = AuthorizationManager.lastState(pi.packageName, pi.applicationInfo!!.uid)?.on == true

    private val stateListener: (ShizukuStateMachine.State) -> Unit = {
        if (ShizukuStateMachine.isDead() && !isFinishing)
            finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (ShizukuStateMachine.isRunning()) showList() else lifecycleScope.launch {
            // The shortcut of the launcher may have started this process.
            withContext(Dispatchers.IO) { ShizukuStateMachine.awaitBinder(BINDER_WAIT_MS) }
            if (ShizukuStateMachine.isRunning()) showList() else finish()
        }
    }

    private fun showList() {
        val binding = AppsActivityBinding.inflate(layoutInflater, rootView, true)

        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        // The list is no longer the direct child the app bar would find on its own.
        findViewById<AppBarLayout>(R.id.toolbar_container).liftOnScrollTargetViewId = android.R.id.list

        lateinit var filterBar: AppsFilterBar
        fun showApps() {
            filterBar.show(entries.size)
            adapter.updateData(filterBar.apply(entries) { it.second }.map { it.first })
        }
        // The app bar has the title.
        binding.filterBar.header.isVisible = false
        filterBar = AppsFilterBar(binding.filterBar, ::showApps)

        viewModel.packages.observe(this) {
            when (it.status) {
                Status.SUCCESS -> {
                    entries = it.data!!.map { pi ->
                        val ai = pi.applicationInfo!!
                        pi to AppEntry(pi.packageName, ai.loadLabel(packageManager).toString(),
                            isOn(pi), uid = ai.uid, lastUsed = UsageInsight.lastUse(ai.uid))
                    }
                    showApps()
                }
                Status.ERROR -> {
                    finish()
                    val tr = it.error
                    Toast.makeText(this, Objects.toString(tr, "unknown"), Toast.LENGTH_SHORT).show()
                    tr.printStackTrace()
                }
                Status.LOADING -> {

                }
            }
        }
        viewModel.load()
        // The rows show what was read last.
        viewModel.grantedCount.observe(this) { adapter.notifyDataSetChanged() }

        val recyclerView = binding.list
        recyclerView.adapter = adapter
        recyclerView.fixEdgeEffect()
        recyclerView.addEdgeSpacing(top = 8f, bottom = 8f, unit = TypedValue.COMPLEX_UNIT_DIP)

        adapter.registerAdapterDataObserver(object : AdapterDataObserver() {
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) {
                viewModel.load(true)
                // The rows read their grant themselves. The entries follow for the next time the list is
                // sorted, which is not while it is on screen.
                if (payload == null) return
                val changed = adapter.getItems<Any>().subList(positionStart, positionStart + itemCount)
                entries = entries.map { (pi, app) ->
                    pi to if (changed.any { it === pi }) app.copy(granted = isOn(pi)) else app
                }
            }
        })

        ShizukuStateMachine.addListener(stateListener)
    }

    override fun onDestroy() {
        ShizukuStateMachine.removeListener(stateListener)
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        // Without the service this would end in an error, which closes the list as soon as it is shown.
        if (ShizukuStateMachine.isRunning()) viewModel.load(true)
    }

    private companion object {
        const val BINDER_WAIT_MS = 3_000L
    }
}
