// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.common

import java.net.IDN
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * Extracts retained search queries for supported & custom search engines, formats omnibox
 * rest-state labels (MIRU-SPEC B3), and validates clipboard URLs for safe one-tap suggestions.
 */
object SearchQueryExtractor {
    private const val MAX_CLIPBOARD_URL_LENGTH = 2048

    fun extractSearchQuery(url: String, customSearchUrl: String? = null): String? {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.lowercase() ?: return null
        val path = uri.rawPath.orEmpty()
        val rawQuery = uri.rawQuery.orEmpty()
        if (rawQuery.isEmpty()) return null

        val builtInKeys = when {
            (host == "google.com" || host == "www.google.com" || host == "m.google.com") && path.startsWith("/search") ->
                listOf("q")
            (host == "bing.com" || host == "www.bing.com" || host == "cn.bing.com" || host == "m.bing.com") && path.startsWith("/search") ->
                listOf("q")
            host == "duckduckgo.com" || host == "www.duckduckgo.com" || host == "html.duckduckgo.com" || host == "lite.duckduckgo.com" ->
                listOf("q")
            (host == "baidu.com" || host == "www.baidu.com" || host == "m.baidu.com") && (path == "/s" || path.startsWith("/s/") || path.startsWith("/from=")) ->
                listOf("wd", "word")
            else -> emptyList()
        }
        for (key in builtInKeys) {
            findQueryParam(rawQuery, key)?.let { return it }
        }

        val customKey = customTemplateParam(customSearchUrl, host, path)
        if (customKey != null) {
            findQueryParam(rawQuery, customKey)?.let { return it }
        }
        return null
    }

    fun displayAddress(url: String, customSearchUrl: String? = null): String {
        val trimmed = url.trim()
        if (trimmed == "about:newtab" || trimmed.isEmpty()) return ""
        extractSearchQuery(trimmed, customSearchUrl)?.let { return it }
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return trimmed
        val host = uri.host ?: return trimmed
        val unicodeHost = runCatching { IDN.toUnicode(host) }.getOrDefault(host).removePrefix("www.")
        val defaultPort = (uri.scheme.equals("https", true) && uri.port == 443) ||
            (uri.scheme.equals("http", true) && uri.port == 80)
        return if (uri.port != -1 && !defaultPort) "$unicodeHost:${uri.port}" else unicodeHost
    }

    fun extractClipboardUrl(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > MAX_CLIPBOARD_URL_LENGTH) return null
        if (trimmed.any { it.isWhitespace() || it.isISOControl() }) return null
        if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
            return null
        }
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val host = uri.host.orEmpty()
        if (host.isBlank() || uri.userInfo != null) return null
        return trimmed
    }

    private fun customTemplateParam(customTemplate: String?, host: String, path: String): String? {
        val template = customTemplate?.trim()?.takeIf(::validateCustomSearchTemplate) ?: return null
        val sentinel = "MIRU_QUERY_SENTINEL"
        val sampleUri = runCatching { URI(template.replace("%s", sentinel)) }.getOrNull() ?: return null
        if (!sampleUri.host.equals(host, ignoreCase = true)) return null
        if (sampleUri.rawPath.orEmpty() != path) return null
        val pairs = sampleUri.rawQuery.orEmpty().split('&')
        for (pair in pairs) {
            val eq = pair.indexOf('=')
            if (eq > 0 && pair.substring(eq + 1) == sentinel) {
                return pair.substring(0, eq)
            }
        }
        return null
    }

    private fun findQueryParam(rawQuery: String, key: String): String? {
        for (pair in rawQuery.split('&')) {
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            if (pair.substring(0, eq) != key) continue
            val rawValue = pair.substring(eq + 1)
            val decoded = runCatching { URLDecoder.decode(rawValue, StandardCharsets.UTF_8.name()) }.getOrNull()
            val cleaned = decoded?.trim().orEmpty()
            if (cleaned.isNotEmpty()) return cleaned
        }
        return null
    }
}
