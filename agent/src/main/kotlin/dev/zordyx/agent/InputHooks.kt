package dev.zordyx.agent

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Win32 calls used to block game input while the overlay is open. */
interface HookUser32 : Library {
    fun SetWindowsHookExW(idHook: Int, lpfn: Callback, hMod: Pointer?, dwThreadId: Int): Pointer?
    fun UnhookWindowsHookEx(hhk: Pointer?): Boolean
    fun CallNextHookEx(hhk: Pointer?, nCode: Int, wParam: Long, lParam: Pointer?): Long
    fun GetForegroundWindow(): Pointer?
    fun GetCursorPos(lpPoint: Pointer): Boolean
    fun ScreenToClient(hWnd: Pointer, lpPoint: Pointer): Boolean
    fun GetClientRect(hWnd: Pointer, lpRect: Pointer): Boolean
    fun GetAsyncKeyState(vKey: Int): Short
}

interface HookKernel32 : Library {
    fun GetModuleHandleW(lpModuleName: String?): Pointer?
}

interface LowLevelHookProc : Callback {
    fun invoke(nCode: Int, wParam: Long, lParam: Pointer?): Long
}

/**
 * Installs global low-level mouse/keyboard hooks while the overlay is open.
 * Events are swallowed before reaching Minecraft, so clicks, camera movement
 * and key presses cannot interact with the game behind the GUI. The overlay
 * itself polls the cursor and mouse buttons through Win32 instead, and the
 * mouse wheel delta is accumulated from the swallowed wheel events.
 */
object InputHooks {
    private const val WH_KEYBOARD_LL = 13
    private const val WH_MOUSE_LL = 14
    private const val WM_MOUSEWHEEL = 0x020A
    private const val WM_LBUTTONDOWN = 0x0201
    private const val WM_LBUTTONUP = 0x0202
    private const val WM_RBUTTONDOWN = 0x0204
    private const val WM_RBUTTONUP = 0x0205
    private const val WM_KEYDOWN = 0x0100
    private const val WM_KEYUP = 0x0101
    private const val WM_SYSKEYDOWN = 0x0104
    private const val WM_SYSKEYUP = 0x0105
    private const val VK_LBUTTON = 0x01
    private const val VK_RBUTTON = 0x02

    private val user32: HookUser32 = Native.load("user32", HookUser32::class.java)
    private val kernel32: HookKernel32 = Native.load("kernel32", HookKernel32::class.java)
    private val moduleHandle: Pointer? by lazy {
        runCatching { kernel32.GetModuleHandleW(null) }.getOrNull()
    }

    private val wheelDelta = AtomicInteger(0)
    private val trackedLeft = AtomicBoolean(false)
    private val trackedRight = AtomicBoolean(false)
    private val point = Memory(8)
    private val clientRect = Memory(16)
    private val keyState: MutableSet<Int> = ConcurrentHashMap.newKeySet()
    private val keyPresses = ConcurrentLinkedQueue<Int>()
    @Volatile private var targetWindow: Pointer? = null
    @Volatile private var installed = false
    @Volatile private var mouseHook: Pointer? = null
    @Volatile private var keyboardHook: Pointer? = null

    private val mouseProc = object : LowLevelHookProc {
        override fun invoke(nCode: Int, wParam: Long, lParam: Pointer?): Long {
            val message = wParam.toInt() and 0xFFFF
            if (nCode >= 0) {
                when (message) {
                    WM_LBUTTONDOWN -> trackedLeft.set(true)
                    WM_LBUTTONUP -> trackedLeft.set(false)
                    WM_RBUTTONDOWN -> trackedRight.set(true)
                    WM_RBUTTONUP -> trackedRight.set(false)
                }
            }
            if (nCode >= 0 && isTargetForeground()) {
                if (message == WM_MOUSEWHEEL) {
                    val mouseData = lParam?.getInt(8) ?: 0
                    wheelDelta.addAndGet(mouseData shr 16)
                }
                return 1L
            }
            return callNext(mouseHook, nCode, wParam, lParam)
        }
    }

    private val keyboardProc = object : LowLevelHookProc {
        override fun invoke(nCode: Int, wParam: Long, lParam: Pointer?): Long {
            if (nCode >= 0 && isTargetForeground()) {
                val message = wParam.toInt() and 0xFFFF
                val vk = if (message == WM_KEYDOWN || message == WM_KEYUP ||
                    message == WM_SYSKEYDOWN || message == WM_SYSKEYUP
                ) (lParam?.getInt(0) ?: 0) else 0
                when (message) {
                    WM_KEYDOWN, WM_SYSKEYDOWN -> {
                        if (vk != 0 && keyState.add(vk)) keyPresses.add(vk)
                    }
                    WM_KEYUP, WM_SYSKEYUP -> {
                        if (vk != 0) keyState.remove(vk)
                    }
                }
                return 1L
            }
            return callNext(keyboardHook, nCode, wParam, lParam)
        }
    }

