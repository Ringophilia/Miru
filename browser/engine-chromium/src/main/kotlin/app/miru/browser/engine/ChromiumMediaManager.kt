// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.browser.engine

import app.miru.chromium.engine.MiruChromiumRuntime
import app.miru.chromium.engine.MiruChromiumTab
import app.miru.media.DetectedMedia
import app.miru.media.MediaIndex
import app.miru.media.MediaSnifferClassifier
import app.miru.media.MediaSnifferCoordinator
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.resume

/**
 * Coordinates C++ network-layer media detections, isolated-world DOM metadata/handoff,
 * web long-press speed control, and profile-isolated `CookieManager` header injection.
 */
internal class ChromiumMediaManager(
    private val cookieFetcher: (isPrivate: Boolean, url: String, onResult: (String) -> Unit) -> Unit =
        { priv, url, cb -> MiruChromiumRuntime.getCookiesForUrl(priv, url, cb) },
    private val userAgentProvider: () -> String = MiruChromiumRuntime::getUserAgent,
    private val uiDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
) {
    internal data class DomMediaInfo(
        val frameId: String,
        val manifests: List<String>,
        val url: String,
        val key: String?,
        val kind: String,
        val duration: Double,
        val position: Double,
        val width: Int,
        val height: Int,
        val playing: Boolean,
        val drm: Boolean,
    )

    // Both Chromium callbacks and DOM events arrive on the UI thread. The Page identity also
    // fences off cookie callbacks that finish after navigation or after a private tab closes.
    private class Page(var url: String) {
        val frames = linkedMapOf<String, List<DomMediaInfo>>()
        var targets = emptyMap<String, DomMediaInfo>()
        val captures = mutableMapOf<String, String>()
        val owners = mutableMapOf<String, Pair<String, String>>()
        var handoff: String? = null
    }

    private val index = MediaIndex()
    private val coordinator = MediaSnifferCoordinator()
    private val pages = mutableMapOf<String, Page>()
    private val hintChannel = Channel<Pair<String, Boolean>>(Channel.CONFLATED)

    val state: StateFlow<Map<String, List<DetectedMedia>>> = index.state
    val hints: Flow<Pair<String, Boolean>> = hintChannel.receiveAsFlow()

    fun onNavigation(tabId: String) {
        pages.remove(tabId)
        coordinator.onNavigation(tabId)
        index.clear(tabId)
    }

    fun onSameDocumentNavigation(tabId: String, pageUrl: String) {
        val page = pages[tabId] ?: return
        page.url = pageUrl
        coordinator.onSameDocumentNavigation(tabId, pageUrl)
        // Keep network captures for MSE, but require a fresh player snapshot at the new URL.
        page.frames.clear()
        mergeDomIntoTab(tabId, page, "")
    }

    fun retainTabs(activeTabIds: Set<String>) {
        pages.keys.retainAll(activeTabIds)
        coordinator.retainTabs(activeTabIds)
        index.retain(activeTabIds)
    }

    fun onNetworkMedia(
        tabId: String,
        pageUrl: String,
        title: String,
        isPrivate: Boolean,
        url: String,
        kind: String,
        mimeType: String,
        contentLength: Long,
        headersJson: String,
    ) {
        if (kind.isEmpty() &&
            MediaSnifferClassifier.classify(url, mimeType.ifEmpty { null }, contentLength.takeIf { it >= 0 }) == null
        ) {
            return
        }
        val page = pages.getOrPut(tabId) { Page(pageUrl) }
        val capturedAt = page.url
        val headers = parseHeadersJson(headersJson)
        fun capture(cookie: String) {
            if (pages[tabId] !== page) return
            val entry = coordinator.onNetworkMedia(
                tabId = tabId,
                pageUrl = page.url,
                title = title,
                isPrivate = isPrivate,
                mediaUrl = url,
                contentType = mimeType.ifEmpty { null },
                contentLength = contentLength.takeIf { it >= 0 },
                headers = if (cookie.isBlank()) headers else headers + ("Cookie" to cookie),
            )
            if (entry != null) {
                val sources = coordinator.state.value[tabId].orEmpty().mapTo(mutableSetOf()) { it.url }
                page.captures.keys.retainAll(sources)
                page.owners.keys.retainAll(sources)
                page.captures[entry.url] = capturedAt
                mergeDomIntoTab(tabId, page, title)
            }
        }
        if (headers.keys.any { it.equals("cookie", ignoreCase = true) }) {
            capture("")
        } else {
            cookieFetcher(isPrivate, url, ::capture)
        }
    }

    fun onDomMediaEvent(
        tabId: String,
        tabUrl: String,
        tabTitle: String,
        isPrivate: Boolean,
        eventJson: JSONObject,
    ) {
        val isTop = eventJson.optBoolean("isTop", true)
        val reportedPage = eventJson.optString("pageUrl")
        if (isTop && reportedPage.isNotBlank() && tabUrl.isNotBlank() &&
            reportedPage.substringBefore('#') != tabUrl.substringBefore('#')
        ) {
            return
        }
        val effectiveTitle = eventJson.optString("title").ifBlank { tabTitle }
        val page = pages.getOrPut(tabId) { Page(tabUrl) }
        val frameId = eventJson.optString("frameId")
        val frameKey = if (isTop) "top" else frameId.ifBlank { reportedPage }
        val manifestUrls = eventJson.optJSONArray("manifests")
        val manifests = if (manifestUrls == null) emptyList() else {
            (0 until minOf(manifestUrls.length(), 8)).mapNotNull {
                manifestUrls.optString(it).takeIf { url -> MediaSnifferClassifier.dedupKey(url) != null }
            }
        }
        val array = eventJson.optJSONArray("items") ?: JSONArray()
        val domList = buildList {
            for (i in 0 until minOf(array.length(), 32)) {
                val obj = array.optJSONObject(i) ?: continue
                val rawUrl = obj.optString("url")
                if (rawUrl.isBlank()) continue
                add(
                    DomMediaInfo(
                        frameId = frameId,
                        manifests = manifests,
                        url = rawUrl,
                        key = MediaSnifferClassifier.dedupKey(rawUrl),
                        kind = obj.optString("kind", "VIDEO"),
                        duration = obj.optDouble("duration", 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                        position = obj.optDouble("position", 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                        width = obj.optInt("width", 0).coerceIn(0, 32768),
                        height = obj.optInt("height", 0).coerceIn(0, 32768),
                        playing = obj.optBoolean("playing", false),
                        drm = obj.optBoolean("drm", false),
                    ),
                )
            }
        }
        page.frames.remove(frameKey)
        if (domList.isNotEmpty()) {
            page.frames[frameKey] = domList
            if (page.frames.size > 32) page.frames.remove(page.frames.keys.first())
        }
        domList.forEach { dom ->
            if (dom.key != null && (dom.duration > 0.0 || dom.width > 0 || dom.playing) &&
                coordinator.state.value[tabId].orEmpty().none { it.id == dom.key }
            ) {
                coordinator.onNetworkMedia(
                    tabId = tabId,
                    pageUrl = page.url,
                    title = effectiveTitle,
                    isPrivate = isPrivate,
                    mediaUrl = dom.url,
                    decodedVideo = dom.kind == "VIDEO" && dom.width > 0 && dom.height > 0,
                )
            }
        }
        mergeDomIntoTab(tabId, page, effectiveTitle)
        val eventName = eventJson.optString("event")
        if ((eventName == "play" || eventName == "fullscreen") &&
            index.state.value[tabId].orEmpty().any { it.playableVideo }
        ) {
            hintChannel.trySend(tabId to (eventName == "fullscreen"))
        }
    }

    private fun mergeDomIntoTab(tabId: String, page: Page, title: String) {
        val current = coordinator.state.value[tabId].orEmpty()
        val domList = page.frames.values.flatten().sortedByDescending { it.playing }
        val targets = mutableMapOf<String, DomMediaInfo>()
        for (dom in domList) dom.key?.let { targets.putIfAbsent(it, dom) }
        val blobs = domList.filter { it.kind == "VIDEO" && it.url.startsWith("blob:") }
        val candidates = current.filter { it.playableVideo && it.id !in targets }
        val streams = candidates.filter { it.kind == "HLS" || it.kind == "DASH" }
        for (blob in blobs) {
            // Only associate one captured source with a blob. A preview, a second iframe
            // or a background audio element must not inherit another video's playing state.
            val owner = blob.frameId to blob.url
            val eligible = streams.filter {
                val bound = page.owners[it.url]
                if (bound != null) bound == owner else page.captures[it.url] == page.url
            }
            val match = if (blob.manifests.isNotEmpty()) {
                // Resource timing belongs to the frame, not to an individual element.
                val hits = eligible.filter { it.url in blob.manifests }
                hits.singleOrNull { page.owners[it.url] == owner }
                    ?: hits.singleOrNull()?.takeIf {
                        blob.manifests.distinct().size == 1 && blobs.count { b -> b.frameId == blob.frameId } == 1
                    }
            } else if (blobs.size == 1) {
                eligible.singleOrNull()
            } else null
            if (match != null) {
                targets.putIfAbsent(match.id, blob)
                page.owners[match.url] = owner
            }
        }
        page.targets = targets
        val previous = index.state.value[tabId].orEmpty().associateBy { it.id }
        val updated = current.map { item ->
            val dom = targets[item.id]
            // Dedup keys omit query parameters, but different episodes can share a path.
            val source = dom?.takeIf { it.key != null }?.url ?: item.url
            val old = previous[item.id]?.takeIf { it.url == source }
            DetectedMedia(
                id = item.id,
                tabId = item.tabId,
                url = source,
                pageUrl = page.url,
                title = if (dom == null) item.title else title.ifBlank { item.title },
                kind = item.kind,
                mimeType = item.mimeType,
                headers = if (source == item.url) item.headers else emptyMap(),
                duration = dom?.duration ?: old?.duration ?: 0.0,
                position = dom?.position ?: old?.position ?: 0.0,
                width = dom?.width ?: old?.width ?: 0,
                height = dom?.height ?: old?.height ?: 0,
                playing = dom?.playing == true && dom.kind == "VIDEO",
                drm = dom?.drm == true || old?.drm == true,
                isPrivate = item.isPrivate,
            )
        }
        index.replace(tabId, updated)
    }

    suspend fun prepareMedia(
        tabId: String,
        nativeTab: MiruChromiumTab?,
        currentPageUrl: String,
        mediaId: String,
    ): PreparedMedia? {
        val item = index.find(tabId, mediaId)?.takeIf { it.playable } ?: return null
        if (currentPageUrl.isNotBlank() && item.pageUrl.isNotBlank() &&
            item.pageUrl.substringBefore('#') != currentPageUrl.substringBefore('#')
        ) {
            return null
        }
        val page = pages[tabId] ?: return null
        val target = page.targets[item.id]
        val token = java.util.UUID.randomUUID().toString()
        var ready = false
        try {
            val prepResult = if (nativeTab != null) {
                evaluatePrepareAllFrames(nativeTab, target?.url ?: item.url, token, target?.frameId.orEmpty())
            } else null
            if (prepResult?.optBoolean("drm") == true) return null
            if (nativeTab != null && item.playing && prepResult?.optBoolean("wasPlaying") != true) return null
            val positionSec = prepResult?.optDouble("position", item.position)
                ?.takeIf { it.isFinite() && it >= 0.0 } ?: item.position
            val headers = freshMediaHeaders(item)
            val latest = index.find(tabId, mediaId) ?: return null
            val currentTarget = page.targets[item.id]
            if (pages[tabId] !== page || !latest.playable || latest.url != item.url ||
                latest.pageUrl != item.pageUrl || target?.url != currentTarget?.url ||
                target?.frameId != currentTarget?.frameId
            ) return null
            page.handoff = token
            ready = true
            return PreparedMedia(media = item, headers = headers, positionMs = (positionSec * 1000.0).toLong())
        } finally {
            // JavaScript may already have paused the element when the callback times out.
            if (!ready && nativeTab != null) {
                withContext(NonCancellable + uiDispatcher) {
                    if (pages[tabId] === page) {
                        nativeTab.evaluateIsolatedJs(ChromiumPageScripts.restoreMediaScript(token), true, null)
                    }
                }
            }
        }
    }

    suspend fun refreshMediaHeaders(tabId: String, mediaId: String): Map<String, String>? {
        val item = index.find(tabId, mediaId) ?: return null
        return freshMediaHeaders(item)
    }

    fun restoreWebMedia(tabId: String, nativeTab: MiruChromiumTab?) {
        val page = pages[tabId] ?: return
        val token = page.handoff ?: return
        page.handoff = null
        nativeTab?.evaluateIsolatedJs(ChromiumPageScripts.restoreMediaScript(token), true, null)
    }

    fun configureWebMedia(tabs: Iterable<MiruChromiumTab>, holdEnabled: Boolean, holdSpeed: Float) {
        val script = ChromiumPageScripts.webHoldConfigScript(holdEnabled, holdSpeed)
        tabs.forEach { it.evaluateIsolatedJs(script, true, null) }
    }

    suspend fun headersForMediaUrl(url: String, isPrivate: Boolean): Map<String, String> =
        buildFreshHeaders(url = url, baseHeaders = emptyMap(), fallbackPageUrl = "", isPrivate = isPrivate)

    suspend fun downloadHeaders(url: String, sourcePage: String?): Map<String, String>? {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return null
        return buildFreshHeaders(url = url, baseHeaders = emptyMap(), fallbackPageUrl = sourcePage.orEmpty(), isPrivate = false)
    }

    private suspend fun freshMediaHeaders(item: DetectedMedia): Map<String, String> =
        buildFreshHeaders(url = item.url, baseHeaders = item.headers, fallbackPageUrl = item.pageUrl, isPrivate = item.isPrivate)

    private suspend fun buildFreshHeaders(
        url: String,
        baseHeaders: Map<String, String>,
        fallbackPageUrl: String,
        isPrivate: Boolean,
    ): Map<String, String> {
        val headers = MediaSnifferClassifier.sanitizeCaptureHeaders(baseHeaders).toMutableMap()
        val cookie = awaitCookies(isPrivate, url)
        if (!cookie.isNullOrBlank()) {
            headers.keys.filter { it.equals("cookie", ignoreCase = true) }.toList().forEach(headers::remove)
            headers["Cookie"] = cookie
        }
        if (headers.keys.none { it.equals("user-agent", ignoreCase = true) }) {
            val ua = userAgentProvider()
            if (ua.isNotBlank()) headers["User-Agent"] = ua
        }
        if (headers.keys.none { it.equals("referer", ignoreCase = true) } &&
            (fallbackPageUrl.startsWith("http://") || fallbackPageUrl.startsWith("https://"))
        ) {
            headers["Referer"] = fallbackPageUrl
        }
        return headers
    }

    private suspend fun evaluatePrepareAllFrames(
        nativeTab: MiruChromiumTab,
        mediaUrl: String,
        token: String,
        frameId: String,
    ): JSONObject? = withTimeoutOrNull(2_000) {
        val raw = withContext(uiDispatcher) {
            suspendCancellableCoroutine<String> { cont ->
                nativeTab.evaluateIsolatedJs(ChromiumPageScripts.prepareMediaScript(mediaUrl, token, frameId), true) { json ->
                    if (cont.isActive) cont.resume(json)
                }
            }
        }
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return@withTimeoutOrNull null
        var best: JSONObject? = null
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            if (obj.optBoolean("drm")) return@withTimeoutOrNull obj
            if (obj.optBoolean("found")) {
                if (obj.optBoolean("wasPlaying") || best == null) best = obj
            }
        }
        best
    }

    private suspend fun awaitCookies(isPrivate: Boolean, url: String): String? = withTimeoutOrNull(2_500) {
        withContext(uiDispatcher) {
            suspendCancellableCoroutine { cont ->
                cookieFetcher(isPrivate, url) { cookie ->
                    if (cont.isActive) cont.resume(cookie)
                }
            }
        }
    }

    internal companion object {
        fun parseHeadersJson(headersJson: String): Map<String, String> {
            if (headersJson.isBlank() || headersJson == "{}") return emptyMap()
            return runCatching {
                val obj = JSONObject(headersJson)
                val raw = buildMap {
                    obj.keys().forEach { key ->
                        val v = obj.optString(key)
                        if (v.isNotEmpty()) put(key, v)
                    }
                }
                MediaSnifferClassifier.sanitizeCaptureHeaders(raw)
            }.getOrDefault(emptyMap())
        }
    }
}
