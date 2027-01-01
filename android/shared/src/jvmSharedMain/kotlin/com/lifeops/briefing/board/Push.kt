package com.lifeops.briefing.board

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import org.json.JSONException
import org.json.JSONObject

/** A card the self-hosted server wrote, as it shows: [until] is when it goes away by itself. */
data class PushedCard(
    val title: String,
    val headline: String? = null,
    val lines: List<String> = emptyList(),
    val until: LocalDateTime? = null,
)

/** A notification that came with a push. The same [key] replaces rather than repeats. */
data class PushNotice(val key: String, val title: String, val text: String)

/**
 * Everything the server wants shown, sent whole each time (lifeops/board.py): a card that is
 * gone is simply absent, and a late or repeated message cannot bring one back, because an
 * older [at] never replaces a newer one.
 */
data class PushSnapshot(val at: Long, private val cards: JSONObject) {
    fun newerThan(other: PushSnapshot?) = other == null || at > other.at

    fun toJson(): String = JSONObject().put("at", at).put("cards", cards).toString()

    /** The cards still showing at [now], by key. A damaged card is left out. */
    fun showing(now: LocalDateTime, zone: ZoneId = ZoneId.systemDefault()): Map<String, PushedCard> =
        cards.keys().asSequence().sorted().mapNotNull { key ->
            val card = cards.optJSONObject(key) ?: return@mapNotNull null
            val until = card.optLong("expiresAt").takeIf { it > 0 }
                ?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it), zone) }
            if (until != null && until <= now) return@mapNotNull null
            val lines = card.optJSONArray("lines")
            key to PushedCard(
                card.optString("title"),
                card.optString("headline").ifBlank { null },
                lines?.let { a -> (0 until a.length()).map { a.get(it).toString() } }.orEmpty(),
                until,
            )
        }.toMap()

    companion object {
        /** Null when [text] is not a snapshot. */
        fun parse(text: String): PushSnapshot? = try {
            val json = JSONObject(text)
            PushSnapshot(json.getLong("at"), json.getJSONObject("cards"))
        } catch (e: JSONException) {
            null
        }

        fun notice(text: String): PushNotice? = try {
            JSONObject(text).optJSONObject("notify")?.let {
                PushNotice(it.optString("key").ifBlank { "server" }, it.getString("title"), it.optString("text"))
            }
        } catch (e: JSONException) {
            null
        }
    }
}
