package dev.zordyx.agent

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Internal OpenGL 3.2+ Core Profile renderer drawn directly inside Minecraft's
 * window on the game's Render thread via [SwapHook].
 *
 * Uses zero Swing / AWT classes so there is no second OS window, no
 * HeadlessException, and no Java2D/AWT threading conflicts.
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
    private var skinTex = 0
    private var skinW = 0
    private var skinH = 0
    private var fontReg: FontAtlas? = null
    private var fontBold: FontAtlas? = null

    // Uniform locations
    private var uResolution = -1
    private var uMode = -1
    private var uRect = -1
    private var uRadius = -1
    private var uFill = -1
    private var uStroke = -1
    private var uStrokeWidth = -1
    private var uTex = -1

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
                if (!isOpen) {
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
        val fitScale = min(winW * 0.9f / LOGICAL_W, winH * 0.9f / LOGICAL_H).coerceIn(0.45f, 1.35f)
        val drawW = LOGICAL_W * fitScale
        val drawH = LOGICAL_H * fitScale

        if (panelX < 0f || panelY < 0f) {
            val savedX = config.overlayX?.toFloat()
            val savedY = config.overlayY?.toFloat()
            panelX = savedX ?: ((winW - drawW) * 0.5f)
            panelY = savedY ?: ((winH - drawH) * 0.5f)
        }
        panelX = panelX.coerceIn(-drawW * 0.6f, winW - drawW * 0.4f)
        panelY = panelY.coerceIn(0f, winH - 60f)

        // Handle mouse input mapped into logical (960 x 600) coordinates.
        val (mx, my) = gl.getCursorPos(window)
        val mouseDown = gl.isMouseDown(window, 0)
        val lx = ((mx.toFloat() - panelX) / fitScale)
        val ly = ((my.toFloat() - panelY) / fitScale)

        detachHovered = !capturingKey && inRect(lx, ly, 40f, 518f, 168f, 42f)

        if (mouseDown && !wasMouseDown && !capturingKey) {
            if (inRect(lx, ly, 0f, 0f, LOGICAL_W, LOGICAL_H)) {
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
                    }
                    isSliderHit(lx, ly) -> {
                        draggingSlider = true
                        updateSlider(lx)
                    }
                    isKeybindHit(lx, ly) -> {
                        capturingKey = true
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

            renderScene(panelX, panelY, fitScale)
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
            if (skinTex != 0) gl.glDeleteTextures(skinTex)
            fontReg?.let { gl.glDeleteTextures(it.textureId) }
            fontBold?.let { gl.glDeleteTextures(it.textureId) }
        }
        program = 0
        vao = 0
        vbo = 0
        skinTex = 0
        fontReg = null
        fontBold = null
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

        loadSkinTexture()
        fontReg = loadFontAtlas(listOf("C:\\Windows\\Fonts\\segoeui.ttf", "C:\\Windows\\Fonts\\arial.ttf"), 32f)
        fontBold = loadFontAtlas(listOf("C:\\Windows\\Fonts\\segoeuib.ttf", "C:\\Windows\\Fonts\\arialbd.ttf"), 32f) ?: fontReg
        PlaceholderAgent.log("Internal OpenGL overlay initialized (fontReg=${fontReg != null}, skin=${skinTex != 0})")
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

    private fun loadSkinTexture() {
        val path = session.skinPath ?: return
        if (!Files.isRegularFile(path)) return
        val bytes = runCatching { Files.readAllBytes(path) }.getOrNull() ?: return
        val decoded = gl.decodePng(bytes) ?: return
        if (decoded.width < 64 || decoded.height < 32) return

        val tex = gl.withCleanUnpackState {
            val id = gl.glGenTextures()
            gl.glBindTexture(GlBridge.GL_TEXTURE_2D, id)
            gl.glPixelStorei(GlBridge.GL_UNPACK_ALIGNMENT, 1)
            gl.glTexParameteri(GlBridge.GL_TEXTURE_2D, GlBridge.GL_TEXTURE_MIN_FILTER, GlBridge.GL_NEAREST)
            gl.glTexParameteri(GlBridge.GL_TEXTURE_2D, GlBridge.GL_TEXTURE_MAG_FILTER, GlBridge.GL_NEAREST)
            gl.glTexParameteri(GlBridge.GL_TEXTURE_2D, GlBridge.GL_TEXTURE_WRAP_S, GlBridge.GL_CLAMP_TO_EDGE)
            gl.glTexParameteri(GlBridge.GL_TEXTURE_2D, GlBridge.GL_TEXTURE_WRAP_T, GlBridge.GL_CLAMP_TO_EDGE)
            gl.glTexImage2D(
                GlBridge.GL_TEXTURE_2D, 0, GlBridge.GL_RGBA,
                decoded.width, decoded.height, 0,
                GlBridge.GL_RGBA, GlBridge.GL_UNSIGNED_BYTE, decoded.pixels
            )
            id
        }
        skinTex = tex
        skinW = decoded.width
        skinH = decoded.height
    }

    private fun loadFontAtlas(candidates: List<String>, pixelHeight: Float): FontAtlas? {
        for (candidate in candidates) {
            val p = Paths.get(candidate)
            if (!Files.isRegularFile(p)) continue
            val bytes = runCatching { Files.readAllBytes(p) }.getOrNull() ?: continue
            val baked = gl.bakeFont(bytes, pixelHeight, 512, 512) ?: continue
            val tex = gl.withCleanUnpackState {
                val id = gl.glGenTextures()
                gl.glBindTexture(GlBridge.GL_TEXTURE_2D, id)
                gl.glPixelStorei(GlBridge.GL_UNPACK_ALIGNMENT, 1)
                gl.glTexParameteri(GlBridge.GL_TEXTURE_2D, GlBridge.GL_TEXTURE_MIN_FILTER, GlBridge.GL_LINEAR)
                gl.glTexParameteri(GlBridge.GL_TEXTURE_2D, GlBridge.GL_TEXTURE_MAG_FILTER, GlBridge.GL_LINEAR)
                gl.glTexParameteri(GlBridge.GL_TEXTURE_2D, GlBridge.GL_TEXTURE_WRAP_S, GlBridge.GL_CLAMP_TO_EDGE)
                gl.glTexParameteri(GlBridge.GL_TEXTURE_2D, GlBridge.GL_TEXTURE_WRAP_T, GlBridge.GL_CLAMP_TO_EDGE)
                gl.glTexImage2D(
                    GlBridge.GL_TEXTURE_2D, 0, GlBridge.GL_R8,
                    baked.width, baked.height, 0,
                    GlBridge.GL_RED, GlBridge.GL_UNSIGNED_BYTE, baked.alpha
                )
                id
            }
            return FontAtlas(tex, pixelHeight, baked)
        }
        return null
    }

    // ------------------------------------------------------------------
    // Scene rendering
    // ------------------------------------------------------------------

    private fun renderScene(ox: Float, oy: Float, s: Float) {
        fun rx(x: Float) = ox + x * s
        fun ry(y: Float) = oy + y * s

        // Soft layered shadow.
        for (i in 6 downTo 1) {
            val alpha = (6 + (6 - i) * 4) / 255f
            roundRect(
                rx(16f - i), ry(16f - i + 3f),
                (928f + i * 2f) * s, (568f + i * 2f) * s,
                (28f + i) * s,
                rgba(0, 0, 0, alpha)
            )
        }

        // Outer shell.
        roundRect(rx(16f), ry(16f), 928f * s, 568f * s, 28f * s, rgba(15, 15, 18, 0.96f), rgba(255, 255, 255, 0.10f), 1f * s)

        // Three panels.
        roundRect(rx(28f), ry(28f), 192f * s, 544f * s, 20f * s, rgba(24, 24, 28, 0.94f), rgba(255, 255, 255, 0.05f), 1f * s)
        roundRect(rx(232f), ry(28f), 312f * s, 544f * s, 20f * s, rgba(21, 21, 25, 0.93f), rgba(255, 255, 255, 0.05f), 1f * s)
        roundRect(rx(556f), ry(28f), 378f * s, 544f * s, 20f * s, rgba(21, 21, 25, 0.93f), rgba(255, 255, 255, 0.05f), 1f * s)

        // Sidebar: avatar + username + UID.
        drawAvatar(rx(70f), ry(72f), 27f * s, s)
        val name = session.username.ifBlank { "Player" }
        drawText(name, rx(108f), ry(67f), 15f * s, TEXT, bold = true, maxWidth = 100f * s)
        drawText("UID ${session.uid}", rx(108f), ry(85f), 10f * s, MUTED, bold = false, maxWidth = 100f * s)

        roundRect(rx(44f), ry(114f), 160f * s, max(1f, 1f * s), 0f, rgba(255, 255, 255, 0.07f))
        drawText(config.sectionName.uppercase(), rx(44f), ry(138f), 10f * s, DIM, bold = true)

        // Selected section card.
        roundRect(rx(40f), ry(150f), 168f * s, 40f * s, 12f * s, rgba(45, 40, 68, 0.93f), rgba(139, 124, 246, 0.35f), 1f * s)
        roundRect(rx(54f), ry(166f), 7f * s, 7f * s, 3.5f * s, ACCENT)
        drawText(config.sectionName, rx(70f), ry(175f), 12.5f * s, TEXT, bold = true, maxWidth = 104f * s)
        roundRect(rx(188f), ry(168f), 4f * s, 4f * s, 2f * s, rgba(255, 255, 255, 0.2f))

        // Sidebar footer + Detach button.
        drawText(config.moduleName, rx(44f), ry(506f), 10f * s, rgba(255, 255, 255, 0.19f))
        val detachBg = if (detachHovered) rgba(74, 32, 40, 0.96f) else rgba(32, 32, 39, 0.92f)
        val detachStroke = if (detachHovered) rgba(248, 113, 113, 0.65f) else rgba(255, 255, 255, 0.06f)
        roundRect(rx(40f), ry(518f), 168f * s, 42f * s, 12f * s, detachBg, detachStroke, 1f * s)
        roundRect(rx(54f), ry(533f), 12f * s, 12f * s, 6f * s, null, if (detachHovered) rgba(254, 202, 202, 1f) else rgba(226, 132, 132, 1f), 1.6f * s)
        drawText("Detach", rx(76f), ry(537f), 11.5f * s, if (detachHovered) rgba(254, 226, 226, 1f) else TEXT, bold = true)
        drawText("Keeps Minecraft running", rx(76f), ry(550f), 8.5f * s, MUTED)

        // Middle column: search field + category + single module card.
        roundRect(rx(244f), ry(40f), 288f * s, 34f * s, 12f * s, FIELD, rgba(255, 255, 255, 0.07f), 1f * s)
        drawText("Search placeholder...", rx(262f), ry(61f), 11.5f * s, DIM)
        drawText(config.sectionName, rx(248f), ry(103f), 12.5f * s, TEXT, bold = true)
        roundRect(rx(244f), ry(117f), 288f * s, max(1f, 1f * s), 0f, rgba(255, 255, 255, 0.06f))

        roundRect(rx(244f), ry(128f), 288f * s, 54f * s, 13f * s, rgba(38, 36, 52, 0.96f), rgba(139, 124, 246, 0.43f), 1f * s)
        roundRect(rx(244f), ry(143f), 3.5f * s, 24f * s, 1.75f * s, ACCENT)
        drawText(config.moduleName, rx(260f), ry(152f), 13.5f * s, TEXT, bold = true, maxWidth = 160f * s)
        drawText("Placeholder", rx(260f), ry(169f), 10.5f * s, MUTED)
        drawKeybindPill(rx(522f), ry(144f), config.keybind, s)
        drawText("Placeholder", rx(256f), ry(544f), 10f * s, rgba(255, 255, 255, 0.19f))

        // Right detail column.
        drawText(config.moduleName, rx(572f), ry(66f), 20f * s, TEXT, bold = true, maxWidth = 348f * s)
        drawText("Placeholder", rx(572f), ry(86f), 11.5f * s, MUTED)
        roundRect(rx(572f), ry(102f), 350f * s, max(1f, 1f * s), 0f, rgba(255, 255, 255, 0.06f))

        // Toggle row.
        roundRect(rx(572f), ry(122f), 26f * s, 26f * s, 8f * s, ACCENT_SOFT, rgba(139, 124, 246, 0.31f), 1f * s)
        roundRect(rx(581f), ry(131f), 8f * s, 8f * s, 4f * s, ACCENT)
        drawText("Placeholder", rx(608f), ry(135f), 12.5f * s, TEXT, bold = true)
        drawText("Placeholder", rx(608f), ry(151f), 10f * s, DIM)
        drawToggle(rx(882f), ry(128f), config.placeholderToggle, s)

        // Slider row.
        drawText("Placeholder", rx(572f), ry(194f), 12.5f * s, TEXT, bold = true)
        drawRightText("${config.placeholderSlider}%", rx(922f), ry(194f), 11f * s, MUTED, bold = true)
        drawSlider(rx(572f), ry(208f), 350f * s, config.placeholderSlider, s)

        // Mode row.
        drawText("Placeholder", rx(572f), ry(252f), 12.5f * s, TEXT, bold = true)
        drawText("Placeholder", rx(572f), ry(268f), 10f * s, DIM)
        roundRect(rx(820f), ry(244f), 102f * s, 26f * s, 8f * s, FIELD, rgba(255, 255, 255, 0.07f), 1f * s)
        drawText(config.placeholderMode, rx(832f), ry(261f), 10.5f * s, MUTED, maxWidth = 76f * s)

        roundRect(rx(572f), ry(292f), 350f * s, max(1f, 1f * s), 0f, rgba(255, 255, 255, 0.06f))

        // Keybind row.
        roundRect(rx(572f), ry(310f), 26f * s, 26f * s, 8f * s, ACCENT_SOFT, rgba(139, 124, 246, 0.27f), 1f * s)
        roundRect(rx(581f), ry(319f), 8f * s, 8f * s, 4f * s, ACCENT)
        drawText("Keybind", rx(608f), ry(323f), 12.5f * s, TEXT, bold = true)
        drawText("Open / close the overlay", rx(608f), ry(339f), 10f * s, DIM)

        val keyLabel = if (capturingKey) "Press a key..." else config.keybind
        roundRect(
            rx(806f), ry(310f), 116f * s, 28f * s, 9f * s,
            if (capturingKey) rgba(52, 45, 86, 0.97f) else FIELD,
            if (capturingKey) rgba(139, 124, 246, 0.72f) else rgba(255, 255, 255, 0.08f),
            1f * s
        )
        drawCentered(
            keyLabel, rx(864f), ry(324f), 10.5f * s,
            if (capturingKey) rgba(216, 208, 255, 1f) else MUTED,
            bold = true
        )

        roundRect(rx(572f), ry(360f), 350f * s, max(1f, 1f * s), 0f, rgba(255, 255, 255, 0.06f))

        // Decorative placeholder rows.
        val rows = floatArrayOf(382f, 418f, 454f, 490f)
        for ((idx, y) in rows.withIndex()) {
            roundRect(rx(572f), ry(y), 22f * s, 22f * s, 7f * s, rgba(255, 255, 255, 0.06f))
            roundRect(rx(580f), ry(y + 8f), 6f * s, 6f * s, 3f * s, rgba(255, 255, 255, 0.28f))
            drawText("Placeholder", rx(604f), ry(y + 15f), 11.5f * s, MUTED)
            if (idx == 1) {
                drawToggle(rx(880f), ry(y), false, s)
            } else {
                drawRightText("Placeholder", rx(922f), ry(y + 15f), 10.5f * s, DIM)
            }
            if (idx < rows.size - 1) {
                roundRect(rx(572f), ry(y + 32f), 350f * s, max(1f, 1f * s), 0f, rgba(255, 255, 255, 0.04f))
            }
        }
    }

    private fun drawAvatar(cx: Float, cy: Float, radius: Float, s: Float) {
        val x = cx - radius
        val y = cy - radius
        val d = radius * 2f
        if (skinTex != 0 && skinW > 0 && skinH > 0) {
            // Draw base head (8,8..16,16) clipped to a circle.
            drawTexturedCircle(x, y, d, d, radius, skinTex, 8f / skinW, 8f / skinH, 16f / skinW, 16f / skinH)
            if (skinH >= 64) {
                // Hat/overlay layer (40,8..48,16).
                drawTexturedCircle(x, y, d, d, radius, skinTex, 40f / skinW, 8f / skinH, 48f / skinW, 16f / skinH)
            }
            roundRect(x, y, d, d, radius, null, rgba(139, 124, 246, 0.85f), 2f * s)
        } else {
            roundRect(x, y, d, d, radius, ACCENT, rgba(139, 124, 246, 0.85f), 2f * s)
            val letter = session.username.firstOrNull()?.uppercaseChar()?.toString() ?: "P"
            drawCentered(letter, cx, cy, 20f * s, rgba(255, 255, 255, 1f), bold = true)
        }
    }

    private fun drawToggle(x: Float, y: Float, on: Boolean, s: Float) {
        roundRect(
            x, y, 40f * s, 22f * s, 11f * s,
            if (on) ACCENT else rgba(56, 57, 68, 1f),
            rgba(20, 20, 25, 1f), 1f * s
        )
        val knobX = if (on) x + 22f * s else x + 4f * s
        roundRect(
            knobX, y + 4f * s, 14f * s, 14f * s, 7f * s,
            if (on) rgba(255, 255, 255, 1f) else rgba(178, 181, 194, 1f)
        )
    }

    private fun drawSlider(x: Float, y: Float, w: Float, value: Int, s: Float) {
        val pct = value.coerceIn(0, 100) / 100f
        roundRect(x, y, w, 5f * s, 2.5f * s, TRACK)
        if (pct > 0f) {
            roundRect(x, y, max(5f * s, w * pct), 5f * s, 2.5f * s, ACCENT)
        }
        val knobX = x + w * pct
        val knobY = y + 2.5f * s
        roundRect(knobX - 9.5f * s, knobY - 9.5f * s, 19f * s, 19f * s, 9.5f * s, rgba(139, 124, 246, 0.27f))
        roundRect(knobX - 7f * s, knobY - 7f * s, 14f * s, 14f * s, 7f * s, ACCENT)
        roundRect(knobX - 2.5f * s, knobY - 2.5f * s, 5f * s, 5f * s, 2.5f * s, rgba(255, 255, 255, 1f))
    }

    private fun drawKeybindPill(right: Float, y: Float, label: String, s: Float) {
        val w = measureText(label, 10f * s, bold = true) + 20f * s
        val x = right - w
        roundRect(x, y, w, 22f * s, 11f * s, rgba(255, 255, 255, 0.07f), rgba(255, 255, 255, 0.09f), 1f * s)
        drawCentered(label, x + w * 0.5f, y + 11f * s, 10f * s, MUTED, bold = true)
    }

    // ------------------------------------------------------------------
    // GL drawing primitives
    // ------------------------------------------------------------------

    private fun roundRect(
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        radius: Float,
        fill: FloatArray?,
        stroke: FloatArray? = null,
        strokeWidth: Float = 0f
    ) {
        if (w <= 0f || h <= 0f) return
        val pad = strokeWidth + 2f
        gl.glUniform1i(uMode, 0)
        gl.glUniform4f(uRect, x, y, w, h)
        gl.glUniform1f(uRadius, radius)
        if (fill != null) {
            gl.glUniform4f(uFill, fill[0], fill[1], fill[2], fill[3])
        } else {
            gl.glUniform4f(uFill, 0f, 0f, 0f, 0f)
        }
        if (stroke != null && strokeWidth > 0f) {
            gl.glUniform4f(uStroke, stroke[0], stroke[1], stroke[2], stroke[3])
            gl.glUniform1f(uStrokeWidth, strokeWidth)
        } else {
            gl.glUniform4f(uStroke, 0f, 0f, 0f, 0f)
            gl.glUniform1f(uStrokeWidth, 0f)
        }
        emitQuad(x - pad, y - pad, w + pad * 2f, h + pad * 2f, 0f, 0f, 1f, 1f)
    }

    private fun drawTexturedCircle(
        x: Float, y: Float, w: Float, h: Float, radius: Float,
        texture: Int, u0: Float, v0: Float, u1: Float, v1: Float
    ) {
        gl.glBindTexture(GlBridge.GL_TEXTURE_2D, texture)
        gl.glUniform1i(uMode, 1)
        gl.glUniform4f(uRect, x, y, w, h)
        gl.glUniform1f(uRadius, radius)
        gl.glUniform4f(uFill, 1f, 1f, 1f, 1f)
        gl.glUniform4f(uStroke, 0f, 0f, 0f, 0f)
        gl.glUniform1f(uStrokeWidth, 0f)
        emitQuad(x, y, w, h, u0, v0, u1, v1)
    }

    private fun measureText(value: String, sizePx: Float, bold: Boolean = false): Float {
        val atlas = (if (bold) fontBold else fontReg) ?: return value.length * sizePx * 0.55f
        val scale = sizePx / atlas.pixelHeight
        var width = 0f
        for (ch in value) {
            val idx = ch.code - atlas.baked.firstChar
            if (idx in atlas.baked.glyphs.indices) {
                width += atlas.baked.glyphs[idx].xadvance * scale
            }
        }
        return width
    }

    private fun drawText(
        value: String,
        x: Float,
        baseline: Float,
        sizePx: Float,
        color: FloatArray,
        bold: Boolean = false,
        maxWidth: Float? = null
    ) {
        val atlas = (if (bold) fontBold else fontReg) ?: return
        var text = value
        if (maxWidth != null && measureText(text, sizePx, bold) > maxWidth) {
            while (text.length > 1 && measureText("$text...", sizePx, bold) > maxWidth) {
                text = text.dropLast(1)
            }
            text = "$text..."
        }

        val scale = sizePx / atlas.pixelHeight
        val invW = 1f / atlas.baked.width
        val invH = 1f / atlas.baked.height

        gl.glBindTexture(GlBridge.GL_TEXTURE_2D, atlas.textureId)
        gl.glUniform1i(uMode, 2)
        gl.glUniform4f(uFill, color[0], color[1], color[2], color[3])

        var penX = x
        for (ch in text) {
            val idx = ch.code - atlas.baked.firstChar
            if (idx !in atlas.baked.glyphs.indices) continue
            val g = atlas.baked.glyphs[idx]
            val gw = (g.x1 - g.x0) * scale
            val gh = (g.y1 - g.y0) * scale
            if (gw > 0f && gh > 0f) {
                emitQuad(
                    penX + g.xoff * scale,
                    baseline + g.yoff * scale,
                    gw, gh,
                    g.x0 * invW, g.y0 * invH,
                    g.x1 * invW, g.y1 * invH
                )
            }
            penX += g.xadvance * scale
        }
    }

    private fun drawRightText(value: String, right: Float, baseline: Float, sizePx: Float, color: FloatArray, bold: Boolean = false) {
        drawText(value, right - measureText(value, sizePx, bold), baseline, sizePx, color, bold)
    }

    private fun drawCentered(value: String, cx: Float, cy: Float, sizePx: Float, color: FloatArray, bold: Boolean = false) {
        val w = measureText(value, sizePx, bold)
        drawText(value, cx - w * 0.5f, cy + sizePx * 0.34f, sizePx, color, bold)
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
        config.placeholderSlider = value
    }

    private data class FontAtlas(
        val textureId: Int,
        val pixelHeight: Float,
        val baked: GlBridge.BakedAtlas
    )

    companion object {
        const val LOGICAL_W = 960f
        const val LOGICAL_H = 600f

        private fun rgba(r: Int, g: Int, b: Int, a: Float) = floatArrayOf(r / 255f, g / 255f, b / 255f, a)

        private val TEXT = rgba(244, 245, 249, 1f)
        private val MUTED = rgba(160, 164, 178, 1f)
        private val DIM = rgba(112, 116, 132, 1f)
        private val ACCENT = rgba(139, 124, 246, 1f)
        private val ACCENT_SOFT = rgba(139, 124, 246, 0.16f)
        private val FIELD = rgba(32, 32, 39, 1f)
        private val TRACK = rgba(52, 53, 64, 1f)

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

            float sdRoundBox(vec2 p, vec2 b, float r) {
                vec2 q = abs(p) - b + vec2(r);
                return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
            }

            void main() {
                if (uMode == 2) {
                    float a = texture(uTex, vUV).r * uFill.a;
                    if (a < 0.01) discard;
                    fragColor = vec4(uFill.rgb, a);
                    return;
                }

                vec2 halfSize = uRect.zw * 0.5;
                vec2 center = uRect.xy + halfSize;
                float d = sdRoundBox(vPos - center, halfSize, min(uRadius, min(halfSize.x, halfSize.y)));

                if (uMode == 1) {
                    float mask = 1.0 - smoothstep(-0.75, 0.75, d);
                    vec4 texel = texture(uTex, vUV);
                    fragColor = vec4(texel.rgb * uFill.rgb, texel.a * uFill.a * mask);
                    if (fragColor.a < 0.005) discard;
                    return;
                }

                float fillAlpha = (1.0 - smoothstep(-0.75, 0.75, d)) * uFill.a;
                vec4 col = vec4(uFill.rgb, fillAlpha);

                if (uStrokeWidth > 0.0 && uStroke.a > 0.0) {
                    float outer = 1.0 - smoothstep(-0.75, 0.75, d);
                    float inner = 1.0 - smoothstep(-0.75, 0.75, d + uStrokeWidth);
                    float ring = clamp(outer - inner, 0.0, 1.0) * uStroke.a;
                    col.rgb = mix(col.rgb, uStroke.rgb, ring / max(fillAlpha + ring, 0.0001));
                    col.a = clamp(fillAlpha + ring * (1.0 - fillAlpha), 0.0, 1.0);
                }

                if (col.a < 0.004) discard;
                fragColor = col;
            }
        """
    }
}
