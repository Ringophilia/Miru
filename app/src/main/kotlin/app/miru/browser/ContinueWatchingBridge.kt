// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.browser

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.miru.design.showUndo
import app.miru.design.siteHost
import app.miru.ntp.ContinueWatchingItem
import app.miru.player.ContinueWatchingRecord
import app.miru.player.PlaybackData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal object ContinueWatchingBridge {
    internal fun toNtpItem(record: ContinueWatchingRecord): ContinueWatchingItem {
        val host = record.pageUrl.takeIf { it.isNotBlank() }?.let(::siteHost).orEmpty()
        return ContinueWatchingItem(
            key = record.key,
            title = record.title,
            pageUrl = record.pageUrl,
            host = host,
            positionMs = record.positionMs,
            durationMs = record.durationMs,
            thumbnailPath = record.thumbnailPath,
            offlineId = record.offlineId,
        )
    }

    internal fun removeWithUndo(
        context: Context,
        scope: CoroutineScope,
        snackbars: SnackbarHostState,
        item: ContinueWatchingItem,
        removedMessage: String,
        undoLabel: String,
    ) {
        scope.launch {
            val removed = runCatching { PlaybackData.removeContinueWatching(context, item.key) }.getOrNull() ?: return@launch
            if (snackbars.showUndo(removedMessage, undoLabel)) {
                runCatching { PlaybackData.restoreContinueWatching(context, removed) }
            } else {
                runCatching { PlaybackData.purgeContinueWatchingThumbnail(context, item.key) }
            }
        }
    }
}

internal object VoiceSearchHelper {
    internal fun isAvailable(context: Context): Boolean = runCatching {
        context.packageManager.resolveActivity(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH),
            PackageManager.MATCH_DEFAULT_ONLY,
        ) != null
    }.getOrDefault(false)

    internal fun createIntent(prompt: String): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            if (prompt.isNotBlank()) putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)
        }

    internal fun extractQuery(resultCode: Int, data: Intent?): String? {
        if (resultCode != Activity.RESULT_OK) return null
        return data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            ?.firstOrNull { it.isNotBlank() }
            ?.trim()
    }
}

@Composable
internal fun rememberContinueWatchingItems(): State<List<ContinueWatchingItem>> {
    val context = LocalContext.current.applicationContext
    val flow = remember(context) {
        PlaybackData.observeContinueWatching(context).map { rows ->
            rows.map(ContinueWatchingBridge::toNtpItem)
        }
    }
    return flow.collectAsStateWithLifecycle(initialValue = emptyList())
}

@Composable
internal fun rememberVoiceSearchAction(onUnavailable: () -> Unit, onQuery: (String) -> Unit): (() -> Unit)? {
    val context = LocalContext.current
    val available = remember(context) { VoiceSearchHelper.isAvailable(context) }
    val prompt = stringResource(app.miru.ntp.R.string.ntp_voice_search)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        VoiceSearchHelper.extractQuery(result.resultCode, result.data)?.let(onQuery)
    }
    if (!available) return null
    return {
        try {
            launcher.launch(VoiceSearchHelper.createIntent(prompt))
        } catch (_: ActivityNotFoundException) {
            onUnavailable()
        } catch (_: SecurityException) {
            onUnavailable()
        }
    }
}
