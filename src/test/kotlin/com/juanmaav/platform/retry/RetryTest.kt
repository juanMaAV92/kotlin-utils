package com.juanmaav.platform.retry

import com.juanmaav.platform.exception.HttpException
import com.juanmaav.platform.logger.JsonStructuredLogger
import com.juanmaav.platform.logger.StructuredLogger
import java.io.IOException
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

class RetryTest {
    private val waits = mutableListOf<Duration>()

    @Test
    fun `should return result on first attempt`() {
        val result = retry(sleep = waits::add) { "Success" }
        assertEquals("Success", result)
    }

    @Test
    fun `should reject maxAttempts below 1`() {
        assertFailsWith<IllegalArgumentException> {
            retry(maxAttempts = 0, sleep = waits::add) { "never" }
        }
    }

    @Test
    fun `should reject delays and factors that cannot work before running the block`() {
        val calls = mutableListOf<String>()
        assertFailsWith<IllegalArgumentException> { retry(initialDelay = (-1).milliseconds, sleep = waits::add) { calls.add("a") } }
        assertFailsWith<IllegalArgumentException> { retry(maxDelay = (-1).milliseconds, sleep = waits::add) { calls.add("b") } }
        assertFailsWith<IllegalArgumentException> { retry(factor = -2.0, sleep = waits::add) { calls.add("c") } }
        assertFailsWith<IllegalArgumentException> { retry(factor = Double.NaN, sleep = waits::add) { calls.add("d") } }
        assertFailsWith<IllegalArgumentException> { retry(factor = 0.0, sleep = waits::add) { calls.add("e") } }
        assertFailsWith<IllegalArgumentException> { retry(factor = Double.POSITIVE_INFINITY, sleep = waits::add) { calls.add("f") } }
        assertEquals(emptyList(), calls)
    }

    @Test
    fun `should retry on transient exception and succeed`() {
        var attempts = 0
        val result =
            retry(maxAttempts = 3, initialDelay = 1.milliseconds, sleep = waits::add) {
                attempts++
                if (attempts < 2) throw IOException("Transient error")
                "Success"
            }
        assertEquals("Success", result)
        assertEquals(2, attempts)
    }

    @Test
    fun `should fail after max attempts`() {
        var attempts = 0
        val ex =
            assertFailsWith<IOException> {
                retry(maxAttempts = 2, initialDelay = 1.milliseconds, sleep = waits::add) {
                    attempts++
                    throw IOException("Persistent error")
                }
            }
        assertEquals("Persistent error", ex.message)
        assertEquals(2, attempts)
    }

    @Test
    fun `should not retry on non-transient exception`() {
        var attempts = 0
        val ex =
            assertFailsWith<HttpException> {
                retry(maxAttempts = 3, initialDelay = 1.milliseconds, sleep = waits::add) {
                    attempts++
                    throw HttpException("NOT_FOUND", "User not found", 404)
                }
            }
        assertEquals(404, ex.httpStatus)
        assertEquals(1, attempts) // Should fail immediately
    }

    @Test
    fun `should retry on transient http status`() {
        var attempts = 0
        val result =
            retry(maxAttempts = 2, initialDelay = 1.milliseconds, sleep = waits::add) {
                attempts++
                if (attempts == 1) throw HttpException("UNAVAILABLE", "Try again", 503)
                "Success"
            }
        assertEquals("Success", result)
        assertEquals(2, attempts)
    }

    @Test
    fun `should not retry 500 by default`() {
        var attempts = 0
        assertFailsWith<HttpException> {
            retry(maxAttempts = 3, initialDelay = 1.milliseconds, sleep = waits::add) {
                attempts++
                throw HttpException("SERVER_ERROR", "boom", 500)
            }
        }
        assertEquals(1, attempts)
    }

    @Test
    fun `jitter waits at most the current delay`() {
        var attempts = 0
        val requested = mutableListOf<Pair<Long, Long>>()
        val fixed =
            object : Random() {
                override fun nextBits(bitCount: Int): Int = 0

                override fun nextLong(
                    from: Long,
                    until: Long,
                ): Long {
                    requested += from to until
                    return 37L
                }
            }
        retry(maxAttempts = 2, initialDelay = 100.milliseconds, random = fixed, sleep = waits::add) {
            attempts++
            if (attempts == 1) throw IOException("flaky")
            "ok"
        }
        assertEquals(listOf(0L to 101L), requested)
        assertEquals(listOf(37.milliseconds), waits)
    }

