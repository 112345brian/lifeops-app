package com.lifeops.briefing.daily

import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private val NOW = Instant.parse("2026-12-31T12:00:00Z")

private fun item(title: String, summary: String = "") =
    NewsItem("bbc", "BBC", title, "https://e.test/${title.hashCode()}", NOW.minusSeconds(3600), summary)

class MutingTest {
    @Test fun wholeWordsIgnoringCaseInTitleOrSummary() {
        val items = listOf(item("AI rules pass"), item("Heavy rain"), item("Budget", "New ai tools"))
        assertEquals(listOf("Heavy rain"), unmuted(items, setOf("ai")).map { it.title })
    }

    @Test fun phrasesAndSymbolsAreLiteral() {
        val items = listOf(item("Learning C++ today"), item("Über strike"), item("The World Cup"), item("World news cup"))
        assertEquals(listOf("World news cup"), unmuted(items, setOf("c++", "über", "world cup")).map { it.title })
    }

    @Test fun blankIsIgnoredAndSettingsRoundTrip() {
        val settings = NewsSettings().mute("  ").mute(" Crypto ")
        assertEquals(setOf("crypto"), NewsSettings.fromJson(settings.toJson()).muted)
        assertTrue(settings.unmute("crypto").muted.isEmpty())
    }

    @Test fun mutedStoriesLeaveTheDigestButStayInHistory() {
        val settings = NewsSettings(switches = mapOf("wikipedia" to false, "ap" to false, "google" to false, "npr" to false))
            .mute("crypto")
        val reader = NewsReader { listOf(item("Crypto crashes"), item("Bridge reopens")) }
        val sunday = Instant.parse("2027-01-03T12:00:00Z")
        val recent = NewsReader { reader.read(it).map { i -> i.copy(publishedAt = sunday.minusSeconds(3600)) } }
        val made = makeBriefing(settings, Agenda(), recent, emptyList(), null, sunday, ZoneOffset.UTC)
        assertEquals(listOf("Bridge reopens"), made.briefing.news.stories.map { it.title })
        assertEquals(listOf("Bridge reopens"), made.briefing.weekly!!.stories.map { it.title })
        assertEquals(setOf("Crypto crashes", "Bridge reopens"), made.history.map { it.title }.toSet())
    }
}
