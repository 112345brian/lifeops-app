package com.lifeops.briefing.daily

import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private val NOW = Instant.parse("2026-12-31T12:00:00Z")

private fun source(id: String, kind: SourceKind = SourceKind.FEED, name: String = "Gazette") =
    NewsSource(id, name, kind, "https://example.test/$id")

class FeedTest {
    @Test fun rssItemsKeepTitleLinkDateAndPlainSummary() {
        val items = parseFeed(
            """<?xml version="1.0"?><rss version="2.0"><channel><title>x</title>
            <item><title>Harbour &amp; bridge reopen</title><link>https://example.test/a</link>
            <pubDate>Thu, 31 Dec 2026 09:30:00 GMT</pubDate>
            <description><![CDATA[<p>The <b>bridge</b> opened &quot;early&quot;.</p>]]></description></item>
            <item><title>No date</title><link>https://example.test/b</link></item>
            </channel></rss>""",
            source("g"),
        )
        assertEquals("Harbour & bridge reopen", items[0].title)
        assertEquals("https://example.test/a", items[0].url)
        assertEquals(Instant.parse("2026-12-31T09:30:00Z"), items[0].publishedAt)
        assertEquals("The bridge opened \"early\".", items[0].summary)
        assertEquals("Gazette", items[0].outlet)
        assertNull(items[1].publishedAt)
    }

    @Test fun atomEntriesUseTheAlternateLink() {
        val items = parseFeed(
            """<feed xmlns="http://www.w3.org/2005/Atom"><entry><title type="html">Moon &lt;i&gt;lander&lt;/i&gt;</title>
            <link rel="self" href="https://example.test/self"/><link rel="alternate" href="https://example.test/moon"/>
            <updated>2026-12-30T23:00:00+01:00</updated></entry></feed>""",
            source("a"),
        )
        assertEquals("Moon lander", items.single().title)
        assertEquals("https://example.test/moon", items.single().url)
        assertEquals(Instant.parse("2026-12-30T22:00:00Z"), items.single().publishedAt)
    }

    @Test fun oddDatesAreRead() {
        assertEquals(Instant.parse("2026-12-31T14:00:00Z"), feedDate("Thu, 31 Dec 2026 09:00:00 EST"))
        assertEquals(Instant.parse("2026-12-31T08:00:00Z"), feedDate("31 Dec 2026 09:00 +0100"))
        // A wrong weekday name must not lose the date.
        assertEquals(Instant.parse("2026-12-31T09:00:00Z"), feedDate("Mon, 31 Dec 2026 09:00:00 GMT"))
        assertNull(feedDate("yesterday"))
        assertNull(feedDate(""))
    }

    @Test fun aDoctypeIsRefusedSoNoEntityIsEverResolved() {
        val evil = """<?xml version="1.0"?><!-- hi --><!DOCTYPE rss [<!ENTITY x SYSTEM "file:///etc/passwd">]>
            <rss><channel><item><title>&x;</title><link>https://example.test/a</link></item></channel></rss>"""
        assertThrows(FeedError::class.java) { parseFeed(evil, source("g")) }
    }

    @Test fun aDoctypeInsideAnArticleIsOnlyText() {
        val items = parseFeed(
            """<rss><channel><item><title>T</title><link>https://example.test/a</link>
            <description><![CDATA[<!DOCTYPE html><p>body</p>]]></description></item></channel></rss>""",
            source("g"),
        )
        assertEquals("body", items.single().summary)
    }

    @Test fun junkAndWebPagesAreErrors() {
        assertThrows(FeedError::class.java) { parseFeed("", source("g")) }
        assertThrows(FeedError::class.java) { parseFeed("<html><body>Sign in</body></html>", source("g")) }
        assertThrows(FeedError::class.java) { parseFeed("<rss><channel>", source("g")) }
    }

