// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.browser

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AboutDiagnosticsIntegrationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val container get() = (compose.activity.application as MiruApplication).container

    @Before fun prepare() {
        val skip = compose.activity.getString(R.string.intro_skip)
        compose.waitUntil(15_000) {
            runBlocking { container.settings.settings.first().introCompleted } ||
                compose.onAllNodesWithText(skip).fetchSemanticsNodes().isNotEmpty()
        }
        if (compose.onAllNodesWithText(skip).fetchSemanticsNodes().isNotEmpty()) {
            compose.onNodeWithText(skip).performClick()
        }
        compose.waitUntil(30_000) { container.browser.state.value.ready }
        LocalCrashLogs.clear(compose.activity)
    }

    @After fun cleanup() {
        LocalCrashLogs.clear(compose.activity)
        runBlocking { container.settings.setNtpShowContinueWatching(true) }
    }

    @Test fun aboutShowsEngineVersionOfflineLicensesAndRedactedCrashLogs() {
        // Record one local crash containing a secret URL + cookie to verify redaction and clear UI.
        LocalCrashLogs.record(
            context = compose.activity,
            versionName = BuildConfig.VERSION_NAME,
            threadName = "test-worker",
            throwable = RuntimeException("Failed https://private.example.test/secret?tok=1 Cookie: sid=xyz"),
        )
        assertEquals(1, LocalCrashLogs.summary(compose.activity).count)
        val report = LocalCrashLogs.buildExportText(
            context = compose.activity,
            versionName = BuildConfig.VERSION_NAME,
            engineVersion = EngineBootstrap.ENGINE_VERSION,
            adblockVersion = "adblock-rust",
        )
        assertTrue(report.contains(EngineBootstrap.ENGINE_VERSION))
        assertFalse(report.contains("private.example.test"))
        assertFalse(report.contains("sid=xyz"))

        // Navigate Menu -> Settings -> About Miru.
        compose.onNodeWithContentDescription(compose.activity.getString(app.miru.toolbar.R.string.toolbar_menu)).performClick()
        compose.onNodeWithText(compose.activity.getString(app.miru.menu.R.string.menu_settings)).performClick()
        compose.onNodeWithText(compose.activity.getString(app.miru.settings.R.string.about)).performScrollTo().performClick()

        compose.onNodeWithTag("about-engine-version").assertIsDisplayed()
        compose.onNodeWithTag("about-export-logs").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("about-clear-logs").performScrollTo().performClick()
        compose.waitUntil(5_000) { LocalCrashLogs.summary(compose.activity).count == 0 }

        // Open bundled offline licenses viewer and verify NOTICE.txt renders offline.
        compose.onNodeWithTag("about-bundled-licenses").performScrollTo().performClick()
        compose.onNodeWithText(compose.activity.getString(app.miru.settings.R.string.license_doc_notice)).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("bundled-license-content").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("bundled-license-content").assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(app.miru.settings.R.string.close)).performClick()
    }
}