    @Test
    fun `without jitter waits exactly the current delay`() {
        var attempts = 0
        retry(maxAttempts = 2, initialDelay = 100.milliseconds, jitter = false, sleep = waits::add) {
            attempts++
            if (attempts == 1) throw IOException("flaky")
            "ok"
        }
        assertEquals(listOf(100.milliseconds), waits)
    }

    @Test
    fun `jitter with zero initial delay does not fail`() {
        var attempts = 0
        val result =
            retry(maxAttempts = 2, initialDelay = 0.milliseconds, sleep = waits::add) {
                attempts++
                if (attempts == 1) throw IOException("flaky")
                "ok"
            }
        assertEquals("ok", result)
    }

    @Test
    fun `initial delay above max delay waits at most max delay`() {
        var attempts = 0
        retry(maxAttempts = 2, initialDelay = 10_000.milliseconds, maxDelay = 50.milliseconds, jitter = false, sleep = waits::add) {
            attempts++
            if (attempts == 1) throw IOException("flaky")
            "ok"
        }
        assertEquals(listOf(50.milliseconds), waits)
    }

    @Test
    fun `jitter bound does not overflow with an infinite delay`() {
        var attempts = 0
        val requested = mutableListOf<Pair<Long, Long>>()
        val fixed =
            object : Random() {
                override fun nextBits(bitCount: Int): Int = 0

                override fun nextLong(
                    from: Long,
                    until: Long,
                ): Long {
                    requested += from to until
                    return 5L
                }
            }
        retry(maxAttempts = 2, initialDelay = Duration.INFINITE, maxDelay = Duration.INFINITE, random = fixed, sleep = waits::add) {
            attempts++
            if (attempts == 1) throw IOException("flaky")
            "ok"
        }
        assertEquals(listOf(0L to Long.MAX_VALUE), requested)
        assertEquals(listOf(5.milliseconds), waits)
    }

    @Test
    fun `an interrupted wait stops retrying`() {
        var attempts = 0
        val interrupt = InterruptedException("stop")

        val thrown =
            assertFailsWith<InterruptedException> {
                retry(maxAttempts = 3, sleep = { throw interrupt }) {
                    attempts++
                    throw IOException("flaky")
                }
            }

        assertSame(interrupt, thrown)
        assertEquals(1, attempts)
    }

    @Test
    fun `the default sleep honours a pending interrupt`() {
        var attempts = 0
        Thread.currentThread().interrupt()

        try {
            assertFailsWith<InterruptedException> {
                retry(maxAttempts = 3, initialDelay = 1.milliseconds) {
                    attempts++
                    throw IOException("flaky")
                }
            }
        } finally {
            Thread.interrupted()
        }

        assertEquals(1, attempts)
    }

    @Test
    fun `never retries an InterruptedException`() {
        var attempts = 0

        assertFailsWith<InterruptedException> {
            retry(retryIf = { true }, sleep = waits::add) {
                attempts++
                throw InterruptedException()
            }
        }

        assertEquals(1, attempts)
    }

    @Test
    fun `never retries an Error`() {
        var attempts = 0

        assertFailsWith<AssertionError> {
            retry(retryIf = { true }, sleep = waits::add) {
                attempts++
                throw AssertionError("broken")
            }
        }

        assertEquals(1, attempts)
    }

    @Test
    fun `stops retrying when the failed attempt left the thread interrupted`() {
        var attempts = 0
        val failure = IOException("closed by interrupt")

        val thrown =
            try {
                assertFailsWith<InterruptedException> {
                    retry(maxAttempts = 3, sleep = waits::add) {
                        attempts++
                        Thread.currentThread().interrupt()
                        throw failure
                    }
                }
            } finally {
                Thread.interrupted()
            }

        assertContentEquals(arrayOf<Throwable>(failure), thrown.suppressed)
        assertEquals(1, attempts)
        assertEquals(emptyList<Duration>(), waits)
    }

    @Test
    fun `a logger that throws does not stop the retries`() {
        val broken =
            object : StructuredLogger by JsonStructuredLogger("svc") {
                override fun warn(
                    step: String,
                    message: String,
                    attributes: Map<String, Any?>,
                ) = throw NotImplementedError()
            }
        var attempts = 0

        val result = retry(logger = broken, sleep = waits::add) { if (++attempts < 3) throw IOException("transient") else "ok" }

        assertEquals("ok", result)
        assertEquals(3, attempts)
    }

    @Test
    fun `a wait that returns with the thread interrupted ends the retries`() {
        var attempts = 0
        try {
            assertFailsWith<InterruptedException> {
                retry(sleep = { Thread.currentThread().interrupt() }) {
                    attempts++
                    throw IOException("transient")
                }
            }
        } finally {
            Thread.interrupted()
        }
        assertEquals(1, attempts)
    }
}
