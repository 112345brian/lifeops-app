package com.lifeops.briefing.ai

import com.lifeops.briefing.buildMessagesRequestBody
import com.lifeops.briefing.extractResponseText
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI

/** [PLAN] is the user's Claude plan, asked through their own LifeOps panel. */
enum class AiKind { PLAN, ANTHROPIC, OPENAI }

const val DEFAULT_ANTHROPIC_MODEL = "claude-haiku-4-5-20251001"
const val DEFAULT_OPENAI_BASE_URL = "https://api.openai.com/v1"
private const val ANTHROPIC_URL = "https://api.anthropic.com/v1/messages"
private const val MAX_REPLY_BYTES = 1_000_000

/**
 * Which model to ask. Each provider keeps its own key, so that switching never
 * sends one company's key to another's server.
 */
data class AiSettings(
    val kind: AiKind = AiKind.ANTHROPIC,
    val anthropicKey: String = "",
    val anthropicModel: String = "",
    val openAiKey: String = "",
    val openAiBaseUrl: String = "",
    val openAiModel: String = "",
    /** The panel's address and token, for [AiKind.PLAN]. */
    val planUrl: String = "",
    val planToken: String = "",
) {
    val key: String get() = when (kind) {
        AiKind.PLAN -> planToken
        AiKind.ANTHROPIC -> anthropicKey
        AiKind.OPENAI -> openAiKey
    }.trim()

    /** What the chosen provider needs was given. */
    val ready: Boolean get() = key.isNotBlank() && (kind != AiKind.PLAN || planUrl.isNotBlank())

    /** Never the keys. */
    override fun toString() = "AiSettings($kind, ready=$ready)"
}

/** A reason short enough to show; it never holds a key or a reply's body. */
class AiError(message: String) : IOException(message)

fun interface AiProvider {
    /** One prompt, one answer. Blocks. Throws [AiError]. */
    fun complete(prompt: String, maxTokens: Int): String
}

/** [address] without a trailing slash, when a key may be sent there: https, or http to this device. */
fun safeAiAddress(address: String): String? {
    val trimmed = address.trim().trimEnd('/')
    val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
    val host = uri.host?.lowercase() ?: return null
    if (uri.userInfo != null || uri.query != null || uri.fragment != null) return null
    val local = host == "localhost" || host == "127.0.0.1" || host == "[::1]"
    return trimmed.takeIf { uri.scheme.equals("https", true) || (local && uri.scheme.equals("http", true)) }
}

/** [anthropicUrl] is replaced only by tests. Throws [AiError] when the settings cannot work. */
fun AiSettings.provider(
    anthropicUrl: String = ANTHROPIC_URL,
    connectTimeoutMs: Int = 10_000,
    readTimeoutMs: Int = if (kind == AiKind.PLAN) 90_000 else 45_000,
): AiProvider {
    val key = key
    if (key.isEmpty()) throw AiError(if (kind == AiKind.PLAN) "No panel token" else "No API key")
    // A header value the platform rejects would be quoted in its exception.
    if (key.any { it.code !in 0x21..0x7e }) throw AiError("Bad API key")
    fun send(url: String, headers: Map<String, String>, body: String) =
        postJson(url, headers, body, connectTimeoutMs, readTimeoutMs)
    return when (kind) {
        AiKind.PLAN -> {
            val base = safeAiAddress(planUrl) ?: throw AiError("Panel address must be https")
            // The token goes in the panel's cookie, which stays out of its logs.
            if (';' in key) throw AiError("Bad panel token")
            AiProvider { prompt, _ ->
                val body = JSONObject().put("prompt", prompt).toString()
                answer(send("$base/api/ai", mapOf("Cookie" to "lifeops_auth=$key"), body).optString("text"))
            }
        }
        AiKind.ANTHROPIC -> {
            val model = anthropicModel.trim().ifEmpty { DEFAULT_ANTHROPIC_MODEL }
            AiProvider { prompt, maxTokens ->
                val reply = send(
                    anthropicUrl, mapOf("x-api-key" to key, "anthropic-version" to "2023-06-01"),
                    buildMessagesRequestBody(model, maxTokens, prompt),
                )
                answer(extractResponseText(reply))
            }
        }
        AiKind.OPENAI -> {
            val base = safeAiAddress(openAiBaseUrl.ifBlank { DEFAULT_OPENAI_BASE_URL })
                ?: throw AiError("Address must be https")
            val model = openAiModel.trim().ifEmpty { throw AiError("No model set") }
            AiProvider { prompt, _ ->
                // No token limit: compatible servers disagree on its name.
                val body = JSONObject().put("model", model)
                    .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
                val reply = send("$base/chat/completions", mapOf("Authorization" to "Bearer $key"), body.toString())
                val message = reply.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
                answer(message?.takeUnless { it.isNull("content") }?.optString("content"))
            }
        }
    }
}

private fun answer(text: String?): String =
    text?.filter { it == '\n' || !it.isISOControl() }?.trim()?.takeIf { it.isNotEmpty() } ?: throw AiError("Empty answer")

private fun postJson(url: String, headers: Map<String, String>, body: String, connectMs: Int, readMs: Int): JSONObject {
    var connection: HttpURLConnection? = null
    try {
        val open = URI(url).toURL().openConnection() as HttpURLConnection
        connection = open
        open.requestMethod = "POST"
        open.connectTimeout = connectMs
        open.readTimeout = readMs
        // A redirect would carry the key somewhere else.
        open.instanceFollowRedirects = false
        open.setRequestProperty("Content-Type", "application/json")
        headers.forEach { (name, value) -> open.setRequestProperty(name, value) }
        open.doOutput = true
        open.outputStream.use { it.write(body.toByteArray()) }
        val code = open.responseCode
        if (code !in 200..299) throw AiError(
            when (code) {
                401, 403 -> "Key rejected"
                404 -> "Wrong address or model"
                429 -> "Rate limited"
                else -> "Server error $code"
            },
        )
        return JSONObject(open.inputStream.use(::readCapped))
    } catch (e: AiError) {
        throw e
    } catch (e: SocketTimeoutException) {
        throw AiError("Timed out")
    } catch (e: IOException) {
        throw AiError("No connection")
    } catch (e: Exception) {
        throw AiError("Bad reply")
    } finally {
        connection?.disconnect()
    }
}

private fun readCapped(stream: InputStream): String {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val read = stream.read(buffer)
        if (read < 0) break
        out.write(buffer, 0, read)
        if (out.size() > MAX_REPLY_BYTES) throw AiError("Reply too large")
    }
    return out.toString("UTF-8")
}
