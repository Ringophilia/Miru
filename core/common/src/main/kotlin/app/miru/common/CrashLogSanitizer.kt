// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.common

/**
 * Redacts URLs, cookies, and authorization tokens before writing or exporting local crash logs
 * so private browsing addresses and site credentials never touch disk or diagnostic exports.
 */
object CrashLogSanitizer {
    private const val MAX_OUTPUT_CHARS = 48_000
    private val urlPattern = Regex("""https?://[^\s"'<>)\]]+""", RegexOption.IGNORE_CASE)
    private val headerSecretPattern = Regex(
        """(?im)\b(cookie|set-cookie|authorization|proxy-authorization)\s*[:=]\s*[^\r\n]+""",
    )
    private val bearerPattern = Regex("""(?i)\bBearer\s+[A-Za-z0-9._~+/=-]{8,}""")

    fun sanitize(raw: String): String {
        if (raw.isEmpty()) return ""
        val redacted = raw
            .replace(headerSecretPattern) { match -> "${match.groupValues[1]}: <redacted>" }
            .replace(bearerPattern, "Bearer <redacted>")
            .replace(urlPattern, "<redacted-url>")
        return if (redacted.length > MAX_OUTPUT_CHARS) {
            redacted.take(MAX_OUTPUT_CHARS) + "\n... [truncated]"
        } else {
            redacted
        }
    }
}
