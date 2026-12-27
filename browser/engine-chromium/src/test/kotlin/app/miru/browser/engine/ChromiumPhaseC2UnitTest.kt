// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.browser.engine

import app.miru.adblock.rust.RustAdblockEngine
import app.miru.browser.engine.chromium.R
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.CoroutineContext

class ChromiumPhaseC2UnitTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    // Load the same translated entries that Android resolves in production.
    private fun titlesFor(language: String): (Int) -> String {
        val directory = if (language == "zh") "values-b+zh+Hans" else "values"
        val file = File("src/main/res/$directory/locale_strings.xml")
        val strings = javax.xml.parsers.DocumentBuilderFactory.newInstance()
            .newDocumentBuilder().parse(file).getElementsByTagName("string")
        val titles = (0 until strings.length).associate { index ->
            val entry = strings.item(index)
            val name = entry.attributes.getNamedItem("name").nodeValue
            R.string::class.java.getField(name).getInt(null) to entry.textContent
        }
        return { titles.getValue(it) }
    }

    @Test fun elementPickerUsesEscapedLocalizedLabelsAndExplicitDirection() {
        val script = ChromiumPageScripts.elementPickerScript("Choose \"this\" item", "Don't", "حظر", true)
        assertTrue(script.contains("bar.dir = 'rtl'"))
        assertTrue(script.contains("label.textContent = " + JSONObject.quote("Choose \"this\" item")))
        assertTrue(script.contains("btnConfirm.textContent = \"حظر\""))
    }

    @Test fun startupReadsEachListOnceAndBurstCountersAreWrittenByOneIoWorker() {
        val work = ArrayDeque<Runnable>()
        val io = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) { work.addLast(block) }
        }
        fun drain() { while (work.isNotEmpty()) work.removeFirst().run() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val root = tempFolder.newFolder("adblock-io")
        val config = File(root, "adblock/config.json")
        val reads = mutableListOf<String>()
        try {
            val manager = ChromiumAdblockManager(
                filesDir = root,
                defaultLocaleLanguage = "zh",
                resolveTitle = titlesFor("zh"),
                assetReader = { reads += it; File("src/main/assets", it).readText() },
                scope = scope,
                runtimeSink = RecordingAdblockSink(),
                ioDispatcher = io,
            )
            manager.initializeSync()
            assertTrue(reads.isNotEmpty())
            assertEquals(reads.distinct(), reads)
            drain()
            repeat(120) { manager.recordBlocked() }
            manager.setEnabled(false)
            manager.setSiteAllowed("trusted.example", true)
            assertEquals(120L, manager.totalBlocked)
            assertFalse(manager.isEnabled)
            assertFalse(config.exists())
            assertEquals(1, work.size)
            drain()
            val saved = JSONObject(config.readText())
            assertEquals(120L, saved.getLong("totalBlocked"))
            assertFalse(saved.getBoolean("enabled"))
            assertEquals("trusted.example", saved.getJSONArray("allowedHosts").getString(0))
        } finally {
            scope.cancel()
            drain()
        }
    }

    @Test
    fun adblockManagerLoadsBundledListsCachesSnapshotAndBlocksTrackers() {
        val assetDir = File("src/main/assets")
        val sink = RecordingAdblockSink()
        val filesDir = tempFolder.newFolder("app-files")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val manager = ChromiumAdblockManager(
                filesDir = filesDir,
                defaultLocaleLanguage = "zh",
                resolveTitle = titlesFor("zh"),
                assetReader = { rel -> File(assetDir, rel).readText(Charsets.UTF_8) },
                scope = scope,
                runtimeSink = sink,
                ioDispatcher = Dispatchers.Unconfined,
            )
            manager.initializeSync()

            assertTrue("Snapshot should be serialized and cached on disk", File(filesDir, "adblock/engine.dat").length() > 0L)
            assertEquals(1, sink.snapshots.size)
            val state = manager.state.value
            assertEquals(7, state.filterLists.size)
            assertTrue(state.filterLists.all { it.enabled })
            assertTrue(state.filterLists.filter { it.id in setOf("miru-core", "miru-privacy", "miru-hosts", "miru-cn") }.all { it.ruleCount > 0 })
            assertTrue(state.filterLists.first { it.id == "miru-core" }.title.contains("通用广告拦截"))

            // Verify bundled default lists cover major ad/tracker/Chinese-ad categories.
            RustAdblockEngine.fromSnapshot(sink.snapshots.last()).use { engine ->
                assertTrue(engine.checkNetworkRequest("https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js", "https://example.com/", "script").blocked)
                assertTrue(engine.checkNetworkRequest("https://www.google-analytics.com/analytics.js", "https://example.com/", "script").blocked)
                assertTrue(engine.checkNetworkRequest("https://cpro.baidu.com/cpro/ui/c.js", "https://news.example.cn/", "script").blocked)
                assertTrue(engine.checkNetworkRequest("https://gdt.qq.com/qschema/ad.js", "https://news.example.cn/", "script").blocked)
                assertTrue(engine.checkNetworkRequest("https://browser.sentry-cdn.com/7.0.0/bundle.min.js", "https://example.com/", "script").blocked)
                assertTrue(engine.checkNetworkRequest("http://127.0.0.1:8080/pagead.js", "http://127.0.0.1:8080/page", "script").blocked)
                assertFalse(engine.checkNetworkRequest("https://example.com/main.js", "https://example.com/", "script").blocked)
                val cosmetic = engine.cosmeticResources("https://example.com/")
                assertTrue(cosmetic.hideSelectors.contains("div.ad-banner"))
                assertTrue(cosmetic.hideSelectors.contains("[data-ad-slot]"))
            }

            // Add custom element-picker style rule + site exception and verify persistence across restart.
            assertTrue(manager.addCustomRule("example.com###picked-banner"))
            assertTrue(manager.setSiteAllowed("trusted.example", true))

            RustAdblockEngine.fromSnapshot(sink.snapshots.last()).use { engine ->
                assertTrue(engine.cosmeticResources("https://example.com/").hideSelectors.contains("#picked-banner"))
            }

            val sink2 = RecordingAdblockSink()
            val restarted = ChromiumAdblockManager(
                filesDir = filesDir,
                defaultLocaleLanguage = "en",
                resolveTitle = titlesFor("en"),
                // The cache key includes the current bundled rules as well as user rules.
                assetReader = { rel -> File(assetDir, rel).readText(Charsets.UTF_8) },
                scope = scope,
                runtimeSink = sink2,
                ioDispatcher = Dispatchers.Unconfined,
            )
            restarted.initializeSync()
            assertEquals(1, sink2.snapshots.size)
            RustAdblockEngine.fromSnapshot(sink2.snapshots.single()).use { engine ->
                assertTrue(engine.checkNetworkRequest("https://www.google-analytics.com/analytics.js", "https://example.com/", "script").blocked)
                assertTrue(engine.cosmeticResources("https://example.com/").hideSelectors.contains("#picked-banner"))
            }
            assertTrue(restarted.isSiteAllowed("sub.trusted.example"))
            assertEquals(listOf("example.com###picked-banner"), restarted.state.value.customRules)
            assertEquals(listOf("trusted.example"), sink2.allowedHosts.toList())
            assertEquals("EasyList (General ads)", restarted.state.value.filterLists.first { it.id == "miru-core" }.title)
            assertFalse("English titles must not contain Chinese characters", restarted.state.value.filterLists.any { it.title.any { ch -> ch in '\u4e00'..'\u9fff' } })

            // Auto-refresh schedules when enabled lists have never been fetched and obeys retry backoff.
            val t0 = 1_700_000_000_000L
            val offlineClient = okhttp3.OkHttpClient.Builder()
                .addInterceptor { chain ->
                    okhttp3.Response.Builder()
                        .request(chain.request())
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(503)
                        .message("Offline test")
                        .body("".toResponseBody(null))
                        .build()
                }
                .build()
            val autoMgr = ChromiumAdblockManager(
                filesDir = tempFolder.newFolder("auto-refresh"),
                defaultLocaleLanguage = "en",
                resolveTitle = titlesFor("en"),
                assetReader = { rel -> File(assetDir, rel).readText(Charsets.UTF_8) },
                scope = scope,
                runtimeSink = RecordingAdblockSink(),
                httpClient = offlineClient,
                ioDispatcher = Dispatchers.Unconfined,
            )
            autoMgr.initializeSync()
            assertTrue("First call should attempt auto-refresh", autoMgr.maybeAutoRefreshLists(t0))
            assertFalse("Retry backoff must suppress immediate repeat", autoMgr.maybeAutoRefreshLists(t0 + 60_000L))
            assertTrue("Backoff expires after 30 minutes", autoMgr.maybeAutoRefreshLists(t0 + 31L * 60_000L))

            // Downloaded remote list must remain strictly additive over bundled baseline rules,
            // and restoreDefaultRulesForTesting must revert to the clean offline baseline.
            val mergeDir = tempFolder.newFolder("merge-baseline")
            val mergeSink = RecordingAdblockSink()
            val remoteClient = okhttp3.OkHttpClient.Builder()
                .addInterceptor { chain ->
                    okhttp3.Response.Builder()
                        .request(chain.request())
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("||remote-tracker.example^\n@@://127.0.0.1\$generichide\n".toResponseBody(null))
                        .build()
                }
                .build()
            val mergeMgr = ChromiumAdblockManager(
                filesDir = mergeDir,
                defaultLocaleLanguage = "en",
                resolveTitle = titlesFor("en"),
                assetReader = { rel -> File(assetDir, rel).readText(Charsets.UTF_8) },
                scope = scope,
                runtimeSink = mergeSink,
                httpClient = remoteClient,
                ioDispatcher = Dispatchers.Unconfined,
            )
            mergeMgr.initializeSync()
            mergeMgr.refreshLists()
            RustAdblockEngine.fromSnapshot(mergeSink.snapshots.last()).use { engine ->
                assertTrue("Remote rule must be active", engine.checkNetworkRequest("https://remote-tracker.example/t.js", "https://example.com/", "script").blocked)
                assertTrue("Bundled baseline rule must survive remote update", engine.checkNetworkRequest("http://127.0.0.1:8080/ads/custom_ads.js", "http://127.0.0.1:8080/page", "script").blocked)
                assertTrue("Upstream EasyList generichide applies on 127.0.0.1", engine.cosmeticResources("http://127.0.0.1:8080/ads").genericHide)
            }
            mergeMgr.restoreDefaultRulesForTesting()
            RustAdblockEngine.fromSnapshot(mergeSink.snapshots.last()).use { engine ->
                assertFalse("Test reset must clear downloaded lists so 127.0.0.1 cosmetic fixtures stay deterministic", engine.cosmeticResources("http://127.0.0.1:8080/ads").genericHide)
                assertTrue(engine.cosmeticResources("http://127.0.0.1:8080/ads").hideSelectors.contains("div#ad-slot"))
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun mediaManagerMergesDomStateSanitizesHeadersAndEnforcesDrmAndPrivacy() = runBlocking {
        val cookieCalls = CopyOnWriteArrayList<Pair<Boolean, String>>()
        val manager = ChromiumMediaManager(
            cookieFetcher = { isPrivate, url, cb ->
                cookieCalls += isPrivate to url
                cb(if (isPrivate) "priv=1" else "sess=fresh_cookie")
            },
            userAgentProvider = { "MiruTest/Chrome159" },
            uiDispatcher = Dispatchers.Unconfined,
        )

        manager.onNetworkMedia(
            tabId = "tab-1",
            pageUrl = "https://video.example/watch",
            title = "Episode 1",
            isPrivate = false,
            url = "https://cdn.example/live/master.m3u8?token=abc",
            kind = "HLS",
            mimeType = "application/vnd.apple.mpegurl",
            contentLength = -1L,
            headersJson = """{"Referer":"https://video.example/watch","X-Evil":"drop","Authorization":"Bearer tok"}""",
        )

        val event = JSONObject(
            """{
                "kind":"dom_media",
                "event":"play",
                "pageUrl":"https://video.example/watch",
                "title":"Episode 1 HD",
                "items":[{"url":"blob:https://video.example/1234","kind":"VIDEO","duration":125.5,"position":42.25,"width":1920,"height":1080,"playing":true,"drm":false}]
            }""",
        )
        manager.onDomMediaEvent("tab-1", "https://video.example/watch", "", false, event)

        val detected = manager.state.value["tab-1"].orEmpty().single()
        assertEquals(42.25, detected.position, 0.01)
        assertEquals(1920, detected.width)
        assertEquals(1080, detected.height)
        assertTrue(detected.playing)
        assertEquals("https://video.example/watch", detected.headers["Referer"])
        assertEquals("Bearer tok", detected.headers["Authorization"])
        assertFalse(detected.headers.containsKey("X-Evil"))

        val prepared = manager.prepareMedia("tab-1", null, "https://video.example/watch", detected.id)
        assertNotNull(prepared)
        assertEquals(42_250L, prepared!!.positionMs)
        assertEquals("sess=fresh_cookie", prepared.headers["Cookie"])
        assertEquals("MiruTest/Chrome159", prepared.headers["User-Agent"])

        val dlHeaders = manager.downloadHeaders(detected.url, detected.pageUrl)
        assertEquals("sess=fresh_cookie", dlHeaders?.get("Cookie"))

        // DRM marking blocks handoff cleanly.
        val drmEvent = JSONObject(
            """{
                "kind":"dom_media",
                "event":"encrypted",
                "pageUrl":"https://video.example/watch",
                "title":"Episode 1 HD",
                "items":[{"url":"blob:https://video.example/1234","kind":"VIDEO","duration":125.5,"position":42.25,"width":1920,"height":1080,"playing":true,"drm":true}]
            }""",
        )
        manager.onDomMediaEvent("tab-1", "https://video.example/watch", "", false, drmEvent)
        assertNull(manager.prepareMedia("tab-1", null, "https://video.example/watch", detected.id))

        manager.onNavigation("tab-1")
        assertTrue(manager.state.value["tab-1"].isNullOrEmpty())
        assertTrue(cookieCalls.none { it.first })

        // Verify sub-iframe HTTP <video> DOM event preserves C++ network-captured Referer header.
        manager.onNetworkMedia(
            tabId = "tab-2",
            pageUrl = "https://host.example/watch",
            title = "Subframe Page",
            isPrivate = false,
            url = "https://cdn.example/clip.mp4",
            kind = "VIDEO",
            mimeType = "video/mp4",
            contentLength = 1_500_000L,
            headersJson = """{"Referer":"https://host.example/embed"}""",
        )
        val subEvent = JSONObject(
            """{
                "kind":"dom_media",
                "event":"seeked",
                "isTop":false,
                "pageUrl":"https://host.example/embed",
                "title":"Subframe Player",
                "items":[{"url":"https://cdn.example/clip.mp4","kind":"VIDEO","duration":60.0,"position":12.0,"width":1280,"height":720,"playing":false,"drm":false}]
            }""",
        )
        manager.onDomMediaEvent("tab-2", "https://host.example/watch", "Subframe Page", false, subEvent)
        val merged = manager.state.value["tab-2"].orEmpty().single()
        assertEquals("https://host.example/embed", merged.headers["Referer"])
        assertEquals(12.0, merged.position, 0.01)
    }

    @Test
    fun tabBlockedLogCapsEntriesNewestFirstAndClearsPerTab() {
        val log = TabBlockedLog(maxPerTab = 3)
        log.record("t1", "https://a.example/1.js")
        log.record("t1", "https://b.example/2.js")
        log.record("t1", "https://c.example/3.js")
        log.record("t1", "https://d.example/4.js")
        log.record("t2", "https://priv.example/ad.js")

        assertEquals(
            listOf("https://d.example/4.js", "https://c.example/3.js", "https://b.example/2.js"),
            log.recentFor("t1"),
        )
        log.clearTab("t2")
        assertTrue(log.recentFor("t2").isEmpty())
        assertEquals(3, log.recentFor("t1").size)
    }

    private class RecordingAdblockSink : RuntimeAdblockSink {
        val snapshots = mutableListOf<ByteArray>()
        val allowedHosts = linkedSetOf<String>()
        var adblockEnabled = true

        override fun setSnapshot(snapshot: ByteArray): Boolean {
            snapshots += snapshot
            return true
        }

        override fun setRules(rulesText: String) = Unit
        override fun setEnabled(enabled: Boolean) { adblockEnabled = enabled }
        override fun setSiteAllowed(host: String, allowed: Boolean) {
            if (allowed) allowedHosts.add(host) else allowedHosts.remove(host)
        }
    }
}
