package moe.shizuku.manager.management

import java.util.concurrent.atomic.AtomicInteger
import android.app.Application
import android.content.Context
import android.content.pm.PackageInfo
import androidx.activity.ComponentActivity
import androidx.annotation.MainThread
import androidx.fragment.app.Fragment
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import moe.shizuku.manager.authorization.AuthorizationManager
import moe.shizuku.manager.authorization.sanitizeLabel
import moe.shizuku.manager.utils.ShizukuSystemApis
import moe.shizuku.manager.utils.UsageInsight
import rikka.lifecycle.Resource

class AppsViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = getApplication<Application>().applicationContext

    private val _packages = MutableLiveData<Resource<List<PackageInfo>>>()
    val packages = _packages as LiveData<Resource<List<PackageInfo>>>

    private val _grantedCount = MutableLiveData<Resource<Int>>()
    val grantedCount = _grantedCount as LiveData<Resource<Int>>

    private val latest = AtomicInteger()

    fun load(onlyCount: Boolean = false) {
        // An older load that takes longer must not bring its older state back.
        val load = latest.incrementAndGet()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val list: MutableList<PackageInfo> = ArrayList()
                val cache = ArrayList<AppEntry>()
                var count = 0
                for (pi in AuthorizationManager.getPackages(
                    exclude = listOf(appContext.packageName)
                )) {
                    list.add(pi)
                    val ai = pi.applicationInfo!!
                    val granted = AuthorizationManager.state(pi.packageName, ai.uid).granted
                    if (granted) count++
                    cache.add(AppEntry(pi.packageName, sanitizeLabel(ai.loadLabel(appContext.packageManager)), granted,
                        ai.sourceDir.orEmpty(), ai.icon, ai.uid))
                }
                UsageInsight.readLastUses(cache.map { it.uid }.toIntArray())
                AppsCache.save(cache.map { it.copy(lastUsed = UsageInsight.lastUse(it.uid)) })
                // The lists show the names of other users, and must not ask the server for them. A profile may be new since.
                ShizukuSystemApis.getUsers(useCache = false)
                if (load != latest.get()) return@launch
                if (!onlyCount) _packages.postValue(Resource.success(list))
                _grantedCount.postValue(Resource.success(count))
            } catch (e: CancellationException) {

            } catch (e: Throwable) {
                _packages.postValue(Resource.error(e, null))
                _grantedCount.postValue(Resource.error(e, 0))
            }
        }
    }
    
}
