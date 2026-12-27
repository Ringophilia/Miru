// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.browser

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.miru.downloads.DownloadConfirmSheet
import app.miru.downloads.DownloadCoordinator
import app.miru.downloads.DownloadRequest
import app.miru.downloads.DownloadSettingsScreen
import app.miru.downloads.R as DownloadsR
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise both real pickers without opening the system file manager or granting any URI. */
@RunWith(AndroidJUnit4::class)
class DownloadFolderPickerTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val denied get() = context.getString(DownloadsR.string.download_folder_denied)
    private var cancel = false
    private val owner = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                assertEquals(Intent.ACTION_OPEN_DOCUMENT_TREE, contract.createIntent(context, input).action)
                if (cancel) dispatchResult(requestCode, Activity.RESULT_CANCELED, null)
                else dispatchResult(requestCode, Activity.RESULT_OK,
                    Intent().setData("content://app.miru.unavailable/tree/Denied".toUri()))
            }
        }
    }

    @Test fun settingsKeepPreviousLocationIfProviderDoesNotGivePersistableAccess() {
        val coordinator = DownloadCoordinator.get(context)
        val before = coordinator.settings.value.directoryUri
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                DownloadSettingsScreen(coordinator, onBack = {})
            }
        }
        checkRejectedAndCancelled(context.getString(DownloadsR.string.download_location))
        assertEquals(before, coordinator.settings.value.directoryUri)
    }

    @Test fun downloadConfirmationKeepsItsFolderWhenSelectionFailsOrIsCancelled() {
        val request = DownloadRequest("https://example.org/test", directoryUri = "content://app.miru.test/tree/Previous")
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                DownloadConfirmSheet(request, onDismiss = {}, onConfirm = { error("Unexpected download") })
            }
        }
        checkRejectedAndCancelled("Previous")
    }

    private fun checkRejectedAndCancelled(label: String) {
        compose.onNodeWithText(label).performClick()
        compose.onNodeWithText(denied).assertIsDisplayed()
        cancel = true
        compose.onNodeWithText(label).performClick()
        compose.onNodeWithText(denied).assertDoesNotExist()
        compose.onNodeWithText(label).assertIsDisplayed()
        compose.onNodeWithText("Denied").assertDoesNotExist()
    }
}
