package com.lifeops.briefing.daily

import java.time.Duration
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private val NOW = Instant.parse("2026-12-31T12:00:00Z")

private fun at(source: String, name: String, hours: Long, title: String = "$name $hours") =
    NewsItem(source, name, title, "https://e.test/$source/$title", NOW.minusSeconds(hours * 3600))

private fun only(vararg ids: String) = NewsSettings(widgetSources = ids.toSet())

class HeadlinesTest {
    private val two = only("bbc", "kagi")
    private val all = setOf("bbc", "kagi")

    @Test fun sourcesTakeTurns() {
        val cache = HeadlineCache(
            listOf(at("bbc", "BBC", 1), at("bbc", "BBC", 2), at("bbc", "BBC", 3), at("kagi", "Kagi News", 20)), all, NOW,
        )
        assertEquals(listOf("BBC", "Kagi News", "BBC", "BBC"), headlines(cache, two, NOW).map { it.outlet })
    }

    @Test fun oldMutedAndUnchosenAreLeftOut() {
        val cache = HeadlineCache(
            listOf(at("bbc", "BBC", 37), at("bbc", "BBC", 1, "Crypto falls"), at("npr", "NPR", 1), at("kagi", "Kagi News", 2)),
            all, NOW,
        )
        assertEquals(listOf("Kagi News 2"), headlines(cache, two.mute("crypto"), NOW).map { it.title })
    }

    @Test fun widgetSourcesOverrideTheBriefing() {
        assertEquals(listOf("kagi"), only("kagi").widgetFeeds().map { it.id })
        assertEquals(NewsSettings().sources().filter { it.on }, NewsSettings().widgetFeeds())
        val saved = NewsSettings.fromJson(only("kagi").toJson())
        assertEquals(setOf("kagi"), saved.widgetSources)
        assertEquals(null, NewsSettings.fromJson(NewsSettings().toJson()).widgetSources)
        assertEquals(emptySet<String>(), NewsSettings.fromJson(only().toJson()).widgetSources)
    }

    @Test fun dueAfterTwoHoursOrNewSources() {
        val cache = HeadlineCache(emptyList(), all, NOW)
        assertTrue(!cache.due(two, NOW + Duration.ofMinutes(119)))
        assertTrue(cache.due(two, NOW + Duration.ofHours(2)))
        assertTrue(cache.due(only("bbc"), NOW + Duration.ofMinutes(1)))
        assertTrue(HeadlineCache().due(two, NOW))
    }

    @Test fun aDownSourceKeepsItsHeadlines() {
        val old = HeadlineCache(listOf(at("bbc", "BBC", 5), at("kagi", "Kagi News", 5)), all, NOW.minusSeconds(9000))
        val next = old.refreshed(two, { if (it.id == "kagi") throw java.io.IOException() else listOf(at("bbc", "BBC", 1)) }, NOW)
        assertEquals(setOf("BBC 1", "Kagi News 5"), next.items.map { it.title }.toSet())
        assertEquals(NOW, next.fetchedAt)
    }

    @Test fun everythingDownChangesNothing() {
        val old = HeadlineCache(listOf(at("bbc", "BBC", 5)), all, NOW.minusSeconds(9000))
        assertEquals(old, old.refreshed(two, { throw java.io.IOException() }, NOW))
    }

    @Test fun eachSourceKeepsThirtyAtMost() {
        val next = HeadlineCache().refreshed(only("bbc"), { (0L..40).map { n -> at("bbc", "BBC", 1, "t$n") } }, NOW)
        assertEquals(30, next.items.size)
    }

    @Test fun cacheRoundTripsAndABrokenOneIsEmpty() {
        val cache = HeadlineCache(listOf(at("bbc", "BBC", 1)), all, NOW)
        assertEquals(cache, HeadlineCache.fromJson(cache.toJson()))
        assertEquals(HeadlineCache(), HeadlineCache.fromJson("{"))
        assertEquals(HeadlineCache(), HeadlineCache.fromJson(null))
    }

    @Test fun aFetchTimeInTheFutureIsDue() {
        assertTrue(HeadlineCache(emptyList(), all, NOW.plus(Duration.ofDays(1))).due(two, NOW))
    }

    @Test fun aFeedNamedLikeAFailedSourceKeepsNothingOld() {
        val mine = NewsSettings().withFeed("https://own.test/rss", "AP")!!
        val own = mine.added.single().id
        val settings = mine.copy(widgetSources = setOf("ap", own))
        val cache = HeadlineCache(listOf(at(own, "AP", 3, "old own")), setOf("ap", own), NOW.minusSeconds(8000))
        val next = cache.refreshed(settings, { source ->
            if (source.id == "ap") error("down") else listOf(at(own, "AP", 1, "new own"))
        }, NOW)
        assertEquals(listOf("new own"), next.items.map { it.title })
    }
}
