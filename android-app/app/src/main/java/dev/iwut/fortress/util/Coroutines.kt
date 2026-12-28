package dev.iwut.fortress.util

import kotlinx.coroutines.CancellationException

/**
 * Like [kotlin.runCatching], but always rethrows [CancellationException] so coroutine
 * structured concurrency is never broken.
 */
suspend inline fun <T> runCatchingCancellable(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Throwable) {
    Result.failure(e)
}
