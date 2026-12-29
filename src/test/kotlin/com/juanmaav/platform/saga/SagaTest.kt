package com.juanmaav.platform.saga

import com.juanmaav.platform.exception.ErrorKind
import com.juanmaav.platform.exception.PlatformException
import com.juanmaav.platform.logger.StructuredLogger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SagaTest {
    private class SilentLogger : StructuredLogger {
        override fun fatal(
            step: String,
            message: String,
            attributes: Map<String, Any?>,
        ) {}

        override fun error(
            step: String,
            message: String,
            error: Throwable?,
            attributes: Map<String, Any?>,
        ) {}

        override fun warn(
            step: String,
            message: String,
            attributes: Map<String, Any?>,
        ) {}

        override fun info(
            step: String,
            message: String,
            attributes: Map<String, Any?>,
        ) {}

        override fun debug(
            step: String,
            message: String,
            attributes: Map<String, Any?>,
        ) {}
    }

    private class ThrowingLogger(
        private val fail: () -> Nothing = { error("logger down") },
    ) : StructuredLogger {
        override fun fatal(
            step: String,
            message: String,
            attributes: Map<String, Any?>,
        ): Unit = fail()

        override fun error(
            step: String,
            message: String,
            error: Throwable?,
            attributes: Map<String, Any?>,
        ): Unit = fail()

        override fun warn(
            step: String,
            message: String,
            attributes: Map<String, Any?>,
        ): Unit = fail()

        override fun info(
            step: String,
            message: String,
            attributes: Map<String, Any?>,
        ): Unit = fail()

        override fun debug(
            step: String,
            message: String,
            attributes: Map<String, Any?>,
        ): Unit = fail()
    }

    private val logger = SilentLogger()
    private val undone = mutableListOf<String>()

    @Test
    fun `returns the block result and never undoes on success`() {
        val result =
            saga("order", logger) {
                val a = step("a", undo = { undone += "a:$it" }) { "o" }
                val b = step("b", undo = { undone += "b:$it" }) { "k" }
                a + b
            }

        assertEquals("ok", result)
        assertTrue(undone.isEmpty())
    }

    @Test
    fun `undoes completed steps in reverse order`() {
        assertFailsWith<IllegalStateException> {
            saga("order", logger) {
                step("a", undo = { undone += "a:$it" }) { 1 }
                step("b", undo = { undone += "b:$it" }) { 2 }
                step<Int>("c", undo = { undone += "c:$it" }) { error("c failed") }
            }
        }

        assertEquals(listOf("c:null", "b:2", "a:1"), undone)
    }

    @Test
    fun `the failing step is undone with null`() {
        val original = IllegalStateException("boom")
        val received = mutableListOf<String?>()

        val thrown =
            assertFailsWith<IllegalStateException> {
                saga("order", logger) {
                    step<String>("a", undo = { received += it }) { throw original }
                }
            }

        assertEquals(listOf<String?>(null), received)
        assertSame(original, thrown)
    }

    @Test
    fun `a failure between steps also undoes`() {
        assertFailsWith<IllegalStateException> {
            saga("order", logger) {
                step("a", undo = { undone += "a:$it" }) { 1 }
                error("between steps")
            }
        }

        assertEquals(listOf("a:1"), undone)
    }

    @Test
    fun `a failing undo is suppressed and the rest still run`() {
        val undoError = IllegalStateException("undo failed")

        val thrown =
            assertFailsWith<IllegalArgumentException> {
                saga("order", logger) {
                    step("a", undo = { undone += "a:$it" }) { 1 }
                    step("b", undo = { throw undoError }) { 2 }
                    throw IllegalArgumentException("original")
                }
            }

        assertEquals(listOf<Throwable>(undoError), thrown.suppressed.toList())
        assertEquals(listOf("a:1"), undone)
    }

    @Test
    fun `a throwing logger never replaces the original error`() {
        val original = IllegalArgumentException("original")

        val thrown =
            assertFailsWith<IllegalArgumentException> {
                saga("order", ThrowingLogger()) {
                    step("a", undo = { undone += "a:$it" }) { 1 }
                    step("b", undo = { error("undo failed") }) { 2 }
                    throw original
                }
            }

        assertSame(original, thrown)
        assertEquals(listOf("a:1"), undone)
    }

    @Test
    fun `undo runs with the interrupt flag cleared and restores it`() {
        val seenInUndo = mutableListOf<Boolean>()
        try {
            assertFailsWith<IllegalStateException> {
                saga("order", logger) {
                    step("a", undo = { seenInUndo += Thread.currentThread().isInterrupted }) { 1 }
                    step("b", undo = { seenInUndo += Thread.currentThread().isInterrupted }) {
                        Thread.currentThread().interrupt()
                    }
                    error("boom")
                }
            }

            assertEquals(listOf(false, false), seenInUndo)
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted() // never leak the flag into other tests
        }
        assertFalse(Thread.currentThread().isInterrupted)
    }

    @Test
    fun `observer wraps each step and sees its failure`() {
        val events = mutableListOf<String>()
        val observer =
            StepObserver { name, block ->
                events += "start:$name"
                try {
                    block()
                    events += "end:$name"
                } catch (e: IllegalStateException) {
                    events += "fail:$name:${e.message}"
                    throw e
                }
            }

        assertFailsWith<IllegalStateException> {
            saga("order", logger, observer) {
                step("a", undo = { events += "undo:a" }) { events += "run:a" }
                step<Unit>("b") { error("boom") }
            }
        }

        assertEquals(
            listOf("start:a", "run:a", "end:a", "start:b", "fail:b:boom", "start:undo a", "undo:a", "end:undo a"),
            events,
        )
    }

    @Test
    fun `an observer that swallows a step failure does not hide it`() {
        val original = IllegalStateException("boom")
        val observer =
            StepObserver { _, block ->
                runCatching(block)
            }

        val thrown =
            assertFailsWith<IllegalStateException> {
                saga("order", logger, observer) {
                    step<Int>("a", undo = { undone += "a:$it" }) { throw original }
                }
            }

        assertSame(original, thrown)
        assertEquals(listOf("a:null"), undone)
    }

    @Test
    fun `an observer that skips the step fails the saga without undoing it`() {
        val observer = StepObserver { _, _ -> }

        val thrown =
            assertFailsWith<IllegalStateException> {
                saga("order", logger, observer) {
                    step("a", undo = { undone += "a:$it" }) { 1 }
                }
            }

        assertEquals("StepObserver did not run step 'a'", thrown.message)
        assertTrue(undone.isEmpty())
    }

    @Test
    fun `a logger throwing an Error never skips an undo nor replaces the original error`() {
        val original = IllegalArgumentException("original")

        val thrown =
            assertFailsWith<IllegalArgumentException> {
                saga("order", ThrowingLogger { throw AssertionError("logger down") }) {
                    step("a", undo = { undone += "a:$it" }) { 1 }
                    step("b", undo = { error("undo failed") }) { 2 }
                    throw original
                }
            }

        assertSame(original, thrown)
        assertEquals(listOf("a:1"), undone)
    }

    @Test
    fun `a failure that is not an Exception also undoes`() {
        val original = AssertionError("not an Exception")

        val thrown =
            assertFailsWith<AssertionError> {
                saga("order", logger) {
                    step("a", undo = { undone += "a:$it" }) { 1 }
                    throw original
                }
            }

        assertSame(original, thrown)
        assertEquals(listOf("a:1"), undone)
    }

    @Test
    fun `an interrupted undo restores the flag and the rest still run`() {
        val interruption = InterruptedException("undo interrupted")
        try {
            val thrown =
                assertFailsWith<IllegalStateException> {
                    saga("order", logger) {
                        step("a", undo = { undone += "a:$it" }) { 1 }
                        step("b", undo = { throw interruption }) { 2 }
                        error("boom")
                    }
                }

            assertEquals(listOf<Throwable>(interruption), thrown.suppressed.toList())
            assertEquals(listOf("a:1"), undone)
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted() // never leak the flag into other tests
        }
    }

    private data class Entry(
        val level: String,
        val message: String,
        val error: Throwable?,
        val attributes: Map<String, Any?>,
    )

    private fun recordingLogger(entries: MutableList<Entry>): StructuredLogger =
        object : StructuredLogger by logger {
            override fun error(
                step: String,
                message: String,
                error: Throwable?,
                attributes: Map<String, Any?>,
            ) {
                entries += Entry("error", message, error, attributes)
            }

            override fun warn(
                step: String,
                message: String,
                attributes: Map<String, Any?>,
            ) {
                entries += Entry("warn", message, null, attributes)
            }
        }

    private fun platformFailure(kind: ErrorKind) =
        PlatformException(code = "ORDER_REJECTED", messages = listOf("rejected"), kind = kind, details = mapOf("order" to "o-1"))

    private val codeAndDetails = mapOf<String, Any?>("error_code" to "ORDER_REJECTED", "error_details" to mapOf("order" to "o-1"))

    @Test
    fun `a business failure is a warning without the throwable`() {
        listOf(
            ErrorKind.VALIDATION,
            ErrorKind.UNAUTHORIZED,
            ErrorKind.FORBIDDEN,
            ErrorKind.NOT_FOUND,
            ErrorKind.CONFLICT,
        ).forEach { kind ->
            val entries = mutableListOf<Entry>()

            assertFailsWith<PlatformException> { saga("order", recordingLogger(entries)) { throw platformFailure(kind) } }

            assertEquals(listOf(Entry("warn", "Saga failed, undoing steps", null, codeAndDetails)), entries, kind.name)
        }
    }

    @Test
    fun `a technical failure is an error with the throwable`() {
        listOf(ErrorKind.TIMEOUT, ErrorKind.UNAVAILABLE, ErrorKind.INTERNAL).forEach { kind ->
            val entries = mutableListOf<Entry>()
            val failure = platformFailure(kind)

            assertFailsWith<PlatformException> { saga("order", recordingLogger(entries)) { throw failure } }

            assertEquals(listOf(Entry("error", "Saga failed, undoing steps", failure, codeAndDetails)), entries, kind.name)
        }
        val entries = mutableListOf<Entry>()
        val failure = IllegalStateException("boom")

        assertFailsWith<IllegalStateException> { saga("order", recordingLogger(entries)) { throw failure } }

        assertEquals(listOf(Entry("error", "Saga failed, undoing steps", failure, emptyMap())), entries)
    }

    @Test
    fun `a failed undo is an error even after a business failure`() {
        val entries = mutableListOf<Entry>()
        val undoError = IllegalStateException("undo failed")

        assertFailsWith<PlatformException> {
            saga("order", recordingLogger(entries)) {
                step("a", undo = { throw undoError }) { 1 }
                throw platformFailure(ErrorKind.CONFLICT)
            }
        }

        assertEquals(Entry("error", "Undo failed", undoError, mapOf("saga" to "order")), entries.last())
    }

    /** Runs a saga whose two steps have undos and whose block fails, under [observer]. */
    private fun failTwoSteps(
        observer: StepObserver,
        original: Throwable,
        undoB: () -> Unit = {},
        logger: StructuredLogger = this.logger,
    ): Throwable =
        assertFailsWith<Throwable> {
            saga("order", logger, observer) {
                step("a", undo = { undone += "a" }) { }
                step("b", undo = {
                    undone += "b"
                    undoB()
                }) { }
                throw original
            }
        }

    private fun onUndo(wrap: (block: () -> Unit) -> Unit) =
        StepObserver { name, block -> if (name.startsWith("undo ")) wrap(block) else block() }

    @Test
    fun `the observer sees an undo fail and the failure is logged inside it`() {
        val original = IllegalArgumentException("original")
        val undoError = IllegalStateException("undo failed")
        val events = mutableListOf<String>()
        val recording =
            object : StructuredLogger by logger {
                override fun error(
                    step: String,
                    message: String,
                    error: Throwable?,
                    attributes: Map<String, Any?>,
                ) {
                    events += "log:$message:$step"
                }
            }
        val observer =
            onUndo { block ->
                events += "start"
                try {
                    block()
                } catch (e: IllegalStateException) {
                    events += "seen:${e.message}"
                    throw e
                } finally {
                    events += "end"
                }
            }

        val thrown = failTwoSteps(observer, original, undoB = { throw undoError }, logger = recording)

        assertSame(original, thrown)
        assertEquals(listOf<Throwable>(undoError), thrown.suppressed.toList())
        assertEquals(listOf("b", "a"), undone)
        assertEquals(
            listOf("log:Saga failed, undoing steps:order", "start", "log:Undo failed:b", "seen:undo failed", "end", "start", "end"),
            events,
        )
    }

    @Test
    fun `an observer that swallows an undo failure does not hide it`() {
        val original = IllegalArgumentException("original")
        val undoError = IllegalStateException("undo failed")

        val thrown = failTwoSteps(onUndo { runCatching(it) }, original, undoB = { throw undoError })

        assertSame(original, thrown)
        assertEquals(listOf<Throwable>(undoError), thrown.suppressed.toList())
        assertEquals(listOf("b", "a"), undone)
    }

    @Test
    fun `an observer that skips the block does not skip the undo`() {
        val original = IllegalArgumentException("original")
        val undoError = IllegalStateException("undo failed")

        val thrown = failTwoSteps(onUndo { }, original, undoB = { throw undoError })

        assertSame(original, thrown)
        assertEquals(listOf<Throwable>(undoError), thrown.suppressed.toList())
        assertEquals(listOf("b", "a"), undone)
    }

    @Test
    fun `an observer failing around an undo neither skips it, repeats it nor replaces the error`() {
        val failingObservers =
            listOf<(() -> Unit) -> Unit>(
                { error("before") },
                { block ->
                    block()
                    error("after")
                },
                { throw AssertionError("an Error") },
            )
        failingObservers.forEach { wrap ->
            undone.clear()
            val original = IllegalArgumentException("original")

            val thrown = failTwoSteps(onUndo(wrap), original)

            assertSame(original, thrown)
            assertEquals(listOf("b", "a"), undone)
            assertEquals(2, thrown.suppressed.size, "the observer failures are kept")
        }
    }

    @Test
    fun `an undo never runs twice`() {
        val original = IllegalArgumentException("original")
        val kept = mutableListOf<() -> Unit>()

        val thrown =
            failTwoSteps(
                onUndo { block ->
                    kept += block
                    block()
                    block()
                },
                original,
            )
        kept.forEach { it() }

        assertSame(original, thrown)
        assertEquals(listOf("b", "a"), undone)
    }

    @Test
    fun `an undo runs with the interrupt flag cleared even if the observer sets it`() {
        val seen = mutableListOf<Boolean>()
        val observer =
            onUndo { block ->
                Thread.currentThread().interrupt()
                block()
            }
        try {
            failTwoSteps(observer, IllegalArgumentException("original"), undoB = { seen += Thread.currentThread().isInterrupted })

            assertEquals(listOf(false), seen)
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted() // never leak the flag into other tests
        }
    }

    @Test
    fun `an observer that fails after a step failed does not replace that failure`() {
        val failure = IllegalStateException("remote call")
        val observerFailure = IllegalArgumentException("metrics")
        val observer =
            StepObserver { name, block ->
                try {
                    block()
                } finally {
                    if (name == "a") throw observerFailure
                }
            }

        val thrown =
            assertFailsWith<IllegalStateException> {
                saga("order", logger, observer) { step("a", undo = { undone += "a:$it" }) { throw failure } }
            }

        assertSame(failure, thrown)
        assertEquals(listOf<Throwable>(observerFailure), thrown.suppressed.toList())
        assertEquals(listOf("a:null"), undone)
    }

    @Test
    fun `a flag set before the failure survives a logger that consumes it`() {
        val consuming = ThrowingLogger { Thread.sleep(1).let { error("not interrupted") } }
        try {
            assertFailsWith<IllegalStateException> {
                saga("order", consuming) {
                    step("a", undo = { undone += "a:${Thread.currentThread().isInterrupted}" }) { 1 }
                    Thread.currentThread().interrupt()
                    error("boom")
                }
            }
            assertEquals(listOf("a:false"), undone)
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `an observer interrupted around an undo restores the flag and the rest still run`() {
        val interruption = InterruptedException("observer")
        val observer =
            StepObserver { name, block ->
                block()
                if (name == "undo b") throw interruption
            }
        try {
            val thrown =
                assertFailsWith<IllegalStateException> {
                    saga("order", logger, observer) {
                        step("a", undo = { undone += "a:$it" }) { 1 }
                        step("b", undo = { undone += "b:$it" }) { 2 }
                        error("boom")
                    }
                }
            assertEquals(listOf<Throwable>(interruption), thrown.suppressed.toList())
            assertEquals(listOf("b:2", "a:1"), undone)
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
    }
}
