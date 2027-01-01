package com.lifeops.briefing.board

import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// 2027-01-04 is a Monday, 2027-01-09 a Saturday.
private fun monday(time: String) = LocalDateTime.parse("2027-01-04T$time")

class BoardTest {
    private val board = exampleBoard()

    @Test
    fun aBoardReadsBackAsItWasWritten() {
        assertEquals(board, Board.fromJson(board.toJson().toString()))
    }

    @Test
    fun everyConditionAndBlockReadsBack() {
        val conditions = Condition.fromJson(org.json.JSONObject(
            """{"type":"any","of":[{"type":"time","from":"22:00","to":"6:00"},{"type":"days","days":["sat","Sunday"]},
            {"type":"dates","from":"2027-01-01","to":"2027-02-01"},{"type":"near","place":"Home"},
            {"type":"event","withinMinutes":30,"title":"class"},{"type":"tasks","which":"overdue","atLeast":2},
            {"type":"habitsDue"},{"type":"pushed","key":"door"},{"type":"habit","title":"Gym","done":true},{"type":"weather","contains":"rain","below":40},
            {"type":"not","of":{"type":"script","code":"function show(input) { return 1 }"}},{"type":"all","of":[]}]}""",
        ))
        assertEquals(conditions, Condition.fromJson(conditions.toJson()))
        val blocks = listOf("weather", "calendar", "tasks", "habits", "text", "pushed")
            .map { Block.fromJson(org.json.JSONObject().put("type", it)) } +
            Block(Block.Content.Commute("Home", "Work", TravelMode.TRANSIT, 20), "To work", conditions) +
            Block(Block.Content.News(listOf("https://example.com/feed"), 2)) +
            Block(Block.Content.Script("function show(input) { return 'x' }"))
        blocks.forEach { assertEquals(it, Block.fromJson(it.toJson())) }
    }

    @Test
    fun whatCannotBeReadSaysWhy() {
        fun why(json: String) = runCatching { Board.fromJson(json) }.exceptionOrNull()!!.let {
            assertTrue(it is IllegalArgumentException)
            it.message!!
        }
        fun scene(inner: String) = why("""{"id":"a","scenes":[$inner]}""")
        assertTrue(why("nonsense").isNotBlank())
        assertTrue(why("""{"id":" ","scenes":[]}""").contains("id"))
        assertTrue(scene("""{"when":{"type":"moon"}}""").contains("moon"))
        assertTrue(scene("""{"when":{"type":"time","from":"25:00","to":"1:00"}}""").contains("25:00"))
        assertTrue(scene("""{"when":{"type":"days","days":["someday"]}}""").contains("someday"))
        assertTrue(scene("""{"when":{"type":"dates","from":"soon","to":"later"}}""").contains("soon"))
        assertTrue(scene("""{"blocks":[{"type":"stocks"}]}""").contains("stocks"))
        assertTrue(scene("""{"blocks":[{"type":"commute"}]}""").contains("to"))
        assertTrue(scene("""{"blocks":[{"type":"commute","to":"Home","mode":"boat"}]}""").contains("boat"))
    }

    @Test
    fun aSceneChangesWhenItsTimeComes() {
        val morning = Moment(monday("07:00"))
        assertEquals(monday("11:00"), BoardSchedule.nextBoundary(board, morning))
        assertEquals(monday("17:00"), BoardSchedule.nextBoundary(board, morning.copy(now = monday("11:00"))))
        assertEquals(LocalDateTime.parse("2027-01-05T00:00"), BoardSchedule.nextBoundary(board, morning.copy(now = monday("23:00"))))
    }

    @Test
    fun anEventMovesTheNextLook() {
        val board = Board("a", "a", listOf(Scene("Soon", Condition.Event(30, "class"))))
        val events = listOf(BoardEvent("Math class", monday("14:00"), monday("15:00")))
        assertEquals(monday("13:30"), BoardSchedule.nextBoundary(board, Moment(monday("09:00"), events)))
        assertEquals(monday("15:00"), BoardSchedule.nextBoundary(board, Moment(monday("13:45"), events)))
    }

    @Test
    fun networkBlocksAreReadAgainBeforeTheNextScene() {
        val commute = listOf(Block(Block.Content.Commute(to = "Home")))
        assertEquals(monday("17:15"), BoardSchedule.nextWake(board, Moment(monday("17:00")), commute))
        assertEquals(monday("19:00"), BoardSchedule.nextWake(board, Moment(monday("18:55")), commute))
        assertEquals(monday("19:00"), BoardSchedule.nextWake(board, Moment(monday("18:55")), emptyList()))
    }

    @Test
    fun placesAreMeasuredInMeters() {
        val a = GeoPoint(40.0, -75.0)
        assertEquals(0.0, a.metersTo(a), 0.001)
        assertEquals(111_000.0, a.metersTo(GeoPoint(41.0, -75.0)), 500.0)
        assertFalse(a.metersTo(GeoPoint(40.01, -75.0)) < 250)
    }

