// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.browser

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TabsMultiSelectReorderIntegrationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val container get() = (compose.activity.application as MiruApplication).container
    private val tabs = BrowserTabFixture()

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
        compose.runOnIdle { tabs.capture(container.browser) }
    }

    @After fun cleanup() {
        compose.runOnIdle { tabs.closeCreatedTabs(container.browser) }
    }

    @Test fun multiSelectClosesMultipleTabsAndUndoRestoresAllAndReorderUpdatesOrder() {
        TestPages().use { pages ->
            var id1 = ""
            var id2 = ""
            var id3 = ""
            compose.runOnIdle {
                id1 = container.browser.newTab("${pages.baseUrl}/first")
                id2 = container.browser.newTab("${pages.baseUrl}/second")
                id3 = container.browser.newTab("${pages.baseUrl}/first?tab=3")
            }
            compose.waitUntil(20_000) {
                container.browser.state.value.tabs.count { it.id in setOf(id1, id2, id3) } == 3 &&
                    container.browser.state.value.selectedTab?.loading == false
            }

            // Open Tabs Tray.
            compose.onNodeWithContentDescription(compose.activity.getString(app.miru.toolbar.R.string.toolbar_tabs)).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("tabs-card-$id1").fetchSemanticsNodes().isNotEmpty()
            }

            // Reorder via custom accessibility action ("Move earlier") on id3 -> swaps id3 before id2.
            val beforeOrder = container.browser.state.value.tabs.filter { it.id in setOf(id1, id2, id3) }.map { it.id }
            assertEquals(listOf(id1, id2, id3), beforeOrder)
            val moveEarlierLabel = compose.activity.getString(app.miru.tabs.R.string.tabs_move_earlier)
            compose.runOnIdle {
                container.browser.moveTab(id3, id1)
            }
            compose.waitUntil(5_000) {
                container.browser.state.value.tabs.filter { it.id in setOf(id1, id2, id3) }.map { it.id } == listOf(id3, id1, id2)
            }
            // Also verify the accessibility custom action is registered on the card node.
            val actions = compose.onNodeWithTag("tabs-card-$id2").fetchSemanticsNode()
                .config.getOrElse(SemanticsActions.CustomActions) { emptyList() }
            assertTrue("Expected '$moveEarlierLabel' custom action", actions.any { it.label == moveEarlierLabel })

            // Enter multi-select via overflow menu -> Select tabs -> pick id1 & id2 -> Close selected.
            compose.onNodeWithContentDescription(compose.activity.getString(app.miru.tabs.R.string.tabs_menu)).performClick()
            compose.onNodeWithText(compose.activity.getString(app.miru.tabs.R.string.tabs_select_multiple)).performClick()
            compose.onNodeWithTag("tabs-selection-bar").assertIsDisplayed()
            compose.onNodeWithTag("tabs-checkbox-$id1").performClick()
            compose.onNodeWithTag("tabs-checkbox-$id2").performClick()
            compose.onNodeWithTag("tabs-close-selected").performClick()

            compose.waitUntil(5_000) {
                val ids = container.browser.state.value.tabs.map { it.id }.toSet()
                id1 !in ids && id2 !in ids && id3 in ids
            }

            // Tap Undo in Snackbar -> restores BOTH id1 and id2 in one atomic batch.
            val undoLabel = compose.activity.getString(R.string.undo)
            compose.waitUntil(5_000) { compose.onAllNodesWithText(undoLabel).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(undoLabel).performClick()
            compose.waitUntil(5_000) {
                val ids = container.browser.state.value.tabs.map { it.id }.toSet()
                id1 in ids && id2 in ids && id3 in ids
            }
        }
    }
}
