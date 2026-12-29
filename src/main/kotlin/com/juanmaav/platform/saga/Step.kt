package com.juanmaav.platform.saga

/**
 * A step of a [saga] as a class of its own, with its dependencies in the constructor. Run it with
 * [SagaScope.step]. One with something to undo is an [UndoableStep]; for a step of a line or two,
 * the form with a lambda is enough.
 *
 * It keeps nothing between runs: what it needs is its input and what it produces is its output, so
 * the same instance serves several sagas at once.
 */
public interface Step<in I, out O> {
    /** Identifies the step in logs and traces. */
    public val name: String

    /** Does the work. If it throws, the saga undoes the steps before this one. */
    public fun run(input: I): O
}

/** A [Step] that changes something that a failure later in the saga has to revert. */
public interface UndoableStep<in I, O> : Step<I, O> {
    /**
     * Reverts [run], called with the same [input]. [output] is what it returned, or null if it
     * failed: then it is unknown whether it was applied (e.g. a remote call that timed out), so
     * this has to work in both cases.
     */
    public fun undo(
        input: I,
        output: O?,
    )
}
