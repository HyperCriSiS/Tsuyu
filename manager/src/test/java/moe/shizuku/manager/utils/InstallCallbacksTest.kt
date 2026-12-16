package moe.shizuku.manager.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InstallCallbacksTest {

    @Test
    fun resultsInReverseOrderReachTheirOwnOperation() {
        val callbacks = InstallCallbacks()
        val results = ArrayList<String>()
        val quiet = callbacks.add(InstallCallbacks.Entry({ ok, _ -> results += "quiet $ok" }, {}))
        val manual = callbacks.add(InstallCallbacks.Entry({ ok, _ -> results += "manual $ok" }, null))

        callbacks.remove(manual)!!.onResult!!(false, null)
        callbacks.remove(quiet)!!.onResult!!(true, null)

        assertEquals(listOf("manual false", "quiet true"), results)
    }

    @Test
    fun aResultIsDeliveredOnce() {
        val callbacks = InstallCallbacks()
        val key = callbacks.add(InstallCallbacks.Entry(null, null))
        callbacks.remove(key)
        assertNull(callbacks.remove(key))
        assertNull(callbacks.get(key))
    }

    @Test
    fun onlyAQuietInstallHasAUserActionHandler() {
        val callbacks = InstallCallbacks()
        val quiet = callbacks.add(InstallCallbacks.Entry(null, {}))
        val manual = callbacks.add(InstallCallbacks.Entry(null, null))
        assertEquals(true, callbacks.get(quiet)?.onUserAction != null)
        assertNull(callbacks.get(manual)?.onUserAction)
        // An unknown key, as from a result that arrives after the process restarted, has no handler either.
        assertNull(callbacks.get(0))
    }

    @Test
    fun aResultForAnotherSessionIsIgnored() {
        val callbacks = InstallCallbacks()
        val key = callbacks.add(InstallCallbacks.Entry(null, null, sessionId = 7))
        assertNull(callbacks.remove(key, sessionId = 8))
        assertEquals(true, callbacks.remove(key, sessionId = 7) != null)
    }

    @Test
    fun failedQuietInstallCannotInterceptNextUninstall() {
        val callbacks = InstallCallbacks()
        val quiet = callbacks.add(InstallCallbacks.Entry(null, { error("Stale handler") }, 7))
        callbacks.remove(quiet, 7)
        val uninstall = callbacks.add(InstallCallbacks.Entry(null, null))
        assertNull(callbacks.get(quiet))
        assertNull(callbacks.get(uninstall)!!.onUserAction)
    }
}
