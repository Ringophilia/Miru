// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.browser

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentPasteGo
import androidx.compose.material.icons.rounded.NorthWest
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import app.miru.common.SearchQueryExtractor

internal fun ClipData.markPrivate(isPrivate: Boolean): ClipData = apply {
    if (isPrivate && Build.VERSION.SDK_INT >= 33) {
        description.extras = (description.extras ?: PersistableBundle()).apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
    }
}

/**
 * Safely reads a single copied http(s) URL from the system clipboard when the user focuses the
 * omnibox, skipping sensitive clips (Android 13+ password/OTP clips) and never transmitting clipboard
 * contents to any remote suggestion service.
 */
internal object ClipboardLinkReader {
    fun readUrlOrNull(context: Context, currentPageUrl: String?): String? {
        val manager = context.getSystemService(ClipboardManager::class.java) ?: return null
        val desc = try { manager.primaryClipDescription } catch (_: SecurityException) { null } ?: return null
        if (!desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) &&
            !desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML)
        ) {
            return null
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            desc.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true
        ) {
            return null
        }
        val text = try {
            val clip = manager.primaryClip ?: return null
            // The clipboard can change between reading the description and the actual entry.
            if (Build.VERSION.SDK_INT >= 33 &&
                clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true
            ) return null
            clip.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
        } catch (_: SecurityException) {
            return null
        }
        val candidate = SearchQueryExtractor.extractClipboardUrl(text) ?: return null
        return candidate.takeUnless { it.equals(currentPageUrl?.trim(), ignoreCase = true) }
    }
}

@Composable
internal fun ClipboardSuggestionRow(
    url: String,
    fillLabel: String,
    onOpen: (String) -> Unit,
    onFill: (String) -> Unit,
) {
    ListItem(
        content = { Text(stringResource(R.string.suggest_clipboard_link), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(url.removePrefix("https://").removePrefix("http://"), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingContent = { Icon(Icons.Outlined.ContentPasteGo, null) },
        trailingContent = { IconButton(onClick = { onFill(url) }) { Icon(Icons.Rounded.NorthWest, fillLabel) } },
        modifier = Modifier.clickable { onOpen(url) },
    )
}
