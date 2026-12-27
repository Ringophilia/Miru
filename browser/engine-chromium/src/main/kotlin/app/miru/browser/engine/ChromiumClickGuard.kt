// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.browser.engine

import android.os.SystemClock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

/** A renderer activation is also visible to scripts listening for unrelated clicks. */
internal class ChromiumClickGuard(private val clock: () -> Long = SystemClock::elapsedRealtime) {
    private var link: String? = null
    private var getForm = false
    private var button = false
    private var expiresAt = 0L

    fun rememberLink(url: String, isGetForm: Boolean = false) {
        button = false
        getForm = isGetForm
        link = url.takeIf { it.length <= 8192 && siteOrigin(it) != null }
        expiresAt = clock() + 1_000L
    }

    fun rememberButton() {
        button = true
        link = null
        expiresAt = clock() + 750L
    }

    fun consumeButton(): Boolean {
        if (!button) return false
        button = false
        return clock() <= expiresAt
    }

    fun reset() {
        button = false
        link = null
    }

    fun consumeLink(target: String): Boolean {
        val clicked = link ?: return false
        if (clock() > expiresAt) {
            reset()
            return false
        }
        // Browsers replace the action query when encoding a GET form.
        if (getForm) {
            if (clicked.substringBefore('?').substringBefore('#') != target.substringBefore('?').substringBefore('#')) return false
        } else if (clicked != target) return false
        reset()
        return true
    }

    // Resolve once per document. A site may have multiple hosts, including login and media.
    private var pageSite: String? = null

    fun onNavigation() {
        pageSite = null
        reset()
    }

    fun guardsTarget(target: String): Boolean {
        // A link can be interactive before DOMContentLoaded, while the agent isn't installed yet.
        val site = pageSite ?: return false
        return !belongsToSite(site, target)
    }

    fun script(pageUrl: String, enabled: Boolean): String {
        val page = pageUrl.toHttpUrlOrNull() ?: return ""
        if (pageSite == null) {
            pageSite = try {
                page.topPrivateDomain() ?: page.host
            } catch (_: IllegalStateException) {
                // A missing suffix asset must not prevent the browser or media agent starting.
                page.host
            }
        }
        return agent(JSONObject.quote(pageSite), enabled)
    }

    companion object {
        fun belongsToSite(site: String, target: String): Boolean {
            val domain = target.toHttpUrlOrNull()?.host ?: return false
            return domain == site || domain.endsWith(".$site")
        }

        // Run in the same isolated world as the media agent. Do not replace page APIs.
        // Only the top document cancels navigations. Embedded frames can still signal real links.
        private fun agent(site: String, enabled: Boolean): String {
            return """
                (() => {
                  if (globalThis.__miruGuard) {
                    globalThis.__miruGuard($enabled);
                    return;
                  }
                  let protect = $enabled;
                  let click = null;
                  let sentIntent = false;
                  const site = $site;
                  globalThis.__miruGuard = value => { if (protect !== value) click = null; protect = value; };
                  const send = (kind, url) => {
                    if (typeof url === 'string' && url.length <= 8192) console.info('__MIRU_EVT__:__MIRU_NONCE__:' + JSON.stringify({kind, url}));
                  };
                  function observe(e) {
                    if (!e.isTrusted) return;
                    const path = e.composedPath();
                    const link = path.find(n => n.matches?.('a[href],area[href]'));
                    const href = link?.href;
                    // Preserve explicit sign-in and payment controls. A button on a player
                    // controls the video, so it is not permission to open a third-party site.
                    const button = path.find(n => n.matches?.('button,input[type=button],input[type=submit],[role=button]'));
                    const media = path.some(n => n.matches?.('audio,video,[role=slider]')) ||
                      (button && path.slice(0, 5).some(n => n.matches?.('div,section,figure') && n.querySelector('video,audio')));
                    const action = !link && button && !media;
                    click = action ? null : { time: performance.now(), href };
                    // pointerdown arrives before listeners in the page can spend the gesture.
                    // An accessibility or keyboard click can arrive without a pointer event.
                    if (e.type === 'click' && e.detail !== 0) return;
                    if (typeof href === 'string' && /^https?:/.test(href)) send('clicked_link', href);
                    else if (action) send('clicked_button', '');
                    else if (sentIntent) send('clicked_content', '');
                    sentIntent = !!(link || action);
                  }
                  addEventListener('pointerdown', observe, true);
                  addEventListener('click', observe, true);
                  addEventListener('submit', e => {
                    if (!e.isTrusted) return;
                    click = null;
                    sentIntent = true;
                    const method = e.submitter?.getAttribute('formmethod') || e.target.method;
                    const url = e.submitter?.getAttribute('formaction') ? e.submitter.formAction : e.target.action;
                    send(method?.toLowerCase() === 'get' ? 'clicked_get_form' : 'clicked_link', url);
                  }, true);
                  if (window !== top || !site) return;
                  globalThis.navigation?.addEventListener('navigate', e => {
                    if (!protect || !click || performance.now() - click.time > 1000 || !e.cancelable ||
                        e.userInitiated || e.hashChange || e.formData || e.downloadRequest != null ||
                        e.navigationType === 'traverse' || e.navigationType === 'reload') return;
                    const dst = new URL(e.destination.url);
                    if (!/^https?:$/.test(dst.protocol) || dst.href === click.href ||
                        dst.hostname === site || dst.hostname.endsWith('.' + site)) return;
                    e.preventDefault();
                    send('blocked_redirect', dst.href);
                  }, true);
                })();
            """.trimIndent()
        }
    }
}
