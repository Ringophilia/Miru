// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.browser.capability

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.miru.browser.BrowserTabFixture
import app.miru.browser.MainActivity
import app.miru.browser.MiruApplication
import app.miru.browser.R
import app.miru.browser.engine.ChromiumEngineController
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Explicit phone smoke only. Never run against a user's installed browser profile. */
@RunWith(AndroidJUnit4::class)
@OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
class IsolatedBrowsingSmokeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val container get() = (compose.activity.application as MiruApplication).container
    private val engine get() = container.browser as ChromiumEngineController
    private val tabs = BrowserTabFixture()
    private var restoreNotificationPrompt = false

    @Before fun prepare() {
        assumeTrue(compose.activity.packageName == "app.miru.browser.validation")
        val skip = compose.activity.getString(R.string.intro_skip)
        compose.waitUntil(20_000) {
            runBlocking { container.settings.settings.first().introCompleted } ||
                compose.onAllNodesWithText(skip).fetchSemanticsNodes().isNotEmpty()
        }
        if (compose.onAllNodesWithText(skip).fetchSemanticsNodes().isNotEmpty()) {
            compose.onNodeWithText(skip).performClick()
        }
        compose.waitUntil(30_000) { engine.state.value.ready }
        compose.runOnIdle { tabs.capture(engine) }
    }

    @After fun cleanup() {
        if (compose.activity.packageName == "app.miru.browser.validation") {
            try {
                compose.runOnIdle { tabs.closeCreatedTabs(engine) }
            } finally {
                if (restoreNotificationPrompt) runBlocking { container.settings.setPrivateNotificationPrompted(false) }
            }
        }
    }

    @Test fun addAfterClosingAllUsesTheReplacementOnlyOnce() {
        val activity = compose.activity
        // Only use a fresh isolated profile. No existing browsing sessions are closed.
        val blank = engine.state.value.tabs.single()
        assertEquals(app.miru.browser.engine.NEW_TAB_URL, blank.url)
        compose.runOnIdle { engine.newTab() }
        fun showTabs() {
            compose.onNodeWithContentDescription(activity.getString(app.miru.toolbar.R.string.toolbar_tabs)).performClick()
            compose.waitForIdle()
        }
        showTabs()
        compose.onNodeWithContentDescription(activity.getString(app.miru.tabs.R.string.tabs_menu)).performClick()
        compose.onNodeWithText(activity.getString(app.miru.tabs.R.string.tabs_close_all)).performClick()
        try {
            compose.waitUntil(5_000) { engine.state.value.tabs.size == 1 }
            val replacement = engine.state.value.tabs.single()
            compose.onNodeWithTag("tabs-add-button").performClick()
            compose.waitForIdle()
            assertEquals(replacement.id, engine.state.value.tabs.single().id)
            showTabs()
            compose.onNodeWithTag("tabs-add-button").performClick()
            compose.waitUntil(5_000) { engine.state.value.tabs.size == 2 }
        } finally {
            compose.runOnIdle { if (engine.state.value.tabs.none { it.id == blank.id }) engine.undoClose() }
        }
    }

    @Test fun loginPersistsAcrossNormalTabsAndIsAbsentInPrivateMode() {
        // On a fresh test profile the separate notification permission dialog would cover the page.
        // Keep the OS permission unchanged and restore the in-app prompt state in cleanup.
        runBlocking {
            restoreNotificationPrompt = !container.settings.settings.first().privateNotificationPrompted
            if (restoreNotificationPrompt) container.settings.setPrivateNotificationPrompted(true)
        }
        SessionOrigin().use { origin ->
            fun open(path: String, title: String, incognito: Boolean = false) {
                val id = compose.runOnIdle { engine.newTab(origin.url + path, isPrivate = incognito) }
                compose.waitUntil(20_000) {
                    engine.state.value.selectedTab?.let { it.id == id && !it.loading && it.title == title } == true
                }
            }
            open("/form", "Sign in")
            compose.runOnIdle {
                engine.evaluateJavaScript(script = "document.querySelector('form').requestSubmit()") {}
            }
            compose.waitUntil(20_000) { engine.state.value.selectedTab?.title == "Signed in" }
            assertTrue(origin.submitted.get())
            open("/account", "Signed in")
            open("/account", "Guest", incognito = true)
            open("/logout", "Signed out")
        }
    }

    @Test fun opensPublicHomePages() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("miru.publicSites") == "true")
        val failed = mutableListOf<String>()
        for (host in listOf("www.baidu.com", "www.bilibili.com", "github.com")) {
            val started = SystemClock.elapsedRealtime()
            val id = compose.runOnIdle { engine.newTab("https://$host/") }
            val domain = host.removePrefix("www.")
            var secureMs: Long? = null
            var titleMs: Long? = null
            var completeMs: Long? = null
            try {
                compose.waitUntil(35_000) {
                    val tab = engine.state.value.selectedTab ?: return@waitUntil false
                    val destination = Uri.parse(tab.url).host.orEmpty()
                    if (tab.id != id || (destination != domain && !destination.endsWith(".$domain"))) {
                        return@waitUntil false
                    }
                    val elapsed = SystemClock.elapsedRealtime() - started
                    if (tab.secure && secureMs == null) secureMs = elapsed
                    val hasTitle = tab.title.isNotBlank() && tab.title != tab.url
                    if (hasTitle && titleMs == null) titleMs = elapsed
                    !tab.loading && tab.secure && !tab.crashed && hasTitle
                }
                completeMs = SystemClock.elapsedRealtime() - started
            } catch (_: androidx.compose.ui.test.ComposeTimeoutException) {
                failed.add(host)
            }
            val tab = engine.state.value.selectedTab
            Log.i("MiruPageSmoke", "$host secureMs=$secureMs titleMs=$titleMs completeMs=$completeMs " +
                "loading=${tab?.loading} crashed=${tab?.crashed} timing=${documentTiming(id)}")
        }
        assertTrue("No complete HTTPS navigation for $failed", failed.isEmpty())
    }

    /** Only timing and readiness. Never record page text, credentials, redirects or query strings. */
    private fun documentTiming(id: String): String {
        val done = CountDownLatch(1)
        var timing = "unavailable"
        val script = """
            (() => {
                const entry = performance.getEntriesByType('navigation')[0];
                const paint = performance.getEntriesByName('first-contentful-paint')[0];
                return [document.readyState, Math.round(paint?.startTime || 0),
                    Math.round(entry?.domContentLoadedEventEnd || 0), Math.round(entry?.loadEventEnd || 0)];
            })()
        """.trimIndent()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            engine.evaluateJavaScript(id, script) { value ->
                if (TIMING_RESULT.matches(value)) timing = value
                done.countDown()
            }
        }
        return if (done.await(2, TimeUnit.SECONDS)) timing else "timeout"
    }

    private companion object {
        val TIMING_RESULT = Regex("""\[\s*"(loading|interactive|complete)"(\s*,\s*\d+){3}\s*]""")
    }
}

