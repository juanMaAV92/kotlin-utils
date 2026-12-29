package com.juanmaav.platform.logger

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.assertTimeoutPreemptively
import java.math.BigDecimal
import java.nio.CharBuffer
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class JsonStructuredLoggerTest {
    private val clock = Clock.fixed(Instant.parse("2026-10-14T15:04:05.123456Z"), ZoneOffset.UTC)

    private fun parse(line: String): JsonObject = Json.parseToJsonElement(line).jsonObject

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.content

    @Test
    fun `line follows the log contract`() {
        val logger = JsonStructuredLogger("svc", clock = clock)
        val o = parse(logger.format("info", "create_user", "User created", mapOf("user_id" to "u-1", "count" to 3)))

        assertEquals("info", o.str("level"))
        assertEquals("2026-10-14T15:04:05.123Z", o.str("time"))
        assertEquals("svc", o.str("service"))
        assertEquals("create_user", o.str("step"))
        assertEquals("User created", o.str("message"))
        assertEquals("u-1", o.str("user_id"))
        assertEquals(3, o["count"]!!.jsonPrimitive.content.toInt())
        assertTrue(o.values.all { it is JsonPrimitive }, "all fields must be flat: $o")
    }

    @Test
    fun `level can be upper case`() {
        val logger = JsonStructuredLogger("svc", clock = clock, levelCase = LevelCase.UPPER)
        assertEquals("ERROR", parse(logger.format("error", "s", "m", emptyMap())).str("level"))
    }

    @Test
    fun `trace provider puts trace_id and span_id at root`() {
        val logger = JsonStructuredLogger("svc", traceProvider = { TraceInfo("t-1", "s-1") }, clock = clock)
        val o = parse(logger.format("info", "s", "m", mapOf("traceId" to "ignored")))
        assertEquals("t-1", o.str("trace_id"))
        assertEquals("s-1", o.str("span_id"))
        assertEquals(null, o["traceId"])
    }

    @Test
    fun `traceId attribute is promoted when there is no trace provider`() {
        val logger = JsonStructuredLogger("svc", clock = clock)
        val o = parse(logger.format("info", "s", "m", mapOf("traceId" to "trace-1")))
        assertEquals("trace-1", o.str("trace_id"))
    }

    @Test
    fun `sensitive keys are redacted regardless of case`() {
        val logger = JsonStructuredLogger("svc", clock = clock)
        val o =
            parse(
                logger.format(
                    "info",
                    "s",
                    "m",
                    mapOf(
                        "password" to "p",
                        "Authorization" to "Bearer x",
                        "access_token" to "t",
                        "X-Api-Secret" to "s",
                        "session_cookie" to "c",
                        "name" to "Ana",
                    ),
                ),
            )
        listOf("password", "Authorization", "access_token", "X-Api-Secret", "session_cookie").forEach {
            assertEquals("***", o.str(it), "key $it")
        }
        assertEquals("Ana", o.str("name"))
    }

    @Test
    fun `special characters survive a round trip`() {
        val logger = JsonStructuredLogger("svc", clock = clock)
        val message = "Message with \"quotes\", \\ and \n newlines"
        val o = parse(logger.format("info", "s", message, mapOf("tab" to "\t")))
        assertEquals(message, o.str("message"))
        assertEquals("\t", o.str("tab"))
    }

    @Test
    fun `category is fixed`() {
        assertEquals("structured", JsonStructuredLogger.CATEGORY)
    }

    @Test
    fun `attributes with reserved keys are prefixed instead of duplicating fields`() {
        val logger = JsonStructuredLogger("svc", traceProvider = { TraceInfo("t-1", "s-1") }, clock = clock)
        val line =
            logger.format(
                "info",
                "real_step",
                "m",
                mapOf(
                    "level" to "debug",
                    "step" to "fake_step",
                    "trace_id" to "fake-trace",
                    "time" to "yesterday",
                    "service" to "other",
                    "message" to "other message",
                    "span_id" to "fake-span",
                ),
            )
        listOf("time", "level", "service", "step", "message", "trace_id", "span_id").forEach { key ->
            assertEquals(1, Regex("\"$key\":").findAll(line).count(), "key $key must appear once: $line")
        }
        val o = parse(line)
        assertEquals("info", o.str("level"))
        assertEquals("real_step", o.str("step"))
        assertEquals("t-1", o.str("trace_id"))
        assertEquals("debug", o.str("attr_level"))
        assertEquals("fake_step", o.str("attr_step"))
        assertEquals("fake-trace", o.str("attr_trace_id"))
        assertEquals("yesterday", o.str("attr_time"))
    }

    @Test
    fun `reserved attributes still go through the redactor with their own key`() {
        val logger = JsonStructuredLogger("svc", redactor = { key, v -> if (key == "step") "masked" else v }, clock = clock)
        val o = parse(logger.format("info", "s", "m", mapOf("step" to "x")))
        assertEquals("masked", o.str("attr_step"))
        assertEquals("s", o.str("step"))
    }

    @Test
    fun `secrets inside maps and lists are redacted by their own key`() {
        val logger = JsonStructuredLogger("svc", clock = clock)
        val details = mapOf("password" to "p-1", "id" to 7, "calls" to listOf(mapOf("accessToken" to "t-1", "host" to "h")), "none" to null)
        val o = parse(logger.format("info", "s", "m", mapOf("details" to details)))
        assertEquals("{password=***, id=7, calls=[{accessToken=***, host=h}], none=null}", o.str("details"))
    }

    @Test
    fun `a map that contains itself is masked, not followed forever`() {
        val loop = mutableMapOf<String, Any?>("id" to 1)
        loop["again"] = listOf(loop)
        val logger = JsonStructuredLogger("svc", clock = clock)
        assertTrue(DefaultRedactor.MASK in parse(logger.format("info", "s", "m", mapOf("details" to loop))).str("details")!!)
    }

    @Test
    fun `what can be iterated without being a collection is written as its text`() {
        val logger = JsonStructuredLogger("svc", clock = clock)
        val o =
            parse(
                logger.format(
                    "info",
                    "s",
                    "m",
                    mapOf(
                        "file" to
                            java.nio.file.Path
                                .of("a", "b"),
                    ),
                ),
            )
        assertEquals("a/b", o.str("file"))
    }

    @Test
    fun `a map that cannot be read is masked`() {
        val broken =
            object : AbstractMap<String, Any?>() {
                override val entries: Set<Map.Entry<String, Any?>> get() = error("broken")
            }
        val logger = JsonStructuredLogger("svc", clock = clock)
        assertEquals(DefaultRedactor.MASK, parse(logger.format("info", "s", "m", mapOf("details" to broken))).str("details"))
    }

    @Test
    fun `traceId attribute is promoted when the provider has no active trace`() {
        val logger = JsonStructuredLogger("svc", traceProvider = { null }, clock = clock)
        assertEquals("trace-1", parse(logger.format("info", "s", "m", mapOf("traceId" to "trace-1"))).str("trace_id"))
    }

    @Test
    fun `a throwing redactor fails closed to the mask`() {
        val logger = JsonStructuredLogger("svc", redactor = { _, _ -> throw IllegalStateException("redactor") }, clock = clock)
        val o = parse(logger.format("info", "s", "m", mapOf("user_id" to "u-1")))
        assertEquals(DefaultRedactor.MASK, o.str("user_id"))
    }

    @Test
    fun `a value whose toString throws does not break the line`() {
        val bad =
            object {
                override fun toString(): String = throw IllegalStateException("toString")
            }
        val logger = JsonStructuredLogger("svc", clock = clock)
        val o = parse(logger.format("info", "s", "m", mapOf("bad" to bad, "details" to mapOf("k" to bad), "ok" to 1)))
        assertTrue(o.str("bad")!!.isNotEmpty())
        assertTrue(o.str("details")!!.isNotEmpty())
        assertEquals("1", o.str("ok"))
    }

    private fun assertCapped(line: String) {
        val bytes = line.toByteArray().size
        assertTrue(bytes <= 15_000, "line has $bytes bytes")
    }

    private fun assertUniqueKeys(line: String) {
        // Json.parseToJsonElement keeps the last duplicate, so count keys on the raw line
        parse(line).keys.forEach { assertEquals(1, Regex("\"$it\":").findAll(line).count(), "key $it must appear once: $line") }
    }

    private val marker = "… [truncated]"

    @Test
    fun `every line has thread and instance`() {
        val logger = JsonStructuredLogger("svc", clock = clock, instance = "pod-1")
        val o = parse(logger.format("info", "s", "m", emptyMap()))
        assertEquals(threadLabel(), o.str("thread"))
        assertEquals("pod-1", o.str("instance"))
    }

    @Test
    fun `instance is omitted when it is null`() {
        val logger = JsonStructuredLogger("svc", clock = clock, instance = null)
        assertEquals(null, parse(logger.format("info", "s", "m", emptyMap()))["instance"])
    }

    @Test
    fun `an unnamed virtual thread is labelled with its id`() {
        val logger = JsonStructuredLogger("svc", clock = clock, instance = null)
        var line = ""
        val thread = Thread.ofVirtual().start { line = logger.format("info", "s", "m", emptyMap()) }
        thread.join()
        assertEquals("virtual-${thread.threadId()}", parse(line).str("thread"))
        assertEquals("virtual-${thread.threadId()}", threadLabel(thread))
        assertEquals("worker", threadLabel(Thread.ofVirtual().name("worker").unstarted {}))
    }

    @Test
    fun `names used by the log pipeline are prefixed`() {
        val logger = JsonStructuredLogger("svc", clock = clock, instance = "pod-1")
        val names = listOf("thread", "instance", "log", "source", "container_id", "container_name", "ecs_cluster", "truncated")
        val o = parse(logger.format("info", "s", "m", names.associateWith { "x" }))
        names.forEach { assertEquals("x", o.str("attr_$it"), it) }
        assertEquals("pod-1", o.str("instance"))
        assertEquals(null, o["log"])
        assertEquals(null, o["ecs_cluster"])
    }

    @Test
    fun `renaming a reserved attribute never duplicates a key`() {
        val logger = JsonStructuredLogger("svc", clock = clock)
        listOf(listOf("thread", "attr_thread"), listOf("attr_thread", "thread")).forEach { (first, second) ->
            val line = logger.format("info", "s", "m", mapOf(first to 1, second to 2))
            assertUniqueKeys(line)
            assertEquals("1", parse(line).str("attr_thread"))
            assertEquals("2", parse(line).str("attr_attr_thread"))
        }
    }

    @Test
    fun `a huge stack trace is shortened first`() {
        val logger = JsonStructuredLogger("svc", clock = clock)
        val message = "m".repeat(2_000)
        val line = logger.format("error", "s", message, mapOf("stack_trace" to "ñ".repeat(40_000), "user_id" to "u-1"))
        assertCapped(line)
        val o = parse(line)
        assertTrue(o.str("stack_trace")!!.endsWith(marker))
        assertTrue(line.toByteArray().size > 14_990, "keeps as much as fits")
        assertEquals(message, o.str("message"))
        assertEquals("u-1", o.str("user_id"))
        assertEquals(null, o["truncated"])
    }

    @Test
    fun `the longest strings are shortened after the stack trace`() {
        val logger = JsonStructuredLogger("svc", clock = clock)
        val line =
            logger.format(
                "error",
                "s",
                "ñ".repeat(40_000),
                mapOf("stack_trace" to "t".repeat(40_000), "body" to "b".repeat(30_000), "user_id" to "u-1"),
            )
        assertCapped(line)
        val o = parse(line)
        assertEquals(marker, o.str("stack_trace"))
        assertTrue(o.str("message")!!.endsWith(marker))
        assertTrue(o.str("body")!!.endsWith(marker))
        assertEquals("u-1", o.str("user_id"))
        assertEquals(null, o["truncated"])
    }

    @Test
    fun `escapes and surrogate pairs are never cut`() {
        val logger = JsonStructuredLogger("svc", clock = clock)
        listOf("\uD83D\uDE00", "\n", "\"", "\\", "\u0001", "€").forEach { unit ->
            repeat(8) { pad ->
                val message = "a".repeat(pad) + unit.repeat(20_000)
                val line = logger.format("info", "s", message, emptyMap())
                assertCapped(line)
                val kept = parse(line).str("message")!!.removeSuffix(marker)
                assertTrue(message.startsWith(kept), "prefix of the original for $unit pad $pad")
                assertEquals(0, (kept.length - pad) % unit.length, "whole units for $unit pad $pad")
                assertTrue(line.toByteArray().size > 14_990, "keeps as much as fits for $unit pad $pad")
            }
        }
    }

    @Test
    fun `attributes are dropped when shortening is not enough`() {
        val logger = JsonStructuredLogger("svc", traceProvider = { TraceInfo("t-1", "s-1") }, clock = clock, instance = "pod-1")
        val many = (1..2_000).associate { "key_$it" to it }
        listOf<Map<String, Any?>>(
            many + ("truncated" to "mine"),
            mapOf("k".repeat(20_000) to 1),
            mapOf("big" to java.math.BigDecimal("0." + "9".repeat(20_000))),
        ).forEach { attributes ->
            val line = logger.format("info", "create_user", "User created", attributes)
            assertCapped(line)
            assertUniqueKeys(line)
            val o = parse(line)
            assertEquals(
                setOf("time", "level", "service", "step", "message", "thread", "instance", "trace_id", "span_id", "truncated"),
                o.keys,
            )
            assertEquals("User created", o.str("message"), "kept whole once the attributes are gone")
            assertEquals("true", o.str("truncated"))
        }
    }

    @Test
    fun `oversized fixed fields are shortened, never dropped`() {
        val logger = JsonStructuredLogger("svc", clock = clock, instance = "pod-1")
        val line = logger.format("info", "s".repeat(20_000), "m", mapOf("traceId" to "t".repeat(20_000)))
        assertCapped(line)
        val o = parse(line)
        assertTrue(o.str("step")!!.endsWith(marker))
        assertTrue(o.str("trace_id")!!.endsWith(marker))
        assertEquals("pod-1", o.str("instance"))
    }

    @Test
    fun `contract line for a framework record`() {
        val logger = JsonStructuredLogger("svc", clock = clock, instance = "pod-1")
        val line =
            logger.contractLine(
                level = "warn",
                step = "framework",
                message = "pool exhausted",
                loggerName = "io.agroal",
                threadName = "",
                threadId = 42,
                traceId = "t-1",
                spanId = "s-1",
                error = IllegalStateException("no connection"),
                time = Instant.parse("2026-01-02T03:04:05Z"),
            )
        val o = parse(line)
        assertEquals(
            listOf(
                "time",
                "level",
                "service",
                "step",
                "message",
                "thread",
                "instance",
                "trace_id",
                "span_id",
                "logger",
                "error_type",
                "error_message",
                "stack_trace",
            ),
            o.keys.toList(),
        )
        assertEquals("2026-01-02T03:04:05.000Z", o.str("time"))
        assertEquals("virtual-42", o.str("thread"))
        assertEquals("io.agroal", o.str("logger"))
        assertEquals("IllegalStateException", o.str("error_type"))
        assertEquals("no connection", o.str("error_message"))
        assertTrue(o.str("stack_trace")!!.contains("no connection"))
    }

    @Test
    fun `contract line omits what is unknown and applies level case`() {
        val logger = JsonStructuredLogger("svc", levelCase = LevelCase.UPPER, clock = clock, instance = null)
        val o = parse(logger.contractLine("info", "framework", "m", "x", "main", 1))
        assertEquals(listOf("time", "level", "service", "step", "message", "thread", "logger"), o.keys.toList())
        assertEquals("INFO", o.str("level"))
        assertEquals("main", o.str("thread"))
        assertEquals("2026-10-14T15:04:05.123Z", o.str("time"))
    }

    @Test
    fun `contract line is capped and redacted`() {
        val logger = JsonStructuredLogger("svc", redactor = { key, v -> if (key == "error_message") "masked" else v }, clock = clock)
        val error = IllegalStateException("ñ".repeat(40_000))
        val masked = parse(logger.contractLine("error", "framework", "m", "x", "main", 1, error = error))
        assertEquals("masked", masked.str("error_message"))

        val line = JsonStructuredLogger("svc", clock = clock).contractLine("error", "framework", "m", "x", "main", 1, error = error)
        assertCapped(line)
        val o = parse(line)
        assertTrue(o.str("stack_trace")!!.endsWith(marker))
        assertTrue(o.str("error_message")!!.endsWith(marker))
        assertEquals("m", o.str("message"))
    }

    @Test
    fun `a huge level is shortened too`() {
        val logger = JsonStructuredLogger("svc", clock = clock)
        val line = logger.contractLine("x".repeat(20_000), "framework", "m", "x", "main", 1)
        assertCapped(line)
        assertTrue(parse(line).str("level")!!.endsWith(marker))
        assertEquals("2026-10-14T15:04:05.123Z", parse(line).str("time"))
    }

    @Test
    fun `contract line lowers the level by default`() {
        val logger = JsonStructuredLogger("svc", clock = clock)
        assertEquals("warn", parse(logger.contractLine("WARN", "framework", "m", "x", "main", 1)).str("level"))
    }

    @Test
    fun `a blank thread name is labelled with the thread id`() {
        val thread = Thread.ofVirtual().name(" ").unstarted {}
        assertEquals("virtual-${thread.threadId()}", threadLabel(thread))
        val logger = JsonStructuredLogger("svc", clock = clock)
        assertEquals("virtual-7", parse(logger.contractLine("info", "framework", "m", "x", " ", 7)).str("thread"))
    }

    @Test
    fun `attributes are dropped rather than wiping many of them`() {
        val logger = JsonStructuredLogger("svc", clock = clock)
        val attributes = (1..100).associate { "key_$it" to "v".repeat(300) }
        val line = logger.format("info", "s", "User created", attributes)
        assertCapped(line)
        val o = parse(line)
        assertEquals("true", o.str("truncated"))
        assertEquals("User created", o.str("message"))
        assertTrue(o.keys.none { it.startsWith("key_") })
    }

    @Test
    fun `what is left after dropping attributes is still shortened`() {
        val logger = JsonStructuredLogger("svc", clock = clock)
        val attributes = (1..2_000).associate { "key_$it" to it } + ("stack_trace" to "t".repeat(20_000))
        val line = logger.format("error", "s", "ñ".repeat(40_000), attributes)
        assertCapped(line)
        val o = parse(line)
        assertEquals("true", o.str("truncated"))
        assertEquals(marker, o.str("stack_trace"))
        assertTrue(o.str("message")!!.endsWith(marker))
        assertTrue(line.toByteArray().size > 14_990, "keeps as much as fits")
    }

    @Test
    fun `a line of 15000 bytes is untouched and one byte more is shortened`() {
        val logger = JsonStructuredLogger("svc", clock = clock)
        val overhead = logger.format("info", "s", "", emptyMap()).toByteArray().size

        val fits = "a".repeat(15_000 - overhead)
        val exact = logger.format("info", "s", fits, emptyMap())
        assertEquals(15_000, exact.toByteArray().size)
        assertEquals(fits, parse(exact).str("message"))

        val over = logger.format("info", "s", fits + "a", emptyMap())
        assertEquals(15_000, over.toByteArray().size)
        assertTrue(parse(over).str("message")!!.endsWith(marker))
    }

    @Test
    fun `a long line under the cap is left untouched`() {
        val logger = JsonStructuredLogger("svc", clock = clock)
        val message = "ñ".repeat(6_000)
        assertEquals(message, parse(logger.format("info", "s", message, emptyMap())).str("message"))
    }

    @Test
    fun `unpaired surrogates stay within the cap and keep the line valid`() {
        val logger = JsonStructuredLogger("svc", clock = clock)
        listOf("\uD800", "\uDC00").forEach { unit ->
            val line = logger.format("info", "s", unit.repeat(20_000), emptyMap())
            assertCapped(line)
            val kept = parse(line).str("message")!!.removeSuffix(marker)
            // Half a pair cannot be encoded.
            assertTrue(kept.isNotEmpty() && kept.all { it == '\uFFFD' })
            StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(line))
        }
    }

    @Test
    fun `a small value that is endless once written neither exhausts the memory nor leaks`() {
        val logger = JsonStructuredLogger("svc", clock = clock)
        val loop = ArrayList<Any?>()
        repeat(8) { loop.add(loop) }
        val long = "x".repeat(1_000_000)
        val repeated = mapOf("password" to "p-1", "texts" to List(100_000) { long }, "last" to 1)

        assertTimeoutPreemptively(Duration.ofSeconds(5)) {
            val line = logger.format("info", "s", "m", mapOf("loop" to loop, "repeated" to repeated, "id" to 7))
            assertCapped(line)
            val o = parse(line)
            assertEquals("7", o.str("id"))
            assertTrue(o.str("repeated")!!.startsWith("{password=***, texts=[xxx"), o.str("repeated"))
        }
    }

    @Test
    fun `an entry is redacted whole before it is cut`() {
        val masking = Redactor { _, value -> if (value is String) value.replace("ana@x.com", "***") else value }
        val logger = JsonStructuredLogger("svc", redactor = masking, clock = clock)
        for (padding in 14_980..15_000) {
            val line = logger.format("info", "s", "m", mapOf("texts" to listOf("x".repeat(padding) + "ana@x.com")))
            assertTrue("ana" !in line, "padding $padding")
        }
    }

    @Test
    fun `only a text is promoted to trace_id, and through the redactor`() {
        val logger = JsonStructuredLogger("svc", clock = clock)
        val o = parse(logger.format("info", "s", "m", mapOf("traceId" to mapOf("token" to "t-1"))))
        assertEquals(null, o["trace_id"])
        assertEquals("{token=***}", o.str("traceId"))

        val hiding = JsonStructuredLogger("svc", redactor = { _, _ -> "hidden" }, clock = clock)
        assertEquals("hidden", parse(hiding.format("info", "s", "m", mapOf("traceId" to "t-1"))).str("trace_id"))

        val numbering = JsonStructuredLogger("svc", redactor = { _, _ -> 42 }, clock = clock)
        assertTrue("\"trace_id\":\"42\"" in numbering.format("info", "s", "m", mapOf("traceId" to "t-1")), "always a text")
    }

    @Test
    fun `an Error of the redactor or of a toString does not cost the line`() {
        val logger = JsonStructuredLogger("svc", redactor = { _, _ -> throw AssertionError("redactor") }, clock = clock)
        val line = logger.contractLine("info", "s", "m", "org.x", "main", 1, error = IllegalStateException("secret"))
        assertEquals(DefaultRedactor.MASK, parse(line).str("error_message"))

        val bad =
            object {
                override fun toString(): String = throw NotImplementedError()
            }
        val o = parse(JsonStructuredLogger("svc", clock = clock).format("info", "s", "m", mapOf("bad" to bad)))
        assertEquals("<unavailable: NotImplementedError>", o.str("bad"))
    }

    @Test
    fun `a number that is not written as JSON does is quoted`() {
        class Written(
            private val text: String,
        ) : Number() {
            override fun toByte() = 1.toByte()

            override fun toDouble() = 1.25

            override fun toFloat() = 1.25f

            override fun toInt() = 1

            override fun toLong() = 1L

            override fun toShort() = 1.toShort()

            override fun toString() = text
        }
        val logger = JsonStructuredLogger("svc", clock = clock)
        val line =
            logger.format(
                "info",
                "s",
                "m",
                mapOf(
                    "comma" to Written("1,25"),
                    "dot" to Written(".5"),
                    "nan" to Double.NaN,
                    "double" to 1.5,
                    "big" to BigDecimal("1E+3"),
                ),
            )
        listOf("\"comma\":\"1,25\"", "\"dot\":0.5", "\"nan\":\"NaN\"", "\"double\":1.5", "\"big\":1E+3").forEach {
            assertTrue(it in line, "$it in $line")
        }
    }

    @Test
    fun `api keys and credentials are sensitive too`() {
        listOf("api_key", "apiKey", "X-Api-Key", "client_credential").forEach {
            assertEquals(DefaultRedactor.MASK, DefaultRedactor.redact(it, "v"), it)
        }
        assertEquals("v", DefaultRedactor.redact("key", "v"))
    }
}
