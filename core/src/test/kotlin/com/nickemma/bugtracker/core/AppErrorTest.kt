package com.nickemma.bugtracker.core

import com.nickemma.bugtracker.core.domain.AppError
import org.junit.jupiter.api.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppErrorTest {
    @Test
    fun `server failures are retryable`() {
        for (code in listOf(500, 502, 503)) assertTrue(AppError.fromHttpStatus(code, "").retryable, "$code")
    }

    @Test
    fun `client errors are not retried`() {
        for (code in listOf(400, 404, 409, 422)) assertFalse(AppError.fromHttpStatus(code, "").retryable, "$code")
    }

    @Test
    fun `timeouts and rate limits are retryable`() {
        for (code in listOf(408, 429)) assertTrue(AppError.fromHttpStatus(code, "").retryable, "$code")
    }

    @Test
    fun `network failures are retryable`() {
        assertTrue(AppError.Network.retryable)
    }
}
