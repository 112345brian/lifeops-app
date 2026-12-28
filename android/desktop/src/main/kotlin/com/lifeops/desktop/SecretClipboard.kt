package com.lifeops.desktop

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.win32.StdCallLibrary

/*
 * Copying a secret. Windows keeps what is copied in its clipboard history and can
 * send it to the user's other devices; these extra formats ask it not to. Java's
 * own clipboard cannot set them.
 */

private const val CF_UNICODETEXT = 13
/** Format name to the DWORD stored under it. */
private val PRIVATE_MARKS = listOf(
    "ExcludeClipboardContentFromMonitorProcessing" to 0,
    "CanIncludeInClipboardHistory" to 0,
    "CanUploadToCloudClipboard" to 0,
)

internal interface SystemClipboard {
    /** False when another program is holding the clipboard. */
    fun open(): Boolean
    /** The number Windows knows a format by; 0 when it will not say. */
    fun format(name: String): Int
    fun empty()
    fun put(format: Int, bytes: ByteArray): Boolean
    fun close()
}

/**
 * False when nothing was copied. The marks go on before the text, so there is
 * never an unmarked copy: without them the text is not put there at all.
 */
internal fun copySecret(
    text: String,
    clipboard: SystemClipboard = WindowsClipboard(),
    wait: (Long) -> Unit = Thread::sleep,
): Boolean {
    var tries = 1
    while (!clipboard.open()) {
        if (tries++ == 10) return false
        wait(20)
    }
    try {
        clipboard.empty()
        for ((name, value) in PRIVATE_MARKS) {
            val format = clipboard.format(name)
            if (format == 0 || !clipboard.put(format, byteArrayOf(value.toByte(), 0, 0, 0))) return false
        }
        return clipboard.put(CF_UNICODETEXT, (text + "\u0000").toByteArray(Charsets.UTF_16LE))
    } finally {
        clipboard.close()
    }
}

@Suppress("FunctionName")
internal interface User32Clipboard : StdCallLibrary {
    fun OpenClipboard(owner: Pointer?): Boolean
    fun EmptyClipboard(): Boolean
    fun SetClipboardData(format: Int, memory: Pointer): Pointer?
    fun CloseClipboard(): Boolean
    fun RegisterClipboardFormatW(name: WString): Int
    fun CreateWindowExW(
        exStyle: Int, className: WString, title: WString?, style: Int, x: Int, y: Int, width: Int, height: Int,
        parent: Pointer?, menu: Pointer?, instance: Pointer?, param: Pointer?,
    ): Pointer?
    fun DestroyWindow(window: Pointer): Boolean
}

@Suppress("FunctionName")
internal interface Kernel32Memory : StdCallLibrary {
    fun GlobalAlloc(flags: Int, bytes: com.sun.jna.platform.win32.BaseTSD.SIZE_T): Pointer?
    fun GlobalLock(memory: Pointer): Pointer?
    fun GlobalUnlock(memory: Pointer): Boolean
    fun GlobalFree(memory: Pointer): Pointer?
}

internal class WindowsClipboard : SystemClipboard {
    private val user = Native.load("user32", User32Clipboard::class.java)
    private val kernel = Native.load("kernel32", Kernel32Memory::class.java)
    /** A hidden window to own the clipboard: without an owner Windows may refuse the data. */
    private var window: Pointer? = null

    override fun open(): Boolean {
        val owner = window ?: user.CreateWindowExW(
            0, WString("STATIC"), null, 0, 0, 0, 0, 0, Pointer.createConstant(-3L) /* message only */, null, null, null,
        ).also { window = it }
        return user.OpenClipboard(owner)
    }

    override fun format(name: String): Int = user.RegisterClipboardFormatW(WString(name))

    override fun empty() {
        user.EmptyClipboard()
    }

    override fun put(format: Int, bytes: ByteArray): Boolean {
        val memory = kernel.GlobalAlloc(0x0002 /* movable */, com.sun.jna.platform.win32.BaseTSD.SIZE_T(bytes.size.toLong()))
            ?: return false
        val at = kernel.GlobalLock(memory)
        if (at != null) {
            at.write(0, bytes, 0, bytes.size)
            kernel.GlobalUnlock(memory)
            // Once taken, the memory is the system's to free.
            if (user.SetClipboardData(format, memory) != null) return true
        }
        kernel.GlobalFree(memory)
        return false
    }

    override fun close() {
        user.CloseClipboard()
        window?.let(user::DestroyWindow)
        window = null
    }
}
