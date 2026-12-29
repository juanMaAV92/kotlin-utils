package com.juanmaav.platform.saga

import com.juanmaav.platform.concurrent.Parallel
import com.juanmaav.platform.logger.JsonStructuredLogger
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

class StepTest {
    private val logger = JsonStructuredLogger("test")
    private val observed = mutableListOf<String>()
    private val observer =
        StepObserver { name, block ->
            observed += name
            block()
        }
    private val undone = mutableListOf<String>()

    private class Length : Step<String, Int> {
        override val name = "length"

        override fun run(input: String) = input.length
    }

    private inner class Reserve(
        override val name: String = "reserve",
        private val action: (Int) -> String = { "reservation-$it" },
    ) : UndoableStep<Int, String> {
        override fun run(input: Int) = action(input)

        override fun undo(
            input: Int,
            output: String?,
        ) {
            synchronized(undone) { undone += "$name $input $output" }
        }
    }

    @Test
    fun `the output of a step is the input of the next one, in the order they are written`() {
        val result =
            saga("order", logger, observer) {
                val length = step(Length(), "abc")
                step(Reserve(), length)
            }

        assertEquals("reservation-3", result)
        assertEquals(listOf("length", "reserve"), observed)
        assertEquals(emptyList(), undone)
    }

    @Test
    fun `a failure undoes with input and output, and a step without undo leaves no trace of one`() {
        val failure = IllegalStateException("boom")

        val thrown =
            assertFailsWith<IllegalStateException> {
                saga("order", logger, observer) {
                    step(Reserve("first"), 1)
                    step(Length(), "abc")
                    step(Reserve("second"), 2)
                    throw failure
                }
            }

        assertSame(failure, thrown)
        assertEquals(listOf("second 2 reservation-2", "first 1 reservation-1"), undone)
        assertEquals(listOf("first", "length", "second", "undo second", "undo first"), observed)
    }

    @Test
    fun `the step that fails is undone too, without an output`() {
        assertFailsWith<IllegalStateException> {
            saga("order", logger) { step(Reserve(action = { error("no answer") }), 5) }
        }

        assertEquals(listOf("reserve 5 null"), undone)
    }

    @Test
    fun `steps in parallel are undone when one of them fails`() {
        val reserved = CountDownLatch(1)
        val hotel = Reserve("hotel", action = { "hotel-$it".also { reserved.countDown() } })
        val flight =
            Reserve(
                "flight",
                action = {
                    assertTrue(reserved.await(10, TimeUnit.SECONDS))
                    error("no seats")
                },
            )

        val thrown =
            assertFailsWith<IllegalStateException> {
                saga("trip", logger) { Parallel().both({ step(hotel, 1) }, { step(flight, 2) }) }
            }

        assertEquals("no seats", thrown.message)
        assertEquals(2, undone.size)
        assertTrue("flight 2 null" in undone)
        // Interrupted or finished: either way it is undone.
        assertTrue(undone.any { it.startsWith("hotel 1 ") })
    }

    @Test
    fun `steps as classes and with a lambda mix in the same saga`() {
        assertFailsWith<IllegalStateException> {
            saga("order", logger) {
                step(Reserve(), 1)
                step("inline", undo = { output: Int? -> undone += "inline $output" }) { 7 }
                error("boom")
            }
        }

        assertEquals(listOf("inline 7", "reserve 1 reservation-1"), undone)
    }
}
