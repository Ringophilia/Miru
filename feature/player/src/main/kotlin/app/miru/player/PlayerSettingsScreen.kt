// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.player

import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.miru.design.MiruChoiceDialog
import kotlinx.coroutines.*
import app.miru.superres.SuperResFit
import app.miru.superres.SuperResMode
import app.miru.superres.SuperResTier

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerSettingsScreen(repository: PlayerPreferencesRepository, snackbar: SnackbarHostState, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val options by repository.settings.collectAsState(initial = PlayerPreferences())
    var dialog by remember { mutableStateOf<String?>(null) }
    var used by remember { mutableLongStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    val cleared = stringResource(R.string.player_data_cleared)
    val failed = stringResource(R.string.player_settings_failed)
    fun change(transform: (PlayerPreferences) -> PlayerPreferences) { scope.launch {
        try { repository.update(transform) } catch(_: Exception) { snackbar.showSnackbar(failed) }
    } }
    LaunchedEffect(Unit) { while(isActive) {
        used = withContext(Dispatchers.IO) { runCatching { PlaybackCache.usedBytes(context) }.getOrDefault(0) }
        delay(1_000)
    } }
    Scaffold(topBar = { TopAppBar(title = { Text(stringResource(R.string.player_settings)) }, navigationIcon = {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.player_back)) }
    }) }) { padding ->
        Column(Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            PlayerGroup(R.string.player_quality)
            PlayerSetting(stringResource(R.string.player_superres), stringResource(superResModeLabel(options.superResMode))) { dialog = "superres-mode" }
            PlayerSetting(stringResource(R.string.player_superres_tier), stringResource(superResTierLabel(options.superResTier))) { dialog = "superres-tier" }
            options.superResDeviceCeiling?.let { Text(stringResource(R.string.player_superres_limit, stringResource(superResTierLabel(it))), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall) }
            PlayerSetting(stringResource(R.string.player_superres_benchmark), "720P → 1080P") { dialog = "superres-benchmark" }
            PlayerGroup(R.string.player_cache_group)
            PlayerSetting(stringResource(R.string.player_cache_limit), cacheSizeLabel(options.cacheMb)) { dialog = "cache" }
            PlayerSetting(stringResource(R.string.player_prebuffer), pluralStringResource(R.plurals.player_seconds, options.bufferSeconds, options.bufferSeconds)) { dialog = "buffer" }
            Text(stringResource(R.string.player_buffer_detail), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            ListItem(content = { Text(stringResource(R.string.player_cache_used)) }, supportingContent = { Text(Formatter.formatFileSize(context, used)) }, trailingContent = {
                TextButton(onClick = { dialog = "clear-cache" }, enabled = !busy) { Text(stringResource(R.string.player_clear)) }
            })
            ListItem(content = { Text(stringResource(R.string.player_clear_progress)) }, trailingContent = {
                TextButton(onClick = { dialog = "clear-progress" }, enabled = !busy) { Text(stringResource(R.string.player_clear)) }
            })
            Text(stringResource(R.string.player_private_cache_detail), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            PlayerGroup(R.string.player_gestures)
            PlayerSetting(stringResource(R.string.player_double_tap), pluralStringResource(R.plurals.player_seconds, options.doubleTapSeconds, options.doubleTapSeconds)) { dialog = "seek" }
            PlayerSetting(stringResource(R.string.player_hold), playerSpeedLabel(options.holdSpeed)) { dialog = "hold" }
            PlayerSetting(stringResource(R.string.player_drag_range), pluralStringResource(R.plurals.player_seconds, options.dragRangeSeconds, options.dragRangeSeconds)) { dialog = "drag" }
            PlayerSwitch(R.string.player_center_double_tap, options.centerDoubleTap) { value -> change { it.copy(centerDoubleTap = value) } }
            PlayerSwitch(R.string.player_brightness_gesture, options.brightnessGesture) { value -> change { it.copy(brightnessGesture = value) } }
            PlayerSwitch(R.string.player_volume_gesture, options.volumeGesture) { value -> change { it.copy(volumeGesture = value) } }
            PlayerSwitch(R.string.player_haptics, options.haptics) { value -> change { it.copy(haptics = value) } }
            PlayerGroup(R.string.player_behavior)
            PlayerSetting(stringResource(R.string.player_default_speed), playerSpeedLabel(options.defaultSpeed)) { dialog = "default-speed" }
            PlayerSetting(stringResource(R.string.player_default_aspect), stringResource(fitLabel(options.defaultVideoFit))) { dialog = "default-fit" }
            PlayerSetting(stringResource(R.string.player_default_decoder), stringResource(decoderLabel(options.defaultDecoder))) { dialog = "default-decoder" }
            PlayerSwitch(R.string.player_remember_progress, options.rememberProgress) { value -> change { it.copy(rememberProgress = value) } }
            PlayerSwitch(R.string.player_web_hold, options.webHoldSpeed) { value -> change { it.copy(webHoldSpeed = value) } }
            PlayerSwitch(R.string.player_auto_takeover, options.autoTakeover) { value -> change { it.copy(autoTakeover = value) } }
            PlayerSwitch(R.string.player_background_playback, options.backgroundPlayback) { value -> change { it.copy(backgroundPlayback = value) } }
            PlayerSwitch(R.string.player_auto_pip, options.autoPip) { value -> change { it.copy(autoPip = value) } }
        }
    }
    when(dialog) {
        "superres-mode" -> PlayerChoice(stringResource(R.string.player_superres), SuperResMode.entries.toList(), options.superResMode, { stringResource(superResModeLabel(it)) }, { value -> change { it.copy(superResMode = value) }; dialog = null }, { dialog = null })
        "superres-tier" -> PlayerChoice(stringResource(R.string.player_superres_tier), SuperResTier.entries.toList(), options.superResTier, { stringResource(superResTierLabel(it)) }, { value -> change { it.copy(superResTier = value) }; dialog = null }, { dialog = null })
        "superres-benchmark" -> SuperResBenchmarkDialog(onDismiss = { dialog = null }, onApply = { tier -> change { it.copy(superResTier = tier, superResDeviceCeiling = null) }; dialog = null })
        "cache" -> PlayerChoice(stringResource(R.string.player_cache_limit), listOf(128, 256, 512, 1024, 2048, 4096, 8192), options.cacheMb, { cacheSizeLabel(it) }, { value -> change { it.copy(cacheMb = value) }; dialog = null }, { dialog = null })
        "buffer" -> PlayerChoice(stringResource(R.string.player_prebuffer), listOf(15, 30, 60, 120, 180, 300), options.bufferSeconds, { pluralStringResource(R.plurals.player_seconds, it, it) }, { value -> change { it.copy(bufferSeconds = value) }; dialog = null }, { dialog = null })
        "seek" -> PlayerChoice(stringResource(R.string.player_double_tap), listOf(5, 10, 15, 30), options.doubleTapSeconds, { pluralStringResource(R.plurals.player_seconds, it, it) }, { value -> change { it.copy(doubleTapSeconds = value) }; dialog = null }, { dialog = null })
        "hold" -> PlayerChoice(stringResource(R.string.player_hold), listOf(1.25f, 1.5f, 1.75f, 2f, 2.25f, 2.5f, 2.75f, 3f), options.holdSpeed, { playerSpeedLabel(it) }, { value -> change { it.copy(holdSpeed = value) }; dialog = null }, { dialog = null })
        "drag" -> PlayerChoice(stringResource(R.string.player_drag_range), listOf(60, 90, 120, 180, 300), options.dragRangeSeconds, { pluralStringResource(R.plurals.player_seconds, it, it) }, { value -> change { it.copy(dragRangeSeconds = value) }; dialog = null }, { dialog = null })
        "default-speed" -> PlayerChoice(stringResource(R.string.player_default_speed), listOf(0.75f, 1f, 1.25f, 1.5f, 2f), options.defaultSpeed, { playerSpeedLabel(it) }, { value -> change { it.copy(defaultSpeed = value) }; dialog = null }, { dialog = null })
        "default-fit" -> PlayerChoice(stringResource(R.string.player_default_aspect), SuperResFit.entries.toList(), options.defaultVideoFit, { stringResource(fitLabel(it)) }, { value -> change { it.copy(defaultVideoFit = value) }; dialog = null }, { dialog = null })
        "default-decoder" -> PlayerChoice(stringResource(R.string.player_default_decoder), listOf("auto", "hardware", "software"), options.defaultDecoder, { stringResource(decoderLabel(it)) }, { value -> change { it.copy(defaultDecoder = value) }; dialog = null }, { dialog = null })
        "clear-cache", "clear-progress" -> {
            val cache = dialog == "clear-cache"
            AlertDialog(onDismissRequest = { dialog = null }, title = { Text(stringResource(if(cache) R.string.player_clear_cache_title else R.string.player_clear_progress_title), modifier = Modifier.semantics { heading() }) },
                text = { Text(stringResource(if(cache) R.string.player_clear_cache_detail else R.string.player_clear_progress_detail)) },
                confirmButton = { TextButton(onClick = {
                    dialog = null; busy = true
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { if(cache) PlaybackCache.clear(context) else PlaybackData.clearProgress(context) }
                            snackbar.showSnackbar(cleared)
                        } catch(_: Exception) { snackbar.showSnackbar(failed) }
                        finally { busy = false }
                    }
                }) { Text(stringResource(R.string.player_confirm_clear)) } },
                dismissButton = { TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.player_cancel)) } })
        }
    }
}

