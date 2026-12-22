package moe.shizuku.manager.starter

import java.io.EOFException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeoutException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLProtocolException
import moe.shizuku.manager.adb.AdbKeyException
import org.junit.Assert.assertEquals
import org.junit.Test

class StartFailureTest {

    private fun of(error: Throwable?, manufacturer: String = "Google") = StartFailure.of(error, manufacturer)

    @Test
    fun errorsWithACertainCauseNameIt() {
        assertEquals(StartFailure.KEY, of(AdbKeyException(Exception())))
        assertEquals(StartFailure.NO_ROOT, of(NotRootedException()))
        assertEquals(StartFailure.UNREACHABLE, of(ConnectException()))
        assertEquals(StartFailure.UNREACHABLE, of(SocketTimeoutException()))
        assertEquals(StartFailure.NOT_PAIRED, of(SSLProtocolException("")))
        assertEquals(StartFailure.NOT_PAIRED, of(SSLHandshakeException("")))
    }

    @Test
    fun theOppoSettingIsNamedOnlyWhereItExists() {
        assertEquals(StartFailure.NO_BINDER, of(NoBinderException()))
        assertEquals(StartFailure.NO_BINDER_OPPO, of(NoBinderException(), "OnePlus"))
        assertEquals(StartFailure.UNREACHABLE, of(ConnectException(), "OnePlus"))
    }

    @Test
    fun anythingElseGuessesNoCause() {
        assertEquals(StartFailure.OTHER, of(EOFException()))
        // The search for the port ends in one too.
        assertEquals(StartFailure.OTHER, of(TimeoutException()))
        assertEquals(StartFailure.OTHER, of(null))
    }
}
