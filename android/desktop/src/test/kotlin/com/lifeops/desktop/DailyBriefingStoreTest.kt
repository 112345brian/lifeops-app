package com.lifeops.desktop

import org.junit.Assert.assertTrue
import kotlin.concurrent.thread
import com.lifeops.briefing.daily.NewsSettings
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

    @Test fun aReaderNeverSeesHalfWrittenSettings() {
        val dir = Files.createTempDirectory("briefing").toFile()
        val store = DesktopBriefingStore(dir, reversed)
        val words = (0 until 3000).fold(NewsSettings()) { all, i -> all.mute("word $i") }.muted
        store.update { it.copy(muted = words) }
        val writer = thread {
            repeat(200) { i -> store.update { it.copy(minuteOfDay = i) } }
        }
        var torn = 0
        while (writer.isAlive) if (store.settings.muted.size != words.size) torn++
        writer.join()
        assertEquals(0, torn)
        dir.deleteRecursively()
    }

    @Test fun aChangeFromElsewhereIsAnnounced() {
        val dir = Files.createTempDirectory("briefing").toFile()
        val before = DesktopBriefingStore.changes.value
        DesktopBriefingStore(dir, reversed).update { it.mute("golf") }
        assertTrue(DesktopBriefingStore.changes.value > before)
        dir.deleteRecursively()
    }
}
