package com.lifeops.briefing.board

import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

object News {
    fun request(feed: String): WebRequest {
        require(feed.startsWith("https://") || feed.startsWith("http://")) { "A feed is a web address" }
        return WebRequest(feed, headers = mapOf("User-Agent" to AGENT))
    }

    /** Headlines of an RSS or Atom feed, newest as the feed orders them. */
    fun titles(xml: String, count: Int): List<String> {
        require(!xml.contains("<!DOCTYPE", ignoreCase = true)) { "This feed declares a DOCTYPE" }
        val document = try {
            DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(ByteArrayInputStream(xml.trim().toByteArray(Charsets.UTF_8)))
        } catch (e: org.xml.sax.SAXException) {
            throw IllegalArgumentException("Not an RSS or Atom feed")
        }
        val items = listOf("item", "entry").flatMap { tag ->
            val found = document.getElementsByTagName(tag)
            (0 until found.length).map { found.item(it) as Element }
        }
        return items.asSequence()
            .mapNotNull { it.getElementsByTagName("title").item(0)?.textContent?.trim() }
            .filter { it.isNotEmpty() }
            .map { it.replace(Regex("\\s+"), " ") }
            .take(count)
            .toList()
    }
}
