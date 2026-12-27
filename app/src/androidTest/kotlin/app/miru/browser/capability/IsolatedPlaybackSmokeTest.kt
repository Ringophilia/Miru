// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package app.miru.browser.capability

import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.Player
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.miru.player.PlaybackRequest
import app.miru.player.PlaybackRequests
import app.miru.player.PlayerActivity
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** A minute in the actual player, using the bundled silent 720p clip. No screen captures. */
@RunWith(AndroidJUnit4::class)
class IsolatedPlaybackSmokeTest {
    @Test fun playbackKeepsRenderingAcrossLoops() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageName == "app.miru.browser.validation")
        val power = context.getSystemService(PowerManager::class.java)
        val file = File.createTempFile("smoke-", ".mp4", context.cacheDir)
        try {
            context.assets.open("superres/benchmark.mp4").use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            val request = PlaybackRequest(file.toURI().toString(), "720p", mimeType = "video/mp4", isPrivate = true)
            val start = SystemClock.elapsedRealtime()
            ActivityScenario.launch<PlayerActivity>(PlaybackRequests.intent(context, request)).use { scenario ->
                var ready = false
                while (!ready && SystemClock.elapsedRealtime() - start < 20_000) {
                    scenario.onActivity { activity ->
                        val player = activity.playback.player ?: return@onActivity
                        player.repeatMode = Player.REPEAT_MODE_ONE
                        ready = player.isPlaying && player.videoSize.width == 1280 &&
                            player.videoDecoderCounters?.renderedOutputBufferCount?.let { it > 0 } == true
                    }
                    if (!ready) SystemClock.sleep(100)
                }
                assertTrue("720p playback did not start", ready)
                val playing = SystemClock.elapsedRealtime()
                var previous = -1
                for (second in 0..60 step 15) {
                    val remaining = playing + second * 1_000L - SystemClock.elapsedRealtime()
                    if (remaining > 0) SystemClock.sleep(remaining)
                    var rendered = 0
                    var dropped = 0
                    scenario.onActivity { activity ->
                        val player = checkNotNull(activity.playback.player)
                        check(player.playerError == null) { "Player error during playback" }
                        val counts = checkNotNull(player.videoDecoderCounters)
                        counts.ensureUpdated()
                        rendered = counts.renderedOutputBufferCount
                        dropped = counts.droppedBufferCount
                    }
                    val thermal = if (Build.VERSION.SDK_INT >= 29) power.currentThermalStatus else null
                    Log.i("MiruPlaybackSmoke", "second=$second rendered=$rendered dropped=$dropped " +
                        "processPssKiB=${Debug.getPss()} thermal=$thermal")
                    assertTrue("Video stopped advancing at ${second}s", rendered > previous)
                    previous = rendered
                }
            }
        } finally {
            file.delete()
        }
    }
}
