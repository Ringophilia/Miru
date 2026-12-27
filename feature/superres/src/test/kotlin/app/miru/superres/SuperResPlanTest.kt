// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.superres

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class SuperResPlanTest {
    private fun plan(anime: Boolean, tier: SuperResTier, width: Int = 1920, height: Int = 1080): SuperResPlan {
        val assets = File("src/main/assets/anime4k").takeIf { it.isDirectory }
            ?: File("feature/superres/src/main/assets/anime4k")
        val passes = SuperResPolicy.chain(anime, tier).flatMap {
            HookShader.parse(File(assets, "$it.glsl").readText())
        }
        val ordered = passes.filter { it.hook == "MAIN" } + passes.filter { it.hook == "PREKERNEL" }
        return SuperResPlan.build(ordered, 1280, 720, width, height)
    }

    @Test fun highlightClampIsDisplayedAndBothStatisticsPassesUseOneChannel() {
        for (tier in SuperResTier.entries) {
            val plan = plan(true, tier)
            val clamp = plan.steps.last()
            assertEquals("PREKERNEL", clamp.hook?.hook)
            assertEquals(clamp.target, plan.result)
            assertEquals(SuperResPlan.Format(1920, 1080), plan.textures[clamp.target])
            // At 1.5x the clamp directly scales the x2 output into the 1080p target.
            val hooked = plan.textures[clamp.inputs.getValue("HOOKED")]
            assertEquals(SuperResPlan.Format(2560, 1440), hooked)
            val stats = plan.steps.take(2)
            assertTrue(stats.all { plan.textures[it.target].singleChannel })
            assertNotEquals(stats.first().target, stats.last().target)
            assertEquals(stats.last().target, clamp.inputs["STATSMAX"])
        }
    }

    @Test fun liveInputsSurviveReuseAndNeverAliasTheCurrentDraw() {
        for (tier in SuperResTier.entries) {
            for (output in listOf(1920 to 1080, 2560 to 1440, 3840 to 2160)) {
                val plan = plan(true, tier, output.first, output.second)
                val latest = mutableMapOf("MAIN" to 0, "NATIVE" to 0)
                val contents = mutableMapOf(0 to 0)
                plan.steps.forEachIndexed { index, step ->
                    assertNotEquals(0, step.target)
                    assertFalse(step.target in step.inputs.values)
                    for ((name, slot) in step.inputs) {
                        val key = if (name == "HOOKED") "MAIN" else name
                        assertEquals("Overwritten $key in $tier pass $index", latest.getValue(key), contents.getValue(slot))
                    }
                    contents[step.target] = index + 1
                    latest[step.hook?.target ?: "MAIN"] = index + 1
                }
                assertEquals(latest.getValue("MAIN"), contents.getValue(plan.result))
                assertTrue(plan.textures.size < plan.steps.size)
            }
        }
    }

    @Test fun fsrPreservesTheSourceForComparisonAndProducesTheRequestedSize() {
        val plan = plan(false, SuperResTier.FAST)
        assertEquals(2, plan.steps.size)
        assertEquals(SuperResPlan.Format(1920, 1080), plan.textures[plan.result])
        assertTrue(plan.steps.none { it.target == 0 || it.target in it.inputs.values })
        val passthrough = SuperResPlan.build(emptyList(), 1280, 720, 1280, 720)
        assertTrue(passthrough.steps.isEmpty())
        assertEquals(0, passthrough.result)
    }
}
