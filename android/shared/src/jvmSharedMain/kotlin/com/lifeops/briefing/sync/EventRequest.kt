package com.lifeops.briefing.sync

import com.lifeops.briefing.calendar.MAX_TRAVEL
import com.lifeops.briefing.calendar.NewEvent
import com.lifeops.briefing.calendar.Repeat
import com.lifeops.briefing.calendar.allDaySpan
import com.lifeops.briefing.data.PhoneSnapshot
import com.lifeops.briefing.scheduling.CalendarEvent
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.tags.cleanTags
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/*
 * Something the computer asks the phone to do to its calendar, which only the
 * phone can write. It travels like a CompletionMove. An all-day event is sent
 * as dates, so the two devices need not share a time zone.
 */
data class EventRequest(
    val id: String,
    val at: Long,
    val title: String,
    val start: Long,
    val end: Long,
    /** The calendar a new event goes in; unused with [travelOnly]. */
    val calendar: Long = 0,
    /** First date and number of days of an all-day event, else null. */
    val day: String? = null,
    val days: Int = 0,
    val location: String = "",
    val repeat: Repeat = Repeat.NEVER,
    val travelBefore: Int = 0,
    val travelAfter: Int = 0,
    val busy: Boolean = true,
    /** Only sets the travel time of the event that has [title] and [start]. */
    val travelOnly: Boolean = false,
    /** From an outside source: one key is one event, added once and then updated. */
    val key: String? = null,
    /** Takes away the event [key] made. */
    val remove: Boolean = false,
    val tags: List<String> = emptyList(),
) {
    /** The event to add, as [zone] sees it. */
    fun event(zone: ZoneId = ZoneId.systemDefault()): NewEvent = NewEvent(
        title,
        day?.let { allDaySpan(LocalDate.parse(it), days, zone) }
            ?: TimeSpan(Instant.ofEpochMilli(start), Instant.ofEpochMilli(end)),
        day != null, location, repeat, travelBefore, travelAfter, busy, tags,
    )

    // A keyed one has its own kind, so a phone too old to know it does not add it blindly.
    fun toLine(): String = JSONObject().put("v", if (key == null) "event" else "feed-event")
        .putOpt("key", key).putOpt("remove", true.takeIf { remove }).put("id", id).put("t", at).put("title", title)
        .put("start", start).put("end", end).put("calendar", calendar).putOpt("day", day).put("days", days)
        .put("location", location).put("repeat", repeat.name).put("before", travelBefore).put("after", travelAfter)
        .put("busy", busy).put("travel", travelOnly)
        .putOpt("tags", JSONArray(tags).takeIf { tags.isNotEmpty() }).toString()

    companion object {
        private const val MAX_TEXT = 1000
        private const val MAX_DAYS = 366

        fun add(calendar: Long, event: NewEvent, at: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()) =
            EventRequest(
                UUID.randomUUID().toString(), at, event.title.take(MAX_TEXT),
                event.span.start.toEpochMilli(), event.span.end.toEpochMilli(), calendar,
                day = if (event.allDay) event.span.start.atZone(zone).toLocalDate().toString() else null,
                days = if (event.allDay) java.time.temporal.ChronoUnit.DAYS.between(
                    event.span.start.atZone(zone).toLocalDate(), event.span.end.atZone(zone).toLocalDate(),
                ).toInt().coerceIn(1, MAX_DAYS) else 0,
                location = event.location.take(MAX_TEXT), repeat = event.repeat,
                travelBefore = event.travelBefore.coerceIn(0, MAX_TRAVEL),
                travelAfter = event.travelAfter.coerceIn(0, MAX_TRAVEL), busy = event.busy,
                tags = cleanTags(event.tags),
            )

        fun travel(title: String, span: TimeSpan, before: Int, after: Int, at: Long = System.currentTimeMillis()) =
            EventRequest(
                UUID.randomUUID().toString(), at, title, span.start.toEpochMilli(), span.end.toEpochMilli(),
                travelBefore = before.coerceIn(0, MAX_TRAVEL), travelAfter = after.coerceIn(0, MAX_TRAVEL), travelOnly = true,
            )

        /** Null for any other line, and for one that asks for something impossible. */
        fun parse(line: String): EventRequest? = try {
            val o = JSONTokener(line.trim()).nextValue() as? JSONObject
            o?.takeIf { it.optString("v") == if (it.has("key")) "feed-event" else "event" }?.let {
                EventRequest(
                    it.optString("id"), it.optLong("t"), it.optString("title"), it.optLong("start"), it.optLong("end"),
                    it.optLong("calendar"), it.optString("day").takeIf { d -> d.isNotEmpty() }, it.optInt("days"),
                    it.optString("location"), Repeat.entries.first { r -> r.name == it.optString("repeat", "NEVER") },
                    it.optInt("before"), it.optInt("after"), it.optBoolean("busy", true), it.optBoolean("travel"),
                    it.optString("key").takeIf { k -> k.isNotEmpty() }, it.optBoolean("remove"),
                    it.optJSONArray("tags")?.let { all -> cleanTags((0 until all.length()).map { i -> all.getString(i) }) }
                        .orEmpty(),
                )
            }?.takeIf {
                it.id.length in 1..64 && it.at > 0 && it.title.isNotBlank() && it.title.length <= MAX_TEXT &&
                    it.location.length <= MAX_TEXT && it.start > 0 && it.end > it.start &&
                    it.end - it.start <= MAX_DAYS * 86_400_000L &&
                    it.travelBefore in 0..MAX_TRAVEL && it.travelAfter in 0..MAX_TRAVEL &&
                    (it.day == null || it.days in 1..MAX_DAYS && LocalDate.parse(it.day) != null)
            }
        } catch (e: JSONException) {
            null
        } catch (e: DateTimeException) {
            null
        } catch (e: NoSuchElementException) {
            null
        }
    }
}

/**
 * The snapshot as it will read once the phone has done [requests], for those made
 * since it was written. A repeating event shows its first time only.
 */
fun PhoneSnapshot.withEventRequests(requests: List<EventRequest>, zone: ZoneId = ZoneId.systemDefault()): PhoneSnapshot {
    // Keyed ones change events the snapshot may already hold, so they wait for the phone.
    val waiting = requests.filter { it.at > exportedAtEpochMillis && it.key == null }.sortedBy { it.at }
    if (waiting.isEmpty()) return this
    val events = calendar.toMutableList()
    waiting.forEach { request ->
        if (request.travelOnly) {
            val i = events.indexOfFirst { it.title == request.title && it.span.start.toEpochMilli() == request.start }
            if (i >= 0) events[i] = events[i].copy(travelBefore = request.travelBefore, travelAfter = request.travelAfter)
        } else {
            val new = request.event(zone)
            events += CalendarEvent(
                new.title, new.span, new.allDay, new.busy, new.travelBefore, new.travelAfter,
                new.location.takeIf { it.isNotBlank() }, new.tags,
            )
        }
    }
    return copy(calendar = events)
}
