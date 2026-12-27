package moe.shizuku.manager.adb

import kotlinx.coroutines.suspendCancellableCoroutine

@Suppress("NOTHING_TO_INLINE")
inline fun adbError(message: Any): Nothing = throw AdbException(message.toString())

open class AdbException : Exception {

    constructor(message: String, cause: Throwable?) : super(message, cause)
    constructor(message: String) : super(message)
    constructor(cause: Throwable) : super(cause)
    constructor()
}

// With a text for the log: a release build shortens the name of the class.
class AdbInvalidPairingCodeException : AdbException("The pairing code is wrong")

class AdbKeyException(cause: Throwable) : AdbException(cause)

/** adbd answered OPEN with CLSE: the service was refused before it produced any output. */
class AdbStreamRejectedException(service: String) : AdbException("adbd rejected $service")

/**
 * Runs the blocking [block]. Blocked socket I/O ignores coroutine cancellation, so [abort] closes the
 * socket when the caller is canceled and the pending read or write returns at once.
 */
internal suspend fun <T> cancellableIo(abort: () -> Unit, block: () -> T): T =
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { runCatching(abort) }
        continuation.resumeWith(runCatching(block))
    }