    @Test
    fun eachSourceAsksAndReadsItsOwnWay() {
        val from = GeoPoint(1.5, 2.5)
        val to = GeoPoint(3.5, 4.5)
        val osrm = Commute.request(CommuteSource.OSRM, from, to, TravelMode.CAR, "")
        assertTrue(osrm.url.contains("/driving/2.5,1.5;4.5,3.5"))
        val tomtom = Commute.request(CommuteSource.TOMTOM, from, to, TravelMode.WALK, "k&y")
        assertTrue(tomtom.url.contains("1.5,2.5:3.5,4.5") && tomtom.url.contains("pedestrian") && tomtom.url.endsWith("key=k%26y"))
        val google = Commute.request(CommuteSource.GOOGLE, from, to, TravelMode.TRANSIT, "secret")
        assertFalse(google.url.contains("secret"))
        assertEquals("secret", google.headers["X-Goog-Api-Key"])
        assertFalse(google.body!!.contains("routingPreference"))

        assertEquals(CommuteReading(13, meters = 9000),
            Commute.parse(CommuteSource.OSRM, """{"routes":[{"duration":780,"distance":9000.4}]}"""))
        assertEquals(CommuteReading(30, 5, 12000), Commute.parse(CommuteSource.TOMTOM,
            """{"routes":[{"summary":{"travelTimeInSeconds":1800,"trafficDelayInSeconds":300,"lengthInMeters":12000}}]}"""))
        assertEquals(CommuteReading(25, 5, 100), Commute.parse(CommuteSource.GOOGLE,
            """{"routes":[{"duration":"1500s","staticDuration":"1200s","distanceMeters":100}]}"""))
        CommuteSource.entries.filter { it != CommuteSource.MANUAL }.forEach { source ->
            assertTrue(runCatching { Commute.parse(source, """{"routes":[]}""") }.exceptionOrNull() is IllegalArgumentException)
        }
    }

    @Test
    fun aMissingKeyOrModeIsRefusedBeforeAnythingIsSent() {
        val p = GeoPoint(0.0, 0.0)
        assertTrue(runCatching { Commute.request(CommuteSource.TOMTOM, p, p, TravelMode.CAR, " ") }.isFailure)
        assertTrue(runCatching { Commute.request(CommuteSource.OSRM, p, p, TravelMode.WALK, "") }.isFailure)
    }

    @Test
    fun headlinesComeFromRssAndAtom() {
        assertEquals(listOf("One", "Two"), News.titles(
            "<rss><channel><title>Feed</title><item><title>One</title></item><item><title><![CDATA[Two]]></title></item><item><title>Three</title></item></channel></rss>", 2))
        assertEquals(listOf("A b"), News.titles(
            """<?xml version="1.0"?><feed xmlns="http://www.w3.org/2005/Atom"><title>F</title><entry><title>A
              b</title></entry></feed>""", 5))
        assertTrue(runCatching { News.titles("<html>", 1) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { News.titles("""<!DOCTYPE x [<!ENTITY e SYSTEM "file:///etc/passwd">]><rss/>""", 1) }.isFailure)
        assertTrue(runCatching { News.request("file:///etc/passwd") }.isFailure)
    }
}

class PushTest {
    private val now = LocalDateTime.parse("2027-01-04T12:00")
    private val zone = java.time.ZoneId.of("UTC")
    private fun millis(at: LocalDateTime) = at.atZone(zone).toInstant().toEpochMilli()

    @Test
    fun anOlderPushNeverReplacesANewerOne() {
        val first = PushSnapshot.parse("""{"at":1,"cards":{}}""")!!
        val second = PushSnapshot.parse("""{"at":2,"cards":{}}""")!!
        assertTrue(second.newerThan(first) && first.newerThan(null))
        assertFalse(first.newerThan(second) || second.newerThan(second))
        assertEquals(2L, PushSnapshot.parse(second.toJson())!!.at)
        assertEquals(null, PushSnapshot.parse("nonsense"))
        assertEquals(null, PushSnapshot.parse("""{"cards":{}}"""))
    }

    @Test
    fun expiredAndDamagedCardsDoNotShow() {
        val snapshot = PushSnapshot.parse(
            """{"at":1,"cards":{"old":{"title":"Old","expiresAt":${millis(now)}},"bad":3,
            "bus":{"title":"Bus","headline":"5 min","lines":["Route 4"],"expiresAt":${millis(now.plusMinutes(5))}}}}""",
        )!!
        val shown = snapshot.showing(now, zone)
        assertEquals(mapOf("bus" to PushedCard("Bus", "5 min", listOf("Route 4"), now.plusMinutes(5))), shown)
        // The card's end is a moment the widget wakes for.
        assertEquals(now.plusMinutes(5), BoardSchedule.nextBoundary(Board("a", "a", emptyList()), Moment(now, pushed = shown)))
    }

    @Test
    fun aNoticeNeedsATitle() {
        assertEquals(PushNotice("server", "Hi", ""), PushSnapshot.notice("""{"notify":{"title":"Hi"}}"""))
        assertEquals(null, PushSnapshot.notice("""{"notify":{"text":"x"}}"""))
        assertEquals(null, PushSnapshot.notice("{}"))
    }
}
