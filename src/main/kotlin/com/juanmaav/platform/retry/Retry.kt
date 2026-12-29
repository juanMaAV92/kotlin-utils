package com.juanmaav.platform.retry

import com.juanmaav.platform.exception.HttpException
import com.juanmaav.platform.logger.StructuredLogger
import com.juanmaav.platform.logger.safely
import java.io.IOException
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration

/**
 * Runs [block] with exponential backoff, retrying only when [retryIf] accepts the exception
 * (by default [isTransient]). The delay grows by [factor] up to [maxDelay]; with [jitter]
 * ("full jitter") each wait is a random value between 0 and the current delay, so replicas
 * failing together do not retry together.
 *
 * Blocks the calling thread between attempts, through [sleep]. An [InterruptedException], from
 * [block] or from the wait, is rethrown immediately and never retried; neither is an [Error].
 * If the thread is already interrupted when a wait is due (e.g. a client turned the interrupt into
 * an I/O error and kept the flag), or still is after it, an [InterruptedException] is thrown, with that error as
 * `suppressed`, and the flag is cleared as [Thread.sleep] would.
 *
 * A [logger] that throws does not stop the retries.
 */
public fun <T> retry(
    maxAttempts: Int = 3,
    initialDelay: Duration = 100.milliseconds,
    factor: Double = 2.0,
    maxDelay: Duration = 10.seconds,
    logger: StructuredLogger? = null,
    retryIf: (Exception) -> Boolean = ::isTransient,
    jitter: Boolean = true,
    random: Random = Random.Default,
    sleep: (Duration) -> Unit = { Thread.sleep(it.toJavaDuration()) },
    block: () -> T,
): T {
    require(maxAttempts >= 1) { "maxAttempts must be at least 1, was $maxAttempts" }
    // Checked here: failing between two attempts would hide the error of the block.
    require(!initialDelay.isNegative()) { "initialDelay must not be negative, was $initialDelay" }
    require(!maxDelay.isNegative()) { "maxDelay must not be negative, was $maxDelay" }
    require(factor > 0 && factor.isFinite()) { "factor must be a positive number, was $factor" }

    var currentDelay = initialDelay.coerceAtMost(maxDelay)

    repeat(maxAttempts) { attempt ->
        try {
            return block()
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Exception) {
            if (!retryIf(e)) throw e
            if (attempt == maxAttempts - 1) throw e
            stopIfInterrupted(e)

            val wait =
                if (jitter) {
                    // coerce so the exclusive bound cannot overflow (Duration.INFINITE is Long.MAX_VALUE ms)
                    random.nextLong(0, currentDelay.inWholeMilliseconds.coerceAtMost(Long.MAX_VALUE - 1) + 1).milliseconds
                } else {
                    currentDelay
                }

            logger?.safely {
                warn(
                    "retry",
                    "Attempt ${attempt + 1}/$maxAttempts failed, retrying in $wait",
                    mapOf(
                        "attempt" to attempt + 1,
                        "max_attempts" to maxAttempts,
                        "delay_ms" to wait.inWholeMilliseconds,
                        "error_type" to e::class.simpleName,
                        "error_message" to e.message,
                    ),
                )
            }

            sleep(wait)
            stopIfInterrupted(e)
            currentDelay = (currentDelay * factor).coerceAtMost(maxDelay)
        }
    }

    error("unreachable: the last attempt either returns or throws")
}

private fun stopIfInterrupted(failure: Exception) {
    if (Thread.interrupted()) throw InterruptedException("interrupted while retrying").apply { addSuppressed(failure) }
}

/**
 * Default retry predicate: connection/IO errors and transient HTTP statuses
 * (408, 429, 502, 503, 504). 500 is not retried by default — the call may have been
 * applied; add it through `retryIf` only for idempotent operations:
 * `retryIf = { isTransient(it) || (it is HttpException && it.httpStatus == 500) }`.
 */
public fun isTransient(e: Exception): Boolean =
    when (e) {
        is IOException -> true
        is HttpException -> e.httpStatus in TRANSIENT_HTTP_CODES
        else -> false
    }

private val TRANSIENT_HTTP_CODES = setOf(408, 429, 502, 503, 504)
