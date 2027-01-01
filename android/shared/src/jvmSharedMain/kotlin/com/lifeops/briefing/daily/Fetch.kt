package com.lifeops.briefing.daily

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** The text at an address. Blocks and throws. */
fun interface Download {
    fun get(url: String): String
}

/** The articles of one source. Blocks and throws. Newsletters would be read through this too. */
fun interface NewsReader {
    fun read(source: NewsSource): List<NewsItem>
}

/** Names the program and nothing about who runs it. */
const val NEWS_USER_AGENT = "LifeOps-Briefing/1.0 (open-source self-hosted planner; feed reader)"

private const val MAX_BYTES = 3_000_000
private const val TOTAL_MS = 30_000L

/** HTTPS only, with limits on size and on time, including a server that trickles. */
object HttpDownload : Download {
    override fun get(url: String): String {
        var address = URI(url)
        val until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TOTAL_MS)
        repeat(4) {
            if (!address.scheme.equals("https", true)) throw FeedError("Not https")
            val connection = address.toURL().openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 10_000
                connection.readTimeout = 10_000
                connection.instanceFollowRedirects = false
                connection.setRequestProperty("User-Agent", NEWS_USER_AGENT)
                connection.setRequestProperty("Accept", "application/rss+xml, application/atom+xml, application/xml, application/json, text/xml")
                val code = connection.responseCode
                if (code in 300..399) {
                    address = address.resolve(connection.getHeaderField("Location") ?: throw FeedError("Moved"))
                    return@repeat
                }
                if (code !in 200..299) throw FeedError("Server error $code")
                val out = ByteArrayOutputStream()
                connection.inputStream.use { stream ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val read = stream.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        if (out.size() > MAX_BYTES) throw FeedError("Too large")
                        if (System.nanoTime() > until) throw FeedError("Too slow")
                    }
                }
                return decodeFeed(out.toByteArray(), connection.contentType)
            } finally {
                connection.disconnect()
            }
        }
        throw FeedError("Moved too often")
    }
}

private val WIKI_DAY = DateTimeFormatter.ofPattern("yyyy_MMMM_d", Locale.US)

/** Reads the web sources. A [weekly] read also asks for what the sources can still give of the past week. */
fun webReader(download: Download, guardianKey: String, now: Instant, weekly: Boolean) = NewsReader { source ->
    when (source.kind) {
        SourceKind.FEED -> parseFeed(download.get(source.url), source)
        SourceKind.GOOGLE_NEWS -> {
            val urls = listOf(source.url) +
                if (weekly && "when%3A1d" in source.url) listOf(source.url.replace("when%3A1d", "when%3A7d")) else emptyList()
            urls.flatMap { parseFeed(download.get(it), source) }
        }
        SourceKind.WIKIPEDIA -> {
            val today = now.atZone(ZoneOffset.UTC).toLocalDate()
            (0L..if (weekly) 6L else 1L).flatMap { back ->
                val day = today.minusDays(back)
                val page = "Portal:Current_events/${WIKI_DAY.format(day)}"
                val url = "https://en.wikipedia.org/w/api.php?action=parse&prop=wikitext&format=json&formatversion=2&page=$page"
                parseWikipediaDay(download.get(url), day, source, now)
            }
        }
        SourceKind.GUARDIAN -> {
            val key = guardianKey.trim()
            if (key.isEmpty()) throw FeedError("No key")
            val url = "${source.url}?order-by=newest&page-size=50&show-fields=trailText&api-key=" + URLEncoder.encode(key, "UTF-8")
            parseGuardian(download.get(url), source)
        }
    }
}

data class Fetched(val items: List<NewsItem>, /** Names of the sources that gave nothing. */ val failed: List<String>)

/** Every source at once; one that fails or hangs is named and the rest are kept. */
fun fetchNews(sources: List<NewsSource>, deadlineMs: Long = 60_000, reader: NewsReader): Fetched {
    if (sources.isEmpty()) return Fetched(emptyList(), emptyList())
    val pool = Executors.newFixedThreadPool(minOf(sources.size, 6)) { Thread(it, "news").apply { isDaemon = true } }
    try {
        val results = pool.invokeAll(sources.map { Callable { reader.read(it) } }, deadlineMs, TimeUnit.MILLISECONDS)
        val items = mutableListOf<NewsItem>()
        val failed = mutableListOf<String>()
        sources.zip(results).forEach { (source, result) ->
            // Errors too: a hostile document can overflow the parser's stack.
            runCatching { result.get() }.onSuccess { items += it }.onFailure { failed += source.name }
        }
        return Fetched(items, failed)
    } finally {
        pool.shutdownNow()
    }
}
