// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.player

import android.net.TrafficStats
import android.os.Process
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import java.util.Locale
import kotlinx.coroutines.delay

internal object PlayerBufferingSpeed {
    private const val KIB = 1024L
    private const val MIB = 1024L * 1024L

    fun isNetworkPlaybackUrl(url: String, offlineId: String?): Boolean {
        if (!offlineId.isNullOrBlank()) return false
        val trimmed = url.trim().lowercase(Locale.ROOT)
        return trimmed.startsWith("http://") || trimmed.startsWith("https://")
    }

    fun computeBytesPerSecond(deltaBytes: Long, deltaMs: Long): Long {
        if (deltaBytes <= 0L || deltaMs <= 0L) return 0L
        return (deltaBytes * 1000L) / deltaMs
    }

    fun formatSpeed(bytesPerSecond: Long, locale: Locale = Locale.ROOT): String? {
        if (bytesPerSecond < KIB) return null
        return if (bytesPerSecond >= MIB) {
            String.format(locale, "%.1f MB/s", bytesPerSecond.toDouble() / MIB.toDouble())
        } else {
            String.format(locale, "%d KB/s", bytesPerSecond / KIB)
        }
    }
}

internal fun playbackRateNumber(speed: Float, locale: Locale): String =
    String.format(locale, if (speed * 10f % 1f == 0f) "%.1f" else "%.2f", speed)

@Composable
internal fun playerSpeedLabel(speed: Float, label: Int = R.string.player_hold_speed_short): String {
    val locale = LocalConfiguration.current.locales[0]
    return stringResource(label, remember(speed, locale) { playbackRateNumber(speed, locale) })
}

@Composable
internal fun rememberBufferingSpeedLabel(
    buffering: Boolean,
    isNetworkStream: Boolean,
): String? {
    var speedLabel by remember { mutableStateOf<String?>(null) }
    val locale = LocalConfiguration.current.locales[0]
    LaunchedEffect(buffering, isNetworkStream, locale) {
        if (!buffering || !isNetworkStream) {
            speedLabel = null
            return@LaunchedEffect
        }
        val uid = Process.myUid()
        var previousBytes = TrafficStats.getUidRxBytes(uid)
        var previousTimeMs = SystemClock.elapsedRealtime()
        if (previousBytes == TrafficStats.UNSUPPORTED.toLong()) {
            speedLabel = null
            return@LaunchedEffect
        }
        while (true) {
            delay(500L)
            val currentBytes = TrafficStats.getUidRxBytes(uid)
            val currentTimeMs = SystemClock.elapsedRealtime()
            if (currentBytes == TrafficStats.UNSUPPORTED.toLong()) {
                speedLabel = null
                return@LaunchedEffect
            }
            val bps = PlayerBufferingSpeed.computeBytesPerSecond(
                deltaBytes = currentBytes - previousBytes,
                deltaMs = currentTimeMs - previousTimeMs,
            )
            speedLabel = PlayerBufferingSpeed.formatSpeed(bps, locale)
            previousBytes = currentBytes
            previousTimeMs = currentTimeMs
        }
    }
    return speedLabel
}
