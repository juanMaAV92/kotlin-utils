package com.juanmaav.platform.concurrent

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Carries the calling thread's context (trace, MDC, tenant) over to the thread that runs a task.
 *
 * [wrap] is called on the calling thread, so it is the place to capture the context; the returned
 * [Runnable] runs on the task's thread and must run `task` exactly once, letting its failure through.
 */
public fun interface ContextPropagator {
    public fun wrap(task: Runnable): Runnable

    public companion object {
        public val NONE: ContextPropagator = ContextPropagator { it }
    }
}

/**
 * Runs blocking tasks concurrently, each on its own virtual thread named `parallel-<n>`.
 *
 * Both functions return only when every task has finished. The first failure in time interrupts
 * the other tasks, prevents the ones not started yet from starting, and is rethrown as is; failures
 * of the other tasks are attached to it as `suppressed`.
 * If the calling thread is interrupted while waiting, the tasks are cancelled the same way and
 * [InterruptedException] is thrown; if it already was, no task runs.
 *
 * Nothing of the calling thread reaches the tasks except what the [ContextPropagator] carries, not
 * even an [InheritableThreadLocal]. The only exception is its context class loader.
 *
 * Only an [InterruptedException] counts as a task's cancellation: a task that reacts to the
 * interrupt with any other exception (e.g. an I/O one) ends up in `suppressed`. A task that throws
 * its own [InterruptedException] before anything else failed makes the call throw it.
 *
 * Cancellation relies on interruption: a task that ignores it delays the return until it finishes.
 */
public class Parallel(
    private val propagator: ContextPropagator = ContextPropagator.NONE,
) {
    /** Runs [a] and [b] concurrently and returns both results. */
    @Suppress("UNCHECKED_CAST")
    public fun <A, B> both(
        a: () -> A,
        b: () -> B,
    ): Pair<A, B> {
        val results = run(listOf<() -> Any?>(a, b), concurrency = 2)
        return (results[0] as A) to (results[1] as B)
    }

    /**
     * Applies [block] to every item, with at most [concurrency] running at once, and returns the
     * results in the order of [items]. Items are not guaranteed to start in that order.
     */
    public fun <T, R> map(
        items: Collection<T>,
        concurrency: Int,
        block: (T) -> R,
    ): List<R> {
        require(concurrency >= 1) { "concurrency must be at least 1, was $concurrency" }
        return run(items.map { item -> { block(item) } }, concurrency)
    }

    private fun <R> run(
        tasks: List<() -> R>,
        concurrency: Int,
    ): List<R> {
        if (Thread.interrupted()) throw InterruptedException("interrupted before starting")
        if (tasks.isEmpty()) return emptyList()

        val results = arrayOfNulls<Result<R>>(tasks.size)
        val permits = Semaphore(concurrency)
        val pending = AtomicInteger(tasks.size)
        val stopped = AtomicReference<Throwable>() // what stopped the run: nothing starts once it is set
        val others = ConcurrentLinkedQueue<Throwable>() // the failures after that one
        val settled = CountDownLatch(1) // every task finished, or one failed

        fun child(index: Int): Runnable {
            val body = propagator.wrap { results[index] = Result.success(tasks[index]()) }
            return Runnable {
                try {
                    permits.acquire()
                    try {
                        if (stopped.get() == null) {
                            body.run()
                            checkNotNull(results[index]) { "ContextPropagator did not run the task" }
                        }
                    } catch (e: Throwable) {
                        // an interrupt after stopping is the cancellation itself, not a failure
                        if (!stopped.compareAndSet(null, e) && e !is InterruptedException) others.add(e)
                        settled.countDown()
                    } finally {
                        permits.release()
                    }
                } catch (ignored: InterruptedException) {
                    // cancelled while waiting for a permit
                } finally {
                    if (pending.decrementAndGet() == 0) settled.countDown()
                }
            }
        }

        val children = List(tasks.size, ::child)
        val executor = Executors.newThreadPerTaskExecutor(::newThread)
        var interruption: InterruptedException? = null
        try {
            for (child in children) {
                if (stopped.get() != null) break
                executor.execute(child)
            }
            settled.await()
        } catch (e: InterruptedException) {
            interruption = e
            // Keeps the failure that came first, if there was one: it goes as suppressed.
            stopped.compareAndSet(null, e)
        } catch (e: Throwable) {
            // A thread that could not be created.
            if (!stopped.compareAndSet(null, e)) others.add(e)
        } finally {
            cancel(executor)
        }

        (interruption ?: stopped.get())?.let { first ->
            (listOf(stopped.get()) + others).forEach { if (it !== first) first.addSuppressed(it) }
            throw first
        }
        return results.map { checkNotNull(it).getOrThrow() }
    }

    /** Interrupts whatever is still running and waits for it, keeping the caller's interrupt flag. */
    private fun cancel(executor: ExecutorService) {
        executor.shutdownNow()
        executor.close()
    }
}

private val threadCount = AtomicLong()

/** Called on the thread that calls [Parallel]. */
private fun newThread(task: Runnable): Thread =
    Thread
        .ofVirtual()
        .name("parallel-${threadCount.incrementAndGet()}")
        .inheritInheritableThreadLocals(false)
        .unstarted(task)
        // Not inherited either without the thread locals, and frameworks find their configuration through it.
        .apply { contextClassLoader = Thread.currentThread().contextClassLoader }
