package com.lifeops.briefing.daily

import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.Instant

private val REFRESH_AFTER: Duration = Duration.ofHours(2)
private const val KEPT_PER_SOURCE = 30

/** The articles a device keeps for its widgets, apart from the daily briefing. */
data class HeadlineCache(
    val items: List<NewsItem> = emptyList(),
    /** The sources it was read from, so that a new choice is read at once. */
    val sourceIds: Set<String> = emptySet(),
    val fetchedAt: Instant? = null,
) {
    fun due(settings: NewsSettings, now: Instant): Boolean = fetchedAt == null || fetchedAt > now ||
        now >= fetchedAt + REFRESH_AFTER || settings.widgetFeeds().map { it.id }.toSet() != sourceIds

    /** Reads the widgets' sources; one that fails keeps what it had. Blocks. */
    fun refreshed(settings: NewsSettings, reader: NewsReader, now: Instant): HeadlineCache {
        val feeds = settings.widgetFeeds()
        // By id: an added feed may share its name with a built-in one.
        val answered = ConcurrentHashMap.newKeySet<String>()
        val fetched = fetchNews(feeds, reader = { source -> reader.read(source).also { answered += source.id } })
        if (feeds.isNotEmpty() && fetched.failed.size == feeds.size) return this
        val failed = feeds.map { it.id }.toSet() - answered
        val next = (fetched.items + items.filter { it.sourceId in failed })
            .groupBy { it.sourceId }
            .flatMap { (_, own) -> freshItems(own, now, DAILY_AGE).take(KEPT_PER_SOURCE) }
        return HeadlineCache(next, feeds.map { it.id }.toSet(), now)
    }

    fun toJson(): String = JSONObject()
        .put("items", JSONArray(historyToJson(items)))
        .put("sources", JSONArray(sourceIds.toList()))
        .put("at", fetchedAt?.toEpochMilli())
        .toString()

    companion object {
        fun fromJson(json: String?): HeadlineCache = runCatching {
            val o = JSONObject(json!!)
            val sources = o.getJSONArray("sources")
            HeadlineCache(
                historyFromJson(o.getJSONArray("items").toString()),
                (0 until sources.length()).map(sources::getString).toSet(),
                if (o.has("at")) Instant.ofEpochMilli(o.getLong("at")) else null,
            )
        }.getOrDefault(HeadlineCache())
    }
}

/** What the widgets show: fresh and unmuted, one from each source in turn, newest first. */
fun headlines(cache: HeadlineCache, settings: NewsSettings, now: Instant): List<NewsItem> {
    val chosen = settings.widgetFeeds().map { it.id }.toSet()
    val bySource = freshItems(unmuted(cache.items, settings.muted).filter { it.sourceId in chosen }, now, DAILY_AGE)
        .groupBy { it.sourceId }.values
    return (0 until (bySource.maxOfOrNull { it.size } ?: 0)).flatMap { turn -> bySource.mapNotNull { it.getOrNull(turn) } }
}
