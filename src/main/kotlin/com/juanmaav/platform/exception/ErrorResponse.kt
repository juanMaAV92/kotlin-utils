package com.juanmaav.platform.exception

/**
 * Standardised error payload produced by [PlatformException.toErrorResponse]. [details] is null when
 * there is nothing in them: leave the field out of the JSON then.
 */
public data class ErrorResponse(
    val code: String,
    val messages: List<String>,
    val details: Map<String, Any>? = null,
)

/** [ErrorResponse] variant with the HTTP status, produced by [HttpException.toHttpErrorResponse]. */
public data class HttpErrorResponse(
    val code: String,
    val messages: List<String>,
    val httpStatus: Int,
    val details: Map<String, Any>? = null,
)
