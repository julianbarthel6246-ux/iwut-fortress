package dev.iwut.fortress.security

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.nio.CharBuffer
import java.util.Arrays

/**
 * Encodes [chars] into a freshly allocated UTF-8 [ByteArray] and unconditionally zeroes both
 * the intermediate NIO buffer backing array and [chars].
 */
fun encodeAndZeroChars(chars: CharArray): ByteArray {
    val byteBuffer = Charsets.UTF_8.encode(CharBuffer.wrap(chars))
    val out = ByteArray(byteBuffer.remaining())
    byteBuffer.get(out)
    if (byteBuffer.hasArray()) {
        Arrays.fill(byteBuffer.array(), 0.toByte())
    }
    Arrays.fill(chars, '\u0000')
    return out
}

/**
 * Encodes [username] and [password] to temporary UTF-8 [ByteArray]s, invokes [block],
 * and unconditionally zeroes both byte arrays in `finally` even if [block] throws.
 */
inline fun withEncodedCredentials(
    username: String,
    password: String,
    block: (usernameBytes: ByteArray, passwordBytes: ByteArray) -> Unit,
) {
    val userBytes = encodeAndZeroChars(username.toCharArray())
    val passBytes = encodeAndZeroChars(password.toCharArray())
    try {
        block(userBytes, passBytes)
    } finally {
        Arrays.fill(userBytes, 0.toByte())
        Arrays.fill(passBytes, 0.toByte())
    }
}

/**
 * Synchronously clones any non-null [userBytes] / [passBytes] and zeroes the caller's buffers
 * BEFORE launching on [this] [CoroutineScope], then guarantees the cloned buffers are wiped
 * in `finally` (and on early cancellation before start).
 */
fun CoroutineScope.launchWithCredentials(
    userBytes: ByteArray?,
    passBytes: ByteArray?,
    block: suspend (ByteArray?, ByteArray?) -> Unit,
): Job {
    val userCopy = userBytes?.copyOf()
    val passCopy = passBytes?.copyOf()
    userBytes?.let { Arrays.fill(it, 0.toByte()) }
    passBytes?.let { Arrays.fill(it, 0.toByte()) }
    val wipeCopies = {
        userCopy?.let { Arrays.fill(it, 0.toByte()) }
        passCopy?.let { Arrays.fill(it, 0.toByte()) }
    }
    return try {
        launch {
            try {
                block(userCopy, passCopy)
            } finally {
                wipeCopies()
            }
        }.also { job ->
            job.invokeOnCompletion { wipeCopies() }
        }
    } catch (t: Throwable) {
        wipeCopies()
        throw t
    }
}
