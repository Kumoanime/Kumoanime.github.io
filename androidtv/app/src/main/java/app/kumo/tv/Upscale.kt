package app.kumo.tv

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.Effect
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram

/**
 * Anime upscaling with Anime4K (MIT, github.com/bloc97/Anime4K), run on the GPU while a video plays.
 * Restore cleans up blur and compression on line art. Upscale doubles the resolution when the
 * screen is bigger than the video. The shaders are the original mpv files in assets/anime4k.
 */
@androidx.annotation.OptIn(UnstableApi::class)
object Upscale {
    val names = listOf("Off", "Light", "Strong")

    class Pass(val binds: List<String>, val save: String, val width: String, val height: String, val body: String)

    private val cache = HashMap<String, List<Pass>>()

    private fun load(context: Context, file: String): List<Pass> = synchronized(cache) {
        cache.getOrPut(file) { parse(context.assets.open("anime4k/$file").bufferedReader().use { it.readText() }) }
    }

    /** Splits an mpv user shader into its passes. Every pass starts with //!DESC. */
    fun parse(text: String): List<Pass> {
        val passes = mutableListOf<Pass>()
        var started = false
        var binds = mutableListOf<String>()
        var save = ""
        var width = ""
        var height = ""
        val body = StringBuilder()
        fun flush() {
            if (started) passes += Pass(binds, save, width, height, body.toString())
            binds = mutableListOf(); save = ""; width = ""; height = ""; body.clear()
        }
        for (line in text.lines()) {
            val t = line.trim()
            when {
                t.startsWith("//!DESC") -> { flush(); started = true }
                !started -> {}
                t.startsWith("//!BIND ") -> binds += t.removePrefix("//!BIND ").trim()
                t.startsWith("//!SAVE ") -> save = t.removePrefix("//!SAVE ").trim()
                t.startsWith("//!WIDTH ") -> width = t.removePrefix("//!WIDTH ").trim()
                t.startsWith("//!HEIGHT ") -> height = t.removePrefix("//!HEIGHT ").trim()
                t.startsWith("//!") -> {}
                else -> body.appendLine(line)
            }
        }
        flush()
        return passes
    }

    /** The video effects for a level (0 is none). Light uses the small networks, Strong the medium ones. */
    fun effects(context: Context, level: Int): List<Effect> {
        if (level <= 0) return emptyList()
        val app = context.applicationContext
        val m = app.resources.displayMetrics
        val size = if (level >= 2) "M" else "S"
        return listOf(
            Anime4KEffect(
                load(app, "Anime4K_Restore_CNN_$size.glsl"),
                load(app, "Anime4K_Upscale_CNN_x2_$size.glsl"),
                maxOf(m.widthPixels, m.heightPixels),
                minOf(m.widthPixels, m.heightPixels),
            ),
        )
    }
}

@UnstableApi
class Anime4KEffect(
    val restore: List<Upscale.Pass>,
    val upscale: List<Upscale.Pass>,
    val screenW: Int,
    val screenH: Int,
) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram = Anime4KProgram(this, useHdr)
}

@UnstableApi
private class Anime4KProgram(private val fx: Anime4KEffect, hdr: Boolean) : BaseGlShaderProgram(hdr, 1) {
    private class Step(val pass: Upscale.Pass, val program: GlProgram, val w: Int, val h: Int, var tex: Int = 0, var fbo: Int = 0)

    private val programs = HashMap<Pair<Upscale.Pass, Boolean>, GlProgram>()
    private var steps = emptyList<Step>()
    private var inW = 0
    private var inH = 0

