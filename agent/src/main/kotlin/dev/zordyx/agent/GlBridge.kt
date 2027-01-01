package dev.zordyx.agent

import java.lang.reflect.Method
import java.nio.ByteBuffer
import java.nio.DoubleBuffer
import java.nio.FloatBuffer
import java.nio.IntBuffer

/**
 * Reflection bridge over Minecraft's already-loaded LWJGL classes (`GLFW`,
 * `GL11`..`GL30`, `STBImage`, `STBTruetype`). Loading from GLFW's classloader
 * keeps zordyx-agent.jar free of LWJGL native conflicts and mapping issues.
 */
class GlBridge(loader: ClassLoader) {
    private val glfw = Class.forName("org.lwjgl.glfw.GLFW", true, loader)
    private val gl11 = Class.forName("org.lwjgl.opengl.GL11", true, loader)
    private val gl13 = Class.forName("org.lwjgl.opengl.GL13", true, loader)
    private val gl15 = Class.forName("org.lwjgl.opengl.GL15", true, loader)
    private val gl20 = Class.forName("org.lwjgl.opengl.GL20", true, loader)
    private val gl30 = Class.forName("org.lwjgl.opengl.GL30", true, loader)
    private val stbImage = runCatching { Class.forName("org.lwjgl.stb.STBImage", true, loader) }.getOrNull()
    private val stbTruetype = runCatching { Class.forName("org.lwjgl.stb.STBTruetype", true, loader) }.getOrNull()
    private val stbttBakedCharBufClass = runCatching {
        Class.forName("org.lwjgl.stb.STBTTBakedChar\$Buffer", true, loader)
    }.getOrNull()
    private val stbttBakedCharClass = runCatching {
        Class.forName("org.lwjgl.stb.STBTTBakedChar", true, loader)
    }.getOrNull()
    private val memoryUtil = runCatching { Class.forName("org.lwjgl.system.MemoryUtil", true, loader) }.getOrNull()
    private val gl33 = runCatching { Class.forName("org.lwjgl.opengl.GL33", true, loader) }.getOrNull()

