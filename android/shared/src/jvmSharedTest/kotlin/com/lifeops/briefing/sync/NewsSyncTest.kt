package com.lifeops.briefing.sync

import com.lifeops.briefing.daily.NewsSettings
import com.lifeops.briefing.daily.syncNews
import com.lifeops.briefing.daily.edited
import java.time.DayOfWeek
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val FEED = "https://example.test/feed.xml"

class NewsSyncTest {
    private val log = mutableListOf<TaskOp>()

    private inner class Device(val name: String, var settings: NewsSettings = NewsSettings()) {
        fun change(at: Long, edit: (NewsSettings) -> NewsSettings) {
            settings = settings.edited(settings, edit(settings), at)
        }

        fun sync(): Int {
            val synced = syncNews(settings, log, name)
            settings = synced.settings
            log += synced.ops
            return synced.ops.size
        }
    }

    private val phone = Device("phone")
    private val desk = Device("desk")

    private fun converge() {
        phone.sync(); desk.sync(); phone.sync()
    }

    private fun Device.feeds() = settings.added.map { it.url }

    @Test fun firstSyncCombinesFeedsAndMutedWords() {
        // Chosen before this existed, so neither carries a time.
        phone.settings = NewsSettings().mute("crypto").withFeed(FEED, "Mine")!!
        desk.settings = NewsSettings().mute("golf")
        converge()
        listOf(phone, desk).forEach {
            assertEquals(setOf("crypto", "golf"), it.settings.muted)
            assertEquals(listOf(FEED), it.feeds())
            assertEquals("Mine", it.settings.added.single().name)
        }
    }

    @Test fun aLeftoverSwitchAtItsDefaultDoesNotUndoAChoice() {
        // Switched on and off again before times were kept, on the device that wins ties.
        phone.settings = NewsSettings().switched("kagi", true).switched("kagi", false)
        desk.settings = NewsSettings().switched("kagi", true)
        converge()
        listOf(phone, desk).forEach { assertTrue(it.settings.sources().first { s -> s.id == "kagi" }.on) }
    }

    @Test fun laterChangeWins() {
        phone.change(20) { it.switched("bbc", false).copy(weeklyDay = DayOfWeek.MONDAY, widgetSources = emptySet()) }
        desk.change(10) { it.switched("bbc", true).copy(weeklyDay = DayOfWeek.FRIDAY, widgetSources = setOf("kagi")) }
        desk.sync(); phone.sync(); desk.sync()
        listOf(phone, desk).forEach {
            assertEquals(false, it.settings.switches["bbc"])
            assertEquals(DayOfWeek.MONDAY, it.settings.weeklyDay)
            assertEquals(emptySet<String>(), it.settings.widgetSources)
        }
    }

    @Test fun untouchedDefaultNeverOverrides() {
        desk.change(5) { it.switched("kagi", true) }
        converge()
        assertTrue(phone.settings.sources().first { it.id == "kagi" }.on)
        assertTrue(desk.settings.sources().first { it.id == "kagi" }.on)
    }

    @Test fun removedFeedAndWordStayRemoved() {
        phone.change(1_000) { it.withFeed(FEED, "Mine")!!.mute("golf") }
        converge()
        phone.change(2_000) { it.removed("added:$FEED").unmute("golf") }
        phone.sync(); desk.sync()
        assertTrue(desk.feeds().isEmpty() && desk.settings.muted.isEmpty())
        phone.sync()
        assertTrue(phone.feeds().isEmpty() && phone.settings.muted.isEmpty())
    }

    @Test fun goingBackToTheDefaultTravels() {
        phone.change(10) { it.copy(widgetSources = setOf("kagi")) }
        converge()
        desk.change(20) { it.copy(widgetSources = null) }
        desk.sync(); phone.sync()
        assertEquals(null, phone.settings.widgetSources)
    }

    @Test fun aSettledPairSendsNothing() {
        phone.change(10) { it.mute("golf") }
        converge()
        assertEquals(0, phone.sync() + desk.sync())
    }

    @Test fun switchOffSendsAndTakesNothing() {
        desk.change(10) { it.mute("golf") }
        desk.sync()
        phone.change(11) { it.mute("crypto").copy(syncOn = false) }
        assertEquals(0, phone.sync())
        assertEquals(setOf("crypto"), phone.settings.muted)
        assertEquals(false, NewsSettings.fromJson(phone.settings.toJson()).syncOn)
    }

    @Test fun anEditFromAStaleScreenDoesNotUndoWhatArrived() {
        val shown = phone.settings
        desk.change(10) { it.mute("golf") }
        desk.sync(); phone.sync()
        phone.settings = phone.settings.edited(shown, shown.mute("crypto"), 20)
        assertEquals(setOf("golf", "crypto"), phone.settings.muted)
    }

    @Test fun aClockBehindStillWinsOverWhatItSaw() {
        desk.change(1_000) { it.mute("golf") }
        desk.sync(); phone.sync()
        phone.change(5) { it.unmute("golf") }
        phone.sync(); desk.sync()
        assertTrue(desk.settings.muted.isEmpty())
    }

    @Test fun opsSurviveParseAndMakeNoTask() {
        phone.change(10) { it.mute("golf").withFeed(FEED, "Mine")!! }
        phone.sync()
        val read = parseOps(log.joinToString("\n") { it.toLine() })
        assertEquals(newsValues(log), newsValues(read))
        assertEquals("1", newsValues(read).getValue("mute:golf").value)
        assertTrue(materialize(read).isEmpty())
        assertEquals(newsValues(log), newsValues(TaskSyncState("d", read.toSet()).log))
    }

    @Test fun feedAddressesNeverLeaveUnencrypted() {
        phone.change(10) {
            it.mute("golf").withFeed(FEED, "Mine")!!.switched("added:$FEED", false)
                .copy(widgetSources = setOf("added:$FEED"))
        }
        phone.sync()
        val sent = withoutPrivateOps(log).joinToString("\n") { it.toLine() }
        assertTrue("golf" in sent)
        assertTrue("example.test" !in sent)
    }

    /** A screen saves only through [edited], so a setting it does not copy is silently lost. */
    @Test fun everySettingAScreenChangesIsKept() {
        val base = NewsSettings()
        val changes = mapOf<String, Pair<NewsSettings, (NewsSettings) -> Any?>>(
            "switches" to (base.switched("npr", false) to { it.switches }),
            "added" to (base.withFeed("https://own.test/rss", "Mine")!! to { it.added }),
            "deliver" to (base.copy(deliver = true) to { it.deliver }),
            "minuteOfDay" to (base.copy(minuteOfDay = 60) to { it.minuteOfDay }),
            "weeklyDay" to (base.copy(weeklyDay = java.time.DayOfWeek.MONDAY) to { it.weeklyDay }),
            "muted" to (base.mute("golf") to { it.muted }),
            "widgetSources" to (base.copy(widgetSources = setOf("kagi")) to { it.widgetSources }),
            "syncOn" to (base.copy(syncOn = false) to { it.syncOn }),
        )
        val fields = NewsSettings::class.java.declaredFields
            .filterNot { java.lang.reflect.Modifier.isStatic(it.modifiers) }.map { it.name }.toSet()
        assertEquals("add the new setting here and to edited()", fields - "stamps", changes.keys)
        changes.forEach { (name, change) ->
            val (after, read) = change
            assertEquals(name, read(after), read(base.edited(base, after, 100)))
        }
    }
}
