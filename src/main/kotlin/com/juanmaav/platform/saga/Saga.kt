package com.juanmaav.platform.saga

import com.juanmaav.platform.exception.ErrorKind
import com.juanmaav.platform.exception.PlatformException
import com.juanmaav.platform.logger.StructuredLogger
import com.juanmaav.platform.logger.safely
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Runs [block] and, if it throws, undoes the steps declared with [SagaScope.step] in reverse
 * order (Saga pattern), then rethrows the same failure. Any [Throwable] triggers the undos,
 * including one thrown between steps.
 *
 * The failure is logged once: a [PlatformException] of a business [ErrorKind] (`VALIDATION`,
 * `UNAUTHORIZED`, `FORBIDDEN`, `NOT_FOUND`, `CONFLICT`) as a warning without stack trace, since
 * it is an expected outcome; anything else as an error with the throwable.
 *
 * A failing undo does not stop the others: it is attached to the original failure as `suppressed`.
 * Undos run with the thread's interrupt flag cleared, so blocking cleanup still works, and the
 * flag is restored afterwards. A throwing [logger] never replaces the original failure.
 *
 * [observer] wraps every step and, as `undo <step name>`, every undo. If a step fails and the
 * observer does too, the failure of the step is the one thrown. Whatever the observer does around an
 * undo, the undo runs exactly once and the original failure is the one rethrown; a failure of the
 * observer itself is attached as `suppressed` too.
 *
 * Every step must have finished before [block] exits: a step still running on another thread may
 * register an undo that never runs.
 *
 * The undo stack lives in memory: if the process dies mid-saga, nothing is undone.
 */
public fun <R> saga(
    name: String,
    logger: StructuredLogger,
    observer: StepObserver = StepObserver.NONE,
    block: SagaScope.() -> R,
): R {
    val scope = DefaultSagaScope(observer)
    try {
        return scope.block()
    } catch (failure: Throwable) {
        // Taken before logging: a logger that blocks would consume it.
        val interrupted = Thread.interrupted()
        logger.safely { sagaFailed(name, failure) }
        scope.undoAll(name, logger, failure, interrupted)
        throw failure
    }
}

private fun StructuredLogger.sagaFailed(
    name: String,
    failure: Throwable,
) {
    val message = "Saga failed, undoing steps"
    if (failure !is PlatformException) {
        error(name, message, failure)
        return
    }
    val attributes = mapOf("error_code" to failure.code, "error_details" to failure.details)
    if (failure.kind.isBusiness()) warn(name, message, attributes) else error(name, message, failure, attributes)
}

// exhaustive on purpose: a new kind has to choose its severity
private fun ErrorKind.isBusiness(): Boolean =
    when (this) {
        ErrorKind.VALIDATION,
        ErrorKind.UNAUTHORIZED,
        ErrorKind.FORBIDDEN,
        ErrorKind.NOT_FOUND,
        ErrorKind.CONFLICT,
        -> true
        ErrorKind.TIMEOUT,
        ErrorKind.UNAVAILABLE,
        ErrorKind.INTERNAL,
        -> false
    }

/** Receiver of a [saga] block. */
public interface SagaScope {
    /**
     * Runs [action] and returns its result. If the saga fails later, [undo] receives that result;
     * it receives null when this step itself failed, because it is unknown whether it was applied
     * (e.g. a remote call that timed out).
     */
    public fun <T> step(
        name: String,
        undo: ((T?) -> Unit)? = null,
        action: () -> T,
    ): T

    /** Runs [step] with [input] and returns its output. If it is an [UndoableStep], its undo is registered too. */
    public fun <I, O> step(
        step: Step<I, O>,
        input: I,
    ): O {
        val undo = (step as? UndoableStep<I, O>)?.let { undoable -> { output: O? -> undoable.undo(input, output) } }
        return step(step.name, undo) { step.run(input) }
    }
}

private class DefaultSagaScope(
    private val observer: StepObserver,
) : SagaScope {
    // concurrent so that steps run from several threads cannot lose an undo
    private val undos = ConcurrentLinkedDeque<Pair<String, () -> Unit>>()

    override fun <T> step(
        name: String,
        undo: ((T?) -> Unit)?,
        action: () -> T,
    ): T {
        var result: T? = null
        var outcome: Result<T>? = null
        try {
            observer.observe(name) {
                // registered before the action runs, to also cover a step that fails halfway
                if (undo != null) undos.addLast(name to { undo(result) })
                val attempt = runCatching(action).onSuccess { result = it }
                outcome = attempt
                attempt.getOrThrow()
            }
        } catch (e: Throwable) {
            val failure = outcome?.exceptionOrNull() ?: throw e
            if (e !== failure) {
                failure.addSuppressed(e)
                if (e is InterruptedException) Thread.currentThread().interrupt()
            }
            throw failure
        }
        return checkNotNull(outcome) { "StepObserver did not run step '$name'" }.getOrThrow()
    }

    fun undoAll(
        sagaName: String,
        logger: StructuredLogger,
        failure: Throwable,
        interruptedBefore: Boolean,
    ) {
        var interrupted = interruptedBefore

        fun clearInterrupt() {
            if (Thread.interrupted()) interrupted = true
        }
        try {
            while (true) {
                val (stepName, undo) = undos.pollLast() ?: break
                val started = AtomicBoolean()
                var undoError: Throwable? = null
                val undoOnce = {
                    if (started.compareAndSet(false, true)) {
                        clearInterrupt()
                        try {
                            undo()
                        } catch (e: Throwable) {
                            undoError = e
                            if (e is InterruptedException) interrupted = true
                            if (e !== failure) failure.addSuppressed(e)
                            // logged here so that the line belongs to what the observer opened
                            logger.safely { error(stepName, "Undo failed", e, mapOf("saga" to sagaName)) }
                            throw e
                        }
                    }
                }
                clearInterrupt()
                try {
                    observer.observe("undo $stepName", undoOnce)
                } catch (e: Throwable) {
                    if (e is InterruptedException) interrupted = true
                    if (e !== failure && e !== undoError) failure.addSuppressed(e)
                }
                // runs it if the observer did not; its failure is already handled
                runCatching(undoOnce)
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
    }
}
