package com.juanmaav.platform.logger

import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** Case of the `level` field. Log pipelines usually expect lower case (`level="error"`). */
public enum class LevelCase { LOWER, UPPER }

/**
 * [StructuredLogger] that emits one flat JSON object per line through slf4j, under the
 * [CATEGORY] logger so the consumer can route it to a handler that prints the message as is.
 *
 * Contract: `time` (UTC, millis, `Z`), `level` (lower case by default), `service`, `step`,
 * `message`, `thread` (see [threadLabel]), `instance` unless null, `trace_id`/`span_id` when
 * known, then every attribute at the root.
 * Attributes go through [redactor] first, and so does every entry of a map or a list, by its own key
 * (in a list, that of the attribute), down to 10 levels; deeper ones are masked, and what goes beyond
 * the size of a line is left out. An attribute named like one of those fixed fields, or like a field the log pipeline adds (`log`, `source`, `container_id`, `container_name`,
 * `ecs_*`), or `truncated`, is written as `attr_<key>`, so the line never has duplicate keys. A redactor that
 * throws masks the value; a value whose `toString` throws is written as a placeholder.
 *
 * A line takes at most 15,000 UTF-8 bytes. Beyond that `stack_trace` is shortened, then the
 * longest strings, each ending in `… [truncated]`. If that is not enough, or would leave more than
 * three of those strings with nothing but that marker, the attributes are dropped instead and
 * `"truncated":true` is added.
 *
 * While [traceProvider] has an active trace, its `trace_id` and `span_id` are added to the line;
 * without one, a `traceId` attribute that is a String is promoted to `trace_id`.
 */
