// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.superres

import kotlin.math.roundToInt

/** Resolve mpv texture names, sizes and last reads once per video/output configuration. */
internal class SuperResPlan private constructor(
    val textures: List<Format>,
    val steps: List<Step>,
    val result: Int,
) {
    data class Format(val width: Int, val height: Int, val singleChannel: Boolean = false)

    /** A null hook is the final box downsample. Texture zero always holds the original frame. */
    class Step(val hook: HookPass?, val inputs: Map<String, Int>, val target: Int)

    companion object {
        fun build(
            passes: List<HookPass>,
            width: Int,
            height: Int,
            outWidth: Int,
            outHeight: Int,
            singleChannelTargets: Boolean = true,
        ): SuperResPlan {
            val formats = mutableListOf(Format(width, height))
            val logical = mutableListOf<Step>()
            val names = mutableMapOf("MAIN" to 0)
            fun resolve(name: String) = when (name) {
                "HOOKED" -> names["MAIN"]
                "NATIVE" -> 0
                else -> names[name]
            }
            fun size(name: String): Pair<Int, Int>? {
                if (name == "OUTPUT") return outWidth to outHeight
                val format = formats[resolve(name) ?: return null]
                return format.width to format.height
            }

            for (pass in passes) {
                if (pass.condition != null && (HookShader.eval(pass.condition, ::size) ?: 0.0) == 0.0) continue
                if (pass.binds.any { resolve(it) == null }) continue
                val main = formats[names.getValue("MAIN")]
                val w = pass.width?.let { HookShader.eval(it, ::size) }?.roundToInt() ?: main.width
                val h = pass.height?.let { HookShader.eval(it, ::size) }?.roundToInt() ?: main.height
                if (w <= 0 || h <= 0) continue
                val inputs = pass.binds.associateWith { checkNotNull(resolve(it)) }
                val target = formats.size
                formats.add(Format(w, h, singleChannelTargets && pass.components == 1))
                logical.add(Step(pass, inputs, target))
                names[pass.target] = target
            }
            foldFinalResize(logical)
            var result = names.getValue("MAIN")
            val output = formats[result]
            if (output.width > outWidth * 1.5 || output.height > outHeight * 1.5) {
                logical.add(Step(null, mapOf("MAIN" to result), formats.size))
                result = formats.size
                formats.add(Format((output.width / 2).coerceAtLeast(1), (output.height / 2).coerceAtLeast(1)))
            }

            // Track versions, not just names. A hook can read and replace MAIN (or STATSMAX)
            // in one draw. The destination cannot alias an input until the following draw.
            val lastUse = IntArray(formats.size)
            for (step in logical) {
                for (input in step.inputs.values) lastUse[input] = step.target
            }
            lastUse[0] = formats.size
            lastUse[result] = formats.size
            val slots = mutableListOf(formats.first())
            val busyThrough = IntArray(formats.size)
            busyThrough[0] = lastUse[0]
            val assigned = IntArray(formats.size)
            val steps = logical.map { step ->
                val format = formats[step.target]
                val slot = slots.indices.firstOrNull { busyThrough[it] < step.target && slots[it] == format }
                    ?: slots.size.also { slots.add(format) }
                busyThrough[slot] = lastUse[step.target]
                assigned[step.target] = slot
                Step(step.hook, step.inputs.mapValues { assigned[it.value] }, slot)
            }
            return SuperResPlan(slots, steps, assigned[result])
        }

        /**
         * The bundled x2 downscale just samples HOOKED at the destination coordinates.
         * The following highlight clamp already does that same linear sample. Draw it at
         * the resolved output size, without an extra full-size texture between the two.
         */
        private fun foldFinalResize(steps: MutableList<Step>) {
            if (steps.size < 2) return
            val clamp = steps.last()
            val resize = steps[steps.lastIndex - 1]
            if (clamp.hook?.desc != "Anime4K-v4.0-De-Ring-Clamp" ||
                resize.hook?.desc != "Anime4K-v4.0-AutoDownscalePre-x2" ||
                clamp.inputs["HOOKED"] != resize.target
            ) return
            val source = resize.inputs["HOOKED"] ?: return
            steps.removeAt(steps.lastIndex - 1)
            steps[steps.lastIndex] = Step(clamp.hook, clamp.inputs + ("HOOKED" to source), clamp.target)
        }
    }
}
