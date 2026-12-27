// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.browser

import android.app.Activity
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.view.PixelCopy
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Keep existing controlled-device evidence paths. On personal phones only copy our own
 * window and use the isolated app's cache, never the user's public Downloads directory. */
internal fun <T : Activity> ActivityScenario<T>.captureValidationWindow(name: String) {
    require(name.matches(Regex("miru-[a-z0-9-]+\\.png")))
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    if (context.packageName != "app.miru.browser.validation") {
        val pipe = instrumentation.uiAutomation.executeShellCommand("screencap -p /sdcard/Download/$name")
        ParcelFileDescriptor.AutoCloseInputStream(pipe).use { it.readBytes() }
        return
    }

    val done = CountDownLatch(1)
    var status = PixelCopy.ERROR_UNKNOWN
    lateinit var image: Bitmap
    onActivity { activity ->
        val view = activity.window.decorView
        image = createBitmap(view.width, view.height)
        PixelCopy.request(activity.window, image, { result ->
            status = result
            done.countDown()
        }, Handler(Looper.getMainLooper()))
    }
    check(done.await(5, TimeUnit.SECONDS) && status == PixelCopy.SUCCESS) { "Window copy failed ($status)" }
    try {
        File(context.cacheDir, name).outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    } finally {
        image.recycle()
    }
}
