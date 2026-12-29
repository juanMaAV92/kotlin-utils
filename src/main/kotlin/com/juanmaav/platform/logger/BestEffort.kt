package com.juanmaav.platform.logger

/**
 * Logging is best effort: a logger that throws must not replace a failure, skip an undo nor stop a
 * retry. Not even with an Error. If what it throws is an interruption, the flag is set again.
 */
internal inline fun StructuredLogger.safely(call: StructuredLogger.() -> Unit) {
    try {
        call()
    } catch (e: Throwable) {
        if (e is InterruptedException) Thread.currentThread().interrupt()
    }
}