    @Test fun onlyWebLinksSurvive() {
        val items = parseFeed(
            """<rss><channel><item><title>Bad</title><link>javascript:alert(1)</link></item>
            <item><title></title><link>https://example.test/x</link></item></channel></rss>""",
            source("g"),
        )
        assertTrue(items.isEmpty())
    }

    @Test fun googleNewsNamesTheOutletAndDropsItFromTheHeadline() {
        val items = parseFeed(
            """<rss><channel><item><title>Rail strike ends - AP News</title><link>https://news.google.com/rss/articles/abc</link>
            <pubDate>Thu, 31 Dec 2026 09:30:00 GMT</pubDate><description>&lt;ol&gt;junk&lt;/ol&gt;</description>
            <source url="https://apnews.com">AP News</source></item></channel></rss>""",
            source("ap", SourceKind.GOOGLE_NEWS, "AP"),
        )
        assertEquals("Rail strike ends", items.single().title)
        assertEquals("AP", items.single().outlet)
        assertEquals("", items.single().summary)
    }

    @Test fun guardianAnswersAreRead() {
        val items = parseGuardian(
            """{"response":{"status":"ok","results":[{"webTitle":"Floods recede","webUrl":"https://www.theguardian.com/x",
            "webPublicationDate":"2026-12-31T07:00:00Z","fields":{"trailText":"<b>Water</b> falls"}}]}}""",
            source("guardian", SourceKind.GUARDIAN, "Guardian"),
        )
        assertEquals("Floods recede", items.single().title)
        assertEquals("Water falls", items.single().summary)
    }

    @Test fun wikipediaEventsCarryTheirDayAndCitedLink() {
        val wikitext = """{{Current events
|year=2026|month=12|day=30
|content=
;Armed conflicts and attacks
*[[Example war]]
**Forces in [[Northland|the north]] agree to a [[ceasefire]]. [https://example.test/truce (Reuters)]
**A line with no citation.
'''Science'''
*A [[probe]] reaches orbit.<ref>x</ref> [https://example.test/probe (AP)] [https://example.test/two (BBC)]
}}"""
        val json = org.json.JSONObject().put("parse", org.json.JSONObject().put("wikitext", wikitext)).toString()
        val items = parseWikipediaDay(json, LocalDate.of(2026, 12, 30), source("wikipedia", SourceKind.WIKIPEDIA, "Wikipedia"), NOW)
        assertEquals(listOf("Forces in the north agree to a ceasefire.", "A probe reaches orbit."), items.map { it.title })
        assertEquals("https://example.test/truce", items[0].url)
        assertEquals(Instant.parse("2026-12-31T00:00:00Z"), items[0].publishedAt)
        // Today's page is not in the future.
        assertEquals(NOW, parseWikipediaDay(json, LocalDate.of(2026, 12, 31), source("w", SourceKind.WIKIPEDIA), NOW)[0].publishedAt)
    }

    @Test fun theCharsetIsTakenFromTheDocument() {
        val bytes = """<?xml version="1.0" encoding="ISO-8859-1"?><rss>é</rss>""".toByteArray(Charsets.ISO_8859_1)
        assertTrue(decodeFeed(bytes, null).contains("é"))
        assertEquals("é", decodeFeed("é".toByteArray(), "text/xml; charset=UTF-8"))
        assertEquals("é", decodeFeed("é".toByteArray(), "text/xml; charset=no-such-thing"))
    }

    @Test fun addedFeedsMustBeWebAddressesAndAreSentOverHttps() {
        val settings = NewsSettings().withFeed("  http://blog.example.test/rss ", "My blog")!!
        assertEquals("https://blog.example.test/rss", settings.added.single().url)
        assertNull(NewsSettings().withFeed("file:///etc/passwd", ""))
        assertNull(NewsSettings().withFeed("https://user:pw@example.test/", ""))
        assertNull(NewsSettings().withFeed("", "x"))
        assertNull(settings.withFeed("https://blog.example.test/rss", "again"))
        assertEquals("blog.example.test", NewsSettings().withFeed("blog.example.test/feed", "")!!.added.single().name)
    }

