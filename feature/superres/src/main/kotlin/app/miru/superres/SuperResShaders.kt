// Adapted from Ringo-Cove's video_player_android plugin; original BSD-3-Clause
// license is retained in feature/superres/licenses/Flutter-BSD-3-Clause.txt.
package app.miru.superres

/**
 * GLSL ES 3.0 shader templates and hook preamble builder for [SuperResRenderer].
 *
 * Mobile tile-based GPUs (e.g. ARM Mali Valhall, Qualcomm Adreno) execute FP16 (`mediump`) at 2x
 * throughput with half the register footprint. Every intermediate hook render target is already
 * `GL_RGBA16F`, so CNN convolution passes run in `mediump` while texture coordinates and reciprocal
 * texel sizes (`*_pt`) stay `highp` to prevent sub-pixel quantization. Passes that compute explicit
 * texel-grid coordinates using `*_size` (such as FSR EASU and Depth-to-Space) remain `highp`.
 */
internal object SuperResShaders {
    const val VERTEX = """#version 300 es
out highp vec2 v_pos;
void main() {
    highp vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
    v_pos = p;
    gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
}
"""

    // Row 0 of every intermediate texture is the top of the picture, as in mpv.
    const val COPY_FRAGMENT = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
uniform samplerExternalOES tex;
uniform highp mat4 st;
in highp vec2 v_pos;
out mediump vec4 frag_color;
void main() {
    highp vec2 uv = (st * vec4(v_pos.x, 1.0 - v_pos.y, 0.0, 1.0)).xy;
    frag_color = vec4(texture(tex, uv).rgb, 1.0);
}
"""

    const val BOX_FRAGMENT = """#version 300 es
precision mediump float;
uniform sampler2D main_tex;
uniform highp vec2 main_pt;
in highp vec2 v_pos;
out mediump vec4 frag_color;
void main() {
    highp vec2 pt = 0.5 * main_pt;
    frag_color = 0.25 * (texture(main_tex, v_pos + vec2(-pt.x, -pt.y))
        + texture(main_tex, v_pos + vec2(pt.x, -pt.y))
        + texture(main_tex, v_pos + vec2(-pt.x, pt.y))
        + texture(main_tex, v_pos + pt));
}
"""

    const val FINAL_FRAGMENT = """#version 300 es
precision mediump float;
uniform sampler2D main_tex;
uniform sampler2D native_tex;
uniform highp float split;
uniform highp vec2 main_size;
uniform highp vec2 main_pt;
uniform highp vec2 out_size;
in highp vec2 v_pos;
out mediump vec4 frag_color;
// The two central Catmull-Rom weights are nonnegative. One hardware-linear
// lookup can combine them on each axis, reducing a 4x4 filter to 3x3 reads.
vec3 cubicRow(highp vec3 x, highp float y, vec3 weights) {
    return texture(main_tex, vec2(x.x, y)).rgb * weights.x
        + texture(main_tex, vec2(x.y, y)).rgb * weights.y
        + texture(main_tex, vec2(x.z, y)).rgb * weights.z;
}

vec4 bicubic(highp vec2 p) {
    highp vec2 at = p * main_size - 0.5;
    highp vec2 center = floor(at) + 0.5;
    highp vec2 f = fract(at);
    highp vec2 left = f * (-0.5 + f * (1.0 - 0.5 * f));
    highp vec2 right = f * f * (-0.5 + 0.5 * f);
    highp vec2 middle = 1.0 - left - right;
    highp vec2 offset = f * (0.5 + f * (2.0 - 1.5 * f)) / middle;
    highp vec3 x = (center.x + vec3(-1.0, offset.x, 2.0)) * main_pt.x;
    highp vec3 y = (center.y + vec3(-1.0, offset.y, 2.0)) * main_pt.y;
    vec3 weights = vec3(left.x, middle.x, right.x);
    return vec4(cubicRow(x, y.x, weights) * left.y
        + cubicRow(x, y.y, weights) * middle.y
        + cubicRow(x, y.z, weights) * right.y, 1.0);
}
void main() {
    highp vec2 p = vec2(v_pos.x, 1.0 - v_pos.y);
    vec4 c;
    if (p.x < split) {
        c = texture(native_tex, p);
    } else if (abs(main_size.x - out_size.x) < 1.5 && abs(main_size.y - out_size.y) < 1.5) {
        c = texture(main_tex, p);
    } else {
        c = bicubic(p);
    }
    frag_color = vec4(clamp(c.rgb, 0.0, 1.0), 1.0);
}
"""

    fun usesMediump(body: String): Boolean = "_size" !in body

    fun buildHookFragmentSource(pass: HookPass, names: Set<String>): String {
        val mediump = usesMediump(pass.body)
        val precision = if (mediump) "mediump" else "highp"
        val source = StringBuilder(
            "#version 300 es\nprecision $precision float;\nprecision highp int;\nprecision $precision sampler2D;\n" +
                "in highp vec2 v_pos;\nout $precision vec4 frag_color;\n",
        )
        for (name in names) {
            source.append(
                """
                uniform sampler2D ${name}_raw;
                uniform highp vec2 ${name}_size;
                uniform highp vec2 ${name}_pt;
                #define ${name}_pos v_pos
                #define ${name}_tex(pos) texture(${name}_raw, pos)
                #define ${name}_texOff(off) texture(${name}_raw, v_pos + ${name}_pt * (off))
                #define ${name}_mul 1.0
                """.trimIndent(),
            ).append('\n')
        }
        // mpv exposes the hooked texture under its own name as well.
        if ("HOOKED" in names && "MAIN" !in names) {
            for (suffix in listOf("raw", "size", "pos", "pt", "tex", "texOff", "mul")) {
                source.append("#define MAIN_$suffix HOOKED_$suffix\n")
            }
        }
        source.append(pass.body).append("\nvoid main() { frag_color = hook(); }\n")
        return source.toString()
    }
}