    init {
        // The networks keep negative values between passes, so they need float textures to draw into.
        val ext = GLES20.glGetString(GLES20.GL_EXTENSIONS) ?: ""
        if (GlUtil.getContextMajorVersion() < 3 || ("GL_EXT_color_buffer_half_float" !in ext && "GL_EXT_color_buffer_float" !in ext)) {
            throw VideoFrameProcessingException("Upscaling needs OpenGL ES 3 with float render targets")
        }
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        freeSteps()
        inW = inputWidth
        inH = inputHeight
        // As in Anime4K's own setup: upscale only when the screen is over 1.2 times the video.
        val scale = minOf(fx.screenW.toFloat() / inputWidth, fx.screenH.toFloat() / inputHeight)
        val passes = fx.restore + if (scale > 1.2f) fx.upscale else emptyList()
        val sizes = HashMap<String, Pair<Int, Int>>()
        sizes["MAIN"] = inputWidth to inputHeight
        steps = passes.mapIndexed { i, p ->
            val w = eval(p.width, sizes)
            val h = eval(p.height, sizes)
            sizes[p.save] = w to h
            val last = i == passes.lastIndex
            Step(p, programs.getOrPut(p to last) { GlProgram(VERTEX, fragment(p, last)) }, w, h)
        }
        for (s in steps.dropLast(1)) {
            s.tex = GlUtil.createTexture(s.w, s.h, true)
            s.fbo = GlUtil.createFboForTexture(s.tex)
            if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE) {
                throw VideoFrameProcessingException("Upscaling: this GPU can't draw into float textures")
            }
        }
        val out = steps.last()
        android.util.Log.d("KumoUpscale", "${inputWidth}x$inputHeight -> ${out.w}x${out.h} in ${steps.size} passes")
        return Size(out.w, out.h)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        // BaseGlShaderProgram has already bound the output; the last pass draws there.
        val output = IntArray(1)
        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, output, 0)
        val textures = HashMap<String, Triple<Int, Int, Int>>()
        textures["MAIN"] = Triple(inputTexId, inW, inH)
        try {
            for ((i, s) in steps.withIndex()) {
                GlUtil.focusFramebufferUsingCurrentContext(if (i == steps.lastIndex) output[0] else s.fbo, s.w, s.h)
                val p = s.program
                p.use()
                s.pass.binds.distinct().forEachIndexed { unit, name ->
                    val t = textures[name] ?: throw VideoFrameProcessingException("Upscaling: no texture named $name")
                    if (p.getUniformLocation("${name}_raw") >= 0) p.setSamplerTexIdUniform("${name}_raw", t.first, unit)
                    p.setFloatsUniformIfPresent("${name}_size", floatArrayOf(t.second.toFloat(), t.third.toFloat()))
                }
                p.setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
                p.bindAttributesAndUniforms()
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                GlUtil.checkGlError()
                textures[s.pass.save] = Triple(s.tex, s.w, s.h)
            }
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    override fun release() {
        super.release()
        try {
            freeSteps()
            programs.values.forEach { it.delete() }
            programs.clear()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }

    private fun freeSteps() {
        for (s in steps) {
            if (s.fbo != 0) GlUtil.deleteFbo(s.fbo)
            if (s.tex != 0) GlUtil.deleteTexture(s.tex)
        }
        steps = emptyList()
    }

    /** mpv's size expressions are reverse Polish, like "conv2d_last_tf.w 2 *". */
    private fun eval(expr: String, sizes: Map<String, Pair<Int, Int>>): Int {
        val stack = ArrayList<Float>()
        for (token in expr.trim().split(Regex("\\s+"))) {
            when (token) {
                "*", "/", "+", "-" -> {
                    val b = stack.removeAt(stack.size - 1)
                    val a = stack.removeAt(stack.size - 1)
                    stack += when (token) { "*" -> a * b; "/" -> a / b; "+" -> a + b; else -> a - b }
                }
                else -> stack += token.toFloatOrNull() ?: run {
                    val size = sizes[token.substringBefore('.')] ?: throw VideoFrameProcessingException("Upscaling: unknown size $token")
                    (if (token.endsWith(".w")) size.first else size.second).toFloat()
                }
            }
        }
        return stack.last().toInt()
    }

    /**
     * mpv's names for each bound texture, as macros. mpv puts the top of the picture at y = 0 and
     * these textures have it at y = 1, so y is flipped on the way in and out.
     */
    private fun fragment(p: Upscale.Pass, last: Boolean) = buildString {
        appendLine("#version 300 es")
        appendLine("precision highp float;")
        appendLine("precision highp sampler2D;")
        appendLine("in vec2 vTex;")
        appendLine("out vec4 kumoColor;")
        for (b in p.binds.distinct()) {
            appendLine("uniform sampler2D ${b}_raw;")
            appendLine("uniform vec2 ${b}_size;")
            appendLine("#define ${b}_pos vec2(vTex.x, 1.0 - vTex.y)")
            appendLine("#define ${b}_pt (vec2(1.0) / ${b}_size)")
            appendLine("#define ${b}_tex(p) texture(${b}_raw, vec2((p).x, 1.0 - (p).y))")
            appendLine("#define ${b}_texOff(off) ${b}_tex(${b}_pos + ${b}_pt * (off))")
        }
        appendLine(p.body)
        appendLine(
            if (last) "void main() { vec4 c = hook(); kumoColor = vec4(clamp(c.rgb, 0.0, 1.0), 1.0); }"
            else "void main() { kumoColor = hook(); }",
        )
    }

    private companion object {
        const val VERTEX = """#version 300 es
in vec4 aFramePosition;
out vec2 vTex;
void main() {
    gl_Position = aFramePosition;
    vTex = aFramePosition.xy * 0.5 + 0.5;
}
"""
    }
}