    // GLFW
    private val mGetWindowSize = glfw.getMethod("glfwGetWindowSize", Long::class.javaPrimitiveType, IntArray::class.java, IntArray::class.java)
    private val mGetFramebufferSize = glfw.getMethod("glfwGetFramebufferSize", Long::class.javaPrimitiveType, IntArray::class.java, IntArray::class.java)
    private val mGetCursorPos = glfw.getMethod("glfwGetCursorPos", Long::class.javaPrimitiveType, DoubleArray::class.java, DoubleArray::class.java)
    private val mSetCursorPos = glfw.getMethod("glfwSetCursorPos", Long::class.javaPrimitiveType, Double::class.javaPrimitiveType, Double::class.javaPrimitiveType)
    private val mGetMouseButton = glfw.getMethod("glfwGetMouseButton", Long::class.javaPrimitiveType, Int::class.javaPrimitiveType)
    private val mGetInputMode = glfw.getMethod("glfwGetInputMode", Long::class.javaPrimitiveType, Int::class.javaPrimitiveType)
    private val mSetInputMode = glfw.getMethod("glfwSetInputMode", Long::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
    private val mGetWin32Window: Method? = runCatching {
        Class.forName("org.lwjgl.glfw.GLFWNativeWin32", true, loader)
            .getMethod("glfwGetWin32Window", Long::class.javaPrimitiveType)
    }.getOrNull() ?: runCatching {
        glfw.getMethod("glfwGetWin32Window", Long::class.javaPrimitiveType)
    }.getOrNull()

    // GL11
    private val mGetInteger = gl11.getMethod("glGetInteger", Int::class.javaPrimitiveType)
    private val mGetIntegerv = gl11.getMethod("glGetIntegerv", Int::class.javaPrimitiveType, IntArray::class.java)
    private val mIsEnabled = gl11.getMethod("glIsEnabled", Int::class.javaPrimitiveType)
    private val mEnable = gl11.getMethod("glEnable", Int::class.javaPrimitiveType)
    private val mDisable = gl11.getMethod("glDisable", Int::class.javaPrimitiveType)
    private val mBlendFunc = gl11.getMethod("glBlendFunc", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
    private val mViewport = gl11.getMethod("glViewport", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
    private val mDrawArrays = gl11.getMethod("glDrawArrays", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
    private val mGenTextures = gl11.getMethod("glGenTextures")
    private val mBindTexture = gl11.getMethod("glBindTexture", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
    private val mDeleteTextures = gl11.getMethod("glDeleteTextures", Int::class.javaPrimitiveType)
    private val mTexParameteri = gl11.getMethod("glTexParameteri", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
    private val mTexImage2D = gl11.getMethod(
        "glTexImage2D",
        Int::class.javaPrimitiveType,
        Int::class.javaPrimitiveType,
        Int::class.javaPrimitiveType,
        Int::class.javaPrimitiveType,
        Int::class.javaPrimitiveType,
        Int::class.javaPrimitiveType,
        Int::class.javaPrimitiveType,
        Int::class.javaPrimitiveType,
        ByteBuffer::class.java
    )
    private val mPixelStorei = gl11.getMethod("glPixelStorei", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)

    // GL13
    private val mActiveTexture = gl13.getMethod("glActiveTexture", Int::class.javaPrimitiveType)

    // GL15
    private val mGenBuffers = gl15.getMethod("glGenBuffers")
    private val mBindBuffer = gl15.getMethod("glBindBuffer", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
    private val mBufferData = gl15.getMethod("glBufferData", Int::class.javaPrimitiveType, FloatBuffer::class.java, Int::class.javaPrimitiveType)
    private val mDeleteBuffers = gl15.getMethod("glDeleteBuffers", Int::class.javaPrimitiveType)

    // GL20
    private val mCreateShader = gl20.getMethod("glCreateShader", Int::class.javaPrimitiveType)
    private val mShaderSource = gl20.getMethod("glShaderSource", Int::class.javaPrimitiveType, CharSequence::class.java)
    private val mCompileShader = gl20.getMethod("glCompileShader", Int::class.javaPrimitiveType)
    private val mGetShaderi = gl20.getMethod("glGetShaderi", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
    private val mGetShaderInfoLog = gl20.getMethod("glGetShaderInfoLog", Int::class.javaPrimitiveType)
    private val mDeleteShader = gl20.getMethod("glDeleteShader", Int::class.javaPrimitiveType)
    private val mCreateProgram = gl20.getMethod("glCreateProgram")
    private val mAttachShader = gl20.getMethod("glAttachShader", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
    private val mBindAttribLocation = gl20.getMethod("glBindAttribLocation", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, CharSequence::class.java)
    private val mLinkProgram = gl20.getMethod("glLinkProgram", Int::class.javaPrimitiveType)
    private val mGetProgrami = gl20.getMethod("glGetProgrami", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
    private val mGetProgramInfoLog = gl20.getMethod("glGetProgramInfoLog", Int::class.javaPrimitiveType)
    private val mUseProgram = gl20.getMethod("glUseProgram", Int::class.javaPrimitiveType)
    private val mDeleteProgram = gl20.getMethod("glDeleteProgram", Int::class.javaPrimitiveType)
    private val mGetUniformLocation = gl20.getMethod("glGetUniformLocation", Int::class.javaPrimitiveType, CharSequence::class.java)
    private val mUniform1i = gl20.getMethod("glUniform1i", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
    private val mUniform1f = gl20.getMethod("glUniform1f", Int::class.javaPrimitiveType, Float::class.javaPrimitiveType)
    private val mUniform2f = gl20.getMethod("glUniform2f", Int::class.javaPrimitiveType, Float::class.javaPrimitiveType, Float::class.javaPrimitiveType)
    private val mUniform4f = gl20.getMethod("glUniform4f", Int::class.javaPrimitiveType, Float::class.javaPrimitiveType, Float::class.javaPrimitiveType, Float::class.javaPrimitiveType, Float::class.javaPrimitiveType)
    private val mEnableVertexAttribArray = gl20.getMethod("glEnableVertexAttribArray", Int::class.javaPrimitiveType)
    private val mVertexAttribPointer = gl20.getMethod(
        "glVertexAttribPointer",
        Int::class.javaPrimitiveType,
        Int::class.javaPrimitiveType,
        Int::class.javaPrimitiveType,
        Boolean::class.javaPrimitiveType,
        Int::class.javaPrimitiveType,
        Long::class.javaPrimitiveType
    )

    // GL30
    private val mGenVertexArrays = gl30.getMethod("glGenVertexArrays")
    private val mBindVertexArray = gl30.getMethod("glBindVertexArray", Int::class.javaPrimitiveType)
    private val mDeleteVertexArrays = gl30.getMethod("glDeleteVertexArrays", Int::class.javaPrimitiveType)

    private val mBindSampler: Method? = gl33?.runCatching {
        getMethod("glBindSampler", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
    }?.getOrNull()

    // Optional STBImage
    private val mStbiLoadFromMemory: Method? = stbImage?.runCatching {
        getMethod("stbi_load_from_memory", ByteBuffer::class.java, IntArray::class.java, IntArray::class.java, IntArray::class.java, Int::class.javaPrimitiveType)
    }?.getOrNull()
    private val mStbiImageFree: Method? = stbImage?.runCatching {
        getMethod("stbi_image_free", ByteBuffer::class.java)
    }?.getOrNull()

    // Optional STBTruetype
    private val mBakeFontBitmap: Method? = if (stbTruetype != null && stbttBakedCharBufClass != null) {
        stbTruetype.runCatching {
            getMethod(
                "stbtt_BakeFontBitmap",
                ByteBuffer::class.java,
                Float::class.javaPrimitiveType,
                ByteBuffer::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                stbttBakedCharBufClass
            )
        }.getOrNull()
    } else null
    private val mBakedCharMalloc: Method? = stbttBakedCharClass?.runCatching {
        getMethod("malloc", Int::class.javaPrimitiveType)
    }?.getOrNull()
    private val mBakedCharFree: Method? = stbttBakedCharBufClass?.runCatching {
        getMethod("free")
    }?.getOrNull()
    private val mBakedCharGet: Method? = stbttBakedCharBufClass?.runCatching {
        getMethod("get", Int::class.javaPrimitiveType)
    }?.getOrNull()
    private val mCharX0 = stbttBakedCharClass?.runCatching { getMethod("x0") }?.getOrNull()
    private val mCharY0 = stbttBakedCharClass?.runCatching { getMethod("y0") }?.getOrNull()
    private val mCharX1 = stbttBakedCharClass?.runCatching { getMethod("x1") }?.getOrNull()
    private val mCharY1 = stbttBakedCharClass?.runCatching { getMethod("y1") }?.getOrNull()
    private val mCharXoff = stbttBakedCharClass?.runCatching { getMethod("xoff") }?.getOrNull()
    private val mCharYoff = stbttBakedCharClass?.runCatching { getMethod("yoff") }?.getOrNull()
    private val mCharXadvance = stbttBakedCharClass?.runCatching { getMethod("xadvance") }?.getOrNull()
    private val mMemAlloc: Method? = memoryUtil?.runCatching { getMethod("memAlloc", Int::class.javaPrimitiveType) }?.getOrNull()
    private val mMemFree: Method? = memoryUtil?.runCatching { getMethod("memFree", java.nio.Buffer::class.java) }?.getOrNull()

    // Reusable scratch arrays (render thread only)
    private val winW = IntArray(1)
    private val winH = IntArray(1)
    private val fbW = IntArray(1)
    private val fbH = IntArray(1)
    private val curX = DoubleArray(1)
    private val curY = DoubleArray(1)

    fun getWindowSize(window: Long): Pair<Int, Int> {
        mGetWindowSize.invoke(null, window, winW, winH)
        return winW[0] to winH[0]
    }

    fun getFramebufferSize(window: Long): Pair<Int, Int> {
        mGetFramebufferSize.invoke(null, window, fbW, fbH)
        return fbW[0] to fbH[0]
    }

    fun getCursorPos(window: Long): Pair<Double, Double> {
        mGetCursorPos.invoke(null, window, curX, curY)
        return curX[0] to curY[0]
    }

    fun setCursorPos(window: Long, x: Double, y: Double) {
        mSetCursorPos.invoke(null, window, x, y)
    }

    fun isMouseDown(window: Long, button: Int = 0): Boolean =
        (mGetMouseButton.invoke(null, window, button) as Int) == GLFW_PRESS

    fun getCursorMode(window: Long): Int =
        mGetInputMode.invoke(null, window, GLFW_CURSOR) as Int

    fun setCursorMode(window: Long, mode: Int) {
        mSetInputMode.invoke(null, window, GLFW_CURSOR, mode)
    }

    /** Native Win32 HWND behind a GLFW window, or 0 if unavailable. */
    fun getWin32Window(window: Long): Long =
        try {
            (mGetWin32Window?.invoke(null, window) as? Number)?.toLong() ?: 0L
        } catch (_: Throwable) {
            0L
        }

    fun glGetInteger(pname: Int): Int = mGetInteger.invoke(null, pname) as Int
    fun glGetIntegerv(pname: Int, out: IntArray) { mGetIntegerv.invoke(null, pname, out) }
    fun glIsEnabled(cap: Int): Boolean = mIsEnabled.invoke(null, cap) as Boolean
    fun glEnable(cap: Int) { mEnable.invoke(null, cap) }
    fun glDisable(cap: Int) { mDisable.invoke(null, cap) }
    fun glBlendFunc(s: Int, d: Int) { mBlendFunc.invoke(null, s, d) }
    fun glViewport(x: Int, y: Int, w: Int, h: Int) { mViewport.invoke(null, x, y, w, h) }
    fun glDrawArrays(mode: Int, first: Int, count: Int) { mDrawArrays.invoke(null, mode, first, count) }
    fun glGenTextures(): Int = mGenTextures.invoke(null) as Int
    fun glBindTexture(target: Int, tex: Int) { mBindTexture.invoke(null, target, tex) }
    fun glDeleteTextures(tex: Int) { mDeleteTextures.invoke(null, tex) }
    fun glTexParameteri(target: Int, pname: Int, param: Int) { mTexParameteri.invoke(null, target, pname, param) }
    fun glTexImage2D(target: Int, level: Int, internalFormat: Int, w: Int, h: Int, border: Int, format: Int, type: Int, data: ByteBuffer?) {
        mTexImage2D.invoke(null, target, level, internalFormat, w, h, border, format, type, data)
    }
    fun glPixelStorei(pname: Int, param: Int) { mPixelStorei.invoke(null, pname, param) }
    fun glActiveTexture(unit: Int) { mActiveTexture.invoke(null, unit) }
    fun glGenBuffers(): Int = mGenBuffers.invoke(null) as Int
    fun glBindBuffer(target: Int, buffer: Int) { mBindBuffer.invoke(null, target, buffer) }
    fun glBufferData(target: Int, data: FloatBuffer, usage: Int) { mBufferData.invoke(null, target, data, usage) }
    fun glDeleteBuffers(buffer: Int) { mDeleteBuffers.invoke(null, buffer) }
    fun glCreateShader(type: Int): Int = mCreateShader.invoke(null, type) as Int
    fun glShaderSource(shader: Int, src: String) { mShaderSource.invoke(null, shader, src) }
    fun glCompileShader(shader: Int) { mCompileShader.invoke(null, shader) }
    fun glGetShaderi(shader: Int, pname: Int): Int = mGetShaderi.invoke(null, shader, pname) as Int
    fun glGetShaderInfoLog(shader: Int): String = mGetShaderInfoLog.invoke(null, shader) as String
    fun glDeleteShader(shader: Int) { mDeleteShader.invoke(null, shader) }
    fun glCreateProgram(): Int = mCreateProgram.invoke(null) as Int
    fun glAttachShader(program: Int, shader: Int) { mAttachShader.invoke(null, program, shader) }
    fun glBindAttribLocation(program: Int, index: Int, name: String) { mBindAttribLocation.invoke(null, program, index, name) }
    fun glLinkProgram(program: Int) { mLinkProgram.invoke(null, program) }
    fun glGetProgrami(program: Int, pname: Int): Int = mGetProgrami.invoke(null, program, pname) as Int
    fun glGetProgramInfoLog(program: Int): String = mGetProgramInfoLog.invoke(null, program) as String
    fun glUseProgram(program: Int) { mUseProgram.invoke(null, program) }
    fun glDeleteProgram(program: Int) { mDeleteProgram.invoke(null, program) }
    fun glGetUniformLocation(program: Int, name: String): Int = mGetUniformLocation.invoke(null, program, name) as Int
    fun glUniform1i(loc: Int, v: Int) { mUniform1i.invoke(null, loc, v) }
    fun glUniform1f(loc: Int, v: Float) { mUniform1f.invoke(null, loc, v) }
    fun glUniform2f(loc: Int, x: Float, y: Float) { mUniform2f.invoke(null, loc, x, y) }
    fun glUniform4f(loc: Int, x: Float, y: Float, z: Float, w: Float) { mUniform4f.invoke(null, loc, x, y, z, w) }
    fun glEnableVertexAttribArray(idx: Int) { mEnableVertexAttribArray.invoke(null, idx) }
    fun glVertexAttribPointer(idx: Int, size: Int, type: Int, normalized: Boolean, stride: Int, pointer: Long) {
        mVertexAttribPointer.invoke(null, idx, size, type, normalized, stride, pointer)
    }
    fun glGenVertexArrays(): Int = mGenVertexArrays.invoke(null) as Int
    fun glBindVertexArray(vao: Int) { mBindVertexArray.invoke(null, vao) }
    fun glDeleteVertexArrays(vao: Int) { mDeleteVertexArrays.invoke(null, vao) }
    fun glBindSampler(unit: Int, sampler: Int) { mBindSampler?.invoke(null, unit, sampler) }

    /**
     * Minecraft and other mods can leave GL_UNPACK_* pixel-store state dirty
     * (row length, skip rows/pixels, alignment) and may leave a pixel unpack
     * buffer bound. Uploading a client-memory texture under that state skews
     * or garbles the image. This runs [block] with a clean unpack state and
     * restores the previous state afterwards.
     */
    fun <T> withCleanUnpackState(block: () -> T): T {
        val names = intArrayOf(
            GL_UNPACK_SWAP_BYTES,
            GL_UNPACK_LSB_FIRST,
            GL_UNPACK_ROW_LENGTH,
            GL_UNPACK_SKIP_PIXELS,
            GL_UNPACK_SKIP_ROWS,
            GL_UNPACK_IMAGE_HEIGHT,
            GL_UNPACK_ALIGNMENT
        )
        val saved = IntArray(names.size) { glGetInteger(names[it]) }
        val savedPbo = glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING)
        try {
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0)
            glPixelStorei(GL_UNPACK_SWAP_BYTES, 0)
            glPixelStorei(GL_UNPACK_LSB_FIRST, 0)
            glPixelStorei(GL_UNPACK_ROW_LENGTH, 0)
            glPixelStorei(GL_UNPACK_SKIP_PIXELS, 0)
            glPixelStorei(GL_UNPACK_SKIP_ROWS, 0)
            glPixelStorei(GL_UNPACK_IMAGE_HEIGHT, 0)
            glPixelStorei(GL_UNPACK_ALIGNMENT, 1)
            return block()
        } finally {
            for (i in names.indices) glPixelStorei(names[i], saved[i])
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER, savedPbo)
        }
    }

    data class DecodedImage(val width: Int, val height: Int, val pixels: ByteBuffer)

    fun decodePng(bytes: ByteArray): DecodedImage? {
        val load = mStbiLoadFromMemory ?: return null
        val free = mStbiImageFree ?: return null
        val native = allocNative(bytes.size) ?: return null
        return try {
            native.put(bytes).flip()
            val w = IntArray(1)
            val h = IntArray(1)
            val comp = IntArray(1)
            val decoded = load.invoke(null, native, w, h, comp, 4) as ByteBuffer? ?: return null
            try {
                val copy = ByteBuffer.allocateDirect(w[0] * h[0] * 4)
                decoded.rewind()
                copy.put(decoded).flip()
                DecodedImage(w[0], h[0], copy)
            } finally {
                free.invoke(null, decoded)
            }
        } catch (_: Throwable) {
            null
        } finally {
            freeNative(native)
        }
    }

    data class BakedGlyph(
        val x0: Int,
        val y0: Int,
        val x1: Int,
        val y1: Int,
        val xoff: Float,
        val yoff: Float,
        val xadvance: Float
    )

    data class BakedAtlas(
        val width: Int,
        val height: Int,
        val firstChar: Int,
        val alpha: ByteBuffer,
        val glyphs: Array<BakedGlyph>
    )

    fun bakeFont(ttfBytes: ByteArray, pixelHeight: Float, atlasW: Int = 512, atlasH: Int = 512): BakedAtlas? {
        val bake = mBakeFontBitmap ?: return null
        val malloc = mBakedCharMalloc ?: return null
        val freeChar = mBakedCharFree ?: return null
        val getChar = mBakedCharGet ?: return null
        val ttfBuf = allocNative(ttfBytes.size) ?: return null
        val bitmap = ByteBuffer.allocateDirect(atlasW * atlasH)
        var cdata: Any? = null
        return try {
            ttfBuf.put(ttfBytes).flip()
            val firstChar = 32
            val count = 96
            cdata = malloc.invoke(null, count)
            val rows = bake.invoke(null, ttfBuf, pixelHeight, bitmap, atlasW, atlasH, firstChar, cdata) as Int
            if (rows <= 0) return null
            val glyphs = Array(count) { i ->
                val ch = getChar.invoke(cdata, i)
                BakedGlyph(
                    x0 = (mCharX0!!.invoke(ch) as Number).toInt(),
                    y0 = (mCharY0!!.invoke(ch) as Number).toInt(),
                    x1 = (mCharX1!!.invoke(ch) as Number).toInt(),
                    y1 = (mCharY1!!.invoke(ch) as Number).toInt(),
                    xoff = (mCharXoff!!.invoke(ch) as Number).toFloat(),
                    yoff = (mCharYoff!!.invoke(ch) as Number).toFloat(),
                    xadvance = (mCharXadvance!!.invoke(ch) as Number).toFloat()
                )
            }
            bitmap.rewind()
            BakedAtlas(atlasW, atlasH, firstChar, bitmap, glyphs)
        } catch (_: Throwable) {
            null
        } finally {
            if (cdata != null) runCatching { freeChar.invoke(cdata) }
            freeNative(ttfBuf)
        }
    }

    private fun allocNative(size: Int): ByteBuffer? =
        mMemAlloc?.runCatching { invoke(null, size) as ByteBuffer }?.getOrNull()
            ?: ByteBuffer.allocateDirect(size)

    private fun freeNative(buf: ByteBuffer) {
        mMemFree?.let { method -> runCatching { method.invoke(null, buf) } }
    }

    companion object {
        const val GLFW_PRESS = 1
        const val GLFW_CURSOR = 0x00033001
        const val GLFW_CURSOR_NORMAL = 0x00034001

        const val GL_BLEND = 0x0BE2
        const val GL_CULL_FACE = 0x0B44
        const val GL_DEPTH_TEST = 0x0B71
        const val GL_SCISSOR_TEST = 0x0C11
        const val GL_SRC_ALPHA = 0x0302
        const val GL_ONE_MINUS_SRC_ALPHA = 0x0303
        const val GL_TEXTURE_2D = 0x0DE1
        const val GL_TEXTURE0 = 0x84C0
        const val GL_TEXTURE_MIN_FILTER = 0x2801
        const val GL_TEXTURE_MAG_FILTER = 0x2800
        const val GL_TEXTURE_WRAP_S = 0x2802
        const val GL_TEXTURE_WRAP_T = 0x2803
        const val GL_LINEAR = 0x2601
        const val GL_NEAREST = 0x2600
        const val GL_CLAMP_TO_EDGE = 0x812F
        const val GL_RGBA = 0x1908
        const val GL_RED = 0x1903
        const val GL_R8 = 0x8229
        const val GL_UNSIGNED_BYTE = 0x1401
        const val GL_FLOAT = 0x1406
        const val GL_UNPACK_ALIGNMENT = 0x0CF5
        const val GL_TRIANGLES = 0x0004
        const val GL_ARRAY_BUFFER = 0x8892
        const val GL_STREAM_DRAW = 0x88E0
        const val GL_VERTEX_SHADER = 0x8B31
        const val GL_FRAGMENT_SHADER = 0x8B30
        const val GL_COMPILE_STATUS = 0x8B81
        const val GL_LINK_STATUS = 0x8B82

        const val GL_CURRENT_PROGRAM = 0x8B8D
        const val GL_VERTEX_ARRAY_BINDING = 0x85B5
        const val GL_ARRAY_BUFFER_BINDING = 0x8894
        const val GL_ACTIVE_TEXTURE = 0x84E0
        const val GL_TEXTURE_BINDING_2D = 0x8069
        const val GL_BLEND_SRC_RGB = 0x80C9
        const val GL_BLEND_DST_RGB = 0x80C8
        const val GL_VIEWPORT = 0x0BA2
        const val GL_SAMPLER_BINDING = 0x8919
        const val GL_PIXEL_UNPACK_BUFFER = 0x88EC
        const val GL_PIXEL_UNPACK_BUFFER_BINDING = 0x88EF
        const val GL_UNPACK_SWAP_BYTES = 0x0CF0
        const val GL_UNPACK_LSB_FIRST = 0x0CF1
        const val GL_UNPACK_ROW_LENGTH = 0x0CF2
        const val GL_UNPACK_SKIP_ROWS = 0x0CF3
        const val GL_UNPACK_SKIP_PIXELS = 0x0CF4
        const val GL_UNPACK_IMAGE_HEIGHT = 0x806E
    }
}
