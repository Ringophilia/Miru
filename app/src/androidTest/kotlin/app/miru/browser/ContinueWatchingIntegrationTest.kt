// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.browser

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.miru.player.PlaybackData
import app.miru.player.PlaybackHistory
import app.miru.player.PlaybackPolicy
import app.miru.player.PlaybackProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ContinueWatchingIntegrationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val container get() = (compose.activity.application as MiruApplication).container
    private val tabs = BrowserTabFixture()
    private var oldPrivateNotificationPrompted = false

    @Before fun prepare() {
        oldPrivateNotificationPrompted = runBlocking { container.settings.settings.first().privateNotificationPrompted }
        runBlocking { container.settings.setPrivateNotificationPrompted(true) }
        val skip = compose.activity.getString(R.string.intro_skip)
        compose.waitUntil(15_000) {
            runBlocking { container.settings.settings.first().introCompleted } ||
                compose.onAllNodesWithText(skip).fetchSemanticsNodes().isNotEmpty()
        }
        if (compose.onAllNodesWithText(skip).fetchSemanticsNodes().isNotEmpty()) {
            compose.onNodeWithText(skip).performClick()
        }
        compose.waitUntil(30_000) { container.browser.state.value.ready }
        compose.runOnIdle { tabs.capture(container.browser) }
    }

    @After fun cleanup() {
        runBlocking {
            PlaybackData.clearProgress(compose.activity)
            container.settings.setPrivateNotificationPrompted(oldPrivateNotificationPrompted)
        }
        compose.runOnIdle { tabs.closeCreatedTabs(container.browser) }
    }

    @Test fun continueWatchingShowsOnRegularNtpHidesInIncognitoAndOpensPage() {
        TestPages().use { pages ->
            val targetUrl = "${pages.baseUrl}/first"
            val key = PlaybackPolicy.progressKey(targetUrl, "${pages.baseUrl}/video.mp4")
            runBlocking {
                PlaybackData.clearProgress(compose.activity)
                PlaybackHistory.get(compose.activity).progress().put(
                    PlaybackProgress(
                        key = key,
                        position = 45_000L,
                        duration = 180_000L,
                        updatedAt = System.currentTimeMillis(),
                        title = "Miru Episode 1",
                        pageUrl = targetUrl,
                        offlineId = "",
                    ),
                )
            }

            // Regular NTP shows Continue Watching card and (if device supports it) voice search button.
            compose.runOnIdle { container.browser.newTab() }
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag("ntp-continue-watching").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("ntp-continue-card-$key").assertIsDisplayed()
            compose.onNodeWithText("Miru Episode 1").assertIsDisplayed()
            compose.onNodeWithText("0:45 / 3:00").assertIsDisplayed()
            if (VoiceSearchHelper.isAvailable(compose.activity)) {
                compose.onNodeWithTag("new-tab-voice-search").assertIsDisplayed()
            }

            // Incognito NTP must NEVER expose Continue Watching or voice search.
            compose.runOnIdle { container.browser.newTab(isPrivate = true) }
            compose.waitUntil(10_000) { container.browser.state.value.selectedTab?.isPrivate == true }
            compose.waitForIdle()
            assertTrue(compose.onAllNodesWithTag("ntp-continue-watching").fetchSemanticsNodes().isEmpty())
            assertTrue(compose.onAllNodesWithTag("new-tab-voice-search").fetchSemanticsNodes().isEmpty())

            // Back to regular NTP -> tapping card navigates to its webpage.
            compose.runOnIdle { container.browser.newTab() }
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag("ntp-continue-card-$key").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("ntp-continue-card-$key").performClick()
            compose.waitUntil(20_000) {
                container.browser.state.value.selectedTab?.let { it.url == targetUrl && it.title == "Miru One" && !it.loading } == true
            }

            // Clearing playback progress hides Continue Watching on NTP immediately.
            compose.runOnIdle { container.browser.newTab() }
            runBlocking { PlaybackData.clearProgress(compose.activity) }
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag("ntp-continue-watching").fetchSemanticsNodes().isEmpty()
            }
        }
    }
}
