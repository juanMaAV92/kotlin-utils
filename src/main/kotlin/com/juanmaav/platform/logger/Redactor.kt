package com.juanmaav.platform.logger

/**
 * Transforms an attribute before it is written (e.g. masks secrets).
 *
 * The entries of a map or collection go first, each with its own key, and then the whole. The whole
 * holds only the entries that fit in a line, so decide by the key: an entry that would tell
 * whether to hide the others may have been left out.
 */
public fun interface Redactor {
    public fun redact(
        key: String,
        value: Any?,
    ): Any?

    public companion object {
        public val NONE: Redactor = Redactor { _, value -> value }
    }
}

/**
 * Masks values whose key (case-insensitive) contains a sensitive word:
 * `password`, `token`, `secret`, `authorization`, `cookie`, `credential`, `api_key` (also `apikey`, `api-key`).
 */
public object DefaultRedactor : Redactor {
    public const val MASK: String = "***"

    private val sensitive = listOf("password", "token", "secret", "authorization", "cookie", "credential", "api_key", "apikey", "api-key")

    override fun redact(
        key: String,
        value: Any?,
    ): Any? {
        if (value == null) return null
        val lower = key.lowercase()
        return if (sensitive.any { lower.contains(it) }) MASK else value
    }
}
