// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.browser

import android.content.Context
import app.miru.browser.engine.BrowserEngineController
import app.miru.browser.engine.PreparedMedia
import app.miru.media.DetectedMedia
import app.miru.player.PageMediaChoice
import app.miru.player.PlaybackRequest
import java.util.Locale

internal object BrowserMediaLauncher {
    fun buildPlaybackRequest(
        context: Context,
        controller: BrowserEngineController,
        container: AppContainer,
        item: DetectedMedia,
        prepared: PreparedMedia,
        onReturn: (failed: Boolean) -> Unit,
    ): PlaybackRequest {
        val pageChoices = siblingChoices(context, controller, item)
        return PlaybackRequest(
            url = item.url,
            title = item.title,
            pageUrl = item.pageUrl,
            mimeType = when (item.kind) {
                "HLS" -> "application/x-mpegURL"
                "DASH" -> "application/dash+xml"
                else -> item.mimeType
            },
            headers = prepared.headers,
            positionMs = prepared.positionMs,
            fromWeb = true,
            isPrivate = item.isPrivate,
            refreshHeaders = { controller.refreshMediaHeaders(item.tabId, item.id) },
            onReturn = onReturn,
            onVideoSize = { width, height -> container.recordMediaSize(item, width, height) },
            pageVideos = pageChoices,
            resolvePageVideo = if (pageChoices.size > 1) {
                { targetId ->
                    val target = controller.media.value[item.tabId].orEmpty()
                        .firstOrNull { it.id == targetId && it.playableVideo }
                    val targetPrepared = target?.let { controller.prepareMedia(it.tabId, it.id) }
                    if (target != null && targetPrepared != null) {
                        buildPlaybackRequest(context, controller, container, target, targetPrepared, onReturn)
                    } else {
                        null
                    }
                }
            } else {
                null
            },
        )
    }

    private fun siblingChoices(
        context: Context,
        controller: BrowserEngineController,
        current: DetectedMedia,
    ): List<PageMediaChoice> {
        val pageBase = current.pageUrl.substringBefore('#')
        val siblings = controller.media.value[current.tabId].orEmpty().filter { media ->
            media.playableVideo && (pageBase.isBlank() || media.pageUrl.substringBefore('#') == pageBase)
        }
        if (siblings.size <= 1) return emptyList()
        return siblings.mapIndexed { index, media ->
            val label = media.title.ifBlank {
                context.getString(app.miru.media.R.string.media_number, index + 1)
            }
            val resolution = media.height.takeIf { it > 0 }?.let { "${media.width} × $it" }
            val duration = media.duration.takeIf { it > 0 && it.isFinite() }?.let(::formatSeconds)
            val subtitle = listOfNotNull(media.kind, resolution, duration).joinToString(" · ")
            PageMediaChoice(
                id = media.id,
                title = label,
                subtitle = subtitle,
                isCurrent = media.id == current.id,
            )
        }
    }

    private fun formatSeconds(seconds: Double): String {
        val total = seconds.toLong().coerceAtLeast(0L)
        val hours = total / 3600
        val minutes = (total % 3600) / 60
        val secs = total % 60
        return if (hours > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, secs)
        } else {
            String.format(Locale.US, "%d:%02d", minutes, secs)
        }
    }
}
