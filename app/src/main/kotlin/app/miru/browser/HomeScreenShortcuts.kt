// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.browser

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.IconCompat
import androidx.core.net.toUri
import java.net.URI
import java.security.MessageDigest
import java.util.Locale

internal object HomeScreenShortcuts {
    private const val ICON_SIZE_PX = 192
    private const val MAX_LABEL_LENGTH = 40

    fun isPinEligible(url: String, isPrivate: Boolean): Boolean {
        if (isPrivate) return false
        val trimmed = url.trim()
        if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
            return false
        }
        val host = runCatching { URI(trimmed).host }.getOrNull().orEmpty()
        return host.isNotBlank()
    }

    fun defaultTitle(pageTitle: String, url: String): String {
        val cleaned = pageTitle.trim().replace(Regex("\\s+"), " ")
        if (cleaned.isNotEmpty()) return cleaned.take(MAX_LABEL_LENGTH)
        val host = runCatching { URI(url.trim()).host }.getOrNull().orEmpty().removePrefix("www.")
        return host.ifBlank { "Miru" }.take(MAX_LABEL_LENGTH)
    }

    fun displayHost(url: String): String =
        runCatching { URI(url.trim()).host }.getOrNull().orEmpty().removePrefix("www.").ifBlank { url }

    fun shortcutIdFor(url: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(url.trim().toByteArray(Charsets.UTF_8))
        val hex = bytes.take(8).joinToString("") { "%02x".format(it) }
        return "miru-site-$hex"
    }

    fun monogramLetter(title: String, url: String): String {
        val first = title.firstOrNull { it.isLetterOrDigit() }
            ?: displayHost(url).firstOrNull { it.isLetterOrDigit() }
            ?: 'M'
        return first.toString().uppercase(Locale.ROOT)
    }

    fun renderShortcutIcon(title: String, url: String, favicon: Bitmap?, accentColor: Int): Bitmap {
        val bitmap = createBitmap(ICON_SIZE_PX, ICON_SIZE_PX)
        val canvas = Canvas(bitmap)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        canvas.drawRect(0f, 0f, ICON_SIZE_PX.toFloat(), ICON_SIZE_PX.toFloat(), bgPaint)

        val usableIcon = favicon?.takeUnless { it.isRecycled || it.width <= 0 || it.height <= 0 }
        if (usableIcon != null) {
            val inset = (ICON_SIZE_PX * 0.24f).toInt()
            val dst = Rect(inset, inset, ICON_SIZE_PX - inset, ICON_SIZE_PX - inset)
            canvas.drawBitmap(usableIcon, null, dst, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        } else {
            val badgeInset = ICON_SIZE_PX * 0.22f
            val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accentColor }
            canvas.drawOval(
                RectF(badgeInset, badgeInset, ICON_SIZE_PX - badgeInset, ICON_SIZE_PX - badgeInset),
                circlePaint,
            )
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = ICON_SIZE_PX * 0.30f
                typeface = Typeface.DEFAULT_BOLD
                textAlign = Paint.Align.CENTER
            }
            val letter = monogramLetter(title, url)
            val baseline = ICON_SIZE_PX / 2f - (textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText(letter, ICON_SIZE_PX / 2f, baseline, textPaint)
        }
        return bitmap
    }

    fun requestPin(
        context: Context,
        url: String,
        title: String,
        favicon: Bitmap?,
        accentColor: Int,
    ): Boolean {
        if (!isPinEligible(url, isPrivate = false)) return false
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(context)) return false
        val cleanTitle = defaultTitle(title, url)
        val iconBitmap = renderShortcutIcon(cleanTitle, url, favicon, accentColor)
        val launchIntent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = url.trim().toUri()
        }
        val shortcut = ShortcutInfoCompat.Builder(context, shortcutIdFor(url))
            .setShortLabel(cleanTitle)
            .setLongLabel(cleanTitle)
            .setIcon(IconCompat.createWithAdaptiveBitmap(iconBitmap))
            .setIntent(launchIntent)
            .build()
        return ShortcutManagerCompat.requestPinShortcut(context, shortcut, null)
    }
}

@Composable
internal fun AddToHomeScreenDialog(
    url: String,
    initialTitle: String,
    favicon: Bitmap?,
    onDismiss: () -> Unit,
    onConfirm: (label: String) -> Unit,
) {
    var label by remember(url, initialTitle) { mutableStateOf(HomeScreenShortcuts.defaultTitle(initialTitle, url)) }
    val accentArgb = MaterialTheme.colorScheme.primary.toArgb()
    val preview = remember(url, label, favicon, accentArgb) {
        HomeScreenShortcuts.renderShortcutIcon(label, url, favicon, accentArgb)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(R.string.add_to_home_title),
                modifier = Modifier.semantics { heading() },
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Image(
                        bitmap = preview.asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)),
                    )
                    Text(
                        text = HomeScreenShortcuts.displayHost(url),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it.take(40) },
                    label = { Text(stringResource(R.string.add_to_home_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(label.trim()) },
                enabled = label.isNotBlank(),
            ) { Text(stringResource(R.string.add_to_home_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}
