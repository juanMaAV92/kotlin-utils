package com.juanmaav.platform.exception

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlatformExceptionTest {
    @Test
    fun `should create PlatformException with single message`() {
        val ex = PlatformException("ERR001", "Something failed")
        assertEquals("ERR001", ex.code)
        assertEquals("Something failed", ex.message)
        assertTrue(ex.messages.contains("Something failed"))
    }

    @Test
    fun `should create HttpException with status`() {
        val ex = HttpException("NOT_FOUND", "User not found", 404)
        assertEquals(404, ex.httpStatus)
        assertEquals("NOT_FOUND", ex.code)
    }

    @Test
    fun `PlatformException defaults to INTERNAL kind`() {
        assertEquals(ErrorKind.INTERNAL, PlatformException("ERR", "boom").kind)
    }

    @Test
    fun `PlatformException keeps an explicit kind`() {
        val ex = PlatformException("USER_NOT_FOUND", listOf("missing"), kind = ErrorKind.NOT_FOUND)
        assertEquals(ErrorKind.NOT_FOUND, ex.kind)
    }

    @Test
    fun `HttpException derives kind from status`() {
        assertEquals(ErrorKind.VALIDATION, HttpException("BAD", "bad", 400).kind)
        assertEquals(ErrorKind.VALIDATION, HttpException("BAD", "bad", 422).kind)
        assertEquals(ErrorKind.UNAUTHORIZED, HttpException("X", "x", 401).kind)
        assertEquals(ErrorKind.FORBIDDEN, HttpException("X", "x", 403).kind)
        assertEquals(ErrorKind.NOT_FOUND, HttpException("X", "x", 404).kind)
        assertEquals(ErrorKind.CONFLICT, HttpException("X", "x", 409).kind)
        assertEquals(ErrorKind.TIMEOUT, HttpException("X", "x", 408).kind)
        assertEquals(ErrorKind.TIMEOUT, HttpException("X", "x", 504).kind)
        assertEquals(ErrorKind.UNAVAILABLE, HttpException("X", "x", 429).kind)
        assertEquals(ErrorKind.UNAVAILABLE, HttpException("X", "x", 502).kind)
        assertEquals(ErrorKind.UNAVAILABLE, HttpException("X", "x", 503).kind)
        assertEquals(ErrorKind.INTERNAL, HttpException("X", "x", 500).kind)
        assertEquals(ErrorKind.INTERNAL, HttpException("X", "x", 418).kind)
    }

    @Test
    fun `Forbidden and Unauthorized carry their kinds`() {
        assertEquals(ErrorKind.FORBIDDEN, ForbiddenException().kind)
        assertEquals(ErrorKind.UNAUTHORIZED, UnauthorizedException().kind)
    }
}