public class JsonStructuredLogger(
    private val serviceName: String,
    private val traceProvider: TraceProvider? = null,
    private val redactor: Redactor = DefaultRedactor,
    private val levelCase: LevelCase = LevelCase.LOWER,
    private val clock: Clock = Clock.systemUTC(),
    private val instance: String? = System.getenv("HOSTNAME"),
) : StructuredLogger {
    private val slf4j = LoggerFactory.getLogger(CATEGORY)

    override fun fatal(
        step: String,
        message: String,
        attributes: Map<String, Any?>,
    ) {
        if (!slf4j.isErrorEnabled) return
        slf4j.error(format("fatal", step, message, attributes))
    }

    override fun error(
        step: String,
        message: String,
        error: Throwable?,
        attributes: Map<String, Any?>,
    ) {
        if (!slf4j.isErrorEnabled) return
        val attrs = if (error != null) attributes + errorFields(error) else attributes
        slf4j.error(format("error", step, message, attrs))
    }

    override fun warn(
        step: String,
        message: String,
        attributes: Map<String, Any?>,
    ) {
        if (!slf4j.isWarnEnabled) return
        slf4j.warn(format("warn", step, message, attributes))
    }

    override fun info(
        step: String,
        message: String,
        attributes: Map<String, Any?>,
    ) {
        if (!slf4j.isInfoEnabled) return
        slf4j.info(format("info", step, message, attributes))
    }

    override fun debug(
        step: String,
        message: String,
        attributes: Map<String, Any?>,
    ) {
        if (!slf4j.isDebugEnabled) return
        slf4j.debug(format("debug", step, message, attributes))
    }

    /**
     * Builds a line of the same contract without writing it. Meant for log formatters of a
     * framework, so that records not written through this class keep the same fields, escaping
     * and size cap; applications use the level methods. [level] takes the case of [levelCase]; [threadName]
     * follows the rule of [threadLabel]; [error] adds `error_type`,
     * `error_message` and `stack_trace`, which go through the redactor.
     */
    public fun contractLine(
        level: String,
        step: String,
        message: String,
        loggerName: String,
        threadName: String,
        threadId: Long,
        traceId: String? = null,
        spanId: String? = null,
        error: Throwable? = null,
        time: Instant = clock.instant(),
    ): String {
        val fields = fixedFields(time, level, step, message, threadLabel(threadName, threadId), traceId, spanId)
        fields["logger"] = loggerName
        if (error != null) {
            for ((key, value) in errorFields(error)) fields[key] = scalar(redact(key, value))
        }
        return jsonLine(fields)
    }

    internal fun format(
        level: String,
        step: String,
        message: String,
        attributes: Map<String, Any?>,
    ): String {
        val trace = traceProvider?.currentTrace()
        // without an active trace, a traceId attribute is promoted to trace_id
        val ownTraceId = attributes["traceId"] as? String
        val traceId = if (trace != null) trace.traceId else ownTraceId?.let { redact("traceId", it) }
        val fields = fixedFields(clock.instant(), level, step, message, threadLabel(), traceId, trace?.spanId)

        for ((key, value) in attributes) {
            if (key == "traceId" && (trace != null || ownTraceId != null)) continue
            var name = if (key in RESERVED_KEYS || key.startsWith(RESERVED_PREFIX)) "attr_$key" else key
            while (name in fields) name = "attr_$name"
            fields[name] = scalar(redact(key, value))
        }
        return jsonLine(fields)
    }

    private fun fixedFields(
        time: Instant,
        level: String,
        step: String,
        message: String,
        thread: String,
        traceId: Any?,
        spanId: String?,
    ): LinkedHashMap<String, Any?> {
        val fields = LinkedHashMap<String, Any?>()
        fields["time"] = TIME_FORMAT.format(time)
        fields["level"] = if (levelCase == LevelCase.UPPER) level.uppercase() else level.lowercase()
        fields["service"] = serviceName
        fields["step"] = step
        fields["message"] = message
        fields["thread"] = thread
        if (instance != null) fields["instance"] = instance
        if (traceId != null) fields["trace_id"] = scalar(traceId)?.toString()
        if (spanId != null) fields["span_id"] = spanId
        return fields
    }

    private fun errorFields(error: Throwable): Map<String, Any?> =
        mapOf(
            "error_type" to error::class.simpleName,
            "error_message" to guarded { error.message },
            "stack_trace" to guarded { error.stackTraceToString() },
        )

    private fun redact(
        key: String,
        value: Any?,
    ): Any? =
        try {
            redactor.redact(key, redactInside(key, value, depth = 0, Budget()))
        } catch (e: Throwable) {
            DefaultRedactor.MASK // fail closed
        }

    /**
     * A map or collection is written as its text, where a key could no longer be told: its entries go
     * first. Only what fits in [budget]: a structure that contains itself several times is small in
     * memory and endless written out.
     */
    private fun redactInside(
        key: String,
        value: Any?,
        depth: Int,
        budget: Budget,
    ): Any? {
        if (value !is Map<*, *> && value !is Collection<*>) return value
        if (depth == MAX_NESTING) return DefaultRedactor.MASK

        fun entry(
            entryKey: String,
            inner: Any?,
        ) = budget.cut(redactor.redact(entryKey, redactInside(entryKey, inner, depth + 1, budget)))

        if (value is Map<*, *>) {
            val copy = LinkedHashMap<String, Any?>()
            for ((name, inner) in value) {
                val innerKey = name.toString()
                if (!budget.spend(1 + innerKey.length)) {
                    copy[LEFT_OUT] = LEFT_OUT
                    break
                }
                copy[innerKey] = entry(innerKey, inner)
            }
            return copy
        }
        val copy = ArrayList<Any?>()
        for (inner in value as Collection<*>) {
            if (!budget.spend(1)) {
                copy.add(LEFT_OUT)
                break
            }
            copy.add(entry(key, inner))
        }
        return copy
    }

    /** The characters that the entries of one attribute may still take: more than a line can hold is useless. */
    private class Budget {
        private var left = MAX_LINE_BYTES

        fun spend(characters: Int): Boolean {
            left -= characters
            return left >= 0
        }

        /** After redacting: half of a secret or of an address would not be recognised. */
        fun cut(value: Any?): Any? {
            if (value !is String) return value
            val room = left.coerceAtLeast(0)
            spend(value.length)
            return if (value.length <= room) value else value.take(room) + LEFT_OUT
        }
    }

    /** What gets written for [value]: null, a Boolean, a finite Number or a String. */
    private fun scalar(value: Any?): Any? =
        when (value) {
            null, is String, is Boolean -> value
            is Int, is Long, is Short, is Byte -> value
            // Not every Number is written as JSON does, and NaN/Infinity are no numbers there: those are quoted
            is Number -> guarded { value.toString() }.orEmpty().let { it.toBigDecimalOrNull() ?: it }
            else -> guarded { value.toString() }.orEmpty()
        }

    private inline fun guarded(text: () -> String?): String? =
        try {
            text()
        } catch (e: Throwable) {
            "<unavailable: ${e::class.simpleName}>"
        }

    public companion object {
        /** slf4j category of every line written by this logger. */
        public const val CATEGORY: String = "structured"

        /** Fields of the contract or of the log pipeline; an attribute with one of these names is written as `attr_<key>`. */
        private val RESERVED_KEYS =
            setOf(
                "time",
                "level",
                "service",
                "step",
                "message",
                "thread",
                "instance",
                "trace_id",
                "span_id",
                "log",
                "source",
                "container_id",
                "container_name",
                "truncated",
            )

        private const val RESERVED_PREFIX = "ecs_"

        private const val MAX_NESTING = 10

        private const val LEFT_OUT = "…"

        private val TIME_FORMAT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)
    }
}
