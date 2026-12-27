// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0

package app.miru.settings

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.miru.design.MiruSnackbarHost
import app.miru.design.showMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class BundledLicenseAsset(val assetName: String, val titleRes: Int)

private val bundledLicenses = listOf(
    BundledLicenseAsset("NOTICE.txt", R.string.license_doc_notice),
    BundledLicenseAsset("Miru-NOTICE.txt", R.string.license_doc_miru_notice),
    BundledLicenseAsset("BSD-3-Clause.txt", R.string.license_doc_bsd3),
    BundledLicenseAsset("MPL-2.0.txt", R.string.license_doc_mpl2),
    BundledLicenseAsset("Apache-2.0.txt", R.string.license_doc_apache2),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(
    versionName: String,
    onBack: () -> Unit,
    onOpenUrl: (String) -> Unit,
    adblockVersion: String? = null,
    @Suppress("UNUSED_PARAMETER") nativeAdblock: Boolean = true,
    engineVersion: String? = null,
    crashLogCount: Int? = null,
    buildDiagnosticsText: (() -> String)? = null,
    onClearCrashLogs: (() -> Int)? = null,
    snackbarHostState: SnackbarHostState? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val localSnackbar = remember { SnackbarHostState() }
    val snackbar = snackbarHostState ?: localSnackbar
    var localCrashCount by remember(crashLogCount) { mutableStateOf(crashLogCount) }
    var clearingLogs by remember { mutableStateOf(false) }
    var licenseListOpen by remember { mutableStateOf(false) }
    var viewingLicense by remember { mutableStateOf<BundledLicenseAsset?>(null) }
    val exportedMessage = stringResource(R.string.local_logs_exported)
    val exportFailedMessage = stringResource(R.string.local_logs_export_failed)
    val clearedMessage = stringResource(R.string.local_logs_cleared)
    val clearFailedMessage = stringResource(R.string.local_logs_clear_failed)

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    val report = buildDiagnosticsText?.invoke().orEmpty()
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(report.toByteArray(Charsets.UTF_8))
                    } ?: error("OPEN_STREAM_FAILED")
                    true
                }.getOrDefault(false)
            }
            snackbar.showMessage(if (saved) exportedMessage else exportFailedMessage)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.about)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back))
                    }
                },
            )
        },
        snackbarHost = { if (snackbarHostState == null) MiruSnackbarHost(snackbar, Modifier.padding(8.dp)) },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(R.string.miru),
                style = MaterialTheme.typography.headlineLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(stringResource(R.string.version, versionName))
            Text(stringResource(R.string.author), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.native_preview_detail), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.privacy_detail), style = MaterialTheme.typography.bodyMedium)
            if (!engineVersion.isNullOrBlank()) {
                Text(
                    stringResource(R.string.engine_version_label, engineVersion),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("about-engine-version"),
                )
            }
            if (!adblockVersion.isNullOrBlank()) {
                Text(
                    stringResource(R.string.native_adblock_version, adblockVersion),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }

            if (buildDiagnosticsText != null) {
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                Text(
                    stringResource(R.string.local_logs_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
                localCrashCount?.let { count ->
                    Text(
                        if (count == 0) stringResource(R.string.local_logs_empty)
                        else pluralStringResource(R.plurals.local_logs_count, count, count),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(
                        enabled = !clearingLogs,
                        onClick = { exportLauncher.launch("miru-local-logs.txt") },
                        modifier = Modifier.testTag("about-export-logs"),
                    ) {
                        Text(stringResource(R.string.local_logs_export))
                    }
                    if ((localCrashCount ?: 0) > 0 && onClearCrashLogs != null) {
                        TextButton(
                            enabled = !clearingLogs,
                            onClick = {
                                clearingLogs = true
                                scope.launch {
                                    val remaining = withContext(Dispatchers.IO) { runCatching(onClearCrashLogs).getOrNull() }
                                    if (remaining != null) localCrashCount = remaining
                                    clearingLogs = false
                                    snackbar.showMessage(if (remaining == 0) clearedMessage else clearFailedMessage)
                                }
                            },
                            modifier = Modifier.testTag("about-clear-logs"),
                        ) {
                            Text(stringResource(R.string.local_logs_clear))
                        }
                    }
                }
            }

            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            Text(
                stringResource(R.string.open_source),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            OutlinedButton(
                onClick = { licenseListOpen = true },
                modifier = Modifier.testTag("about-bundled-licenses"),
            ) {
                Text(stringResource(R.string.bundled_licenses_button))
            }
            TextButton(onClick = { onOpenUrl("https://github.com/Ringophilia/Miru") }) {
                Text(stringResource(R.string.project_source))
            }
            TextButton(onClick = { onOpenUrl("https://github.com/Ringophilia/Miru/blob/main/LICENSE") }) {
                Text(stringResource(R.string.project_license))
            }
            TextButton(onClick = { onOpenUrl("https://github.com/Ringophilia/Miru/blob/main/third_party/README.md") }) {
                Text(stringResource(R.string.third_party_notices))
            }
            TextButton(onClick = { onOpenUrl("https://chromium.googlesource.com/chromium/src/+/HEAD/LICENSE") }) {
                Text(stringResource(R.string.chromium_license))
            }
            TextButton(onClick = { onOpenUrl("https://github.com/brave/adblock-rust") }) {
                Text(stringResource(R.string.adblock_rust_license))
            }
            TextButton(onClick = { onOpenUrl("https://source.android.com/docs/setup/about/licenses") }) {
                Text(stringResource(R.string.android_license))
            }
        }
    }

    if (licenseListOpen) {
        AlertDialog(
            onDismissRequest = { licenseListOpen = false },
            title = {
                Text(
                    stringResource(R.string.bundled_licenses_title),
                    modifier = Modifier.semantics { heading() },
                )
            },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    bundledLicenses.forEach { asset ->
                        ListItem(
                            content = { Text(stringResource(asset.titleRes)) },
                            supportingContent = { Text(asset.assetName) },
                            trailingContent = { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    licenseListOpen = false
                                    viewingLicense = asset
                                },
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { licenseListOpen = false }) {
                    Text(stringResource(R.string.close))
                }
            },
        )
    }

    viewingLicense?.let { asset ->
        BundledLicenseReaderDialog(
            context = context,
            asset = asset,
            onDismiss = { viewingLicense = null },
        )
    }
}

@Composable
private fun BundledLicenseReaderDialog(
    context: Context,
    asset: BundledLicenseAsset,
    onDismiss: () -> Unit,
) {
    var content by remember(asset.assetName) { mutableStateOf<String?>(null) }
    val unavailable = stringResource(R.string.bundled_licenses_unavailable)
    LaunchedEffect(asset.assetName) {
        content = withContext(Dispatchers.IO) {
            runCatching {
                context.assets.open("licenses/${asset.assetName}").bufferedReader(Charsets.UTF_8).use { it.readText() }
            }.getOrDefault(unavailable)
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(asset.titleRes),
                modifier = Modifier.semantics { heading() },
            )
        },
        text = {
            Column(
                Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = content ?: stringResource(R.string.bundled_licenses_loading),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.testTag("bundled-license-content"),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.close))
            }
        },
    )
}
