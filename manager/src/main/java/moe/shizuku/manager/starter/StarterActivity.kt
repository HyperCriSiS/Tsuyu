package moe.shizuku.manager.starter

import android.app.Application
import android.os.Bundle
import android.util.Log
import androidx.activity.viewModels
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import moe.shizuku.manager.app.AppAlertDialogBuilder
import com.topjohnwu.superuser.CallbackList
import com.topjohnwu.superuser.Shell
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import moe.shizuku.manager.AppConstants.EXTRA
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.adb.AdbStarter
import moe.shizuku.manager.app.AppBarActivity
import moe.shizuku.manager.home.StartActions
import moe.shizuku.manager.utils.ActivityLog
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.ShizukuStateMachine.State
import moe.shizuku.manager.utils.StartReason
import moe.shizuku.manager.databinding.StarterActivityBinding
import rikka.lifecycle.Resource
import rikka.lifecycle.Status

class StarterActivity : AppBarActivity() {

    private val viewModel: ViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // The process ended in the middle of a start. The port of that time may be closed by now.
        if (savedInstanceState != null && !viewModel.started && !intent.getBooleanExtra(EXTRA_IS_ROOT, false)) return finish()

        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.setHomeAsUpIndicator(R.drawable.ic_close_24)

        val binding = StarterActivityBinding.inflate(layoutInflater, rootView, true)

        viewModel.output.observe(this) {
            val output = it.data!!.trim()
            if (output.endsWith(Starter.serviceStartedMessage)) {
                window?.decorView?.postDelayed({
                    if (!isFinishing) finish()
                }, 3000)
            } else if (it.status == Status.ERROR && !viewModel.errorSeen) {
                val failure = StartFailure.of(it.error)
                AppAlertDialogBuilder(this)
                    .setTitle(R.string.notification_service_start_failed)
                    .setMessage(failure.message)
                    .apply {
                        val remedy = failure.remedy
                        if (remedy == null) setPositiveButton(android.R.string.ok, null)
                        else {
                            setPositiveButton(remedy.label) { _, _ ->
                                if (remedy == StartFailure.Remedy.PAIR) StartActions.pair(this@StarterActivity)
                                else runCatching { startActivity(remedy.intent(this@StarterActivity)) }
                            }
                            setNegativeButton(android.R.string.cancel, null)
                        }
                    }
                    .setOnDismissListener { viewModel.errorSeen = true }
                    .show()
            }
            binding.text1.text = output
        }
        viewModel.stopped.observe(this) { finish() }
    }

    private var hasStarted = false

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !hasStarted && !isFinishing) {
            hasStarted = true
            viewModel.start(
                intent.getBooleanExtra(EXTRA_IS_ROOT, false),
                intent.getIntExtra(EXTRA_PORT, 0)
            )
        }
    }

    companion object {

        const val EXTRA_IS_ROOT = "$EXTRA.IS_ROOT"
        const val EXTRA_PORT = "$EXTRA.PORT"
    }
}

class ViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = getApplication<Application>().applicationContext

    private val sb = StringBuilder()
    private val _output = MutableLiveData<Resource<StringBuilder>>()

    val output = _output as LiveData<Resource<StringBuilder>>

    private val _stopped = MutableLiveData<Unit>()

    /** The user stopped Tsuyu in another way, as with the tile, while this waited for the server. */
    val stopped = _stopped as LiveData<Unit>

    /** The user closed the dialog about the error. The screen gets the same output again when it is recreated. */
    var errorSeen = false

    /** The number of the start for [ShizukuStateMachine.startEnded], once it has begun. */
    @Volatile
    private var start: Int? = null

    private val handler = CoroutineExceptionHandler { _, throwable ->
        start?.let { ShizukuStateMachine.startEnded(it) }
        ActivityLog.add(ActivityLog.Event.START_FAILED, throwable.message ?: throwable.javaClass.simpleName)
        log(error = throwable)
    }

    var started = false
        private set

    fun start(root: Boolean, port: Int) {
        if (started) return
        started = true
        StartReason.onStart()

        viewModelScope.launch(handler) {
            if (root) startRoot()
            else start = AdbStarter.startAdb(appContext, port, { log(it) })
            val waiting = launch { Starter.waitForBinder({ log(it) }) }
            val end = ShizukuStateMachine.asFlow().first { it == State.RUNNING || it == State.STOPPED }
            if (end == State.STOPPED) {
                // No server comes any more, and that is no error.
                waiting.cancel()
                _stopped.postValue(Unit)
            }
        }
    }

    /** The user left while this waited for the server. One that still comes is noticed all the same. */
    override fun onCleared() {
        if (ShizukuStateMachine.get() == State.STARTING) start?.let { ShizukuStateMachine.startEnded(it) }
    }

    private fun log(line: String? = null, error: Throwable? = null) {
        line?.let { sb.appendLine(it) }
        error?.let { sb.appendLine().appendLine(Log.getStackTraceString(it)) }

        if (error == null) _output.postValue(Resource.success(sb))
        else _output.postValue(Resource.error(error, sb))
    }

    private suspend fun startRoot() {
        log("Starting with root...\n")

        return withContext(Dispatchers.IO) {
            if (!Shell.getShell().isRoot) {
                // Try again just in case
                Shell.getCachedShell()?.close()

                if (!Shell.getShell().isRoot) {
                    Shell.getCachedShell()?.close()
                    throw NotRootedException()
                }
            }

            start = ShizukuStateMachine.startBegins()
            ShizukuSettings.setServerOverAdbRoot(false)
            try {
                suspendCancellableCoroutine { cont ->
                    Shell.cmd(Starter.internalCommand)
                        .to(object : CallbackList<String?>() {
                            override fun onAddElement(s: String?) { s?.let { log(it) } }
                        })
                        .submit {
                            if (it.isSuccess) {
                                cont.resume(Unit)
                            } else {
                                cont.resumeWithException(Exception("Failed to start with root"))
                            }
                        }
                }
            } finally {
                EnvironmentUtils.closeRootShell()
            }
        }
    }
    
}
