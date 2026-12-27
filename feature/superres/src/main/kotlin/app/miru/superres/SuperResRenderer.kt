// Adapted from Ringo-Cove's video_player_android plugin; original BSD-3-Clause
// license is retained in feature/superres/licenses/Flutter-BSD-3-Clause.txt.
package app.miru.superres

import android.content.res.AssetManager
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Runs the original Anime4K/FSR mpv shader chains between a decoder and an Android Surface.
 *
 * ExoPlayer decodes into [inputSurface]; every frame is copied from the external texture into an
 * RGBA texture (top row first, like mpv), run through the hook passes on half-float render targets,
 * and drawn to a SurfaceView surface. Initialization, shader compilation and disposal are
 * asynchronous; no wait, codec call, or UI surface ownership is hidden inside this class.
 */
class SuperResRenderer(
    private val assets: AssetManager,
    private val onInputSurface: (Surface) -> Unit,
    private val onError: (String) -> Unit,
) : SurfaceTexture.OnFrameAvailableListener {

    private val thread = HandlerThread("MiruSuperRes").apply { start() }
    private val handler = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null
    private var pbuffer: EGLSurface = EGL14.EGL_NO_SURFACE
    private var window: EGLSurface = EGL14.EGL_NO_SURFACE
    private var windowWidth = 0
    private var windowHeight = 0
    private var outputSurface: Surface? = null
    private var viewportWidth = 0
    private var viewportHeight = 0
    private var outputAttached = false

    private var oesTexture = 0
    private lateinit var surfaceTexture: SurfaceTexture
    private lateinit var inputSurface: Surface
    private val transform = FloatArray(16)

    private var copyProgram = 0
    private var copyStLoc = -1
    private var finalProgram = 0
    private var finalSplitLoc = -1
    private var finalMainSizeLoc = -1
    private var finalMainPtLoc = -1
    private var finalOutSizeLoc = -1
    private var downsampleProgram = 0
    private var downsamplePtLoc = -1
    private var maxTextureSize = 4096
    private var checkErrorNextFrame = true
    private var currentEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private val programs = HashMap<HookPass, Program>()
    private val parsed = HashMap<String, List<HookPass>>()
    private var passes: List<HookPass> = emptyList()
    private var config = SuperResConfig(emptyList())

    @Volatile private var videoWidth = 0
    @Volatile private var videoHeight = 0
    private var pixelRatio = 1f

    private var prepared: Frame? = null
    private var filtered = false
    private var supportsRedTarget = false
    private var textureBytes = 0L
    private var filterRuns = 0L
    private val pool = ArrayList<Target>()

    @Volatile private var snapshot = SuperResStatus()
    private var avgMs = 0.0
    private var totalMeasuredMs = 0.0
    private var measuredFrames = 0L
    private var frameIntervalMs = 0.0
    private var frames = 0L
    private var presentations = 0L
    private var generation = 0L
    private var failed: String? = null
    private var initialized = false
    private var haveFrame = false
    private var presentedOutput = false
    private var lastTimestamp = 0L
    private val released = AtomicBoolean(false)
    private val releaseLock = Any()
    private var releaseComplete = false
    private val releaseCallbacks = ArrayList<() -> Unit>()
    private var timerQueries = IntArray(0)
    private data class TimerSample(val query: Int, val frame: Long, val budgetMs: Double)
    private val pendingTimers = ArrayDeque<TimerSample>()
    private val freeTimers = ArrayDeque<Int>()
    private val frameLoad = SuperResFrameLoad()

    /** First frames after a change allocate targets and finish lazy driver compiles. */
    private fun resetStats() {
        avgMs = 0.0
        totalMeasuredMs = 0.0
        measuredFrames = 0
        frameIntervalMs = 0.0
        frames = 0
        generation++
        frameLoad.clear()
        lastTimestamp = 0L
        presentedOutput = false
        checkErrorNextFrame = true
        pendingTimers.clear()
        freeTimers.clear()
        timerQueries.forEach { freeTimers.addLast(it) }
    }

    init {
        handler.post {
            if(released.get()) return@post
            try {
                setUpGl()
                initialized = true
                snapshot = snapshot.copy(initialized = true)
                main.post { if(!released.get() && failed == null) onInputSurface(inputSurface) }
            } catch (t: Throwable) {
                fail("超分初始化失败：${t.message}")
                tearDownGl()
            }
        }
    }

    fun configure(next: SuperResConfig) = enqueue {
        try {
            val normalized = next.copy(compareSplit = next.compareSplit.coerceIn(0f, 1f))
            if(normalized == config) return@enqueue
            if (normalized.shaders == config.shaders && normalized.fit == config.fit) {
                // Timing changes affect overload detection, not texture dimensions or pixels.
                val retimed = normalized.playbackSpeed != config.playbackSpeed ||
                    normalized.frameRateHint != config.frameRateHint
                config = normalized
                if (retimed) resetStats()
                redrawRetainedFrame()
                if (retimed) publish()
                return@enqueue
            }
            check(next.shaders.size <= 12) { "着色器链过长" }
            val chain = next.shaders.flatMap { name ->
                require(name.matches(Regex("[A-Za-z0-9_]+"))) { "无效着色器名称" }
                parsed.getOrPut(name) {
                    HookShader.parse(assets.open("anime4k/$name.glsl").bufferedReader().use { it.readText() })
                }
            }
            // mpv runs PREKERNEL hooks after every MAIN hook, right before the final scaler.
            passes = chain.filter { it.hook == "MAIN" } + chain.filter { it.hook == "PREKERNEL" }
            config = normalized
            for (pass in passes) program(pass)
            clearPool()
            resetStats()
            redrawRetainedFrame()
            publish()
        } catch (t: Throwable) {
            fail("超分着色器加载失败：${t.message}")
        }
    }

    fun setVideoSize(width: Int, height: Int, pixelWidthHeightRatio: Float = 1f) = enqueue {
        if(videoWidth != width || videoHeight != height || pixelRatio != pixelWidthHeightRatio) {
            videoWidth = width.coerceAtLeast(0)
            videoHeight = height.coerceAtLeast(0)
            pixelRatio = pixelWidthHeightRatio.takeIf { it.isFinite() && it > 0f } ?: 1f
            if(width > 0 && height > 0) surfaceTexture.setDefaultBufferSize(width, height)
            clearPool()
            resetStats()
            redrawRetainedFrame()
            publish()
        }
    }

    fun setCompare(split: Float) = enqueue {
        val normalized = split.coerceIn(0f, 1f)
        if (normalized == config.compareSplit) return@enqueue
        config = config.copy(compareSplit = normalized)
        // Redraw the retained decoded frame so comparison also follows a drag while paused.
        redrawRetainedFrame()
    }

    /** SurfaceView owns the supplied Surface; this renderer never releases it. */
    fun attachOutput(surface: Surface, width: Int, height: Int) = enqueue {
        val changed = outputSurface !== surface || width != viewportWidth || height != viewportHeight || !outputAttached
        if(changed) {
            destroyWindow()
            clearPool()
            resetStats()
        }
        outputSurface = surface
        viewportWidth = width.coerceAtLeast(0)
        viewportHeight = height.coerceAtLeast(0)
        outputAttached = surface.isValid && width > 0 && height > 0
        if(changed) redrawRetainedFrame()
        publish()
    }

    /** Keep draining the decoder input while its display Surface is unavailable. */
    fun detachOutput() = enqueue {
        outputAttached = false
        outputSurface = null
        destroyWindow()
        publish()
    }

    fun status(): SuperResStatus = snapshot

    private fun enqueue(block: () -> Unit): Boolean {
        if(released.get()) return false
        return handler.post {
            if(!released.get() && initialized && failed == null)
                runCatching(block).onFailure { fail("超分渲染失败：${it.message}") }
        }
    }

    /** Completion runs on main after EGL disconnects from output, allowing decoder direct output. */
    fun release(onReleased: (() -> Unit)? = null) {
        if(onReleased != null) synchronized(releaseLock) {
            if(releaseComplete) main.post(onReleased) else releaseCallbacks.add(onReleased)
        }
        if (!released.compareAndSet(false, true)) return
        snapshot = snapshot.copy(active = false)
        handler.post {
            try {
                tearDownGl()
            } finally {
                val callbacks = synchronized(releaseLock) {
                    releaseComplete = true
                    releaseCallbacks.toList().also { releaseCallbacks.clear() }
                }
                main.post { callbacks.forEach { it() } }
                thread.quitSafely()
            }
        }
    }

    override fun onFrameAvailable(st: SurfaceTexture) {
        if (released.get()) return
        try {
            surfaceTexture.updateTexImage()
            filtered = false
            haveFrame = true
            if (failed != null || !outputAttached) return
            val timestamp = surfaceTexture.timestamp
            if (lastTimestamp != 0L && timestamp > lastTimestamp) {
                val interval = (timestamp - lastTimestamp) / 1e6
                if (interval < 250) {
                    val scaled = interval / config.playbackSpeed.takeIf { it.isFinite() && it > 0f }.let { it ?: 1f }
                    frameIntervalMs = if (frameIntervalMs == 0.0) scaled else frameIntervalMs * 0.9 + scaled * 0.1
                }
            }
            lastTimestamp = timestamp
            render(true)
        } catch (t: Throwable) {
            fail("超分渲染失败：${t.message}")
        }
    }

    private fun fail(message: String) {
        if (failed != null) return
        failed = message
        snapshot = snapshot.copy(active = false, error = message)
        main.post { if(!released.get()) onError(message) }
    }

    private fun publish(passes: Int = snapshot.passes, outW: Int = snapshot.outputWidth, outH: Int = snapshot.outputHeight) {
        snapshot = SuperResStatus(initialized = initialized, active = initialized && failed == null && outputAttached && presentedOutput,
            inputWidth = videoWidth, inputHeight = videoHeight, outputWidth = outW, outputHeight = outH,
            viewportWidth = viewportWidth, viewportHeight = viewportHeight,
            imageRect = prepared?.rect ?: SuperResPolicy.imageRect(videoWidth, videoHeight, viewportWidth, viewportHeight, config.fit, pixelRatio),
            filterRuns = filterRuns, textureBytes = textureBytes,
            gpuMs = avgMs, averageMs = if(measuredFrames > 0) totalMeasuredMs / measuredFrames else 0.0,
            frameIntervalMs = frameBudget(), passes = passes, frames = frames, presentations = presentations, generation = generation,
            timing = if(timerQueries.isEmpty()) SuperResTiming.SYNCHRONIZED_RENDER else SuperResTiming.GPU_QUERY,
            consecutiveOverloadedFrames = frameLoad.consecutive, overloadDetected = frameLoad.overloadDetected, error = failed)
    }

    /** Retained decoded pixels can be reprocessed while paused; these are not new decoder frames. */
    private fun redrawRetainedFrame() {
        if(haveFrame && failed == null && outputAttached)
            runCatching { render(false) }.onFailure { fail("超分渲染失败：${it.message}") }
    }

    private fun frameBudget(): Double = if(config.frameRateHint.isFinite() && config.frameRateHint > 0f)
        1000.0 / config.frameRateHint / config.playbackSpeed.coerceAtLeast(.1f) else frameIntervalMs

    private fun measured(frame: Long, ms: Double, budget: Double) {
        if(frame < WARMUP_FRAMES || !ms.isFinite() || ms <= 0) return
        avgMs = if(avgMs == 0.0) ms else avgMs * .8 + ms * .2
        totalMeasuredMs += ms
        measuredFrames++
        frameLoad.record(frame, ms, budget)
    }

    private fun collectTimers() {
        val value = IntArray(1)
        while(pendingTimers.isNotEmpty()) {
            val sample = pendingTimers.first()
            GLES30.glGetQueryObjectuiv(sample.query, GLES30.GL_QUERY_RESULT_AVAILABLE, value, 0)
            if(value[0] == 0) break
            GLES30.glGetIntegerv(GL_GPU_DISJOINT_EXT, value, 0)
            if(value[0] == 0) {
                GLES30.glGetQueryObjectuiv(sample.query, GLES30.GL_QUERY_RESULT, value, 0)
                measured(sample.frame, (value[0].toLong() and 0xffffffffL) / 1e6, sample.budgetMs)
            } else { frameLoad.record(sample.frame, Double.NaN, sample.budgetMs) }
            pendingTimers.removeFirst()
            freeTimers.addLast(sample.query)
        }
    }

    // region GL setup

    private fun setUpGl() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "eglInitialize" }
        val attributes = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE)
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        check(EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) && count[0] > 0) {
            "设备不支持 OpenGL ES 3"
        }
        eglConfig = configs[0]
        context = EGL14.eglCreateContext(
            display, eglConfig, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        check(context != EGL14.EGL_NO_CONTEXT) { "eglCreateContext" }
        pbuffer = EGL14.eglCreatePbufferSurface(
            display, eglConfig, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)) { "eglMakeCurrent" }
        currentEglSurface = pbuffer
        val maxSizeArr = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, maxSizeArr, 0)
        if (maxSizeArr[0] > 0) maxTextureSize = maxSizeArr[0]

        val extensions = GLES30.glGetString(GLES30.GL_EXTENSIONS) ?: ""
        supportsRedTarget = "GL_EXT_color_buffer_float" in extensions
        if ("GL_EXT_disjoint_timer_query" in extensions) {
            val bits = IntArray(1)
            GLES30.glGetQueryiv(GL_TIME_ELAPSED_EXT, GL_QUERY_COUNTER_BITS_EXT, bits, 0)
            if (GLES30.glGetError() == GLES30.GL_NO_ERROR && bits[0] >= 30) {
                timerQueries = IntArray(8)
                GLES30.glGenQueries(timerQueries.size, timerQueries, 0)
                timerQueries.forEach { freeTimers.addLast(it) }
                // Clear pre-existing DVFS/disjoint state before measuring this chain.
                GLES30.glGetIntegerv(GL_GPU_DISJOINT_EXT, bits, 0)
            }
        }
        check("GL_EXT_color_buffer_half_float" in extensions || "GL_EXT_color_buffer_float" in extensions) {
            "设备不支持浮点渲染目标"
        }

        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        oesTexture = ids[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexture)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        surfaceTexture = SurfaceTexture(oesTexture)
        surfaceTexture.setOnFrameAvailableListener(this, handler)
        inputSurface = Surface(surfaceTexture)

        copyProgram = link(SuperResShaders.VERTEX, SuperResShaders.COPY_FRAGMENT)
        val copyTexLoc = GLES30.glGetUniformLocation(copyProgram, "tex")
        copyStLoc = GLES30.glGetUniformLocation(copyProgram, "st")
        finalProgram = link(SuperResShaders.VERTEX, SuperResShaders.FINAL_FRAGMENT)
        val finalMainLoc = GLES30.glGetUniformLocation(finalProgram, "main_tex")
        val finalNativeLoc = GLES30.glGetUniformLocation(finalProgram, "native_tex")
        finalSplitLoc = GLES30.glGetUniformLocation(finalProgram, "split")
        finalMainSizeLoc = GLES30.glGetUniformLocation(finalProgram, "main_size")
        finalMainPtLoc = GLES30.glGetUniformLocation(finalProgram, "main_pt")
        finalOutSizeLoc = GLES30.glGetUniformLocation(finalProgram, "out_size")
        downsampleProgram = link(SuperResShaders.VERTEX, SuperResShaders.BOX_FRAGMENT)
        val downsampleTexLoc = GLES30.glGetUniformLocation(downsampleProgram, "main_tex")
        downsamplePtLoc = GLES30.glGetUniformLocation(downsampleProgram, "main_pt")
        GLES30.glUseProgram(copyProgram)
        GLES30.glUniform1i(copyTexLoc, 0)
        GLES30.glUseProgram(downsampleProgram)
        GLES30.glUniform1i(downsampleTexLoc, 0)
        GLES30.glUseProgram(finalProgram)
        GLES30.glUniform1i(finalMainLoc, 0)
        GLES30.glUniform1i(finalNativeLoc, 1)
    }

    private fun tearDownGl() {
        if (display == EGL14.EGL_NO_DISPLAY) return
        EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)
        currentEglSurface = pbuffer
        for (program in programs.values) GLES30.glDeleteProgram(program.id)
        programs.clear()
        if (timerQueries.isNotEmpty()) GLES30.glDeleteQueries(timerQueries.size, timerQueries, 0)
        if (copyProgram != 0) GLES30.glDeleteProgram(copyProgram)
        if (finalProgram != 0) GLES30.glDeleteProgram(finalProgram)
        if (downsampleProgram != 0) GLES30.glDeleteProgram(downsampleProgram)
        clearPool()
        if (oesTexture != 0) GLES30.glDeleteTextures(1, intArrayOf(oesTexture), 0)
        if (::surfaceTexture.isInitialized) surfaceTexture.release()
        if (::inputSurface.isInitialized) inputSurface.release()
        destroyWindow()
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        currentEglSurface = EGL14.EGL_NO_SURFACE
        if (pbuffer != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, pbuffer)
        if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
        EGL14.eglTerminate(display)
        display = EGL14.EGL_NO_DISPLAY
        initialized = false
        snapshot = snapshot.copy(initialized = false, active = false)
    }

    private fun destroyWindow() {
        if (window != EGL14.EGL_NO_SURFACE) {
            if (currentEglSurface === window) {
                EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)
                currentEglSurface = pbuffer
            }
            EGL14.eglDestroySurface(display, window)
            window = EGL14.EGL_NO_SURFACE
        }
        windowWidth = 0
        windowHeight = 0
    }

    private fun makeCurrent(surface: EGLSurface, label: String) {
        if (currentEglSurface === surface) return
        check(EGL14.eglMakeCurrent(display, surface, surface, context)) { "eglMakeCurrent($label)" }
        currentEglSurface = surface
    }

    private fun ensureWindow(width: Int, height: Int): Boolean {
        if (window != EGL14.EGL_NO_SURFACE && width == windowWidth && height == windowHeight) {
            return true
        }
        destroyWindow()
        val surface = outputSurface?.takeIf { outputAttached && it.isValid } ?: return false
        window = EGL14.eglCreateWindowSurface(
            display, eglConfig, surface, intArrayOf(EGL14.EGL_NONE), 0)
        check(window != EGL14.EGL_NO_SURFACE) { "eglCreateWindowSurface: 0x${EGL14.eglGetError().toString(16)}" }
        windowWidth = width
        windowHeight = height
        return true
    }

    private fun clearPool() {
        pool.forEach { it.delete() }
        pool.clear()
        textureBytes = 0L
        prepared = null
        filtered = false
    }

    // endregion

    // region Rendering

    private class Target(val texture: Int, val fbo: Int, val width: Int, val height: Int) {
        fun delete() {
            GLES30.glDeleteFramebuffers(1, intArrayOf(fbo), 0)
            GLES30.glDeleteTextures(1, intArrayOf(texture), 0)
        }
    }

    private class Program(
        val id: Int,
        val samplers: List<Pair<String, Int>>,
        val sizes: List<Pair<String, Int>>,
        val pts: List<Pair<String, Int>>,
    )

    private fun newTarget(width: Int, height: Int, red: Boolean): Target {
        check(width in 1..maxTextureSize && height in 1..maxTextureSize) { "渲染尺寸超出设备限制" }
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        val texture = ids[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        val format = if (red) GLES30.GL_R16F else GLES30.GL_RGBA16F
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, format, width, height)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glGenFramebuffers(1, ids, 0)
        val fbo = ids[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, texture, 0)
        val target = Target(texture, fbo, width, height)
        if (GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            target.delete()
            if (red) {
                supportsRedTarget = false
                return newTarget(width, height, false)
            }
            error("浮点渲染目标不可用")
        }
        return target
    }

    /** Resolve GL handles once. The decoder, hook chain and viewport have fixed dimensions
     * until configure, setVideoSize or attachOutput invalidates the plan. */
    private class Uniform(val location: Int, val x: Float, val y: Float)
    private class Draw(
        val program: Int,
        val target: Target,
        val textures: IntArray,
        val uniforms: Array<Uniform>,
    )
    private class Frame(
        val source: Target,
        val result: Target,
        val draws: Array<Draw>,
        val rect: SuperResImageRect,
        val outWidth: Int,
        val outHeight: Int,
    )

    private fun prepareFrame(width: Int, height: Int): Frame {
        val rect = SuperResPolicy.imageRect(width, height, viewportWidth, viewportHeight, config.fit, pixelRatio)
        val boxW = rect.width.coerceAtLeast(2f)
        val boxH = rect.height.coerceAtLeast(2f)
        val limit = min(maxTextureSize, 4096).toDouble()
        val factor = min(1.0, min(limit / boxW, limit / boxH))
        val outW = max(2, (boxW * factor).roundToInt() and 1.inv())
        val outH = max(2, (boxH * factor).roundToInt() and 1.inv())
        val plan = SuperResPlan.build(passes, width, height, outW, outH, supportsRedTarget)
        for (format in plan.textures) {
            val red = format.singleChannel && supportsRedTarget
            pool.add(newTarget(format.width, format.height, red))
            textureBytes += format.width.toLong() * format.height * (if (red && supportsRedTarget) 2 else 8)
        }
        val draws = plan.steps.map { step ->
            val target = pool[step.target]
            fun texture(name: String) = pool[step.inputs.getValue(name)]
            val hook = step.hook
            if (hook == null) {
                val main = texture("MAIN")
                Draw(downsampleProgram, target, intArrayOf(main.texture),
                    arrayOf(Uniform(downsamplePtLoc, 1f / main.width, 1f / main.height)))
            } else {
                val program = program(hook)
                val textures = IntArray(program.samplers.size) { texture(program.samplers[it].first).texture }
                val uniforms = buildList {
                    for ((name, location) in program.sizes) {
                        val t = texture(name)
                        add(Uniform(location, t.width.toFloat(), t.height.toFloat()))
                    }
                    for ((name, location) in program.pts) {
                        val t = texture(name)
                        add(Uniform(location, 1f / t.width, 1f / t.height))
                    }
                }
                Draw(program.id, target, textures, uniforms.toTypedArray())
            }
        }.toTypedArray()
        return Frame(pool.first(), pool[plan.result], draws, rect, outW, outH)
    }

    private fun invalidateColorAttachment() {
        GLES30.glInvalidateFramebuffer(GLES30.GL_FRAMEBUFFER, 1, INVALIDATE_COLOR_ATTACHMENT, 0)
    }

    private fun filterFrame(frame: Frame) {
        val source = frame.source
        surfaceTexture.getTransformMatrix(transform)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, source.fbo)
        invalidateColorAttachment()
        GLES30.glViewport(0, 0, source.width, source.height)
        GLES30.glUseProgram(copyProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexture)
        GLES30.glUniformMatrix4fv(copyStLoc, 1, false, transform, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        for (draw in frame.draws) {
            val target = draw.target
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.fbo)
            invalidateColorAttachment()
            GLES30.glViewport(0, 0, target.width, target.height)
            GLES30.glUseProgram(draw.program)
            for (unit in draw.textures.indices) {
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, draw.textures[unit])
            }
            for (uniform in draw.uniforms) {
                GLES30.glUniform2f(uniform.location, uniform.x, uniform.y)
            }
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        }
        filterRuns++
        filtered = true
    }

    private fun render(measure: Boolean) {
        val width = videoWidth
        val height = videoHeight
        if (width <= 0 || height <= 0) return
        val started = SystemClock.elapsedRealtimeNanos()
        if (!ensureWindow(viewportWidth, viewportHeight)) return
        makeCurrent(window, "output")
        val frame = prepared ?: prepareFrame(width, height).also { prepared = it }
        collectTimers()
        val query = if (measure && frames >= WARMUP_FRAMES) freeTimers.removeFirstOrNull() ?: 0 else 0
        if (query != 0) GLES30.glBeginQuery(GL_TIME_ELAPSED_EXT, query)

        // Moving the comparison divider only changes a final uniform. The decoded original
        // and the last enhanced texture stay live until the next frame or configuration.
        if (!filtered) filterFrame(frame)
        val rect = frame.rect
        val mainTexture = frame.result
        val native = frame.source

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        // A negative viewport origin crops cover; contain leaves black bars. Top-left UI coords
        // become bottom-left GL viewport coordinates without modifying source sampling.
        val drawW = rect.width.roundToInt().coerceAtLeast(1)
        val drawH = rect.height.roundToInt().coerceAtLeast(1)
        GLES30.glViewport(rect.left.roundToInt(), (viewportHeight - rect.bottom).roundToInt(), drawW, drawH)
        GLES30.glUseProgram(finalProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, mainTexture.texture)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, native.texture)
        GLES30.glUniform1f(finalSplitLoc, config.compareSplit)
        GLES30.glUniform2f(finalMainSizeLoc, mainTexture.width.toFloat(), mainTexture.height.toFloat())
        GLES30.glUniform2f(finalMainPtLoc, 1f / mainTexture.width.toFloat(), 1f / mainTexture.height.toFloat())
        GLES30.glUniform2f(finalOutSizeLoc, drawW.toFloat(), drawH.toFloat())
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        if (checkErrorNextFrame || frames < WARMUP_FRAMES) {
            check(GLES30.glGetError() == GLES30.GL_NO_ERROR) { "OpenGL frame error" }
            checkErrorNextFrame = false
        }
        // Timestamp every rendered frame without serializing the GPU queue. Drivers lacking
        // timer queries use an explicitly identified synchronized render duration instead.
        if (query != 0) {
            GLES30.glEndQuery(GL_TIME_ELAPSED_EXT)
            pendingTimers.addLast(TimerSample(query, frames, frameBudget()))
        }
        if (measure && timerQueries.isEmpty()) GLES30.glFinish()
        EGLExt.eglPresentationTimeANDROID(display, window, surfaceTexture.timestamp)
        check(EGL14.eglSwapBuffers(display, window)) { "eglSwapBuffers" }
        if (measure && timerQueries.isEmpty()) {
            val ms = (SystemClock.elapsedRealtimeNanos() - started) / 1e6
            measured(frames, ms, frameBudget())
        }
        if(measure) frames++
        presentedOutput = true
        presentations++
        publish(frame.draws.size, frame.outWidth, frame.outHeight)
    }

    // endregion

    // region Shaders

    private fun program(pass: HookPass): Program = programs.getOrPut(pass) {
        val names = LinkedHashSet<String>()
        pass.binds.forEach { names.add(it) }
        val id = link(SuperResShaders.VERTEX, SuperResShaders.buildHookFragmentSource(pass, names))
        Program(
            id,
            names.map { it to GLES30.glGetUniformLocation(id, "${it}_raw") }.filter { it.second >= 0 },
            names.map { it to GLES30.glGetUniformLocation(id, "${it}_size") }.filter { it.second >= 0 },
            names.map { it to GLES30.glGetUniformLocation(id, "${it}_pt") }.filter { it.second >= 0 },
        ).also { program ->
            GLES30.glUseProgram(program.id)
            program.samplers.forEachIndexed { unit, (_, location) -> GLES30.glUniform1i(location, unit) }
        }
    }

    private fun compile(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(shader)
            GLES30.glDeleteShader(shader)
            throw IllegalStateException(log.take(300))
        }
        return shader
    }

    private fun link(vertex: String, fragment: String): Int {
        val vs = compile(GLES30.GL_VERTEX_SHADER, vertex)
        val fs = compile(GLES30.GL_FRAGMENT_SHADER, fragment)
        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vs)
        GLES30.glAttachShader(program, fs)
        GLES30.glLinkProgram(program)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(program)
            GLES30.glDeleteProgram(program)
            throw IllegalStateException(log.take(300))
        }
        return program
    }

    private companion object {
        const val WARMUP_FRAMES = 6L
        const val GL_TIME_ELAPSED_EXT = 0x88BF
        const val GL_GPU_DISJOINT_EXT = 0x8FBB
        const val GL_QUERY_COUNTER_BITS_EXT = 0x8864
        val INVALIDATE_COLOR_ATTACHMENT = intArrayOf(GLES30.GL_COLOR_ATTACHMENT0)
    }

    // endregion
}
