package dev.zordyx.agent

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference

/** Win32 user32 calls needed for key polling and focus detection. */
interface User32 : Library {
    fun GetAsyncKeyState(vKey: Int): Short
    fun GetForegroundWindow(): Pointer?
    fun GetWindowThreadProcessId(hWnd: Pointer, lpdwProcessId: IntByReference): Int
}

/** Supported keybind names mapped to Windows virtual-key codes. */
val KEY_CODES: LinkedHashMap<String, Int> = linkedMapOf(
    "Right Alt" to 0xA5,
    "Left Alt" to 0xA4,
    "Right Ctrl" to 0xA3,
    "Left Ctrl" to 0xA2,
    "Right Shift" to 0xA1,
    "Left Shift" to 0xA0,
    "Insert" to 0x2D,
    "Delete" to 0x2E,
    "Home" to 0x24,
    "End" to 0x23,
    "Page Up" to 0x21,
    "Page Down" to 0x22,
    "Tab" to 0x09,
    "Space" to 0x20,
    "Caps Lock" to 0x14,
    "0" to 0x30,
    "1" to 0x31,
    "2" to 0x32,
    "3" to 0x33,
    "4" to 0x34,
    "5" to 0x35,
    "6" to 0x36,
    "7" to 0x37,
    "8" to 0x38,
    "9" to 0x39,
    "A" to 0x41,
    "B" to 0x42,
    "C" to 0x43,
    "D" to 0x44,
    "E" to 0x45,
    "F" to 0x46,
    "G" to 0x47,
    "H" to 0x48,
    "I" to 0x49,
    "J" to 0x4A,
    "K" to 0x4B,
    "L" to 0x4C,
    "M" to 0x4D,
    "N" to 0x4E,
    "O" to 0x4F,
    "P" to 0x50,
    "Q" to 0x51,
    "R" to 0x52,
    "S" to 0x53,
    "T" to 0x54,
    "U" to 0x55,
    "V" to 0x56,
    "W" to 0x57,
    "X" to 0x58,
    "Y" to 0x59,
    "Z" to 0x5A,
    "F1" to 0x70,
    "F2" to 0x71,
    "F3" to 0x72,
    "F4" to 0x73,
    "F5" to 0x74,
    "F6" to 0x75,
    "F7" to 0x76,
    "F8" to 0x77,
    "F9" to 0x78,
    "F10" to 0x79,
    "F11" to 0x7A,
    "F12" to 0x7B,
    "Escape" to 0x1B
)

object Keyboard {
    private val user32: User32 = Native.load("user32", User32::class.java)

    fun isDown(virtualKey: Int): Boolean =
        (user32.GetAsyncKeyState(virtualKey).toInt() and 0x8000) != 0

    fun foregroundProcessId(): Int {
        val hwnd = user32.GetForegroundWindow() ?: return -1
        val pid = IntByReference(0)
        user32.GetWindowThreadProcessId(hwnd, pid)
        return pid.value
    }

    fun codeFor(name: String): Int = KEY_CODES[name] ?: KEY_CODES.getValue("Right Alt")
}
