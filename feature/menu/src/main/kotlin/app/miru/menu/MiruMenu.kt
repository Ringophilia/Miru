// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0

package app.miru.menu

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.AddToHomeScreen
import androidx.compose.material.icons.automirrored.outlined.ExitToApp
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import java.text.NumberFormat
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.miru.design.AnchoredMenu

enum class MenuAction {
    FORWARD, BOOKMARK, DOWNLOAD, PAGE_INFO, RELOAD,
    NEW_TAB, NEW_PRIVATE_TAB, HISTORY, DOWNLOADS, BOOKMARKS,
    SHARE, FIND_IN_PAGE, ADD_TO_HOME, DESKTOP_SITE, ADBLOCK, SETTINGS, QUIT,
}

@Composable
fun MiruMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    onAction: (MenuAction) -> Unit,
    onBookmark: ((Boolean?) -> Unit) -> Unit,
    enabledActions: Set<MenuAction>,
    modifier: Modifier = Modifier,
    canGoForward: Boolean = false,
    loading: Boolean = false,
    desktopMode: Boolean = false,
    bookmarked: Boolean = false,
    bookmarkUrl: String = "",
    activeDownloads: Int = 0,
    blockedCount: Int = 0,
    totalBlockedCount: Long = 0L,
    reducedMotion: Boolean = false,
) {
    fun invoke(action: MenuAction) {
        if (expanded) {
            onDismiss()
            onAction(action)
        }
    }
    // Unavailable page actions are left out rather than greyed; on the NTP the whole row disappears.
    // Forward stays visible but disabled on web pages, matching Chrome.
    val pageActions = listOf(MenuAction.FORWARD, MenuAction.BOOKMARK, MenuAction.DOWNLOAD, MenuAction.PAGE_INFO, MenuAction.RELOAD).filter { it in enabledActions }
    AnchoredMenu(expanded, onDismiss, reducedMotion, modifier.width(260.dp)) {
        if (pageActions.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                pageActions.forEach { action ->
                    when (action) {
                        MenuAction.FORWARD -> MenuIcon(Icons.AutoMirrored.Outlined.ArrowForward, R.string.menu_forward, canGoForward) { invoke(action) }
                        MenuAction.BOOKMARK -> key(bookmarkUrl) {
                            BookmarkMenuButton(bookmarked, expanded, reducedMotion, onBookmark, onDismiss)
                        }
                        MenuAction.DOWNLOAD -> MenuIcon(Icons.Outlined.Download, R.string.menu_download_page) { invoke(action) }
                        MenuAction.PAGE_INFO -> MenuIcon(Icons.Outlined.Info, R.string.menu_page_info) { invoke(action) }
                        else -> MenuIcon(if (loading) Icons.Outlined.Close else Icons.Outlined.Refresh, if (loading) R.string.menu_stop else R.string.menu_reload) { invoke(action) }
                    }
                }
            }
            HorizontalDivider()
        }
        MenuRow(R.string.menu_new_tab, Icons.Outlined.Add, MenuAction.NEW_TAB, enabledActions, ::invoke)
        MenuRow(R.string.menu_new_incognito, Icons.Outlined.VisibilityOff, MenuAction.NEW_PRIVATE_TAB, enabledActions, ::invoke)
        if (enabledActions.any { it in setOf(MenuAction.HISTORY, MenuAction.DOWNLOADS, MenuAction.BOOKMARKS) }) {
            HorizontalDivider()
            MenuRow(R.string.menu_history, Icons.Outlined.History, MenuAction.HISTORY, enabledActions, ::invoke)
            if (MenuAction.DOWNLOADS in enabledActions) DropdownMenuItem(
                text = { Text(stringResource(R.string.menu_downloads)) },
                leadingIcon = { Icon(Icons.Outlined.Download, null) },
                trailingIcon = if (activeDownloads > 0) ({
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (!reducedMotion) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        }
                        Text(
                            pluralStringResource(R.plurals.menu_download_active, activeDownloads, activeDownloads),
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        )
                    }
                }) else null,
                onClick = { invoke(MenuAction.DOWNLOADS) },
            )
            MenuRow(R.string.menu_bookmarks, Icons.Outlined.StarBorder, MenuAction.BOOKMARKS, enabledActions, ::invoke)
        }
        HorizontalDivider()
        MenuRow(R.string.menu_share, Icons.Outlined.Share, MenuAction.SHARE, enabledActions, ::invoke)
        MenuRow(R.string.menu_find, Icons.Outlined.FindInPage, MenuAction.FIND_IN_PAGE, enabledActions, ::invoke)
        MenuRow(R.string.menu_add_to_home, Icons.AutoMirrored.Outlined.AddToHomeScreen, MenuAction.ADD_TO_HOME, enabledActions, ::invoke)
        if (MenuAction.DESKTOP_SITE in enabledActions) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.menu_desktop_site)) },
                leadingIcon = { Icon(Icons.Outlined.Computer, null) },
                trailingIcon = { Checkbox(checked = desktopMode, onCheckedChange = null) },
                onClick = { invoke(MenuAction.DESKTOP_SITE) },
            )
        }
        HorizontalDivider()
        if (MenuAction.ADBLOCK in enabledActions) DropdownMenuItem(
            text = { Text(stringResource(R.string.menu_adblock)) },
            leadingIcon = { Icon(Icons.Outlined.Shield, null) },
            trailingIcon = adblockMenuSummary(blockedCount, totalBlockedCount)?.let { label ->
                { Text(label, style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")) }
            },
            onClick = { invoke(MenuAction.ADBLOCK) },
        )
        MenuRow(R.string.menu_settings, Icons.Outlined.Settings, MenuAction.SETTINGS, enabledActions, ::invoke)
        if (MenuAction.QUIT in enabledActions) {
            HorizontalDivider()
            MenuRow(R.string.menu_quit, Icons.AutoMirrored.Outlined.ExitToApp, MenuAction.QUIT, enabledActions, ::invoke)
        }
    }
}

@Composable
private fun MenuIcon(icon: ImageVector, label: Int, enabled: Boolean = true, tint: Color = LocalContentColor.current, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(48.dp)) {
        Icon(icon, stringResource(label), Modifier.size(24.dp), tint = if (enabled) tint else LocalContentColor.current)
    }
}

@Composable
private fun MenuRow(label: Int, icon: ImageVector, action: MenuAction, enabled: Set<MenuAction>, onAction: (MenuAction) -> Unit) {
    if (action in enabled) {
        DropdownMenuItem(
            text = { Text(stringResource(label)) },
            leadingIcon = { Icon(icon, null) },
            onClick = { onAction(action) },
        )
    }
}

@Composable
private fun adblockMenuSummary(pageCount: Int, totalCount: Long): String? {
    val locale = LocalConfiguration.current.locales[0]
    val formatter = remember(locale) { NumberFormat.getIntegerInstance(locale) }
    return when {
        pageCount > 0 && totalCount > 0L -> stringResource(
            R.string.menu_adblock_page_and_total,
            formatter.format(pageCount),
            formatter.format(totalCount),
        )
        totalCount > 0L -> stringResource(R.string.menu_adblock_total, formatter.format(totalCount))
        pageCount > 0 -> formatter.format(pageCount)
        else -> null
    }
}
