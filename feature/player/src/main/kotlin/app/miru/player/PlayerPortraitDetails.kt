// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.player

import androidx.core.net.toUri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun PlayerPortraitDetails(
    request: PlaybackRequest,
    state: PlayerSnapshot,
    fitLabel: Int,
    switchingVideo: Boolean,
    onSpeed: () -> Unit,
    onCycleFit: () -> Unit,
    onOptions: () -> Unit,
    onTracks: () -> Unit,
    onQuality: () -> Unit,
    onSelectPageVideo: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            request.title.ifBlank { stringResource(R.string.player_title) },
            color = Color.White,
            style = MaterialTheme.typography.titleLarge,
        )
        val source = remember(request.pageUrl, request.url) {
            runCatching { request.pageUrl.ifBlank { request.url }.toUri().host }.getOrNull().orEmpty()
        }
        if (source.isNotBlank()) {
            Text(
                stringResource(R.string.player_source_site, source),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        if (state.width > 0 && state.height > 0) {
            Text(
                stringResource(
                    R.string.player_source_resolution,
                    playerResolutionLabel(state.width, state.height),
                    state.width,
                    state.height,
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onSpeed) {
                Text(stringResource(R.string.player_speed_value, state.speed.toString()))
            }
            OutlinedButton(onClick = onCycleFit) {
                Text(stringResource(fitLabel))
            }
        }
        TextButton(onClick = onOptions) { Text(stringResource(R.string.player_playback_options)) }
        TextButton(onClick = onTracks, modifier = Modifier.testTag("player_tracks")) {
            Text(stringResource(R.string.player_tracks))
        }
        TextButton(onClick = onQuality, modifier = Modifier.testTag("player_quality_details")) {
            Text(stringResource(R.string.player_quality))
        }

        if (request.pageVideos.size > 1 && request.resolvePageVideo != null) {
            HorizontalDivider(color = Color(0x1FFFFFFF))
            Text(
                text = stringResource(R.string.player_other_videos),
                color = Color(0xCCFFFFFF),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.semantics { heading() },
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                request.pageVideos.forEach { option ->
                    Surface(
                        onClick = { if (!option.isCurrent && !switchingVideo) onSelectPageVideo(option.id) },
                        enabled = !option.isCurrent && !switchingVideo,
                        shape = RoundedCornerShape(12.dp),
                        color = if (option.isCurrent) Color(0x29FFB4AB) else Color(0xFF1C1B1F),
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (option.isCurrent) MaterialTheme.colorScheme.primary else Color(0x22FFFFFF),
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .sizeIn(minHeight = 48.dp)
                            .testTag("player_other_video_${option.id}")
                            .semantics { selected = option.isCurrent },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = option.title.ifBlank { stringResource(R.string.player_title) },
                                    color = Color.White,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (option.subtitle.isNotBlank()) {
                                    Text(
                                        text = option.subtitle,
                                        color = Color(0x99FFFFFF),
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (option.isCurrent) {
                                Text(
                                    text = stringResource(R.string.player_now_playing),
                                    color = MaterialTheme.colorScheme.primary,
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
