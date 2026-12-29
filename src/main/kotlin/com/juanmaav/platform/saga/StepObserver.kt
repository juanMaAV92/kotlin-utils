package com.juanmaav.platform.saga

/**
 * Hook around each [SagaScope.step] and each undo, e.g. to open a tracing span or measure
 * duration. An undo is observed as `undo <step name>`, and the "Undo failed" line is logged
 * inside its `block`.
 *
 * Implementations must call `block` exactly once, on the same thread, and let its failure
 * propagate. A swallowed failure is rethrown anyway, and skipping `block` fails the step.
 * If the observer itself fails after the action succeeded, the step fails and is undone,
 * with its undo receiving the action's result.
 *
 * Around an undo nothing the observer does changes the outcome: if it does not run `block`, the
 * undo runs without it, and it never runs twice. A failure of the observer itself is attached to
 * the saga's failure as `suppressed`.
 */
public fun interface StepObserver {
    public fun observe(
        name: String,
        block: () -> Unit,
    )

    public companion object {
        public val NONE: StepObserver = StepObserver { _, block -> block() }
    }
}