@Composable private fun PlayerGroup(label: Int) { Text(stringResource(label), Modifier.padding(start = 16.dp, top = 24.dp, bottom = 8.dp).semantics { heading() }, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge) }
@Composable private fun PlayerSetting(title: String, value: String, onClick: () -> Unit) { ListItem(content = { Text(title) }, supportingContent = { Text(value) }, trailingContent = { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null) }, modifier = Modifier.clickable(onClick = onClick)) }
@Composable private fun PlayerSwitch(label: Int, value: Boolean, onChange: (Boolean) -> Unit) {
    val title = stringResource(label)
    ListItem(content = { Text(title) }, trailingContent = { Switch(value, onChange, Modifier.semantics { contentDescription = title }) })
}
@Composable private fun <T> PlayerChoice(title: String, choices: List<T>, selected: T, label: @Composable (T) -> String, onSelect: (T) -> Unit, onDismiss: () -> Unit) {
    MiruChoiceDialog(title, choices, selected, stringResource(R.string.player_cancel), label, onSelect, onDismiss)
}

@Composable
private fun cacheSizeLabel(mb: Int): String =
    if (mb >= 1024 && mb % 1024 == 0) stringResource(R.string.player_gigabytes, mb / 1024)
    else stringResource(R.string.player_megabytes, mb)

private fun fitLabel(fit: SuperResFit): Int = when (fit) {
    SuperResFit.CONTAIN -> R.string.player_fit
    SuperResFit.COVER -> R.string.player_crop
    SuperResFit.FILL -> R.string.player_stretch
    SuperResFit.RATIO_16_9 -> R.string.player_ratio_16_9
    SuperResFit.RATIO_4_3 -> R.string.player_ratio_4_3
}

private fun decoderLabel(decoder: String): Int = when (decoder) {
    "hardware" -> R.string.player_decoder_hardware
    "software" -> R.string.player_decoder_software
    else -> R.string.player_decoder_auto
}
