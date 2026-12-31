package com.juanmaav.platform.exception

/**
 * Base exception with a stable error [code], one or more [messages], a domain [kind]
 * and free-form [details]. Pass [cause] when wrapping another exception to preserve
 * the original chain.
 */
public open class PlatformException(
    public val code: String,
    public val messages: List<String>,
    public val kind: ErrorKind = ErrorKind.INTERNAL,
    public val details: Map<String, Any> = emptyMap(),
    cause: Throwable? = null,
) : RuntimeException(messages.joinToString("; "), cause) {
    public constructor(
        code: String,
        message: String,
        kind: ErrorKind = ErrorKind.INTERNAL,
        cause: Throwable? = null,
    ) : this(code, listOf(message), kind, cause = cause)

    public fun toErrorResponse(): ErrorResponse =
        ErrorResponse(
            code = code,
            messages = messages,
            details = details.ifEmpty { null },
        )
}

/**
 * [PlatformException] carrying an HTTP status, for errors coming from downstream HTTP
 * services. Its [kind] is derived from [httpStatus].
 */
public open class HttpException(
    code: String,
    messages: List<String>,
    public val httpStatus: Int = 500,
    details: Map<String, Any> = emptyMap(),
    cause: Throwable? = null,
) : PlatformException(
        code,
        messages,
        kind = ErrorKind.fromHttpStatus(httpStatus),
        details = details,
        cause = cause,
    ) {
    public constructor(code: String, message: String, httpStatus: Int = 500, cause: Throwable? = null) :
        this(code, listOf(message), httpStatus, cause = cause)

    public fun toHttpErrorResponse(): HttpErrorResponse =
        HttpErrorResponse(
            code = code,
            messages = messages,
            httpStatus = httpStatus,
            details = details.ifEmpty { null },
        )
}

public class ForbiddenException(
    message: String = "Insufficient permissions",
    details: Map<String, Any> = emptyMap(),
) : HttpException("FORBIDDEN", listOf(message), 403, details)

public class UnauthorizedException(
    message: String = "Authentication required",
    details: Map<String, Any> = emptyMap(),
) : HttpException("UNAUTHORIZED", listOf(message), 401, details)
