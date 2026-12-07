// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.player

import app.miru.nativecore.MiruNativeCore
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest

object PlaybackPolicy {
    private val signatures = setOf("sign", "token", "expires", "timestamp", "t", "auth_key", "Expires", "Signature", "Key-Pair-Id", "Policy")
    fun normalizedCacheUrl(raw: String, range: Boolean = false): String {
        if (MiruNativeCore.isAvailable) {
            MiruNativeCore.normalizedCacheUrl(raw, range)?.let { return it }
        }
        return runCatching {
            val uri = URI(raw)
            val path = uri.path.orEmpty().lowercase()
            if(path.endsWith(".m3u8") || path.endsWith(".mpd")) return raw
            val segment = range || listOf(".ts", ".m4s", ".mp4").any(path::endsWith)
            val keys = uri.rawQuery?.split('&')?.map { URLDecoder.decode(it.substringBefore('='), "UTF-8") }.orEmpty()
            if(segment && keys.isNotEmpty() && keys.all { it in signatures }) raw.substringBefore('?') else raw
        }.getOrDefault(raw)
    }
    fun digest(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
    fun resume(position: Long, duration: Long): Long = if(position > 5_000 && duration > position + 15_000) position else 0
    fun progressKey(page: String, media: String): String = digest("$page|${media.substringBefore('?')}")

    fun sanitizedContinuePageUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.any(Char::isWhitespace)) return ""
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return ""
        val scheme = uri.scheme?.lowercase() ?: return ""
        if (scheme != "http" && scheme != "https") return ""
        if (uri.host.isNullOrBlank() || uri.rawUserInfo != null) return ""
        return trimmed
    }

    fun sanitizedContinueTitle(raw: String): String =
        raw.replace(Regex("[\\r\\n\\t]+"), " ").trim().take(120)

    fun isContinueWatchingEligible(
        positionMs: Long,
        durationMs: Long,
        pageUrl: String,
        offlineId: String,
    ): Boolean = resume(positionMs, durationMs) > 0L && (pageUrl.isNotBlank() || offlineId.isNotBlank())
}

object PlayerGestures {
    const val SINGLE_TAP_MS = 260L
    const val DOUBLE_TAP_MS = 280L
    const val SEEK_STREAK_MS = 750L
    const val DOUBLE_TAP_DISTANCE_DP = 80
    const val DRAG_SLOP_DP = 10
    const val SEEK_STEP_MS = 10_000L
    const val DRAG_RANGE_MS = 120_000L
    const val HOLD_SPEED = 2f
    const val VERTICAL_HEIGHT_FRACTION = 0.75f
    private const val HOLD_STEP_DP = 40f
    private val holdSpeedSteps = listOf(1.5f, 2f, 2.5f, 3f)

    internal fun holdSpeedAt(initial: Float, displacementDp: Float): Float {
        val steps = (displacementDp / HOLD_STEP_DP).toInt().coerceIn(-holdSpeedSteps.size, holdSpeedSteps.size)
        if (steps == 0) return initial
        // Older settings can contain speeds between the current slide presets.
        val start = if (steps > 0) holdSpeedSteps.indexOfLast { it <= initial }
            else holdSpeedSteps.indexOfFirst { it >= initial }.let { if (it < 0) holdSpeedSteps.size else it }
        return holdSpeedSteps[(start + steps).coerceIn(holdSpeedSteps.indices)]
    }

    internal fun isDoubleTap(previousUpMs: Long, nextDownMs: Long, distancePx: Float, density: Float): Boolean =
        previousUpMs > 0L &&
            nextDownMs - previousUpMs in 0L until DOUBLE_TAP_MS &&
            distancePx < DOUBLE_TAP_DISTANCE_DP * density

    internal fun isSeekStreak(previousUpMs: Long, nextDownMs: Long): Boolean =
        previousUpMs > 0L && nextDownMs - previousUpMs in 0L..SEEK_STREAK_MS
}
