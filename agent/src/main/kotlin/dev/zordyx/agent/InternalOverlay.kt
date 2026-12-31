package dev.zordyx.agent

import java.awt.image.BufferedImage
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Internal OpenGL overlay drawn directly inside Minecraft's window on the
 * game's Render thread via [SwapHook].
 *
 * All UI pixels (shapes, icons, text) are painted by Java2D into one ARGB
 * image ([UiRenderer]). That image is uploaded as a single RGBA texture and
 * drawn as one textured quad. No glyph atlas, no per-glyph quads.
 */
class InternalOverlay(
    private val gl: GlBridge,
    private val session: Session,
    private val config: Config,
    private val onDetachRequested: () -> Unit
) {
    @Volatile
    var isOpen: Boolean = false

    private var initialized = false
    private var disposed = false

    // GL resources
    private var program = 0
    private var vao = 0
    private var vbo = 0
    private var uiTex = 0

    // Uniform locations
    private var uResolution = -1
    private var uMode = -1
    private var uRect = -1
    private var uRadius = -1
    private var uFill = -1
    private var uStroke = -1
    private var uStrokeWidth = -1
    private var uTex = -1

    // Cached UI texture state
    private var uiDirty = true
    private var lastRenderScale = -1f
    private var lastDetachHovered = false
    private var lastCapturing = false
    private var lastKeybind = ""
    private var lastToggle = false
    private var lastSlider = -1
    private var lastMode = ""
    private var lastSection = ""
    private var lastModule = ""

    private val skin: BufferedImage? = run {
        try {
            val path = session.skinPath
            if (path != null && Files.isRegularFile(path)) ImageIO.read(path.toFile()) else null
        } catch (_: Throwable) {
            null
        }
    }

    // Reusable 6-vertex quad buffer: (x, y, u, v)
    private val quadBuf: FloatBuffer = ByteBuffer
        .allocateDirect(6 * 4 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()

    // Window / interaction state
    private var savedCursorMode: Int? = null
    private var cursorWasOverridden = false
    private var panelX = -1f
    private var panelY = -1f
    private var wasMouseDown = false
    private var draggingWindow = false
    private var draggingSlider = false
    private var detachHovered = false
    private var capturingKey = false
    private var grabDx = 0f
    private var grabDy = 0f

    // Key polling (render thread only)
    private val previousKeys = HashMap<Int, Boolean>()
    private var detachCheckTick = 0

    // Saved GL state scratch
    private val savedViewport = IntArray(4)

    init {
        for (code in KEY_CODES.values) {
            previousKeys[code] = Keyboard.isDown(code)
        }
    }

    /** Called on Minecraft's Render thread inside `GLFW.glfwSwapBuffers`. */
    fun onFrame(window: Long, detachFlagExists: () -> Boolean) {
        if (disposed) return

        // Check launcher detach flag periodically.
        detachCheckTick++
        if (detachCheckTick >= 15) {
            detachCheckTick = 0
            if (detachFlagExists()) {
                closeAndRestoreCursor(window)
                dispose()
                onDetachRequested()
                return
            }
        }

        // Poll keybinds directly on the render thread (fast Win32 call).
        val focused = isFocused(window)
        var pressed: String? = null
        for ((name, code) in KEY_CODES) {
            val down = Keyboard.isDown(code)
            val was = previousKeys[code] ?: false
            if (down && !was && pressed == null) {
                pressed = name
            }
            previousKeys[code] = down
        }

        if (focused) {
            if (capturingKey) {
                if (pressed != null) {
                    capturingKey = false
                    if (pressed != "Escape") {
                        config.keybind = pressed
                        ConfigStore.save(session.configPath, config)
                        PlaceholderAgent.log("Keybind changed to $pressed")
                    }
                }
            } else if (pressed != null && pressed == config.keybind) {
                isOpen = !isOpen
                if (isOpen) {
                    uiDirty = true
                } else {
                    draggingWindow = false
                    draggingSlider = false
                    restoreCursorIfNeeded(window)
                }
            }
        }

        if (!isOpen) {
            restoreCursorIfNeeded(window)
            wasMouseDown = false
            return
        }

        // Unlock cursor while overlay is open so user can click controls.
        if (!cursorWasOverridden) {
            savedCursorMode = gl.getCursorMode(window)
            if (savedCursorMode != GlBridge.GLFW_CURSOR_NORMAL) {
                gl.setCursorMode(window, GlBridge.GLFW_CURSOR_NORMAL)
                cursorWasOverridden = true
            }
        }

        val (winW, winH) = gl.getWindowSize(window)
        val (fbW, fbH) = gl.getFramebufferSize(window)
        if (winW <= 0 || winH <= 0 || fbW <= 0 || fbH <= 0) return

        // Scale the overlay to fit comfortably inside the Minecraft window.
        val fitScale = min(winW * 0.9f / LOGICAL_WF, winH * 0.9f / LOGICAL_HF)
            .coerceIn(0.45f, 1.35f)

        if (panelX < 0f || panelY < 0f) {
            val savedX = config.overlayX?.toFloat()
            val savedY = config.overlayY?.toFloat()
            panelX = savedX ?: ((winW - LOGICAL_WF * fitScale) * 0.5f)
            panelY = savedY ?: ((winH - LOGICAL_HF * fitScale) * 0.5f)
        }
        panelX = panelX.coerceIn(-LOGICAL_WF * fitScale * 0.6f, winW - LOGICAL_WF * fitScale * 0.4f)
        panelY = panelY.coerceIn(0f, winH - 60f)

        // Handle mouse input mapped into logical (960 x 600) coordinates.
        val (mx, my) = gl.getCursorPos(window)
        val mouseDown = gl.isMouseDown(window, 0)
        val lx = ((mx.toFloat() - panelX) / fitScale)
        val ly = ((my.toFloat() - panelY) / fitScale)

        detachHovered = !capturingKey && inRect(lx, ly, 40f, 518f, 168f, 42f)

        if (mouseDown && !wasMouseDown && !capturingKey) {
            if (inRect(lx, ly, 0f, 0f, LOGICAL_WF, LOGICAL_HF)) {
                when {
                    isDetachHit(lx, ly) -> {
                        wasMouseDown = true
                        closeAndRestoreCursor(window)
                        dispose()
                        onDetachRequested()
                        return
                    }
                    isToggleHit(lx, ly) -> {
                        config.placeholderToggle = !config.placeholderToggle
                        ConfigStore.save(session.configPath, config)
                        uiDirty = true
                    }
                    isSliderHit(lx, ly) -> {
                        draggingSlider = true
                        updateSlider(lx)
                    }
                    isKeybindHit(lx, ly) -> {
                        capturingKey = true
                        uiDirty = true
                    }
                    isModuleHit(lx, ly) -> {
                        // Already selected module.
                    }
                    else -> {
                        draggingWindow = true
                        grabDx = mx.toFloat() - panelX
                        grabDy = my.toFloat() - panelY
                    }
                }
            }
        } else if (mouseDown && wasMouseDown) {
            if (draggingSlider) {
                updateSlider(lx)
            } else if (draggingWindow) {
                panelX = mx.toFloat() - grabDx
                panelY = my.toFloat() - grabDy
            }
        } else if (!mouseDown && wasMouseDown) {
            if (draggingSlider) {
                draggingSlider = false
                ConfigStore.save(session.configPath, config)
            }
            if (draggingWindow) {
                draggingWindow = false
                config.overlayX = panelX.roundToInt()
                config.overlayY = panelY.roundToInt()
                ConfigStore.save(session.configPath, config)
            }
        }
        wasMouseDown = mouseDown

        // Save GL state, draw internal overlay, restore GL state.
        val prevProgram = gl.glGetInteger(GlBridge.GL_CURRENT_PROGRAM)
        val prevVao = gl.glGetInteger(GlBridge.GL_VERTEX_ARRAY_BINDING)
        val prevVbo = gl.glGetInteger(GlBridge.GL_ARRAY_BUFFER_BINDING)
        val prevActiveTex = gl.glGetInteger(GlBridge.GL_ACTIVE_TEXTURE)
        val prevTex = gl.glGetInteger(GlBridge.GL_TEXTURE_BINDING_2D)
        val prevBlend = gl.glIsEnabled(GlBridge.GL_BLEND)
        val prevCull = gl.glIsEnabled(GlBridge.GL_CULL_FACE)
        val prevDepth = gl.glIsEnabled(GlBridge.GL_DEPTH_TEST)
        val prevScissor = gl.glIsEnabled(GlBridge.GL_SCISSOR_TEST)
        val prevBlendSrc = gl.glGetInteger(GlBridge.GL_BLEND_SRC_RGB)
        val prevBlendDst = gl.glGetInteger(GlBridge.GL_BLEND_DST_RGB)
        val prevSampler = gl.glGetInteger(GlBridge.GL_SAMPLER_BINDING)
        gl.glGetIntegerv(GlBridge.GL_VIEWPORT, savedViewport)

        try {
            // Initialize our GL objects only after Minecraft's state was saved,
            // so the finally block restores the game's state, not our own.
            if (!initialized) {
                initGl()
                initialized = true
            }
            gl.glViewport(0, 0, fbW, fbH)
            gl.glDisable(GlBridge.GL_DEPTH_TEST)
            gl.glDisable(GlBridge.GL_CULL_FACE)
            gl.glDisable(GlBridge.GL_SCISSOR_TEST)
            gl.glEnable(GlBridge.GL_BLEND)
            gl.glBlendFunc(GlBridge.GL_SRC_ALPHA, GlBridge.GL_ONE_MINUS_SRC_ALPHA)
            gl.glActiveTexture(GlBridge.GL_TEXTURE0)
            gl.glUseProgram(program)
            gl.glBindVertexArray(vao)
            gl.glBindBuffer(GlBridge.GL_ARRAY_BUFFER, vbo)
            gl.glUniform2f(uResolution, winW.toFloat(), winH.toFloat())
            gl.glUniform1i(uTex, 0)
            // Drop any sampler object bound to texture unit 0 by the game.
            gl.glBindSampler(0, 0)

            renderUi(
                panelX, panelY, fitScale,
                fbW.toFloat() / winW.toFloat(),
                fbH.toFloat() / winH.toFloat()
            )
        } finally {
            gl.glBindVertexArray(prevVao)
            gl.glBindBuffer(GlBridge.GL_ARRAY_BUFFER, prevVbo)
            gl.glActiveTexture(prevActiveTex)
            gl.glBindTexture(GlBridge.GL_TEXTURE_2D, prevTex)
            gl.glBindSampler(0, prevSampler)
            gl.glUseProgram(prevProgram)
            gl.glViewport(savedViewport[0], savedViewport[1], savedViewport[2], savedViewport[3])
            gl.glBlendFunc(prevBlendSrc, prevBlendDst)
            if (prevBlend) gl.glEnable(GlBridge.GL_BLEND) else gl.glDisable(GlBridge.GL_BLEND)
            if (prevCull) gl.glEnable(GlBridge.GL_CULL_FACE) else gl.glDisable(GlBridge.GL_CULL_FACE)
            if (prevDepth) gl.glEnable(GlBridge.GL_DEPTH_TEST) else gl.glDisable(GlBridge.GL_DEPTH_TEST)
            if (prevScissor) gl.glEnable(GlBridge.GL_SCISSOR_TEST) else gl.glDisable(GlBridge.GL_SCISSOR_TEST)
        }
    }

    fun closeAndRestoreCursor(window: Long) {
        isOpen = false
        restoreCursorIfNeeded(window)
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        runCatching {
            if (program != 0) gl.glDeleteProgram(program)
            if (vao != 0) gl.glDeleteVertexArrays(vao)
            if (vbo != 0) gl.glDeleteBuffers(vbo)
            if (uiTex != 0) gl.glDeleteTextures(uiTex)
        }
        program = 0
        vao = 0
        vbo = 0
        uiTex = 0
    }

    private fun restoreCursorIfNeeded(window: Long) {
        if (cursorWasOverridden) {
            val restore = savedCursorMode
            if (restore != null) {
                gl.setCursorMode(window, restore)
            }
            cursorWasOverridden = false
            savedCursorMode = null
        }
    }

    private fun isFocused(@Suppress("UNUSED_PARAMETER") window: Long): Boolean {
        val myPid = ProcessHandle.current().pid().toInt()
        return Keyboard.foregroundProcessId() == myPid
    }

    // ------------------------------------------------------------------
    // OpenGL initialization
    // ------------------------------------------------------------------

    private fun initGl() {
        val vs = compileShader(GlBridge.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fs = compileShader(GlBridge.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        val prog = gl.glCreateProgram()
        gl.glAttachShader(prog, vs)
        gl.glAttachShader(prog, fs)
        gl.glBindAttribLocation(prog, 0, "aPos")
        gl.glBindAttribLocation(prog, 1, "aUV")
        gl.glLinkProgram(prog)
        if (gl.glGetProgrami(prog, GlBridge.GL_LINK_STATUS) == 0) {
            val log = gl.glGetProgramInfoLog(prog)
            gl.glDeleteShader(vs)
            gl.glDeleteShader(fs)
            gl.glDeleteProgram(prog)
            throw IllegalStateException("Overlay shader link failed: $log")
        }
        gl.glDeleteShader(vs)
        gl.glDeleteShader(fs)
        program = prog

        uResolution = gl.glGetUniformLocation(prog, "uResolution")
        uMode = gl.glGetUniformLocation(prog, "uMode")
        uRect = gl.glGetUniformLocation(prog, "uRect")
        uRadius = gl.glGetUniformLocation(prog, "uRadius")
        uFill = gl.glGetUniformLocation(prog, "uFill")
        uStroke = gl.glGetUniformLocation(prog, "uStroke")
        uStrokeWidth = gl.glGetUniformLocation(prog, "uStrokeWidth")
        uTex = gl.glGetUniformLocation(prog, "uTex")

        vao = gl.glGenVertexArrays()
        vbo = gl.glGenBuffers()
        gl.glBindVertexArray(vao)
        gl.glBindBuffer(GlBridge.GL_ARRAY_BUFFER, vbo)
        gl.glEnableVertexAttribArray(0)
        gl.glVertexAttribPointer(0, 2, GlBridge.GL_FLOAT, false, 16, 0L)
        gl.glEnableVertexAttribArray(1)
        gl.glVertexAttribPointer(1, 2, GlBridge.GL_FLOAT, false, 16, 8L)

        PlaceholderAgent.log("Internal OpenGL overlay initialized (single-texture UI, skin=${skin != null})")
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = gl.glCreateShader(type)
        gl.glShaderSource(shader, src)
        gl.glCompileShader(shader)
        if (gl.glGetShaderi(shader, GlBridge.GL_COMPILE_STATUS) == 0) {
            val log = gl.glGetShaderInfoLog(shader)
            gl.glDeleteShader(shader)
            throw IllegalStateException("Overlay shader compile failed: $log")
        }
        return shader
    }

    // ------------------------------------------------------------------
    // UI texture + drawing
    // ------------------------------------------------------------------

    private fun renderUi(ox: Float, oy: Float, s: Float, dpiX: Float, dpiY: Float) {
        val dpi = ((dpiX + dpiY) * 0.5f).coerceIn(0.5f, 3f)
        val renderScale = (s * dpi).coerceIn(0.4f, 3f)

        if (detachHovered != lastDetachHovered || capturingKey != lastCapturing ||
            config.keybind != lastKeybind || config.placeholderToggle != lastToggle ||
            config.placeholderSlider != lastSlider || config.placeholderMode != lastMode ||
            config.sectionName != lastSection || config.moduleName != lastModule ||
            abs(renderScale - lastRenderScale) > 0.001f
        ) {
            uiDirty = true
        }

        if (uiDirty || uiTex == 0) {
            lastDetachHovered = detachHovered
            lastCapturing = capturingKey
            lastKeybind = config.keybind
            lastToggle = config.placeholderToggle
            lastSlider = config.placeholderSlider
            lastMode = config.placeholderMode
            lastSection = config.sectionName
            lastModule = config.moduleName
            lastRenderScale = renderScale

            val image = UiRenderer(session, config, skin, capturingKey, detachHovered).render(renderScale.toDouble())
            uploadUi(image)
            uiDirty = false
        }

        val w = LOGICAL_WF * s
        val h = LOGICAL_HF * s
        gl.glBindTexture(GlBridge.GL_TEXTURE_2D, uiTex)
        gl.glUniform1i(uMode, 1)
        gl.glUniform4f(uRect, ox, oy, w, h)
        gl.glUniform1f(uRadius, 0f)
        gl.glUniform4f(uFill, 1f, 1f, 1f, 1f)
        gl.glUniform4f(uStroke, 0f, 0f, 0f, 0f)
        gl.glUniform1f(uStrokeWidth, 0f)
        emitQuad(ox, oy, w, h, 0f, 0f, 1f, 1f)
    }

    private fun uploadUi(image: BufferedImage) {
        val w = image.width
        val h = image.height
        val argb = IntArray(w * h)
        image.getRGB(0, 0, w, h, argb, 0, w)

        val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        for (p in argb) {
            buf.put(((p shr 16) and 0xFF).toByte())
            buf.put(((p shr 8) and 0xFF).toByte())
            buf.put((p and 0xFF).toByte())
            buf.put(((p ushr 24) and 0xFF).toByte())
        }
        buf.flip()

        gl.withCleanUnpackState {
            if (uiTex == 0) {
                uiTex = gl.glGenTextures()
            }
            gl.glBindTexture(GlBridge.GL_TEXTURE_2D, uiTex)
            gl.glPixelStorei(GlBridge.GL_UNPACK_ALIGNMENT, 1)
            gl.glTexParameteri(GlBridge.GL_TEXTURE_2D, GlBridge.GL_TEXTURE_MIN_FILTER, GlBridge.GL_LINEAR)
            gl.glTexParameteri(GlBridge.GL_TEXTURE_2D, GlBridge.GL_TEXTURE_MAG_FILTER, GlBridge.GL_LINEAR)
            gl.glTexParameteri(GlBridge.GL_TEXTURE_2D, GlBridge.GL_TEXTURE_WRAP_S, GlBridge.GL_CLAMP_TO_EDGE)
            gl.glTexParameteri(GlBridge.GL_TEXTURE_2D, GlBridge.GL_TEXTURE_WRAP_T, GlBridge.GL_CLAMP_TO_EDGE)
            gl.glTexImage2D(
                GlBridge.GL_TEXTURE_2D, 0, GlBridge.GL_RGBA,
                w, h, 0,
                GlBridge.GL_RGBA, GlBridge.GL_UNSIGNED_BYTE, buf
            )
        }
    }

    private fun emitQuad(x: Float, y: Float, w: Float, h: Float, u0: Float, v0: Float, u1: Float, v1: Float) {
        val x2 = x + w
        val y2 = y + h
        quadBuf.clear()
        quadBuf.put(x).put(y).put(u0).put(v0)
        quadBuf.put(x2).put(y).put(u1).put(v0)
        quadBuf.put(x2).put(y2).put(u1).put(v1)
        quadBuf.put(x).put(y).put(u0).put(v0)
        quadBuf.put(x2).put(y2).put(u1).put(v1)
        quadBuf.put(x).put(y2).put(u0).put(v1)
        quadBuf.flip()
        gl.glBufferData(GlBridge.GL_ARRAY_BUFFER, quadBuf, GlBridge.GL_STREAM_DRAW)
        gl.glDrawArrays(GlBridge.GL_TRIANGLES, 0, 6)
    }

    // ------------------------------------------------------------------
    // Hit testing
    // ------------------------------------------------------------------

    private fun inRect(px: Float, py: Float, x: Float, y: Float, w: Float, h: Float): Boolean =
        px >= x && px <= x + w && py >= y && py <= y + h

    private fun isToggleHit(x: Float, y: Float) = inRect(x, y, 874f, 118f, 60f, 42f)
    private fun isSliderHit(x: Float, y: Float) = inRect(x, y, 558f, 182f, 376f, 46f)
    private fun isKeybindHit(x: Float, y: Float) = inRect(x, y, 798f, 302f, 130f, 44f)
    private fun isModuleHit(x: Float, y: Float) = inRect(x, y, 244f, 128f, 288f, 54f)
    private fun isDetachHit(x: Float, y: Float) = inRect(x, y, 40f, 518f, 168f, 42f)

    private fun updateSlider(logicalX: Float) {
        val value = (((logicalX - 572f) / 350f) * 100f).roundToInt().coerceIn(0, 100)
        if (value != config.placeholderSlider) {
            config.placeholderSlider = value
            uiDirty = true
        }
    }

    companion object {
        private const val LOGICAL_WF = 960f
        private const val LOGICAL_HF = 600f

        private const val VERTEX_SHADER = """
            #version 150 core
            in vec2 aPos;
            in vec2 aUV;
            uniform vec2 uResolution;
            out vec2 vPos;
            out vec2 vUV;
            void main() {
                vPos = aPos;
                vUV = aUV;
                vec2 ndc = (aPos / uResolution) * 2.0 - 1.0;
                gl_Position = vec4(ndc.x, -ndc.y, 0.0, 1.0);
            }
        """

        private const val FRAGMENT_SHADER = """
            #version 150 core
            in vec2 vPos;
            in vec2 vUV;
            out vec4 fragColor;

            uniform int uMode;
            uniform vec4 uRect;
            uniform float uRadius;
            uniform vec4 uFill;
            uniform vec4 uStroke;
            uniform float uStrokeWidth;
            uniform sampler2D uTex;

            void main() {
                vec4 texel = texture(uTex, vUV);
                float a = texel.a * uFill.a;
                if (a < 0.004) discard;
                fragColor = vec4(texel.rgb * uFill.rgb, a);
            }
        """
    }
}
