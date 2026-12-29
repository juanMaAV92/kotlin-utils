package com.juanmaav.platform.exception

/**
 * Domain-level category of a failure. Adapters translate it to their own protocol
 * (an HTTP adapter maps it to a status code); the core never deals with HTTP.
 */
public enum class ErrorKind {
    VALIDATION,
    NOT_FOUND,
    CONFLICT,
    UNAUTHORIZED,
    FORBIDDEN,
    TIMEOUT,
    UNAVAILABLE,
    INTERNAL,
    ;

    public companion object {
        /** Category of a downstream HTTP error status. */
        public fun fromHttpStatus(status: Int): ErrorKind =
            when (status) {
                400, 422 -> VALIDATION
                401 -> UNAUTHORIZED
                403 -> FORBIDDEN
                404 -> NOT_FOUND
                409 -> CONFLICT
                408, 504 -> TIMEOUT
                429, 502, 503 -> UNAVAILABLE
                else -> INTERNAL
            }
    }
}
