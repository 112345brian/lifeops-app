package com.lifeops.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeClipboard(var busy: Int = 0, val refused: String? = null) : SystemClipboard {
    val names = listOf("ExcludeClipboardContentFromMonitorProcessing", "CanIncludeInClipboardHistory", "CanUploadToCloudClipboard")
    val held = linkedMapOf<Int, ByteArray>()
    var open = false
    override fun open(): Boolean = if (busy-- > 0) false else true.also { open = true }
    override fun format(name: String) = if (name == refused) 0 else 1000 + names.indexOf(name)
    override fun empty() = held.clear()
    override fun put(format: Int, bytes: ByteArray) = true.also { held[format] = bytes }
    override fun close() {
        open = false
    }
}

/** The fake stands in for Windows, so no test touches the real clipboard. */
class SecretClipboardTest {
    @Test
    fun `a secret is marked as private before it is copied`() {
        val clipboard = FakeClipboard()
        assertTrue(copySecret("abc", clipboard) {})
        assertEquals(listOf(1000, 1001, 1002, 13), clipboard.held.keys.toList())
        assertEquals("abc\u0000", clipboard.held.getValue(13).toString(Charsets.UTF_16LE))
        listOf(1000, 1001, 1002).forEach { assertEquals(listOf<Byte>(0, 0, 0, 0), clipboard.held.getValue(it).toList()) }
        assertFalse(clipboard.open)
    }

    @Test
    fun `a busy clipboard is tried again, and then given up on`() {
        assertTrue(copySecret("abc", FakeClipboard(busy = 3)) {})
        val stuck = FakeClipboard(busy = 100)
        assertFalse(copySecret("abc", stuck) {})
        assertTrue(stuck.held.isEmpty())
    }

    @Test
    fun `without the marks the secret is not copied`() {
        val clipboard = FakeClipboard(refused = "CanUploadToCloudClipboard")
        assertFalse(copySecret("abc", clipboard) {})
        assertFalse(13 in clipboard.held)
        assertFalse(clipboard.open)
    }

    @Test
    fun `Windows knows the formats`() {
        val clipboard = WindowsClipboard()
        FakeClipboard().names.forEach { assertNotEquals(0, clipboard.format(it)) }
    }
}
