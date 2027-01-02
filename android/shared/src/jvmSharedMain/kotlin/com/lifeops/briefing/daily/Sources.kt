package com.lifeops.briefing.daily

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.time.DayOfWeek
import java.time.Instant

/** How a source is read. A newsletter reader would be one more kind and one more [NewsReader]. */
enum class SourceKind { FEED, GOOGLE_NEWS, WIKIPEDIA, GUARDIAN }

data class NewsSource(
    val id: String,
    val name: String,
    val kind: SourceKind,
    val url: String,
    val on: Boolean = true,
    /** Added by the user, who can remove it. */
    val added: Boolean = false,
)

/** One article, as a source gave it. */
data class NewsItem(
    val sourceId: String,
    /** Who published it, which for an aggregator is not the source. */
    val outlet: String,
    val title: String,
    val url: String,
    val publishedAt: Instant?,
    val summary: String = "",
    val added: Boolean = false,
)

private const val GOOGLE_LOCALE = "hl=en-US&gl=US&ceid=US:en"

/** AP is read through Google News search; apnews.com itself is never fetched. */
private val BUILT_IN = listOf(
    NewsSource("wikipedia", "Wikipedia", SourceKind.WIKIPEDIA, "https://en.wikipedia.org/wiki/Portal:Current_events"),
    NewsSource("ap", "AP", SourceKind.GOOGLE_NEWS, "https://news.google.com/rss/search?q=site%3Aapnews.com+when%3A1d&$GOOGLE_LOCALE"),
    NewsSource("google", "Google News", SourceKind.GOOGLE_NEWS, "https://news.google.com/rss?$GOOGLE_LOCALE"),
    NewsSource("npr", "NPR", SourceKind.FEED, "https://feeds.npr.org/1001/rss.xml"),
    NewsSource("bbc", "BBC", SourceKind.FEED, "https://feeds.bbci.co.uk/news/rss.xml"),
    // Needs the user's own key, so it starts off.
    NewsSource("guardian", "Guardian", SourceKind.GUARDIAN, "https://content.guardianapis.com/search", on = false),
    // Headlines and summaries are AI-written and CC BY-NC 4.0, so the reader chooses it.
    NewsSource("kagi", "Kagi News", SourceKind.FEED, "https://news.kagi.com/usa.xml", on = false),
)

/** What a device is told to read and when. It holds no keys. */
data class NewsSettings(
    /** Sources switched away from how they start. */
    val switches: Map<String, Boolean> = emptyMap(),
    val added: List<NewsSource> = emptyList(),
    val deliver: Boolean = false,
    val minuteOfDay: Int = 7 * 60,
    val weeklyDay: DayOfWeek = DayOfWeek.SUNDAY,
    /** Words and phrases whose stories are not shown, in lower case. */
    val muted: Set<String> = emptySet(),
    /** The sources the widgets show; null follows the briefing's. */
    val widgetSources: Set<String>? = null,
    /** Whether these are shared with the other device. */
    val syncOn: Boolean = true,
    /** When each shared choice was last made; see [syncNews]. */
    val stamps: Map<String, Long> = emptyMap(),
) {
    fun widgetFeeds(): List<NewsSource> = sources().filter { widgetSources?.contains(it.id) ?: it.on }

    fun sources(): List<NewsSource> = (BUILT_IN + added).map { it.copy(on = switches[it.id] ?: it.on) }

    fun switched(id: String, on: Boolean) = copy(switches = switches + (id to on))

    fun mute(text: String): NewsSettings {
        val word = text.trim().lowercase()
        return if (word.isEmpty()) this else copy(muted = muted + word)
    }

    fun unmute(word: String) = copy(muted = muted - word)

    /** Null when [address] is no web address or is already listed. */
    fun withFeed(address: String, name: String): NewsSettings? {
        val url = feedAddress(address) ?: return null
        if (sources().any { it.url == url }) return null
        val label = name.trim().take(60).ifEmpty { URI(url).host }
        return copy(added = added + NewsSource("added:$url", label, SourceKind.FEED, url, added = true))
    }

    fun removed(id: String) = copy(added = added.filterNot { it.id == id }, switches = switches - id)

    fun toJson(): String = JSONObject()
        .put("switches", JSONObject(switches as Map<*, *>))
        .put(
            "added",
            JSONArray(added.map { JSONObject().put("id", it.id).put("name", it.name).put("url", it.url) }),
        )
        .put("deliver", deliver).put("minute", minuteOfDay).put("weeklyDay", weeklyDay.value)
        .put("muted", JSONArray(muted.toList()))
        .put("widgetSources", widgetSources?.let { JSONArray(it.toList()) })
        .put("sync", syncOn)
        .put("stamps", JSONObject(stamps as Map<*, *>))
        .toString()

    companion object {
        /** The defaults for anything missing or unreadable. */
        fun fromJson(json: String?): NewsSettings = runCatching {
            val o = JSONObject(json!!)
            val switches = o.optJSONObject("switches")
            val added = o.optJSONArray("added")
            val muted = o.optJSONArray("muted")
            val widget = o.optJSONArray("widgetSources")
            val stamps = o.optJSONObject("stamps")
            NewsSettings(
                switches = switches?.keys()?.asSequence()?.associateWith { switches.getBoolean(it) }.orEmpty(),
                added = (0 until (added?.length() ?: 0)).map { added!!.getJSONObject(it) }.mapNotNull {
                    val url = feedAddress(it.getString("url")) ?: return@mapNotNull null
                    NewsSource(it.getString("id"), it.getString("name"), SourceKind.FEED, url, added = true)
                },
                deliver = o.optBoolean("deliver"),
                minuteOfDay = o.optInt("minute", 7 * 60).coerceIn(0, 24 * 60 - 1),
                weeklyDay = DayOfWeek.of(o.optInt("weeklyDay", DayOfWeek.SUNDAY.value).coerceIn(1, 7)),
                muted = (0 until (muted?.length() ?: 0)).map { muted!!.getString(it) }.toSet(),
                widgetSources = widget?.let { list -> (0 until list.length()).map(list::getString).toSet() },
                syncOn = o.optBoolean("sync", true),
                stamps = stamps?.keys()?.asSequence()?.associateWith { stamps.getLong(it) }.orEmpty(),
            )
        }.getOrDefault(NewsSettings())
    }
}

/** [typed] as an https address without a password, or null. */
fun feedAddress(typed: String): String? {
    var text = typed.trim()
    if (text.isEmpty()) return null
    if ("://" !in text) text = "https://$text"
    // The phone refuses plain http, so ask the same server securely.
    if (text.startsWith("http://", ignoreCase = true)) text = "https://" + text.substring(7)
    val uri = runCatching { URI(text) }.getOrNull() ?: return null
    val host = uri.host ?: return null
    if (!uri.scheme.equals("https", true) || uri.userInfo != null || '.' !in host) return null
    return text
}
