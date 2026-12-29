package com.juanmaav.platform.logger

/*
 * Serialization of one log line, capped at MAX_LINE_BYTES so that no log pipeline splits it.
 * Values are already scalars: String, Boolean, finite Number or null.
 */

internal const val MAX_LINE_BYTES = 15_000
private const val MAX_UTF8_BYTES_PER_CHAR = 3
private const val REPLACEMENT = '\uFFFD'
private const val TRUNCATION_MARKER = "… [truncated]"
private val MARKER_BYTES = TRUNCATION_MARKER.toByteArray().size

/** Beyond this many values reduced to the bare marker, the line says more without its attributes. */
private const val MAX_WIPED_VALUES = 3

/** What is left of a line when shortening is not enough. */
private val KEPT_WHEN_DROPPING =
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
        "logger",
        "error_type",
        "error_message",
        "stack_trace",
    )

/** Writes [fields] as a flat JSON object of at most MAX_LINE_BYTES UTF-8 bytes. */
internal fun jsonLine(fields: Map<String, Any?>): String {
    val line = render(fields)
    val excess = excessBytes(line)
    if (excess <= 0) return line

    val shortened = LinkedHashMap(fields)
    if (shorten(shortened, excess, maxWiped = MAX_WIPED_VALUES)) return render(shortened)

    // Numbers become strings here so that every remaining value can be shortened
    val kept = LinkedHashMap<String, Any?>()
    for ((key, value) in fields) {
        if (key in KEPT_WHEN_DROPPING) kept[key] = if (value is Number) value.toString() else value
    }
    kept["truncated"] = true
    val keptExcess = excessBytes(render(kept))
    if (keptExcess > 0) shorten(kept, keptExcess)
    return render(kept)
}

private fun render(fields: Map<String, Any?>): String {
    val sb = StringBuilder(256).append('{')
    for ((key, value) in fields) {
        if (sb.length > 1) sb.append(',')
        sb.append('"').appendEscaped(key).append("\":")
        if (value is String) sb.append('"').appendEscaped(value).append('"') else sb.append(value)
    }
    return sb.append('}').toString()
}

private fun StringBuilder.appendEscaped(text: String): StringBuilder {
    if (text.none { it == '"' || it == '\\' || it < ' ' || it.isSurrogate() }) return append(text)
    for ((i, ch) in text.withIndex()) {
        when {
            // Half a pair cannot be encoded: a strict encoder would fail with the whole line.
            ch.isHighSurrogate() && text.getOrNull(i + 1)?.isLowSurrogate() != true -> append(REPLACEMENT)
            ch.isLowSurrogate() && text.getOrNull(i - 1)?.isHighSurrogate() != true -> append(REPLACEMENT)
            ch == '"' -> append("\\\"")
            ch == '\\' -> append("\\\\")
            ch == '\n' -> append("\\n")
            ch == '\r' -> append("\\r")
            ch == '\t' -> append("\\t")
            ch < ' ' -> append("\\u").append(ch.code.toString(16).padStart(4, '0'))
            else -> append(ch)
        }
    }
    return this
}

private fun excessBytes(line: String): Int {
    // cheap way out for the usual short line
    if (line.length <= MAX_LINE_BYTES / MAX_UTF8_BYTES_PER_CHAR) return 0
    var bytes = 0
    var i = 0
    while (i < line.length) {
        val codePoint = line.codePointAt(i)
        bytes += utf8Bytes(codePoint)
        i += Character.charCount(codePoint)
    }
    return bytes - MAX_LINE_BYTES
}

/** A lone surrogate counts as 3, as [REPLACEMENT], which is written instead. */
private fun utf8Bytes(codePoint: Int): Int =
    when {
        codePoint < 0x80 -> 1
        codePoint < 0x800 -> 2
        codePoint < 0x10000 -> 3
        else -> 4
    }

private fun escapedBytes(codePoint: Int): Int =
    when {
        codePoint == '"'.code || codePoint == '\\'.code -> 2
        codePoint == '\n'.code || codePoint == '\r'.code || codePoint == '\t'.code -> 2
        codePoint < ' '.code -> 6
        else -> utf8Bytes(codePoint)
    }

private fun escapedBytes(text: String): Int {
    var bytes = 0
    var i = 0
    while (i < text.length) {
        val codePoint = text.codePointAt(i)
        bytes += escapedBytes(codePoint)
        i += Character.charCount(codePoint)
    }
    return bytes
}

/**
 * Shortens string values until [excess] bytes are saved: `stack_trace` first, then the longest ones.
 * Returns false if there is not enough text to cut, or if it would take more than [maxWiped] of
 * those left with nothing but the marker.
 */
private fun shorten(
    fields: MutableMap<String, Any?>,
    excess: Int,
    maxWiped: Int = Int.MAX_VALUE,
): Boolean {
    var remaining = excess - cut(fields, "stack_trace", excess)
    if (remaining <= 0) return true

    val longestFirst =
        fields.entries
            .filter { it.value is String && it.key != "time" }
            .map { it.key to escapedBytes(it.value as String) }
            .sortedByDescending { it.second }
    var wiped = 0
    for ((key, _) in longestFirst) {
        val saved = cut(fields, key, remaining)
        remaining -= saved
        if (saved > 0 && fields[key] == TRUNCATION_MARKER && ++wiped > maxWiped) return false
        if (remaining <= 0) return true
    }
    return false
}

/**
 * Cuts the string at [key] by at least [excess] bytes when it is long enough, between code points and
 * before escaping, so no escape sequence or surrogate pair is split. Returns the bytes saved.
 */
private fun cut(
    fields: MutableMap<String, Any?>,
    key: String,
    excess: Int,
): Int {
    val text = fields[key] as? String ?: return 0
    val size = escapedBytes(text)
    if (size <= MARKER_BYTES) return 0

    val budget = size - excess - MARKER_BYTES
    var used = 0
    var end = 0
    while (end < text.length) {
        val codePoint = text.codePointAt(end)
        val bytes = escapedBytes(codePoint)
        if (used + bytes > budget) break
        used += bytes
        end += Character.charCount(codePoint)
    }
    fields[key] = text.substring(0, end) + TRUNCATION_MARKER
    return size - used - MARKER_BYTES
}