    val isInstalled: Boolean get() = installed

    fun install(windowHandle: Long) {
        val handle = if (windowHandle != 0L) Pointer(windowHandle) else user32.GetForegroundWindow()
        targetWindow = handle
        if (installed) return
        wheelDelta.set(0)
        trackedLeft.set((user32.GetAsyncKeyState(VK_LBUTTON).toInt() and 0x8000) != 0)
        trackedRight.set((user32.GetAsyncKeyState(VK_RBUTTON).toInt() and 0x8000) != 0)
        keyPresses.clear()
        keyState.clear()
        // Seed keys that are already held (for example the key that opened the
        // overlay) so their key-repeat does not register as a new key press.
        for (vk in 1..254) {
            runCatching {
                if ((user32.GetAsyncKeyState(vk).toInt() and 0x8000) != 0) keyState.add(vk)
            }
        }
        val module = moduleHandle
        mouseHook = user32.SetWindowsHookExW(WH_MOUSE_LL, mouseProc, module, 0)
        keyboardHook = user32.SetWindowsHookExW(WH_KEYBOARD_LL, keyboardProc, module, 0)
        installed = mouseHook != null || keyboardHook != null
    }

    fun uninstall() {
        if (!installed && mouseHook == null && keyboardHook == null) return
        runCatching { mouseHook?.let { user32.UnhookWindowsHookEx(it) } }
        runCatching { keyboardHook?.let { user32.UnhookWindowsHookEx(it) } }
        mouseHook = null
        keyboardHook = null
        installed = false
        wheelDelta.set(0)
        trackedLeft.set(false)
        trackedRight.set(false)
        keyState.clear()
        keyPresses.clear()
    }

    /** Mouse wheel delta accumulated since the last call (120 = one notch). */
    fun drainWheel(): Int = wheelDelta.getAndSet(0)

    /** Virtual-key codes of newly pressed keys since the last call. */
    fun drainKeyDowns(): List<Int> {
        if (keyPresses.isEmpty()) return emptyList()
        val result = ArrayList<Int>()
        while (true) {
            val vk = keyPresses.poll() ?: break
            result.add(vk)
        }
        return result
    }

    /**
     * Cursor position in the same screen-coordinate space that GLFW uses for
     * [windowWidth] x [windowHeight] (the overlay's panel mapping). Win32
     * returns client pixels, which can differ from GLFW coordinates when the
     * window's DPI scale is not 100%, so the result is scaled to match.
     */
    fun cursorClientPos(windowWidth: Int, windowHeight: Int): Pair<Double, Double>? {
        val target = targetWindow ?: return null
        return try {
            if (!user32.GetCursorPos(point)) return null
            if (!user32.ScreenToClient(target, point)) return null
            var x = point.getInt(0).toDouble()
            var y = point.getInt(4).toDouble()
            if (windowWidth > 0 && windowHeight > 0 && user32.GetClientRect(target, clientRect)) {
                val clientW = clientRect.getInt(8) - clientRect.getInt(0)
                val clientH = clientRect.getInt(12) - clientRect.getInt(4)
                if (clientW > 0 && clientH > 0) {
                    x *= windowWidth.toDouble() / clientW.toDouble()
                    y *= windowHeight.toDouble() / clientH.toDouble()
                }
            }
            x to y
        } catch (_: Throwable) {
            null
        }
    }

    fun leftDown(): Boolean =
        (mouseHook != null && trackedLeft.get()) ||
            (user32.GetAsyncKeyState(VK_LBUTTON).toInt() and 0x8000) != 0

    fun rightDown(): Boolean =
        (mouseHook != null && trackedRight.get()) ||
            (user32.GetAsyncKeyState(VK_RBUTTON).toInt() and 0x8000) != 0

    private fun isTargetForeground(): Boolean {
        val target = targetWindow ?: return false
        val foreground = user32.GetForegroundWindow() ?: return false
        return foreground == target
    }

    private fun callNext(hook: Pointer?, nCode: Int, wParam: Long, lParam: Pointer?): Long =
        user32.CallNextHookEx(hook, nCode, wParam, lParam)
}