    @Test fun switchesAndAddedFeedsSurviveSaving() {
        val added = NewsSettings(deliver = true, minuteOfDay = 390).withFeed("https://blog.example.test/rss", "Blog")!!
        val settings = added.switched("npr", false).switched("guardian", true)
        val back = NewsSettings.fromJson(settings.toJson())
        assertEquals(settings, back)
        assertEquals(listOf("wikipedia", "ap", "google", "bbc", "guardian"), back.sources().filter { it.on && !it.added }.map { it.id })
        assertTrue(back.removed(back.added.single().id).added.isEmpty())
        assertEquals(NewsSettings(), NewsSettings.fromJson("not json"))
        assertEquals(NewsSettings(), NewsSettings.fromJson(null))
    }

    @Test fun theDefaultsNeverReadApnewsAndHoldNoKey() {
        assertTrue(NewsSettings().sources().none { it.url.startsWith("https://apnews.com") })
        assertTrue(NewsSettings().sources().none { "api-key" in it.url })
        assertTrue(NewsSettings().sources().first { it.id == "guardian" }.on.not())
    }

    @Test fun kagiNewsIsOfferedButStartsOffAndIsReadAsAFeed() {
        assertTrue(NewsSettings().sources().first { it.id == "kagi" }.on.not())
        val kagi = NewsSettings().switched("kagi", true).sources().first { it.id == "kagi" }
        val items = webReader(
            {
                "<rss><channel><item><title>Floods recede</title><link>https://kite.kagi.com/usa/1</link>" +
                    "<description>&lt;p&gt;Water fell.&lt;/p&gt;</description>" +
                    "<pubDate>Thu, 31 Dec 2026 12:00:00 +0000</pubDate></item></channel></rss>"
            },
            guardianKey = "", now = NOW, weekly = false,
        ).read(kagi)
        assertEquals("Kagi News", items.single().outlet)
        assertEquals("Water fell.", items.single().summary)
    }

    @Test fun oneBrokenSourceDoesNotLoseTheRest() {
        val got = fetchNews(listOf(source("ok", name = "Fine"), source("bad", name = "Broken"))) {
            if (it.id == "bad") throw StackOverflowError()
            listOf(NewsItem(it.id, it.name, "T", "https://example.test/t", NOW))
        }
        assertEquals(1, got.items.size)
        assertEquals(listOf("Broken"), got.failed)
    }

    @Test fun aSourceThatHangsIsGivenUpOn() {
        val got = fetchNews(listOf(source("slow", name = "Slow")), deadlineMs = 50) { Thread.sleep(5_000); emptyList() }
        assertEquals(listOf("Slow"), got.failed)
    }

    @Test fun theWebReaderAsksTheRightAddresses() {
        val asked = mutableListOf<String>()
        val download = Download { url -> asked += url; if ("wikipedia" in url) """{"parse":{"wikitext":""}}""" else "<rss><channel/></rss>" }
        val on = NewsSettings().sources().associateBy { it.id }
        val reader = webReader(download, guardianKey = "", now = NOW, weekly = false)
        reader.read(on.getValue("ap"))
        reader.read(on.getValue("wikipedia"))
        assertTrue(asked[0].contains("news.google.com/rss/search?q=site%3Aapnews.com+when%3A1d"))
        assertEquals(3, asked.size)
        assertTrue(asked[1].contains("2026_December_31"))
        assertTrue(asked[2].contains("2026_December_30"))
        assertThrows(FeedError::class.java) { reader.read(on.getValue("guardian")) }
        asked.clear()
        webReader(download, "", NOW, weekly = true).read(on.getValue("ap"))
        assertTrue(asked.any { "when%3A7d" in it })
    }
}
