package com.dualdex.emulator

import android.content.Context
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.util.AttributeSet
import android.util.Log
import android.view.MotionEvent
import android.view.SurfaceHolder
import com.dualdex.system.SystemId
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

internal class EmulationLoopController(
    private val coordinator: LibretroCoreCoordinator = LibretroCoreCoordinator.defaultInstance,
    private val joinTimeoutMs: Long = DEFAULT_JOIN_TIMEOUT_MS,
    private val onWarn: (String) -> Unit = {},
    private val onError: (String, Throwable) -> Unit = { _, _ -> }
) {
    internal class RunSession(val token: Long) {
        val cancelled = AtomicBoolean(false)
        @Volatile var thread: Thread? = null
    }

    private val lifecycleLock = Any()
    @Volatile private var activeSession: RunSession? = null
    private val retiringThreads = mutableListOf<Thread>()

    /** Optional test hook invoked after the loop entry check and before [coordinator.stepFrameForSession]. */
    internal var beforeStepHookForTest: ((Long) -> Unit)? = null

    val isRunning: Boolean
        get() {
            val session = activeSession ?: return false
            return !session.cancelled.get() && coordinator.isPacingSessionActive(session.token)
        }

    val retiringCount: Int
        get() = synchronized(lifecycleLock) {
            retiringThreads.removeAll { !it.isAlive }
            retiringThreads.size
        }

    fun start(
        rateProvider: () -> Float,
        onEffectiveSpeedChanged: (Float) -> Unit = {}
    ) {
        synchronized(lifecycleLock) {
            retiringThreads.removeAll { !it.isAlive }
            val existing = activeSession
            if (existing != null && !existing.cancelled.get() && coordinator.isPacingSessionActive(existing.token)) {
                return
            }
            if (existing != null) {
                existing.cancelled.set(true)
                existing.thread?.let { thread ->
                    if (thread.isAlive && thread !in retiringThreads) {
                        retiringThreads.add(thread)
                    }
                }
                activeSession = null
            }
            val token = coordinator.beginPacingSession()
            val session = RunSession(token)
            val thread = try {
                Thread(
                    { runLoop(session, rateProvider, onEffectiveSpeedChanged) },
                    "DualDexEmuLoop-${session.token}"
                ).apply {
                    isDaemon = true
                    priority = Thread.MAX_PRIORITY
                }
            } catch (t: Throwable) {
                coordinator.endPacingSession(token)
                throw t
            }
            session.thread = thread
            activeSession = session
            try {
                thread.start()
            } catch (t: Throwable) {
                if (activeSession === session) {
                    activeSession = null
                }
                coordinator.endPacingSession(token)
                throw t
            }
        }
    }

    fun stop(onEffectiveSpeedChanged: ((Float) -> Unit)? = null) {
        val threadsToStop = mutableListOf<Thread>()
        var stoppedCoordinatorSession = false
        synchronized(lifecycleLock) {
            retiringThreads.removeAll { !it.isAlive }
            val session = activeSession
            if (session != null) {
                session.cancelled.set(true)
                activeSession = null
                stoppedCoordinatorSession = coordinator.endPacingSession(session.token)
                session.thread?.let { thread ->
                    if (thread.isAlive && thread !in retiringThreads) {
                        retiringThreads.add(thread)
                    }
                }
            }
            threadsToStop.addAll(retiringThreads)
        }
        if (stoppedCoordinatorSession) {
            onEffectiveSpeedChanged?.invoke(1.0f)
        }
        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(joinTimeoutMs)
        for (thread in threadsToStop) {
            thread.interrupt()
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime())
            if (remainingMs > 0) {
                try {
                    thread.join(remainingMs)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
        }
        synchronized(lifecycleLock) {
            retiringThreads.removeAll { !it.isAlive }
            for (thread in retiringThreads) {
                onWarn("emulation thread ${thread.name} still alive ${joinTimeoutMs}ms after stop; retaining retiring reference")
            }
        }
    }

    internal fun awaitRetiringForTest(timeoutMs: Long = 5_000L): Boolean {
        val snapshot = synchronized(lifecycleLock) {
            retiringThreads.removeAll { !it.isAlive }
            retiringThreads.toList()
        }
        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        for (thread in snapshot) {
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime()).coerceAtLeast(1L)
            thread.join(remainingMs)
        }
        return retiringCount == 0
    }

    private fun runLoop(
        session: RunSession,
        rateProvider: () -> Float,
        onEffectiveSpeedChanged: (Float) -> Unit
    ) {
        var nextDeadlineNs = System.nanoTime()

        FastForwardDiagnostics.refreshFromSystemProperty()
        FastForwardDiagnostics.onEmulationLoopStart()
        var lastReportedRate = 1.0f

        try {
            while (!session.cancelled.get() && coordinator.isPacingSessionActive(session.token)) {
                val rate = rateProvider().coerceAtLeast(0.01f)
                if (rate != lastReportedRate) {
                    lastReportedRate = rate
                    onEffectiveSpeedChanged(rate)
                }
                val speed = rate.toInt().coerceIn(1, 8)
                val targetIntervalNs = (frameIntervalNs(coordinator.activeSystem) / rate).toLong().coerceAtLeast(1_000_000L)
                FastForwardDiagnostics.onSpeedChanged(speed)
                FastForwardDiagnostics.setTargetInterval(targetIntervalNs)
                FastForwardDiagnostics.onLoopIteration()

                beforeStepHookForTest?.invoke(session.token)
                if (session.cancelled.get() || !coordinator.isPacingSessionActive(session.token)) break

                // A throw here previously killed the loop silently, leaving a permanently black
                // screen with audio still playing and no diagnostic anywhere.
                // This thread only paces frames: stepFrameForSession() takes the fair core lock in
                // turn with queued save/load/ROM-switch/polling commands, re-checks the session
                // token at admission, and runs retro_run on the coordinator's single owner thread.
                try {
                    coordinator.stepFrameForSession(session.token)
                } catch (t: Throwable) {
                    onError("stepFrame() failed; emulation loop is aborting", t)
                    break
                }
                if (session.cancelled.get() || !coordinator.isPacingSessionActive(session.token)) break

                nextDeadlineNs += targetIntervalNs
                val now = System.nanoTime()
                val sleepNs = nextDeadlineNs - now

                if (sleepNs > 0) {
                    val sleepMs = sleepNs / 1_000_000L
                    val sleepRemNs = (sleepNs % 1_000_000L).toInt()
                    if (sleepMs > 0 || sleepRemNs > 200_000) {
                        try {
                            Thread.sleep(sleepMs, sleepRemNs)
                        } catch (_: InterruptedException) {
                            break
                        }
                    }
                    FastForwardDiagnostics.noteWakeLateness(System.nanoTime() - nextDeadlineNs)
                } else {
                    FastForwardDiagnostics.onLeftOverDeadline(-sleepNs)
                    if (sleepNs < -targetIntervalNs * 3) {
                        // Fell behind deadline by more than 3 frames (e.g. hitch or pause) -> reset deadline
                        FastForwardDiagnostics.onDeadlineReset(-sleepNs / targetIntervalNs)
                        nextDeadlineNs = now
                    }
                }

                FastForwardDiagnostics.tick()
            }
        } finally {
            val endedCoordinatorSession = synchronized(lifecycleLock) {
                retiringThreads.remove(Thread.currentThread())
                if (activeSession === session) {
                    activeSession = null
                }
                coordinator.endPacingSession(session.token)
            }
            if (endedCoordinatorSession) {
                onEffectiveSpeedChanged(1.0f)
            }
        }
    }

    companion object {
        const val DEFAULT_JOIN_TIMEOUT_MS = 300L

        private const val GBA_FRAME_NS = 16_742_706L // 59.7275 fps, also GB and GBC
        private const val NDS_FRAME_NS = 16_715_113L // 59.8261 fps

        internal fun frameIntervalNs(system: SystemId?): Long =
            if (system == SystemId.NDS) NDS_FRAME_NS else GBA_FRAME_NS
    }
}

class EmulatorSurfaceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    /** Injected so held-input state can outlive this view when its activity is recreated. */
    private val inputManager: InputManager = InputManager()
) : GLSurfaceView(context, attrs), GLSurfaceView.Renderer {

    private companion object {
        const val TAG = "DualDexEmu"
        /** Two triangle-strip quads of four (x, y) vertices. */
        const val NDS_QUAD_FLOATS = 2 * 4 * 2
    }

    fun setShortcutHandler(handler: ((InputManager.Trigger) -> Unit)?) { inputManager.onShortcut = handler }
    fun setTriggerHoldHandler(handler: ((InputManager.Trigger, Boolean) -> Unit)?) { inputManager.onTriggerHold = handler }
    fun setChordHandler(handler: ((ChordMatcher.Chord) -> Unit)?) { inputManager.onChord = handler }
    fun setRewindChordEnabled(enabled: Boolean) { inputManager.rewindChordEnabled = enabled }
    fun resetTriggerHolds() { inputManager.resetTriggers() }

    /** Releases buttons, chords, touch overlay, trigger holds and the DS stylus (pause, focus loss, unload). */
    fun releaseAllInputs() {
        inputManager.releaseAllInputs()
        stylus.cancel()
    }
    fun setSwapAB(swap: Boolean) { inputManager.swapAB = swap }
    fun setTouchMask(mask: Int) { inputManager.touchMask = mask }

    /** Transient hold-to-speed override (L2 slow-mo / R2 fast-forward); 0 = none. */
    @Volatile
    var holdSpeed: Float = 0f
    private val pixelBuffer: ByteBuffer =
        ByteBuffer.allocateDirect(CoreVideoGeometry.MAX_FRAME_BYTES).order(ByteOrder.nativeOrder())
    private val frameMetadata = IntArray(4) // width, height, pitch, pixelFormat
    private var textureId: Int = 0
    private var isTextureAllocated = false
    private var lastAllocatedWidth = 0
    private var lastAllocatedHeight = 0
    private var lastAllocatedFormat = 0

    @Volatile
    private var speedMultiplier: Int = 1
    /** Per-ROM smart fast-forward; null disables it. Set from MainActivity after a ROM loads. */
    @Volatile var smartFastForward: SmartFastForward? = null
    /** Optional callback fired when effective frame speed changes (used by pitch-steady FF audio). */
    @Volatile var onEffectiveSpeedChanged: ((Float) -> Unit)? = null

    /** Written on the GL thread only when the core's frame geometry changes. */
    private val geometryTracker = CoreVideoGeometryTracker()

    /** Geometry of the most recent core frame; [CoreVideoGeometry.GBA_DEFAULT] before the first one. */
    val currentVideoGeometry: CoreVideoGeometry get() = geometryTracker.current

    /** Invoked on the main thread when [currentVideoGeometry] changes (never per frame). */
    @Volatile var onVideoGeometryChanged: ((CoreVideoGeometry) -> Unit)? = null

    @Volatile
    private var currentFilter: ShaderFilter = ShaderFilter.NEAREST
    /** When set, drawn instead of [currentFilter]. */
    @Volatile
    private var consoleShader: ConsoleShader? = null
    private var activeProgram: Int = 0

    // Shader programs map
    private val programMap = mutableMapOf<ShaderFilter, Int>()
    private val consoleProgramMap = mutableMapOf<ConsoleShader, Int>()

    private val vertexShaderCode = """
        attribute vec4 aPosition;
        attribute vec2 aTexCoord;
        varying vec2 vTexCoord;
        void main() {
            gl_Position = aPosition;
            vTexCoord = aTexCoord;
        }
    """.trimIndent()

    private val nearestFragmentShader = """
        precision mediump float;
        varying vec2 vTexCoord;
        uniform sampler2D uTexture;
        void main() {
            gl_FragColor = texture2D(uTexture, vTexCoord);
        }
    """.trimIndent()

    private val sharpBilinearFragmentShader = """
        precision mediump float;
        varying vec2 vTexCoord;
        uniform sampler2D uTexture;
        uniform vec2 uTextureSize;
        void main() {
            vec2 texel = vTexCoord * uTextureSize;
            vec2 texelFloor = floor(texel);
            vec2 texelFract = fract(texel);
            // Sharp clamping factor
            vec2 sharpFract = clamp((texelFract - 0.5) * 4.0 + 0.5, 0.0, 1.0);
            vec2 coord = (texelFloor + sharpFract) / uTextureSize;
            gl_FragColor = texture2D(uTexture, coord);
        }
    """.trimIndent()

    private val lcdGridFragmentShader = """
        precision mediump float;
        varying vec2 vTexCoord;
        uniform sampler2D uTexture;
        uniform vec2 uTextureSize;
        void main() {
            vec4 color = texture2D(uTexture, vTexCoord);
            vec2 grid = fract(vTexCoord * uTextureSize);
            float border = 1.0;
            if (grid.x < 0.08 || grid.x > 0.92 || grid.y < 0.08 || grid.y > 0.92) {
                border = 0.82;
            }
            gl_FragColor = vec4(color.rgb * border, color.a);
        }
    """.trimIndent()

    private val crtScanlineFragmentShader = """
        precision mediump float;
        varying vec2 vTexCoord;
        uniform sampler2D uTexture;
        uniform vec2 uTextureSize;
        void main() {
            vec4 color = texture2D(uTexture, vTexCoord);
            float scanline = sin(vTexCoord.y * 3.14159265 * 320.0);
            scanline = 0.88 + 0.12 * scanline * scanline;
            gl_FragColor = vec4(color.rgb * scanline, color.a);
        }
    """.trimIndent()

    private val dmgGreenFragmentShader = """
        precision mediump float;
        varying vec2 vTexCoord;
        uniform sampler2D uTexture;
        uniform vec2 uTextureSize;
        void main() {
            vec4 color = texture2D(uTexture, vTexCoord);
            float shade = dot(color.rgb, vec3(0.299, 0.587, 0.114)) * 3.0;
            // The LCD's four shades, darkest to lightest
            vec3 c0 = vec3(0.059, 0.220, 0.059);
            vec3 c1 = vec3(0.188, 0.384, 0.188);
            vec3 c2 = vec3(0.545, 0.675, 0.059);
            vec3 c3 = vec3(0.608, 0.737, 0.059);
            vec3 lcd = mix(c0, c1, clamp(shade, 0.0, 1.0));
            lcd = mix(lcd, c2, clamp(shade - 1.0, 0.0, 1.0));
            lcd = mix(lcd, c3, clamp(shade - 2.0, 0.0, 1.0));
            // Gaps between pixels show the lighter LCD background
            vec2 grid = fract(vTexCoord * uTextureSize);
            float gap = max(step(0.92, grid.x), step(0.92, grid.y));
            gl_FragColor = vec4(mix(lcd, c3, gap * 0.25), color.a);
        }
    """.trimIndent()

    private val gbaColorCorrectFragmentShader = """
        precision mediump float;
        varying vec2 vTexCoord;
        uniform sampler2D uTexture;
        void main() {
            vec4 color = texture2D(uTexture, vTexCoord);
            // Darker panel response, then channel bleed; each row sums to 1 so white stays white
            vec3 lin = pow(color.rgb, vec3(2.6));
            vec3 lcd = vec3(
                dot(lin, vec3(0.820, 0.125, 0.055)),
                dot(lin, vec3(0.100, 0.720, 0.180)),
                dot(lin, vec3(0.080, 0.180, 0.740))
            );
            gl_FragColor = vec4(pow(lcd, vec3(1.0 / 2.2)), color.a);
        }
    """.trimIndent()

    private val gbcLcdGridFragmentShader = """
        precision mediump float;
        varying vec2 vTexCoord;
        uniform sampler2D uTexture;
        uniform vec2 uTextureSize;
        void main() {
            vec4 color = texture2D(uTexture, vTexCoord);
            // Channel mixing of the GBC panel, in 32nds; each row sums to 1
            vec3 lcd = vec3(
                dot(color.rgb, vec3(0.8125, 0.1250, 0.0625)),
                dot(color.rgb, vec3(0.0000, 0.7500, 0.2500)),
                dot(color.rgb, vec3(0.1875, 0.1250, 0.6875))
            );
            // Each pixel is a red, a green and a blue stripe above a thin row gap
            vec2 cell = fract(vTexCoord * uTextureSize);
            float g = step(1.0 / 3.0, cell.x) * (1.0 - step(2.0 / 3.0, cell.x));
            float b = step(2.0 / 3.0, cell.x);
            vec3 stripe = mix(vec3(0.82), vec3(1.12), vec3(1.0 - g - b, g, b));
            float row = 1.0 - 0.18 * step(0.90, cell.y);
            gl_FragColor = vec4(clamp(lcd * stripe * row, 0.0, 1.0), color.a);
        }
    """.trimIndent()

    private val vertexBuffer: FloatBuffer
    private val texCoordBuffer: FloatBuffer
    @Volatile private var stretchToFit: Boolean = false
    private var surfaceWidth: Int = 1920
    private var surfaceHeight: Int = 1080

    private val ndsDisplay get() = LibretroCoreCoordinator.defaultInstance.ndsDisplay

    /**
     * Which display this surface is on; set it before the view is attached. A [NdsSurfaceRole.SECONDARY]
     * surface only draws and takes touches. It never paces the core, which the primary one does.
     */
    var surfaceRole: NdsSurfaceRole = NdsSurfaceRole.PRIMARY
        set(value) {
            check(!isAttachedToWindow) { "surfaceRole must be set before the view is attached" }
            field = value
        }

    /** Horizontal fold in this view's pixels for [NdsLayoutMode.FOLDABLE_CLAMSHELL]; null when flat. */
    @Volatile var foldHinge: NdsRect? = null

    /** Where the DS screens are drawn; empty outside an NDS session. Written on the GL thread. */
    @Volatile private var ndsPlacements: List<NdsPlacement> = emptyList()
    private val ndsVertexBuffer = newFloatBuffer(NDS_QUAD_FLOATS)
    private val ndsTexCoordBuffer = newFloatBuffer(NDS_QUAD_FLOATS)
    private val stylus = NdsStylusTracker { x, y, pressed ->
        LibretroCoreCoordinator.defaultInstance.setPointer(x, y, pressed)
    }

    private fun newFloatBuffer(floats: Int): FloatBuffer =
        ByteBuffer.allocateDirect(floats * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    private val loopController = EmulationLoopController(
        coordinator = LibretroCoreCoordinator.defaultInstance,
        onWarn = { Log.w(TAG, it) },
        onError = { msg, t -> Log.e(TAG, msg, t) }
    )

    fun startEmulation() {
        if (surfaceRole == NdsSurfaceRole.SECONDARY) return
        loopController.start(
            rateProvider = {
                // Smart FF runs every frame (it counts frames to learn/verify) but only ever slows down.
                val smartSlow = smartFastForward?.onFrame() == true
                val hold = holdSpeed
                var rate = if (hold > 0f) hold else speedMultiplier.coerceIn(1, 8).toFloat()
                if (smartSlow) rate = rate.coerceAtMost(1f)
                rate
            },
            onEffectiveSpeedChanged = { rate -> onEffectiveSpeedChanged?.invoke(rate) }
        )
    }

    fun stopEmulation() {
        loopController.stop { rate -> onEffectiveSpeedChanged?.invoke(rate) }
    }

    /**
     * Pauses only the emulation stepping loop, leaving the GL render thread and its EGL context
     * alive. Used to suspend the core across a ROM switch.
     *
     * This must NOT be confused with [onPause]: GLSurfaceView.onPause() tears the render thread
     * down permanently and only GLSurfaceView.onResume() brings it back. Calling it for a ROM
     * switch (which does not pause the Activity) left the top screen black forever while audio
     * and emulation kept running.
     */
    fun pauseEmulationLoop() {
        stopEmulation()
    }

    fun resumeEmulationLoop() {
        startEmulation()
    }

    override fun onPause() {
        stopEmulation()
        stylus.cancel()
        super.onPause()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (surfaceRole == NdsSurfaceRole.SECONDARY) ndsDisplay.onSecondaryAttached()
    }

    override fun onDetachedFromWindow() {
        if (surfaceRole == NdsSurfaceRole.SECONDARY) ndsDisplay.onSecondaryDetached()
        stylus.cancel()
        super.onDetachedFromWindow()
    }

    /** Fingers on the drawn DS touch screen become the stylus; everything else is left alone. */
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val placements = ndsPlacements
        val i = event.actionIndex
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (!stylus.onDown(event.getPointerId(i), event.getX(i), event.getY(i), placements) &&
                    !stylus.isDown
                ) return super.onTouchEvent(event)
            }
            MotionEvent.ACTION_MOVE -> for (p in 0 until event.pointerCount) {
                stylus.onMove(event.getPointerId(p), event.getX(p), event.getY(p), placements)
            }
            MotionEvent.ACTION_POINTER_UP -> stylus.onUp(event.getPointerId(i))
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> stylus.cancel()
            else -> return super.onTouchEvent(event)
        }
        return true
    }

    init {
        setEGLContextClientVersion(2)
        setRenderer(this)
        renderMode = RENDERMODE_CONTINUOUSLY
        isFocusable = true
        isFocusableInTouchMode = true

        // A destroyed surface with a still-running emulation loop is a silent black screen, and
        // GLSurfaceView exposes no public hook for it.
        holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(h: SurfaceHolder) {}
            override fun surfaceChanged(h: SurfaceHolder, format: Int, w: Int, ht: Int) {}
            override fun surfaceDestroyed(h: SurfaceHolder) {
                Log.w(TAG, "GL surface DESTROYED (emulation loop keeps running; no visuals until recreated)")
            }
        })

        // Initial 3:2 aspect ratio scaling
        val aspectScaleX = 0.84375f
        val quadVertices = floatArrayOf(
            -aspectScaleX, -1.0f,
             aspectScaleX, -1.0f,
            -aspectScaleX,  1.0f,
             aspectScaleX,  1.0f
        )
        vertexBuffer = ByteBuffer.allocateDirect(quadVertices.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(quadVertices)
                position(0)
            }

        val texCoords = floatArrayOf(
            0.0f, 1.0f,
            1.0f, 1.0f,
            0.0f, 0.0f,
            1.0f, 0.0f
        )
        texCoordBuffer = ByteBuffer.allocateDirect(texCoords.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(texCoords)
                position(0)
            }
    }

    fun setStretchToFit(stretch: Boolean) {
        stretchToFit = stretch
        queueEvent {
            updateVertices()
        }
    }

    fun isStretchToFit(): Boolean = stretchToFit

    private fun updateVertices() {
        val quadVertices = if (stretchToFit) {
            // Stretch edge-to-edge (no letterbox/pillarbox)
            floatArrayOf(
                -1.0f, -1.0f,
                 1.0f, -1.0f,
                -1.0f,  1.0f,
                 1.0f,  1.0f
            )
        } else {
            // The core's display aspect (3:2 for GBA) letterboxed inside the surface
            val videoAspect = geometryTracker.current.displayAspect
            val screenAspect = if (surfaceHeight > 0) surfaceWidth.toFloat() / surfaceHeight.toFloat() else (16f / 9f)
            val scaleX: Float
            val scaleY: Float
            if (screenAspect > videoAspect) {
                scaleX = videoAspect / screenAspect
                scaleY = 1.0f
            } else {
                scaleX = 1.0f
                scaleY = screenAspect / videoAspect
            }
            floatArrayOf(
                -scaleX, -scaleY,
                 scaleX, -scaleY,
                -scaleX,  scaleY,
                 scaleX,  scaleY
            )
        }
        vertexBuffer.position(0)
        vertexBuffer.put(quadVertices)
        vertexBuffer.position(0)
    }

    fun setShaderFilter(filter: ShaderFilter) {
        currentFilter = filter
    }

    /** Draws with [shader] instead of the selected [ShaderFilter]; null returns to that filter. */
    fun setConsoleShader(shader: ConsoleShader?) {
        consoleShader = shader
    }

    /** Last non-1x step, so the toggle returns to the user's chosen fast-forward speed. */
    private var fastStep = 2

    fun setSpeedMultiplier(multiplier: Int) {
        speedMultiplier = multiplier.coerceIn(1, 8)
        if (speedMultiplier > 1) fastStep = speedMultiplier
    }

    fun getSpeedMultiplier(): Int = speedMultiplier

    /** Toggle between 1x and the last fast-forward step; returns the new speed. */
    fun toggleFastForward(): Int {
        speedMultiplier = if (speedMultiplier == 1) fastStep else 1
        return speedMultiplier
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.0f, 0.0f, 0.0f, 1.0f)

        // Compile all filter shader programs
        programMap[ShaderFilter.NEAREST] = createProgram(vertexShaderCode, nearestFragmentShader)
        programMap[ShaderFilter.SHARP_BILINEAR] = createProgram(vertexShaderCode, sharpBilinearFragmentShader)
        programMap[ShaderFilter.LCD_GRID] = createProgram(vertexShaderCode, lcdGridFragmentShader)
        programMap[ShaderFilter.CRT_SCANLINE] = createProgram(vertexShaderCode, crtScanlineFragmentShader)

        consoleProgramMap[ConsoleShader.DMG_GREEN] = createProgram(vertexShaderCode, dmgGreenFragmentShader)
        consoleProgramMap[ConsoleShader.GBA_COLOR_CORRECT] =
            createProgram(vertexShaderCode, gbaColorCorrectFragmentShader)
        consoleProgramMap[ConsoleShader.GBC_LCD_GRID] = createProgram(vertexShaderCode, gbcLcdGridFragmentShader)

        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        textureId = textures[0]

        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        isTextureAllocated = false
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        surfaceWidth = width
        surfaceHeight = height
        GLES20.glViewport(0, 0, width, height)
        updateVertices()
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        // Fetch latest frame pixels from native buffer (paced by DualDexEmuLoop;
        // retro_run itself executes on the coordinator's emulator owner thread)
        pixelBuffer.position(0)
        val hasFrame = LibretroCoreCoordinator.defaultInstance.getVideoFrame(pixelBuffer, frameMetadata)

        if (hasFrame && frameMetadata[0] > 0 && frameMetadata[1] > 0) {
            val width = frameMetadata[0]
            val height = frameMetadata[1]
            val pixelFormat = frameMetadata[3] // 2 = RGB565, 1 = XRGB8888

            publishGeometry(
                width, height,
                ndsAspectFor(width, height)
                    ?: LibretroCoreCoordinator.defaultInstance.displayAspectFor(width, height)
            )

            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
            pixelBuffer.position(0)

            val glFormat = if (pixelFormat == 2) GLES20.GL_RGB else GLES20.GL_RGBA
            val glType = if (pixelFormat == 2) GLES20.GL_UNSIGNED_SHORT_5_6_5 else GLES20.GL_UNSIGNED_BYTE

            if (!isTextureAllocated || lastAllocatedWidth != width || lastAllocatedHeight != height ||
                lastAllocatedFormat != pixelFormat
            ) {
                // Initial texture allocation
                GLES20.glTexImage2D(
                    GLES20.GL_TEXTURE_2D, 0, glFormat,
                    width, height, 0,
                    glFormat, glType, pixelBuffer
                )
                isTextureAllocated = true
                lastAllocatedWidth = width
                lastAllocatedHeight = height
                lastAllocatedFormat = pixelFormat
            } else {
                // High-performance zero-reallocation subimage update
                GLES20.glTexSubImage2D(
                    GLES20.GL_TEXTURE_2D, 0, 0, 0,
                    width, height, glFormat, glType, pixelBuffer
                )
            }
        }

        // Lay out for the loaded system before its first frame arrives, and stay black until then:
        // the texture still holds the previous session's last frame.
        if (!hasFrame) {
            LibretroCoreCoordinator.defaultInstance.systemVideoGeometry?.let {
                publishGeometry(it.fbWidth, it.fbHeight, ndsAspectFor(it.fbWidth, it.fbHeight) ?: it.displayAspect)
            }
            updateNdsPlacements(emptyList())
            return
        }

        val ndsView = ndsViewFor(frameMetadata[0], frameMetadata[1])
        updateNdsPlacements(
            ndsView?.let {
                NdsDualScreenLayout.placements(it, surfaceWidth, surfaceHeight, foldHinge, stretchToFit)
            }.orEmpty()
        )
        // The second display belongs to the companion except while it shows a DS screen.
        if (ndsView == null && surfaceRole == NdsSurfaceRole.SECONDARY) return

        // Render with active shader filter
        activeProgram = consoleShader?.let { consoleProgramMap[it] }
            ?: programMap[currentFilter] ?: programMap[ShaderFilter.NEAREST] ?: return
        GLES20.glUseProgram(activeProgram)

        val posHandle = GLES20.glGetAttribLocation(activeProgram, "aPosition")
        val texCoordHandle = GLES20.glGetAttribLocation(activeProgram, "aTexCoord")
        val texHandle = GLES20.glGetUniformLocation(activeProgram, "uTexture")
        val sizeHandle = GLES20.glGetUniformLocation(activeProgram, "uTextureSize")

        if (sizeHandle != -1 && frameMetadata[0] > 0 && frameMetadata[1] > 0) {
            GLES20.glUniform2f(sizeHandle, frameMetadata[0].toFloat(), frameMetadata[1].toFloat())
        }

        GLES20.glEnableVertexAttribArray(posHandle)
        GLES20.glVertexAttribPointer(posHandle, 2, GLES20.GL_FLOAT, false, 0, if (ndsView != null) ndsVertexBuffer else vertexBuffer)

        GLES20.glEnableVertexAttribArray(texCoordHandle)
        GLES20.glVertexAttribPointer(texCoordHandle, 2, GLES20.GL_FLOAT, false, 0, if (ndsView != null) ndsTexCoordBuffer else texCoordBuffer)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        GLES20.glUniform1i(texHandle, 0)

        for (quad in 0 until if (ndsView != null) ndsPlacements.size else 1) {
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, quad * 4, 4)
        }

        GLES20.glDisableVertexAttribArray(posHandle)
        GLES20.glDisableVertexAttribArray(texCoordHandle)
    }

    /** What this surface shows of a [width] x [height] DS frame; null for any other frame or for nothing. */
    private fun ndsViewFor(width: Int, height: Int): NdsView? {
        if (LibretroCoreCoordinator.defaultInstance.activeSystem != SystemId.NDS ||
            !NdsDualScreenLayout.isStackedFrame(width, height)
        ) return null
        val metrics = resources.displayMetrics
        return NdsDualScreenLayout.viewFor(
            ndsDisplay.state, surfaceRole, ndsDisplay.secondaryAttached, metrics.widthPixels, metrics.heightPixels
        )
    }

    private fun ndsAspectFor(width: Int, height: Int): Float? = ndsViewFor(width, height)?.let {
        val metrics = resources.displayMetrics
        NdsDualScreenLayout.aspectOf(it, metrics.widthPixels, metrics.heightPixels)
    }

    /** Rebuilds the quads when the layout changed, and lifts a stylus that was down on the old one. */
    private fun updateNdsPlacements(placements: List<NdsPlacement>) {
        if (placements == ndsPlacements) return
        ndsVertexBuffer.position(0)
        ndsTexCoordBuffer.position(0)
        for ((screen, rect) in placements) {
            val left = rect.left / surfaceWidth * 2f - 1f
            val right = rect.right / surfaceWidth * 2f - 1f
            val top = 1f - rect.top / surfaceHeight * 2f
            val bottom = 1f - rect.bottom / surfaceHeight * 2f
            ndsVertexBuffer.put(floatArrayOf(left, bottom, right, bottom, left, top, right, top))
            val uv = NdsDualScreenLayout.uvFor(screen)
            ndsTexCoordBuffer.put(
                floatArrayOf(uv.left, uv.bottom, uv.right, uv.bottom, uv.left, uv.top, uv.right, uv.top)
            )
        }
        ndsVertexBuffer.position(0)
        ndsTexCoordBuffer.position(0)
        ndsPlacements = placements
        post { stylus.cancel() }
    }

    private fun publishGeometry(width: Int, height: Int, displayAspect: Float) {
        val previousAspect = geometryTracker.current.displayAspect
        geometryTracker.update(width, height, displayAspect)?.let { changed ->
            if (changed.displayAspect != previousAspect) updateVertices()
            post { onVideoGeometryChanged?.invoke(changed) }
        }
    }

    private fun loadShader(type: Int, shaderCode: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, shaderCode)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            Log.e(
                TAG,
                "SHADER COMPILE FAILED (type=$type): ${GLES20.glGetShaderInfoLog(shader)}"
            )
        }
        return shader
    }

    private fun createProgram(vertexCode: String, fragmentCode: String): Int {
        val vertexShader = loadShader(GLES20.GL_VERTEX_SHADER, vertexCode)
        val fragmentShader = loadShader(GLES20.GL_FRAGMENT_SHADER, fragmentCode)

        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vertexShader)
        GLES20.glAttachShader(program, fragmentShader)
        GLES20.glLinkProgram(program)

        val status = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            Log.e(TAG, "PROGRAM LINK FAILED: ${GLES20.glGetProgramInfoLog(program)}")
        }
        return program
    }
}
