package com.lifeops.desktop

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class DailyBriefingStoreTest {
    private val reversed = object : SecretCipher {
        override fun encrypt(plain: String) = plain.reversed()
        override fun decrypt(stored: String) = stored.reversed()
    }

    @Test fun choicesAreKeptAndTheKeyIsNotStoredAsTyped() {
        val dir = Files.createTempDirectory("briefing").toFile()
        val store = DesktopBriefingStore(dir, reversed)
        assertFalse(store.aiOn)
        store.aiOn = true
        store.guardianKey = "abc123"
        store.edit(store.settings, store.settings.switched("npr", false))
        val again = DesktopBriefingStore(dir, reversed)
        assertEquals(true, again.aiOn)
        assertEquals("abc123", again.guardianKey)
        assertEquals(false, again.settings.sources().first { it.id == "npr" }.on)
        assertFalse(dir.walk().filter { it.isFile }.any { "abc123" in it.readText() })
        dir.deleteRecursively()
    }
}
