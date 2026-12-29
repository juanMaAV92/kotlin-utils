package com.juanmaav.platform.concurrent

import java.time.Duration
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ParallelTest {
    private val parallel = Parallel()

    /** Bounded wait, so a deadlock fails the test instead of hanging the build. */
    private fun CountDownLatch.awaitOrFail() = check(await(5, TimeUnit.SECONDS)) { "latch never opened" }

    /** Blocks until interrupted. */
    private fun block() = CountDownLatch(1).awaitOrFail()

    @Test
    fun `runs both on virtual threads`() {
        val (a, b) = parallel.both({ Thread.currentThread().isVirtual }, { Thread.currentThread().isVirtual })

        assertTrue(a)
        assertTrue(b)
    }

    @Test
    fun `both returns results of different types and nulls`() {
        val result: Pair<Int, String?> = parallel.both({ 1 }, { null })

        assertEquals(1 to null, result)
    }

    @Test
    fun `map keeps input order`() {
        val lastDone = CountDownLatch(1)

        val result =
            parallel.map(listOf(1, 2, 3), concurrency = 3) {
                if (it == 1) lastDone.awaitOrFail()
                if (it == 3) lastDone.countDown()
                it * 10
            }

        assertContentEquals(listOf(10, 20, 30), result)
    }

    @Test
    fun `map never exceeds concurrency`() {
        val active = AtomicInteger()
        val max = AtomicInteger()
        val entered = CountDownLatch(3)
        val fourthEntered = CountDownLatch(1)
        val gate = CountDownLatch(1)
        val runner =
            Thread.ofVirtual().start {
                parallel.map((1..20).toList(), concurrency = 3) {
                    val now = active.incrementAndGet()
                    max.accumulateAndGet(now, ::maxOf)
                    entered.countDown()
                    if (now > 3) fourthEntered.countDown()
                    gate.awaitOrFail()
                    active.decrementAndGet()
                }
            }

        entered.awaitOrFail()
        assertFalse(fourthEntered.await(200, TimeUnit.MILLISECONDS), "a fourth task ran at once")
        gate.countDown()
        assertTrue(runner.join(Duration.ofSeconds(5)))

        assertEquals(3, max.get())
    }

    @Test
    fun `first failure interrupts siblings and is rethrown as is`() {
        val failure = IllegalStateException("boom")
        val siblingStarted = CountDownLatch(1)
        val interrupted = AtomicBoolean()

        val thrown =
            assertFailsWith<IllegalStateException> {
                parallel.both(
                    {
                        try {
                            siblingStarted.countDown()
                            block()
                        } catch (e: InterruptedException) {
                            interrupted.set(true)
                            throw e
                        }
                    },
                    {
                        siblingStarted.awaitOrFail()
                        throw failure
                    },
                )
            }

        assertSame(failure, thrown)
        assertTrue(interrupted.get())
        assertContentEquals(emptyArray<Throwable>(), thrown.suppressed)
    }

    @Test
    fun `later failures are suppressed in the first one in time`() {
        val first = IllegalStateException("first")
        val later = IllegalArgumentException("later")
        val siblingStarted = CountDownLatch(1)

        val thrown =
            assertFailsWith<IllegalStateException> {
                parallel.both(
                    {
                        try {
                            siblingStarted.countDown()
                            block()
                        } catch (e: InterruptedException) {
                            throw later
                        }
                    },
                    {
                        siblingStarted.awaitOrFail()
                        throw first
                    },
                )
            }

        assertSame(first, thrown)
        assertContentEquals(arrayOf<Throwable>(later), thrown.suppressed)
    }

    @Test
    fun `the same failure from several tasks is not self suppressed`() {
        val failure = IllegalStateException("shared")
        val both = CountDownLatch(2)

        val thrown =
            assertFailsWith<IllegalStateException> {
                parallel.map(listOf(1, 2), concurrency = 2) {
                    both.countDown()
                    both.awaitOrFail()
                    throw failure
                }
            }

        assertSame(failure, thrown)
        assertContentEquals(emptyArray<Throwable>(), thrown.suppressed)
    }

    @Test
    fun `items not started when something fails never start`() {
        val started = AtomicInteger()

        assertFailsWith<IllegalStateException> {
            parallel.map((1..10).toList(), concurrency = 1) {
                started.incrementAndGet()
                error("boom")
            }
        }

        assertEquals(1, started.get())
    }

    @Test
    fun `waits for interrupted siblings before returning`() {
        val siblingStarted = CountDownLatch(1)
        val cleaning = CountDownLatch(1)
        val finishCleanup = CountDownLatch(1)
        val failure = IllegalStateException("boom")
        val thrown = AtomicReference<Throwable>()
        val runner =
            Thread.ofVirtual().start {
                runCatching {
                    parallel.both(
                        {
                            try {
                                siblingStarted.countDown()
                                block()
                            } catch (e: InterruptedException) {
                                cleaning.countDown()
                                finishCleanup.awaitOrFail()
                            }
                        },
                        {
                            siblingStarted.awaitOrFail()
                            throw failure
                        },
                    )
                }.onFailure(thrown::set)
            }

        cleaning.awaitOrFail()
        assertFalse(runner.join(Duration.ofMillis(200)), "returned while a sibling was still running")
        finishCleanup.countDown()
        assertTrue(runner.join(Duration.ofSeconds(5)))
        assertSame(failure, thrown.get())
    }

    @Test
    fun `an interrupted caller cancels the tasks, waits for them and throws InterruptedException`() {
        val started = CountDownLatch(2)
        val finished = AtomicInteger()
        val calls = AtomicInteger()
        val thrown = AtomicReference<Throwable>()
        val finishedWhenThrown = AtomicInteger()
        val runner =
            Thread.ofVirtual().start {
                try {
                    parallel.map((1..5).toList(), concurrency = 2) {
                        calls.incrementAndGet()
                        try {
                            started.countDown()
                            block()
                        } finally {
                            finished.incrementAndGet()
                        }
                    }
                } catch (e: Throwable) {
                    finishedWhenThrown.set(finished.get())
                    thrown.set(e)
                }
            }

        started.awaitOrFail()
        runner.interrupt()
        assertTrue(runner.join(Duration.ofSeconds(5)))

        assertIs<InterruptedException>(thrown.get())
        assertEquals(2, finishedWhenThrown.get())
        assertEquals(2, calls.get())
    }

    @Test
    fun `applies the propagator to every task`() {
        val context = ThreadLocal<String>()
        val propagating =
            Parallel { task ->
                val captured = context.get()
                Runnable {
                    context.set(captured)
                    task.run()
                }
            }
        context.set("request-1")

        val pair = propagating.both({ context.get() }, { context.get() })
        val list = propagating.map(listOf(1, 2, 3), concurrency = 2) { context.get() }

        assertEquals("request-1" to "request-1", pair)
        assertContentEquals(List(3) { "request-1" }, list)
    }

    @Test
    fun `a propagator that does not run the task fails the call`() {
        assertFailsWith<IllegalStateException> {
            Parallel { Runnable { } }.both({ 1 }, { 2 })
        }
    }

    @Test
    fun `a propagator that throws fails the call`() {
        val failure = IllegalStateException("no context")

        val thrown =
            assertFailsWith<IllegalStateException> {
                Parallel { Runnable { throw failure } }.both({ 1 }, { 2 })
            }

        assertSame(failure, thrown)
    }

    @Test
    fun `a wrap that throws on the caller propagates and starts no task`() {
        val failure = IllegalStateException("no context")
        val wraps = AtomicInteger()
        val started = AtomicInteger()
        val propagating =
            Parallel { task ->
                if (wraps.incrementAndGet() == 2) throw failure
                task
            }

        val thrown =
            assertFailsWith<IllegalStateException> {
                propagating.both({ started.incrementAndGet() }, { started.incrementAndGet() })
            }

        assertSame(failure, thrown)
        assertEquals(0, started.get())
    }

    @Test
    fun `an outer failure cancels and waits for the tasks of a nested call`() {
        val failure = IllegalStateException("boom")
        val innerStarted = CountDownLatch(2)
        val cleaning = CountDownLatch(2)
        val finishCleanup = CountDownLatch(1)
        val finished = AtomicInteger()
        val thrown = AtomicReference<Throwable>()
        val inner = {
            try {
                innerStarted.countDown()
                block()
            } catch (e: InterruptedException) {
                cleaning.countDown()
                finishCleanup.awaitOrFail()
                finished.incrementAndGet()
            }
        }
        val runner =
            Thread.ofVirtual().start {
                runCatching {
                    parallel.both(
                        { parallel.both(inner, inner) },
                        {
                            innerStarted.awaitOrFail()
                            throw failure
                        },
                    )
                }.onFailure(thrown::set)
            }

        cleaning.awaitOrFail()
        assertFalse(runner.join(Duration.ofMillis(200)), "returned while inner tasks were still running")
        finishCleanup.countDown()
        assertTrue(runner.join(Duration.ofSeconds(5)))

        assertSame(failure, thrown.get())
        assertEquals(2, finished.get())
        assertContentEquals(emptyArray<Throwable>(), failure.suppressed)
    }

    @Test
    fun `names its threads parallel-n`() {
        val names = ConcurrentLinkedQueue<String>()

        repeat(2) { Parallel().map(listOf(1, 2), concurrency = 2) { names += Thread.currentThread().name } }

        assertTrue(names.all { it.matches(Regex("parallel-\\d+")) }, "$names")
        assertEquals(4, names.toSet().size)
    }

    @Test
    fun `empty input returns empty list`() {
        assertContentEquals(emptyList<Int>(), parallel.map(emptyList<Int>(), concurrency = 1) { it })
    }

    @Test
    fun `concurrency below 1 is rejected`() {
        assertFailsWith<IllegalArgumentException> {
            parallel.map(listOf(1), concurrency = 0) { it }
        }
    }

    @Test
    fun `nothing runs if the caller was already interrupted`() {
        val ran = AtomicInteger()
        try {
            Thread.currentThread().interrupt()
            assertFailsWith<InterruptedException> { parallel.map((1..512).toList(), concurrency = 8) { ran.incrementAndGet() } }
        } finally {
            Thread.interrupted()
        }
        assertEquals(0, ran.get())
    }

    @Test
    fun `the failure that stops the others is always the one thrown`() {
        repeat(300) {
            val both = CountDownLatch(2)
            val order = ConcurrentLinkedQueue<Throwable>()

            fun failing(name: String): () -> Unit =
                {
                    both.countDown()
                    both.awaitOrFail()
                    throw IllegalStateException(name).also(order::add)
                }
            val thrown = assertFailsWith<IllegalStateException> { parallel.both(failing("a"), failing("b")) }

            // Whichever it is, the other one is attached to it and none is lost.
            assertEquals(order.toSet(), setOf<Throwable>(thrown) + thrown.suppressed)
        }
    }

    @Test
    fun `no context is inherited implicitly`() {
        val tenant = InheritableThreadLocal<String>()
        tenant.set("t-1")
        try {
            assertEquals(null to null, parallel.both({ tenant.get() }, { tenant.get() }))
        } finally {
            tenant.remove()
        }
    }

    @Test
    fun `tasks have the context class loader of the caller`() {
        val thread = Thread.currentThread()
        val original = thread.contextClassLoader
        val own = object : ClassLoader(original) {}
        thread.contextClassLoader = own
        try {
            val (a, b) = parallel.both({ Thread.currentThread().contextClassLoader }, { Thread.currentThread().contextClassLoader })
            assertSame<ClassLoader>(own, a)
            assertSame<ClassLoader>(own, b)
        } finally {
            thread.contextClassLoader = original
        }
    }
}
