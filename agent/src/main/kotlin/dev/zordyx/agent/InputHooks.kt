package dev.zordyx.agent

import com.sun.jna.Callback
import com.sun.jna.CallbackReference
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import java.util.concurrent.atomic.AtomicInteger

/** Win32 calls used to block game input while the overlay is open. */
interface HookUser32 : Library {
    fun GetForegroundWindow(): Pointer?
    fun GetCursorPos(lpPoint: Pointer): Boolean
    fun ScreenToClient(hWnd: Pointer, lpPoint: Pointer): Boolean
    fun GetClientRect(hWnd: Pointer, lpRect: Pointer): Boolean
    fun GetAsyncKeyState(vKey: Int): Short
    fun GetWindowLongPtrW(hWnd: Pointer, nIndex: Int): Pointer?
    fun SetWindowLongPtrW(hWnd: Pointer, nIndex: Int, dwNewLong: Pointer): Pointer?
    fun CallWindowProcW(lpPrevWndFunc: Pointer, hWnd: Pointer, Msg: Int, wParam: Long, lParam: Long): Long
}

/** Subclassed window procedure: (HWND, UINT, WPARAM, LPARAM) -> LRESULT. */
interface WndProcCallback : Callback {
    fun invoke(hWnd: Pointer?, msg: Int, wParam: Long, lParam: Long): Long
}

/**
 * Blocks mouse and keyboard messages from reaching the game window while the
 * overlay is open, by subclassing the window procedure (GWLP_WNDPROC).
 *
 * Unlike a low-level mouse hook, swallowing messages here happens after the
 * system has already moved the cursor, so the physical mouse still moves
 * freely for the overlay while Minecraft behind it sees no clicks, wheel,
 * movement or key presses. The overlay reads the cursor and buttons directly
 * with Win32 polling; wheel events are accumulated from the blocked messages.
 */
object InputHooks {
    private const val GWLP_WNDPROC = -4

    // Window messages blocked while the overlay is open.
    private const val WM_INPUT = 0x00FF
    private const val WM_KEYDOWN = 0x0100
    private const val WM_KEYUP = 0x0101
    private const val WM_CHAR = 0x0102
    private const val WM_SYSKEYDOWN = 0x0104
    private const val WM_SYSKEYUP = 0x0105
    private const val WM_SYSCHAR = 0x0106
    private const val WM_MOUSEMOVE = 0x0200
    private const val WM_LBUTTONDOWN = 0x0201
    private const val WM_LBUTTONUP = 0x0202
    private const val WM_LBUTTONDBLCLK = 0x0203
    private const val WM_RBUTTONDOWN = 0x0204
    private const val WM_RBUTTONUP = 0x0205
    private const val WM_RBUTTONDBLCLK = 0x0206
    private const val WM_MBUTTONDOWN = 0x0207
    private const val WM_MBUTTONUP = 0x0208
    private const val WM_MBUTTONDBLCLK = 0x0209
    private const val WM_MOUSEWHEEL = 0x020A
    private const val WM_XBUTTONDOWN = 0x020B
    private const val WM_XBUTTONUP = 0x020C
    private const val WM_XBUTTONDBLCLK = 0x020D
    private const val WM_MOUSEHWHEEL = 0x020E
    private const val VK_LBUTTON = 0x01
    private const val VK_RBUTTON = 0x02

    private val user32: HookUser32 = Native.load("user32", HookUser32::class.java)

    private val wheelDelta = AtomicInteger(0)
    private val point = Memory(8)
    private val clientRect = Memory(16)
    @Volatile private var targetWindow: Pointer? = null
    @Volatile private var previousProc: Pointer? = null
    @Volatile private var windowHooked = false

    private val wndProc = object : WndProcCallback {
        override fun invoke(hWnd: Pointer?, msg: Int, wParam: Long, lParam: Long): Long {
            val previous = previousProc ?: return 0L
            when (msg) {
                WM_MOUSEWHEEL -> {
                    val delta = ((wParam shr 16) and 0xFFFF).toInt().toShort().toInt()
                    wheelDelta.addAndGet(delta)
                    return 0L
                }
                // Swallow presses, character input and raw input. Button/key
                // *release* messages are deliberately allowed through so the
                // game never keeps a key or mouse button stuck down if it was
                // held while the overlay opened.
                WM_MOUSEMOVE, WM_LBUTTONDOWN, WM_LBUTTONDBLCLK,
                WM_RBUTTONDOWN, WM_RBUTTONDBLCLK,
                WM_MBUTTONDOWN, WM_MBUTTONDBLCLK,
                WM_XBUTTONDOWN, WM_XBUTTONDBLCLK, WM_MOUSEHWHEEL,
                WM_INPUT, WM_KEYDOWN, WM_CHAR, WM_SYSKEYDOWN, WM_SYSCHAR -> return 0L
            }
            return runCatching {
                user32.CallWindowProcW(previous, hWnd ?: Pointer.NULL, msg, wParam, lParam)
            }.getOrDefault(0L)
        }
    }

    private val wndProcPointer: Pointer by lazy { CallbackReference.getFunctionPointer(wndProc) }

    val isInstalled: Boolean get() = windowHooked

    /**
     * Subclass the game window and start blocking its mouse/keyboard messages.
     * Must be called on the thread that owns the window (Minecraft's render
     * thread, where the frame callback runs).
     */
    fun install(windowHandle: Long) {
        val handle = if (windowHandle != 0L) Pointer(windowHandle) else (user32.GetForegroundWindow() ?: return)
        targetWindow = handle
        if (windowHooked) return
        val previous = runCatching { user32.GetWindowLongPtrW(handle, GWLP_WNDPROC) }.getOrNull()
        if (previous == null) {
            ZordyxAgent.log("Input blocking unavailable: could not read the game window procedure")
            return
        }
        val result = runCatching { user32.SetWindowLongPtrW(handle, GWLP_WNDPROC, wndProcPointer) }.getOrNull()
        if (result == null) {
            ZordyxAgent.log("Input blocking unavailable: could not subclass the game window")
            return
        }
        previousProc = result
        windowHooked = true
        wheelDelta.set(0)
    }

    /** Restore the game's original window procedure and reset captured input. */
    fun uninstall() {
        if (!windowHooked) return
        val target = targetWindow
        val previous = previousProc
        if (target != null && previous != null) {
            runCatching { user32.SetWindowLongPtrW(target, GWLP_WNDPROC, previous) }
        }
        previousProc = null
        windowHooked = false
        wheelDelta.set(0)
    }

    /** Mouse wheel delta accumulated since the last call (120 = one notch). */
    fun drainWheel(): Int = wheelDelta.getAndSet(0)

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
        (user32.GetAsyncKeyState(VK_LBUTTON).toInt() and 0x8000) != 0

    fun rightDown(): Boolean =
        (user32.GetAsyncKeyState(VK_RBUTTON).toInt() and 0x8000) != 0
}
