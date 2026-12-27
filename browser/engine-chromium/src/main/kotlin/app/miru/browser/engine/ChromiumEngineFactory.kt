// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.browser.engine

import android.app.Application
import android.content.Context
import android.os.Build
import app.miru.chromium.engine.MiruChromiumRuntime
import app.miru.data.BrowserSecuritySettings
import app.miru.data.BrowsingLibrary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import org.chromium.base.CommandLine

/** Process-wide Chromium initialization invoked from `Application.attachBaseContext`. */
object MiruChromiumBootstrap {
    fun attachBaseContext(application: Application) {
        MiruChromiumRuntime.attachBaseContext(application)
    }

    internal fun ensureStarted(context: Context) {
        // The pinned 159 binary registers Miru's initialization hook only from JNI_OnLoad.
        // API 37+ would otherwise choose a Java-less child which aborts before starting.
        // Keep Chromium's isolated Java services until the rebuilt native hook passes device tests.
        if (Build.VERSION.SDK_INT >= 37) {
            if (!CommandLine.isInitialized()) CommandLine.init(emptyArray())
            CommandLine.getInstance().appendSwitchWithValue("javaless-renderers", "disabled")
        }
        MiruChromiumRuntime.ensureStarted(context)
    }
}

/** Factory creating the de-Googled Chromium backend behind [BrowserEngineController]. */
object ChromiumBrowserEngineFactory : BrowserEngineFactory {
    override fun create(
        context: Context,
        applicationScope: CoroutineScope,
        library: BrowsingLibrary,
        securitySettings: Flow<BrowserSecuritySettings>,
        webZoomPercent: Flow<Int>,
    ): BrowserEngineController = ChromiumEngineController(
        context = context,
        applicationScope = applicationScope,
        library = library,
        securitySettings = securitySettings,
        webZoomPercent = webZoomPercent,
    )
}
