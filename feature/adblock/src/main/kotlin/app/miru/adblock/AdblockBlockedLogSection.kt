// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.adblock

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.net.URI
import java.util.Locale

/** Aggregated domain entry for the native adblock blocked-request log (MIRU-SPEC A5). */
data class BlockedHostEntry(
    val host: String,
    val count: Int,
    val sampleUrl: String,
)

internal object AdblockStatsFormatter {
    private const val ESTIMATED_KB_PER_BLOCKED_REQUEST = 40L

    fun groupByHost(urls: List<String>, maxHosts: Int = 25): List<BlockedHostEntry> {
        if (urls.isEmpty()) return emptyList()
        val counts = linkedMapOf<String, Int>()
        val samples = linkedMapOf<String, String>()
        for (raw in urls) {
            val host = extractHost(raw) ?: continue
            counts[host] = (counts[host] ?: 0) + 1
            samples.putIfAbsent(host, raw)
        }
        return counts.entries
            .sortedByDescending { it.value }
            .take(maxHosts)
            .map { (host, count) -> BlockedHostEntry(host, count, samples[host].orEmpty()) }
    }

    fun formatEstimatedSaved(blockedCount: Long, locale: Locale = Locale.ROOT): String {
        val kb = (blockedCount.coerceAtLeast(0L) * ESTIMATED_KB_PER_BLOCKED_REQUEST).toDouble()
        return when {
            kb >= 1024.0 * 1024.0 -> String.format(locale, "%.1f GB", kb / (1024.0 * 1024.0))
            kb >= 1024.0 -> String.format(locale, "%.1f MB", kb / 1024.0)
            else -> String.format(locale, "%.0f KB", kb)
        }
    }

    private fun extractHost(rawUrl: String): String? =
        runCatching { URI(rawUrl.trim()).host?.lowercase(Locale.ROOT) }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
}

@Composable
internal fun AdblockBlockedLogSection(
    blockedUrls: List<String>,
    onAllowBlockedHost: ((String) -> Unit)?,
) {
    val grouped = remember(blockedUrls) { AdblockStatsFormatter.groupByHost(blockedUrls) }
    if (grouped.isEmpty()) return
    var expanded by remember(blockedUrls.isEmpty()) { mutableStateOf(false) }

    HorizontalDivider()
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { expanded = !expanded },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.native_blocked_log_title, grouped.size),
            style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
            contentDescription = stringResource(
                if (expanded) R.string.native_blocked_log_collapse else R.string.native_blocked_log_expand,
            ),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    AnimatedVisibility(visible = expanded) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            grouped.forEach { entry ->
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "%s (%d)".format(LocalConfiguration.current.locales[0], entry.host, entry.count),
                                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = entry.sampleUrl,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (onAllowBlockedHost != null) {
                            TextButton(onClick = { onAllowBlockedHost(entry.host) }) {
                                Text(stringResource(R.string.native_allow_blocked_host))
                            }
                        }
                    }
                }
            }
        }
    }
}
