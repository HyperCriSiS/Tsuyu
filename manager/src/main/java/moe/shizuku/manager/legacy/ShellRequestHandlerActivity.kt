package moe.shizuku.manager.legacy

import android.os.Bundle
import android.widget.Toast
import kotlin.concurrent.thread
import moe.shizuku.manager.app.AppActivity
import moe.shizuku.manager.shell.ShellBinderRequestHandler

class ShellRequestHandlerActivity : AppActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        thread { ShellBinderRequestHandler.handleRequest(applicationContext, intent) }
        finish()
    }
}
