// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.browser.engine

import java.util.Locale
import kotlinx.coroutines.Dispatchers
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChromiumMediaTakeoverTest {
    private val page = "https://site.example/watch"
    private val stream = "https://media.example/master.m3u8"
    private val blob = "blob:https://embed.example/video"
    private val pending = mutableListOf<(String) -> Unit>()
    private val manager = ChromiumMediaManager(
        cookieFetcher = { _, _, callback -> pending += callback },
        userAgentProvider = { "Miru" },
        uiDispatcher = Dispatchers.Unconfined,
    )
    private val items get() = manager.state.value["tab"].orEmpty()

    private fun capture(url: String = stream) {
        manager.onNetworkMedia("tab", page, "", true, url, "HLS", "", -1L, "{}")
    }

    private fun report(
        url: String,
        frame: String = "top",
        at: String = page,
        width: Int = 640,
        duration: Double = 80.0,
        drm: Boolean = false,
        manifests: List<String> = emptyList(),
        paused: String? = null,
    ) {
        val videos = JSONArray()
        if (url.isNotEmpty()) {
            videos.put(
                JSONObject().put("url", url).put("kind", "VIDEO")
                    .put("duration", duration).put("width", width).put("height", 360)
                    .put("playing", true).put("drm", drm),
            )
        }
        if (paused != null) {
            videos.put(JSONObject().put("url", paused).put("kind", "VIDEO")
                .put("width", 640).put("height", 360).put("playing", false))
        }
        manager.onDomMediaEvent(
            "tab", at, "Video", true,
            JSONObject().put("frameId", frame).put("isTop", frame == "top").put("items", videos)
                .put("manifests", JSONArray(manifests)).put("pageUrl", at),
        )
    }

    @Test fun iframeSurvivesTopFrameReportsWhileWaitingForManifestAndCookies() {
        capture()
        report(blob, frame = "player")
        report("")
        pending.single()("session=fresh")
        assertTrue(items.single().canAutoTakeover)
        assertEquals("session=fresh", items.single().headers["Cookie"])
        assertTrue(items.single().isPrivate)
        report("", frame = "player")
        assertFalse(items.single().playing)
    }

    @Test fun onlyTheCapturedManifestFromThePlayingFrameCanTakeOver() {
        val unrelated = "https://other.example/preview.m3u8"
        capture(unrelated)
        capture()
        report(blob, frame = "player", manifests = listOf(stream))
        pending.first()("")
        assertFalse(items.single().canAutoTakeover)
        pending.last()("")
        assertEquals(stream, items.single { it.canAutoTakeover }.url)
        report(blob, frame = "player", manifests = listOf(stream), drm = true)
        assertTrue(items.single { it.url == stream }.drm)
        assertTrue(items.none { it.canAutoTakeover })
    }

    @Test fun sameDocumentNavigationKeepsManifestButRequiresNewPlaybackReport() {
        capture()
        pending.single()("")
        report(blob)
        assertTrue(items.single().canAutoTakeover)
        val second = "$page/second"
        manager.onSameDocumentNavigation("tab", second)
        assertFalse(items.single().canAutoTakeover)
        report(blob, at = second)
        assertTrue(items.single().canAutoTakeover)
        assertEquals(second, items.single().pageUrl)
        report(blob, at = second, duration = 0.0)
        assertFalse(items.single().canAutoTakeover)
    }

    @Test fun decodedExtensionlessVideoIsRecognizedWhenDimensionsArrive() {
        val endpoint = "https://media.example/play?id=1"
        report(endpoint, width = 0)
        assertTrue(items.none { it.canAutoTakeover })
        report(endpoint)
        assertTrue(items.single().canAutoTakeover)
        report("https://media.example/segment.m4s")
        assertTrue(items.none { it.canAutoTakeover })
    }

    @Test fun lateCookieCallbacksCannotReviveClosedOrNavigatedTabs() {
        capture()
        manager.onNavigation("tab")
        pending.first()("old=1")
        assertTrue(items.isEmpty())
        capture()
        manager.retainTabs(emptySet())
        pending.last()("private=1")
        assertTrue(items.isEmpty())
    }

    @Test fun playingEpisodeKeepsItsExactQueryEvenAfterASecondCapture() {
        val first = "https://media.example/play?id=1"
        val second = "https://media.example/play?id=2"
        report(first, paused = second)
        assertEquals(first, items.single { it.canAutoTakeover }.url)
        manager.onNetworkMedia("tab", page, "", true, second, "VIDEO", "video/mp4", -1L,
            """{"Authorization":"other"}""")
        pending.single()("")
        val playing = items.single { it.canAutoTakeover }
        assertEquals(first, playing.url)
        assertTrue(playing.headers.isEmpty())
    }

    @Test fun blobCannotBorrowAnotherFramesStreamOrAnEarlierEpisode() {
        capture()
        pending.single()("")
        report(blob, frame = "player")
        assertTrue(items.single().canAutoTakeover)
        report("", frame = "player")
        report(blob, frame = "other")
        assertFalse(items.single().canAutoTakeover)
        manager.onSameDocumentNavigation("tab", "$page/next")
        report("$blob-next", frame = "player", at = "$page/next")
        assertFalse(items.single().canAutoTakeover)
    }

    @Test fun previewAndAmbiguousPlaylistsDoNotTakeOverAnUnrelatedBlob() {
        capture("https://media.example/preview.mp4")
        pending.single()("")
        report(blob)
        assertFalse(items.single().canAutoTakeover)
        val second = "https://media.example/preload.m3u8"
        capture(stream)
        capture(second)
        report(blob, manifests = listOf(second, stream), paused = "$blob-preview")
        pending[1]("")
        report(blob, manifests = listOf(second, stream))
        assertTrue(items.none { it.canAutoTakeover })
        pending[2]("")
        report(blob, manifests = listOf(second, stream))
        assertTrue(items.none { it.canAutoTakeover })
    }

    @Test fun restoreScriptOnlyResumesItsOwnUnchangedElement() {
        val script = ChromiumPageScripts.pageAgentScript(true, 2f)
        assertTrue(script.contains("lastPaused.token !== token"))
        assertTrue(script.contains("srcOf(lastPaused.element) === lastPaused.url"))
        assertTrue(ChromiumPageScripts.prepareMediaScript(blob, "attempt1", "player").contains("attempt1"))
        assertTrue(ChromiumPageScripts.restoreMediaScript("attempt1").contains("attempt1"))
    }

    @Test fun scriptNumbersDoNotDependOnPhoneLanguage() {
        val original = Locale.getDefault()
        try {
            for (locale in listOf(Locale.GERMANY, Locale.forLanguageTag("ar-EG"))) {
                Locale.setDefault(locale)
                assertTrue(ChromiumPageScripts.pageAgentScript(true, 2.5f).contains("holdSpeed: 2.50"))
                assertTrue(ChromiumPageScripts.webHoldConfigScript(true, 2.5f).contains("holdSpeed: 2.50"))
            }
        } finally {
            Locale.setDefault(original)
        }
    }
}
