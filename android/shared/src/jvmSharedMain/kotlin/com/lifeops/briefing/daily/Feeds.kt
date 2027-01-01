package com.lifeops.briefing.daily

import org.json.JSONObject
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.StringReader
import java.nio.charset.Charset
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/** A source's answer could not be used. The message never holds an address or a key. */
class FeedError(message: String) : java.io.IOException(message)

private const val MAX_ITEMS = 100
private const val MAX_TITLE = 300
private const val MAX_SUMMARY = 300

/** The text of a downloaded feed: by byte order mark, then the server's word, then the document's. */
fun decodeFeed(bytes: ByteArray, contentType: String?): String {
    fun starts(vararg mark: Int) = bytes.size >= mark.size && mark.indices.all { bytes[it] == mark[it].toByte() }
    if (starts(0xEF, 0xBB, 0xBF)) return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
    if (starts(0xFE, 0xFF) || starts(0xFF, 0xFE)) return String(bytes, Charsets.UTF_16)
    val declared = contentType?.let { Regex("charset=\"?([A-Za-z0-9._-]+)").find(it)?.groupValues?.get(1) }
        ?: Regex("^<\\?xml[^>]*encoding=[\"']([A-Za-z0-9._-]+)")
            .find(String(bytes, 0, minOf(bytes.size, 200), Charsets.ISO_8859_1))?.groupValues?.get(1)
    val charset = declared?.let { runCatching { Charset.forName(it) }.getOrNull() } ?: Charsets.UTF_8
    return String(bytes, charset)
}

/**
 * Whether a document type is declared. It can only stand before the first
 * element, and it is the only place entities can be declared, so refusing it
 * means none is ever expanded or fetched, on any XML parser.
 */
private fun declaresDoctype(xml: String): Boolean {
    var at = 0
    while (true) {
        while (at < xml.length && (xml[at].isWhitespace() || xml[at] == '\uFEFF')) at++
        val end = when {
            xml.startsWith("<?", at) -> "?>"
            xml.startsWith("<!--", at) -> "-->"
            else -> return xml.startsWith("<!", at)
        }
        val close = xml.indexOf(end, at + 2)
        if (close < 0) return false
        at = close + end.length
    }
}

private fun Element.children(): List<Element> =
    (0 until childNodes.length).map(childNodes::item).filter { it.nodeType == Node.ELEMENT_NODE }.map { it as Element }

private val Element.localTag: String get() = tagName.substringAfter(':')

private fun Element.child(name: String): Element? = children().firstOrNull { it.localTag == name }

private fun Element.text(name: String): String? = child(name)?.textContent?.trim()?.takeIf { it.isNotEmpty() }

private val ENTITIES = mapOf(
    "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ",
    "mdash" to "\u2014", "ndash" to "\u2013", "hellip" to "\u2026",
    "rsquo" to "\u2019", "lsquo" to "\u2018", "rdquo" to "\u201d", "ldquo" to "\u201c",
)

private fun unescape(text: String) = Regex("&(#x[0-9a-fA-F]{1,6}|#[0-9]{1,7}|[a-z]{2,8});").replace(text) { match ->
    val name = match.groupValues[1]
    val code = when {
        name.startsWith("#x") -> name.substring(2).toIntOrNull(16)
        name.startsWith("#") -> name.substring(1).toIntOrNull()
        else -> return@replace ENTITIES[name] ?: match.value
    }
    if (code != null && Character.isValidCodePoint(code)) String(Character.toChars(code)) else match.value
}

/** Markup and control characters gone, spaces collapsed, cut to [max]. */
internal fun plainText(html: String, max: Int): String {
    val text = unescape(html.take(20_000).replace(Regex("<!DOCTYPE[^>]*>|</?[A-Za-z!][^<>]*>"), " "))
        .map { if (it.isWhitespace() || it.isISOControl()) ' ' else it }.joinToString("")
        .replace(Regex(" +"), " ").replace(Regex(" ([.,;:!?])"), "$1").trim()
    return if (text.length <= max) text else text.take(max - 1).trimEnd() + "\u2026"
}

private fun webLink(url: String?): String? = url?.trim()?.takeIf {
    (it.startsWith("https://") || it.startsWith("http://")) && it.length <= 2000 && it.none { c -> c.isWhitespace() || c.isISOControl() }
}

private val ZONES = mapOf(
    "GMT" to "+0000", "UT" to "+0000", "UTC" to "+0000", "Z" to "+0000", "BST" to "+0100",
    "EST" to "-0500", "EDT" to "-0400", "CST" to "-0600", "CDT" to "-0500",
    "MST" to "-0700", "MDT" to "-0600", "PST" to "-0800", "PDT" to "-0700",
)

private val RSS_DATE = DateTimeFormatterBuilder().parseCaseInsensitive()
    .appendPattern("d MMM yyyy H:mm[:ss] xx").toFormatter(Locale.US)