private class SessionOrigin : Closeable {
    private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    val url = "http://127.0.0.1:${server.localPort}"
    private val cookie = "miru_smoke_${server.localPort}=${UUID.randomUUID()}"
    val submitted = AtomicBoolean()

    init {
        thread(isDaemon = true, name = "miru-session-fixture") {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { socket.use(::respond) } }
            }
        }
    }

    private fun respond(socket: Socket) {
        socket.soTimeout = 5_000
        val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
        val request = reader.readLine() ?: return
        val headers = generateSequence { reader.readLine() }.takeWhile { it.isNotEmpty() }
            .associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
        val valid = if (request.startsWith("POST /session ")) {
            val length = headers["content-length"]?.toIntOrNull()?.takeIf { it in 1..256 } ?: return
            val body = buildString { repeat(length) { append(reader.read().toChar()) } }
            body == "account=sample&code=test-only"
        } else false
        val member = headers["cookie"].orEmpty().split("; ").contains(cookie)
        val logout = member && request.startsWith("GET /logout ")
        val html = when {
            request.startsWith("GET /form ") ->
                """<title>Sign in</title><form method=post action="/session">
                   <input name=account value=sample><input type=password name=code value=test-only>
                   <button>Sign in</button></form>"""
            valid -> "<title>Signed in</title>"
            logout -> "<title>Signed out</title>"
            member -> "<title>Signed in</title>"
            else -> "<title>Guest</title>"
        }
        if (valid) submitted.set(true)
        val setCookie = when {
            valid -> "Set-Cookie: $cookie; Path=/; HttpOnly; SameSite=Lax\r\n"
            logout -> "Set-Cookie: $cookie; Path=/; Max-Age=0; HttpOnly\r\n"
            else -> ""
        }
        val data = html.toByteArray()
        socket.getOutputStream().apply {
            write(("HTTP/1.1 200 OK\r\nContent-Type: text/html;charset=utf-8\r\n" +
                "${setCookie}Cache-Control: no-store\r\nConnection: close\r\nContent-Length: ${data.size}\r\n\r\n").toByteArray())
            write(data)
            flush()
        }
    }

    override fun close() = server.close()
}
