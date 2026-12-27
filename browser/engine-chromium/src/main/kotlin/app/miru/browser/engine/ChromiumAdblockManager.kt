// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.browser.engine

import android.content.Context
import app.miru.adblock.rust.RustAdblockEngine
import app.miru.chromium.engine.MiruChromiumRuntime
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.utf8Size
import org.json.JSONArray
import org.json.JSONObject
import app.miru.common.replaceAtomically
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Abstraction over native Chromium runtime adblock calls so unit tests run cleanly on JVM. */
internal interface RuntimeAdblockSink {
    fun setSnapshot(snapshot: ByteArray): Boolean
    fun setRules(rulesText: String)
    fun setEnabled(enabled: Boolean)
    fun setSiteAllowed(host: String, allowed: Boolean)
}

internal object ChromiumRuntimeAdblockSink : RuntimeAdblockSink {
    override fun setSnapshot(snapshot: ByteArray): Boolean = MiruChromiumRuntime.setAdblockSnapshot(snapshot)
    override fun setRules(rulesText: String) = MiruChromiumRuntime.setAdblockRules(rulesText)
    override fun setEnabled(enabled: Boolean) = MiruChromiumRuntime.setAdblockEnabled(enabled)
    override fun setSiteAllowed(host: String, allowed: Boolean) = MiruChromiumRuntime.setSiteAdblockAllowed(host, allowed)
}

/**
 * Manages Miru's bundled & subscription `adblock-rust` filter lists, FlatBuffers snapshot cache
 * (`filesDir/adblock/engine.dat`), per-site allowlist, and user custom rules/picker selectors.
 */