/** An RSS or Atom date, or null. */
fun feedDate(text: String?): Instant? {
    val trimmed = text?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    runCatching { return OffsetDateTime.parse(trimmed, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant() }
    // The weekday says nothing the date does not, and feeds get it wrong.
    val rest = trimmed.substringAfter(',').trim().split(Regex("\\s+")).toMutableList()
    if (rest.size < 5) return null
    ZONES[rest.last().uppercase()]?.let { rest[rest.lastIndex] = it }
    return runCatching { OffsetDateTime.parse(rest.joinToString(" "), RSS_DATE).toInstant() }.getOrNull()
}

/** "AP News" and "The Associated Press" are the same outlet as the AP source. */
internal fun outletName(name: String): String = when (name.trim().lowercase()) {
    "ap", "ap news", "associated press", "the associated press", "apnews.com" -> "AP"
    "bbc", "bbc news", "bbc.com" -> "BBC"
    "npr", "npr news" -> "NPR"
    "the guardian", "guardian" -> "Guardian"
    else -> name.trim()
}

/** The articles of an RSS 2.0, RSS 1.0 or Atom document. Throws [FeedError]. */
fun parseFeed(xml: String, source: NewsSource): List<NewsItem> {
    if (declaresDoctype(xml)) throw FeedError("Declares a document type")
    val root = try {
        val factory = DocumentBuilderFactory.newInstance()
        runCatching { factory.isExpandEntityReferences = false }
        val builder = factory.newDocumentBuilder()
        builder.setEntityResolver { _, _ -> InputSource(StringReader("")) }
        builder.setErrorHandler(object : org.xml.sax.helpers.DefaultHandler() {})
        builder.parse(InputSource(StringReader(xml.trimStart('\uFEFF', ' ', '\n', '\r', '\t')))).documentElement
    } catch (e: Exception) {
        throw FeedError("Not a feed")
    }
    val atom = root.localTag == "feed"
    val entries = when (root.localTag) {
        "feed" -> root.children().filter { it.localTag == "entry" }
        "rss" -> root.child("channel")?.children()?.filter { it.localTag == "item" }.orEmpty()
        "RDF" -> root.children().filter { it.localTag == "item" }
        else -> throw FeedError("Not a feed")
    }
    val google = source.kind == SourceKind.GOOGLE_NEWS
    return entries.take(MAX_ITEMS).mapNotNull { entry ->
        var title = plainText(entry.text("title").orEmpty(), MAX_TITLE)
        var outlet = source.name
        if (google) entry.text("source")?.let { publisher ->
            title = title.removeSuffix(" - $publisher")
            outlet = outletName(publisher)
        }
        val url = webLink(
            if (atom) {
                entry.children().filter { it.localTag == "link" }
                    .firstOrNull { it.getAttribute("rel").let { rel -> rel.isEmpty() || rel == "alternate" } }?.getAttribute("href")
            } else {
                entry.text("link") ?: entry.text("guid")
            },
        )
        if (title.isEmpty() || url == null) return@mapNotNull null
        NewsItem(
            sourceId = source.id,
            outlet = outlet,
            title = title,
            url = url,
            publishedAt = feedDate(entry.text("pubDate") ?: entry.text("published") ?: entry.text("updated") ?: entry.text("date")),
            // Google's description is a list of other headlines, not a summary.
            summary = if (google) "" else plainText(entry.text("description") ?: entry.text("summary") ?: "", MAX_SUMMARY),
            added = source.added,
        )
    }
}

/** The answer of the Guardian's content search. */
fun parseGuardian(json: String, source: NewsSource): List<NewsItem> = try {
    val results = JSONObject(json).getJSONObject("response").getJSONArray("results")
    (0 until minOf(results.length(), MAX_ITEMS)).map(results::getJSONObject).mapNotNull { o ->
        val title = plainText(o.optString("webTitle"), MAX_TITLE)
        val url = webLink(o.optString("webUrl"))
        if (title.isEmpty() || url == null) return@mapNotNull null
        NewsItem(
            source.id, source.name, title, url, feedDate(o.optString("webPublicationDate")),
            plainText(o.optJSONObject("fields")?.optString("trailText").orEmpty(), MAX_SUMMARY),
        )
    }
} catch (e: org.json.JSONException) {
    throw FeedError("Unexpected answer")
}

/**
 * The cited events of one day of Wikipedia's Current Events portal, from the
 * API's wikitext. Each links to the report it cites. The page has no times, so
 * an event is dated the end of its day, or [now] while the day is not over.
 */
fun parseWikipediaDay(json: String, day: LocalDate, source: NewsSource, now: Instant): List<NewsItem> {
    val text = try {
        val answer = JSONObject(json)
        // A day that has no page yet has no events.
        if (answer.optJSONObject("error")?.optString("code") == "missingtitle") return emptyList()
        val parse = answer.getJSONObject("parse")
        parse.optJSONObject("wikitext")?.getString("*") ?: parse.getString("wikitext")
    } catch (e: org.json.JSONException) {
        throw FeedError("Unexpected answer")
    }
    val end = LocalDateTime.of(day.plusDays(1), java.time.LocalTime.MIDNIGHT).toInstant(ZoneOffset.UTC)
    val date = minOf(end, now)
    val cited = Regex("\\[(https?://[^ \\]]+)[^\\]]*\\]")
    return text.lineSequence().filter { it.startsWith("*") }.mapNotNull { line ->
        val url = webLink(cited.find(line)?.groupValues?.get(1)) ?: return@mapNotNull null
        val words = line.trimStart('*', ' ')
            .replace(Regex("<ref[^>]*/>|<ref[^>]*>.*?</ref>|<!--.*?-->|\\{\\{[^{}]*\\}\\}"), " ")
            .replace(cited, " ")
            .replace(Regex("\\[\\[(?:[^\\]|]*\\|)?([^\\]|]*)\\]\\]"), "$1")
            .replace("'''", "").replace("''", "")
        val title = plainText(words, MAX_TITLE)
        if (title.isEmpty()) null else NewsItem(source.id, source.name, title, url, date)
    }.take(MAX_ITEMS).toList()
}
