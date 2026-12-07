// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.common

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashLogSanitizerTest {
    @Test
    fun redactsUrlsCookiesAndBearerTokens() {
        val raw = """
            java.io.IOException: Failed fetching https://secret.example.com/private/video.m3u8?token=abc123
            Cookie: session=supersecretvalue
            Authorization: Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.payload
            at app.miru.browser.Loader.load(Loader.kt:42)
        """.trimIndent()
        val sanitized = CrashLogSanitizer.sanitize(raw)
        assertFalse(sanitized.contains("secret.example.com"))
        assertFalse(sanitized.contains("supersecretvalue"))
        assertFalse(sanitized.contains("eyJhbGci"))
        assertTrue(sanitized.contains("<redacted-url>"))
        assertTrue(sanitized.contains("Cookie: <redacted>"))
        assertTrue(sanitized.contains("Authorization: <redacted>"))
        assertTrue(sanitized.contains("Loader.kt:42"))
    }

    @Test
    fun truncatesOversizedStackTraces() {
        val huge = "x".repeat(60_000)
        val sanitized = CrashLogSanitizer.sanitize(huge)
        assertTrue(sanitized.length < 50_000)
        assertTrue(sanitized.endsWith("[truncated]"))
    }
}