internal class ChromiumAdblockManager(
    private val filesDir: File,
    private val defaultLocaleLanguage: String,
    private val assetReader: (String) -> String,
    private val scope: CoroutineScope,
    private val runtimeSink: RuntimeAdblockSink = ChromiumRuntimeAdblockSink,
    httpClient: OkHttpClient? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    constructor(context: Context, scope: CoroutineScope) : this(
        filesDir = context.applicationContext.filesDir,
        defaultLocaleLanguage = Locale.getDefault().language,
        assetReader = { path -> context.applicationContext.assets.open(path).bufferedReader().use { it.readText() } },
        scope = scope,
    )

    private data class CatalogEntry(
        val id: String,
        val titleZh: String,
        val titleEn: String,
        val assetPath: String,
        val url: String,
        val chineseOnly: Boolean = false,
    ) {
        fun localizedTitle(zh: Boolean): String = if (zh) titleZh else titleEn
    }

    private val httpClient by lazy { httpClient ?: defaultHttpClient() }
    private val isZhLocale = defaultLocaleLanguage.startsWith("zh", ignoreCase = true)

    private val catalog = listOf(
        CatalogEntry(
            id = "miru-core",
            titleZh = "EasyList（通用广告拦截）",
            titleEn = "EasyList (General ads)",
            assetPath = "adblock/default-core.txt",
            url = "https://easylist.to/easylist/easylist.txt",
        ),
        CatalogEntry(
            id = "miru-privacy",
            titleZh = "EasyPrivacy（隐私跟踪拦截）",
            titleEn = "EasyPrivacy (Privacy & trackers)",
            assetPath = "adblock/default-privacy.txt",
            url = "https://easylist.to/easylist/easyprivacy.txt",
        ),
        CatalogEntry(
            id = "miru-hosts",
            titleZh = "Peter Lowe 广告与追踪列表",
            titleEn = "Peter Lowe's Ad & Tracking List",
            assetPath = "adblock/default-hosts.txt",
            url = "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=adblockplus&showintro=0",
        ),
        CatalogEntry(
            id = "miru-mobile",
            titleZh = "AdGuard 移动端广告规则",
            titleEn = "AdGuard Mobile Ads",
            assetPath = "",
            url = "https://filters.adtidy.org/android/filters/11_optimized.txt",
        ),
        CatalogEntry(
            id = "miru-trackers",
            titleZh = "HaGeZi 综合追踪与广告规则",
            titleEn = "HaGeZi Multi Light (Trackers & SDKs)",
            assetPath = "",
            url = "https://cdn.jsdelivr.net/gh/hagezi/dns-blocklists@latest/adblock/light.txt",
        ),
        CatalogEntry(
            id = "miru-annoyances",
            titleZh = "AdGuard 弹窗与 Cookie 提示拦截",
            titleEn = "AdGuard Annoyances (Cookies & popups)",
            assetPath = "",
            url = "https://filters.adtidy.org/android/filters/14_optimized.txt",
        ),
        CatalogEntry(
            id = "miru-cn",
            titleZh = "中文区域规则（EasyList China）",
            titleEn = "EasyList China (Chinese sites)",
            assetPath = "adblock/default-china.txt",
            url = "https://easylist-downloads.adblockplus.org/easylistchina.txt",
            chineseOnly = true,
        ),
    )

    private val adblockDir = File(filesDir, "adblock")
    private val listsDir = File(adblockDir, "lists")
    private val configFile = File(adblockDir, "config.json")
    private val snapshotFile = File(adblockDir, "engine.dat")
    private val hashFile = File(adblockDir, "engine.sha256")
    private val lock = Any()
    private val rebuildLock = Any()

    private var enabled = true
    private var enabledListIds = linkedSetOf<String>()
    private val allowedHosts = linkedSetOf<String>()
    private val customRules = mutableListOf<String>()
    private val listRuleCounts = linkedMapOf<String, Int>()
    private val listUpdatedAt = linkedMapOf<String, Long>()
    private val totalBlockedCounter = AtomicLong(0L)
    private val refreshingNetwork = AtomicBoolean(false)
    private val activeRebuilds = AtomicInteger(0)
    private val refreshGeneration = AtomicLong(0L)
    @Volatile private var refreshJob: Job? = null
    @Volatile private var activeFetchCall: okhttp3.Call? = null
    private var initialized = false
    private var customRulesOverride: String? = null
    private var lastAutoRefreshAttemptMs = 0L

    private val mutableState = MutableStateFlow(NativeAdblockState())
    val state: StateFlow<NativeAdblockState> = mutableState.asStateFlow()

    // One writer owns the temporary file. Bursts of blocked requests only need
    // the most recent counter and configuration, never a disk write per event.
    private val configChanges = Channel<Unit>(Channel.CONFLATED)

    init {
        scope.launch(ioDispatcher) {
            for (change in configChanges) persistConfig()
        }
    }

    val isEnabled: Boolean get() = synchronized(lock) { enabled }
    val totalBlocked: Long get() = totalBlockedCounter.get()

    /**
     * Loads or builds the FlatBuffers `adblock-rust` snapshot synchronously on engine startup
     * before any tab begins loading so cold-start tabs never bypass filtering.
     */
    fun initializeSync() {
        synchronized(lock) {
            if (initialized) return
            initialized = true
            adblockDir.mkdirs()
            listsDir.mkdirs()
            loadConfigLocked()
        }
        rebuildAndPushLocked(preferCachedSnapshot = true)
    }

    fun isSiteAllowed(host: String): Boolean {
        val norm = normalizeHost(host) ?: return false
        synchronized(lock) {
            return allowedHosts.any { norm == it || norm.endsWith(".$it") }
        }
    }

    fun setEnabled(next: Boolean) {
        synchronized(lock) {
            enabled = next
            requestConfigSave()
        }
        runtimeSink.setEnabled(next)
        publishState()
    }

    fun setSiteAllowed(host: String, allowed: Boolean): Boolean {
        val norm = normalizeHost(host) ?: return false
        synchronized(lock) {
            if (allowed) allowedHosts.add(norm) else allowedHosts.remove(norm)
            requestConfigSave()
        }
        runtimeSink.setSiteAllowed(norm, allowed)
        publishState()
        return true
    }

    fun toggleFilterList(id: String, listEnabled: Boolean) {
        synchronized(lock) {
            if (catalog.none { it.id == id }) return
            if (listEnabled) enabledListIds.add(id) else enabledListIds.remove(id)
            customRulesOverride = null
            requestConfigSave()
        }
        launchRebuild(preferCachedSnapshot = false)
    }

    fun addCustomRule(rule: String): Boolean {
        val trimmed = rule.trim()
        if (trimmed.isEmpty() || trimmed.startsWith('!')) return false
        synchronized(lock) {
            if (trimmed !in customRules) {
                customRules.add(trimmed)
                customRulesOverride = null
                requestConfigSave()
            }
        }
        launchRebuild(preferCachedSnapshot = false)
        return true
    }

    fun removeCustomRule(rule: String): Boolean {
        val trimmed = rule.trim()
        val removed = synchronized(lock) {
            val changed = customRules.remove(trimmed)
            if (changed) {
                customRulesOverride = null
                requestConfigSave()
            }
            changed
        }
        if (!removed) return false
        launchRebuild(preferCachedSnapshot = false)
        return true
    }

    fun setRulesOverrideForTesting(rulesText: String) {
        synchronized(lock) { customRulesOverride = rulesText }
        runtimeSink.setRules(rulesText)
        runtimeSink.setEnabled(isEnabled)
        synchronized(lock) { allowedHosts.toList() }.forEach { runtimeSink.setSiteAllowed(it, true) }
    }

    fun restoreDefaultRulesForTesting() {
        refreshGeneration.incrementAndGet()
        activeFetchCall?.cancel()
        activeFetchCall = null
        refreshJob?.cancel()
        refreshJob = null
        refreshingNetwork.set(false)
        synchronized(rebuildLock) {
            val clearedHosts = synchronized(lock) {
                val prevHosts = allowedHosts.toList()
                customRulesOverride = null
                allowedHosts.clear()
                customRules.clear()
                enabled = true
                enabledListIds = defaultEnabledListIds()
                listsDir.listFiles()?.forEach { it.delete() }
                listUpdatedAt.clear()
                lastAutoRefreshAttemptMs = System.currentTimeMillis()
                requestConfigSave()
                prevHosts
            }
            clearedHosts.forEach { runtimeSink.setSiteAllowed(it, false) }
            rebuildAndPushLocked(preferCachedSnapshot = true)
        }
    }

    fun setPickerActive(active: Boolean) {
        mutableState.value = mutableState.value.copy(pickerActive = active)
    }

    fun recordBlocked(): Long {
        val next = totalBlockedCounter.incrementAndGet()
        if (next % 10L == 0L) requestConfigSave()
        return next
    }

    /**
     * Schedules a silent background filter-list update when any enabled list has never been fetched
     * or is older than 24 hours, so users get full EasyList/EasyPrivacy/AdGuard/HaGeZi coverage
     * automatically without blocking cold startup.
     */
    fun maybeAutoRefreshLists(nowMs: Long = System.currentTimeMillis()): Boolean {
        val shouldRefresh = synchronized(lock) {
            if (!initialized || !enabled || customRulesOverride != null || mutableState.value.updatingLists) {
                false
            } else if (lastAutoRefreshAttemptMs > 0L && nowMs - lastAutoRefreshAttemptMs < AUTO_REFRESH_RETRY_BACKOFF_MS) {
                false
            } else {
                val needsFetch = enabledListIds.any { id ->
                    val updated = listUpdatedAt[id] ?: 0L
                    updated <= 0L || (nowMs - updated) >= AUTO_REFRESH_INTERVAL_MS
                }
                if (needsFetch) lastAutoRefreshAttemptMs = nowMs
                needsFetch
            }
        }
        if (shouldRefresh) refreshLists()
        return shouldRefresh
    }

    fun refreshLists() {
        if (!refreshingNetwork.compareAndSet(false, true)) return
        val generation = refreshGeneration.incrementAndGet()
        publishState()
        refreshJob = scope.launch(ioDispatcher) {
            var anyUpdated = false
            try {
                val activeIds = synchronized(lock) { enabledListIds.toSet() }
                val now = System.currentTimeMillis()
                for (entry in catalog) {
                    coroutineContext.ensureActive()
                    if (refreshGeneration.get() != generation) return@launch
                    if (entry.id !in activeIds) continue
                    val downloaded = fetchListText(entry.url) ?: continue
                    coroutineContext.ensureActive()
                    if (refreshGeneration.get() != generation) return@launch
                    val count = countRules(downloaded)
                    if (count <= 0) continue
                    synchronized(rebuildLock) {
                        coroutineContext.ensureActive()
                        if (refreshGeneration.get() != generation) return@synchronized
                        File(listsDir, "${entry.id}.txt").writeText(downloaded, Charsets.UTF_8)
                        synchronized(lock) {
                            listRuleCounts[entry.id] = count
                            listUpdatedAt[entry.id] = now
                        }
                    }
                    anyUpdated = true
                }
                if (anyUpdated && refreshGeneration.get() == generation) {
                    coroutineContext.ensureActive()
                    synchronized(lock) {
                        customRulesOverride = null
                        requestConfigSave()
                    }
                    rebuildAndPushLocked(preferCachedSnapshot = false)
                }
            } finally {
                if (refreshGeneration.get() == generation) {
                    refreshingNetwork.set(false)
                    publishState()
                }
            }
        }
    }

    private fun launchRebuild(preferCachedSnapshot: Boolean) {
        activeRebuilds.incrementAndGet()
        publishState()
        scope.launch(ioDispatcher) {
            try {
                rebuildAndPushLocked(preferCachedSnapshot)
            } finally {
                activeRebuilds.decrementAndGet()
                publishState()
            }
        }
    }

    private fun rebuildAndPushLocked(preferCachedSnapshot: Boolean) = synchronized(rebuildLock) {
        // Never hold the UI-facing settings lock while reading subscription
        // files, counting rules or computing the cache key.
        val (override, active, custom) = synchronized(lock) {
            Triple(customRulesOverride, enabledListIds.toSet(), customRules.toList())
        }
        val parts = if (override != null) listOf(override) else buildList {
            val counts = mutableMapOf<String, Int>()
            for (entry in catalog) {
                if (!preferCachedSnapshot && entry.id !in active) continue
                val text = readListText(entry)
                counts[entry.id] = countRules(text)
                if (entry.id in active && text.isNotBlank()) add(text)
            }
            synchronized(lock) { listRuleCounts.putAll(counts) }
            if (custom.isNotEmpty()) add(custom.joinToString("\n"))
        }
        val signature = rulesSignature(parts)
        val rulesBundle by lazy(LazyThreadSafetyMode.NONE) { parts.joinToString("\n") }

        val cachedBytes = if (preferCachedSnapshot && snapshotFile.isFile && hashFile.isFile) {
            runCatching {
                val savedHash = hashFile.readText(Charsets.UTF_8).trim()
                if (savedHash == signature) snapshotFile.readBytes() else null
            }.getOrNull()
        } else {
            null
        }

        val snapshotBytes = cachedBytes ?: compileSnapshot(rulesBundle)?.also { compiled ->
            try {
                // Don't pair a stale signature with new bytes after an interrupted update.
                java.nio.file.Files.deleteIfExists(hashFile.toPath())
                snapshotFile.replaceAtomically { it.write(compiled) }
                hashFile.replaceAtomically { it.write(signature.toByteArray(Charsets.UTF_8)) }
            } catch (_: java.io.IOException) {
                // This in-memory snapshot is still usable. A missing signature triggers a fresh build.
            }
        }

        val pushed = if (snapshotBytes != null && snapshotBytes.isNotEmpty()) {
            runtimeSink.setSnapshot(snapshotBytes)
        } else {
            false
        }
        if (!pushed) {
            runtimeSink.setRules(rulesBundle)
        }
        val (curEnabled, hostsCopy) = synchronized(lock) { enabled to allowedHosts.toList() }
        runtimeSink.setEnabled(curEnabled)
        hostsCopy.forEach { runtimeSink.setSiteAllowed(it, true) }
        publishState()
    }

    private fun compileSnapshot(rulesText: String): ByteArray? = runCatching {
        RustAdblockEngine.fromRules(rulesText).use { it.serializeSnapshot() }
    }.getOrNull()

    private fun readListText(entry: CatalogEntry): String {
        val baseline = if (entry.assetPath.isEmpty()) "" else runCatching { assetReader(entry.assetPath) }.getOrDefault("")
        val cached = File(listsDir, "${entry.id}.txt")
        if (cached.isFile && cached.length() in 1L..MAX_LIST_BYTES) {
            val downloaded = runCatching { cached.readText(Charsets.UTF_8) }.getOrNull().orEmpty()
            return when {
                downloaded.isBlank() -> baseline
                baseline.isBlank() -> downloaded
                else -> "$baseline\n$downloaded"
            }
        }
        return baseline
    }

    private fun fetchListText(url: String): String? = runCatching {
        val call = httpClient.newCall(Request.Builder().url(url).build())
        activeFetchCall = call
        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val body = resp.body
                if (body.contentLength() > MAX_LIST_BYTES || body.source().request(MAX_LIST_BYTES + 1)) {
                    return@runCatching null
                }
                body.string().takeIf { it.utf8Size() <= MAX_LIST_BYTES }
            }
        } finally {
            if (activeFetchCall === call) activeFetchCall = null
        }
    }.getOrNull()

    private fun defaultEnabledListIds(): LinkedHashSet<String> = catalog
        .filter { !it.chineseOnly || defaultLocaleLanguage.startsWith("zh", ignoreCase = true) }
        .mapTo(linkedSetOf()) { it.id }

    private fun loadConfigLocked() {
        enabledListIds = defaultEnabledListIds()
        allowedHosts.clear()
        customRules.clear()
        listRuleCounts.clear()
        listUpdatedAt.clear()

        if (!configFile.isFile) return
        try {
            val json = JSONObject(configFile.readText(Charsets.UTF_8))
            enabled = json.optBoolean("enabled", true)
            totalBlockedCounter.set(json.optLong("totalBlocked", 0L).coerceAtLeast(0L))
            json.optJSONArray("enabledLists")?.let { arr ->
                enabledListIds.clear()
                for (i in 0 until arr.length()) enabledListIds.add(arr.getString(i))
            }
            // Migrate configs created before mobile/tracker/annoyances lists were added so existing installs gain them once.
            if (json.optInt("catalogVersion", 1) < CATALOG_VERSION) {
                for (id in listOf("miru-mobile", "miru-trackers", "miru-annoyances")) {
                    enabledListIds.add(id)
                }
            }
            json.optJSONArray("allowedHosts")?.let { arr ->
                for (i in 0 until arr.length()) normalizeHost(arr.getString(i))?.let(allowedHosts::add)
            }
            json.optJSONArray("customRules")?.let { arr ->
                for (i in 0 until arr.length()) arr.optString(i).takeIf(String::isNotBlank)?.let(customRules::add)
            }
            json.optJSONObject("updatedAt")?.let { obj ->
                obj.keys().forEach { k -> listUpdatedAt[k] = obj.optLong(k, 0L) }
            }
        } catch (_: java.io.IOException) {
            // The built-in lists remain available while the settings file is inaccessible.
        } catch (_: org.json.JSONException) {
            // Never leave a partially loaded set of exceptions or subscriptions active.
            enabled = true
            enabledListIds = defaultEnabledListIds()
            allowedHosts.clear()
            customRules.clear()
            listUpdatedAt.clear()
            totalBlockedCounter.set(0L)
        }
    }

    private fun requestConfigSave() {
        configChanges.trySend(Unit)
    }

    private fun persistConfig() {
        try {
            val obj = synchronized(lock) {
                JSONObject()
                    .put("catalogVersion", CATALOG_VERSION)
                    .put("enabled", enabled)
                    .put("totalBlocked", totalBlockedCounter.get())
                    .put("enabledLists", JSONArray(enabledListIds.toList()))
                    .put("allowedHosts", JSONArray(allowedHosts.toList()))
                    .put("customRules", JSONArray(customRules.toList()))
                    .put("updatedAt", JSONObject().apply { listUpdatedAt.forEach { (k, v) -> put(k, v) } })
            }
            configFile.replaceAtomically { it.write(obj.toString().toByteArray(Charsets.UTF_8)) }
        } catch (_: java.io.IOException) {
            // Keep the writer alive for the next change without logging private hosts or rules.
            android.util.Log.w("MiruAdblock", "Could not save filter settings")
        }
    }

    private fun publishState() {
        val snapshot = synchronized(lock) {
            val lists = catalog.map { entry ->
                AdblockFilterList(
                    id = entry.id,
                    title = entry.localizedTitle(isZhLocale),
                    url = entry.url,
                    enabled = entry.id in enabledListIds,
                    ruleCount = listRuleCounts[entry.id] ?: 0,
                    lastUpdatedEpochMs = listUpdatedAt[entry.id] ?: 0L,
                    builtIn = true,
                )
            }
            NativeAdblockState(
                enabled = enabled,
                engineVersion = "adblock-rust",
                updatingLists = refreshingNetwork.get() || activeRebuilds.get() > 0,
                filterLists = lists,
                allowedHosts = allowedHosts.toList(),
                customRules = customRules.toList(),
                pickerActive = mutableState.value.pickerActive,
            )
        }
        mutableState.value = snapshot
    }

    companion object {
        private const val CATALOG_VERSION = 2
        private const val MAX_LIST_BYTES = 12L * 1024 * 1024
        private const val AUTO_REFRESH_INTERVAL_MS = 24L * 60L * 60L * 1000L
        private const val AUTO_REFRESH_RETRY_BACKOFF_MS = 30L * 60L * 1000L

        internal fun normalizeHost(raw: String): String? {
            val trimmed = raw.trim().trimEnd('.').lowercase(Locale.ROOT)
            if (trimmed.isEmpty()) return null
            val stripped = if ("://" in trimmed) trimmed.substringAfter("://") else trimmed
            return stripped.substringBefore('/').substringBefore(':').takeIf(String::isNotBlank)
        }

        private fun countRules(text: String): Int =
            text.lineSequence().count { line ->
                val t = line.trim()
                t.isNotEmpty() && !t.startsWith('!') && !t.startsWith('[')
            }

        /** Identical cache key to hashing joinToString("\n"), without joining on cache hits. */
        private fun rulesSignature(parts: List<String>): String {
            val digest = MessageDigest.getInstance("SHA-256")
            parts.forEachIndexed { index, part ->
                if (index != 0) digest.update('\n'.code.toByte())
                digest.update(part.toByteArray(Charsets.UTF_8))
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .build()
    }
}
