package com.lifeops.briefing

import com.lifeops.briefing.ai.AiError
import com.lifeops.briefing.ai.AiKind
import com.lifeops.briefing.ai.AiSettings
import com.lifeops.briefing.ai.RefreshState
import com.lifeops.briefing.ai.Refresher
import com.lifeops.briefing.ai.Suggestion
import com.lifeops.briefing.ai.Summary
import com.lifeops.briefing.ai.judgePrompt
import com.lifeops.briefing.ai.provider
import com.lifeops.briefing.ai.safeAiAddress
import com.lifeops.briefing.sync.SyncTask
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

// Desktop only: a real local server, and the Android host test classpath has a stubbed org.json.
class AiRefreshTest {
    private class Seen(val path: String, val auth: String?, val apiKey: String?, val body: JSONObject)

    private val seen = mutableListOf<Seen>()
    private var server: HttpServer? = null
    private val release = CountDownLatch(1)

    private fun serve(reply: (HttpExchange) -> Unit): String {
        val started = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        started.createContext("/") { exchange ->
            val body = exchange.requestBody.readBytes().decodeToString()
            seen.add(
                Seen(
                    exchange.requestURI.path, exchange.requestHeaders.getFirst("Authorization"),
                    exchange.requestHeaders.getFirst("x-api-key"), JSONObject(body.ifBlank { "{}" }),
                ),
            )
            reply(exchange)
            exchange.close()
        }
        started.start()
        server = started
        return "http://127.0.0.1:${started.address.port}"
    }

    private fun HttpExchange.answer(code: Int, body: String) {
        val bytes = body.toByteArray()
        sendResponseHeaders(code, bytes.size.toLong())
        responseBody.write(bytes)
    }

    @After
    fun stop() {
        release.countDown()
        server?.stop(0)
    }

    private fun openAi(base: String, key: String = "test-key", model: String = "local-model") =
        AiSettings(AiKind.OPENAI, openAiKey = key, openAiBaseUrl = "$base/v1/", openAiModel = model)

    private fun failure(ask: () -> Unit): String {
        try {
            ask()
        } catch (e: AiError) {
            return e.message!!
        }
        fail("expected an AiError")
        return ""
    }

    @Test
    fun `an OpenAI-compatible server gets the model, the key and the prompt`() {
        val base = serve { it.answer(200, """{"choices":[{"message":{"content":" Do the essay. "}}]}""") }
        assertEquals("Do the essay.", openAi(base).provider().complete("plan", 50))
        val request = seen.single()
        assertEquals("/v1/chat/completions", request.path)
        assertEquals("Bearer test-key", request.auth)
        assertNull(request.apiKey)
        assertEquals("local-model", request.body.getString("model"))
        assertEquals("plan", request.body.getJSONArray("messages").getJSONObject(0).getString("content"))
    }

    @Test
    fun `Anthropic gets its own key and never the other one`() {
        val base = serve { it.answer(200, """{"content":[{"type":"text","text":"Fine."}]}""") }
        val ai = AiSettings(anthropicKey = "test-anthropic", openAiKey = "test-other", anthropicModel = "m1")
        assertEquals("Fine.", ai.provider(anthropicUrl = "$base/v1/messages").complete("plan", 50))
        val request = seen.single()
        assertEquals("test-anthropic", request.apiKey)
        assertNull(request.auth)
        assertEquals("m1", request.body.getString("model"))
        assertEquals(50, request.body.getInt("max_tokens"))
    }

    @Test
    fun `the plan is asked through the panel with its token as a cookie`() {
        var cookie: String? = null
        val base = serve { exchange ->
            cookie = exchange.requestHeaders.getFirst("Cookie")
            exchange.answer(200, """{"text":"Do it."}""")
        }
        val ai = AiSettings(AiKind.PLAN, anthropicKey = "test-other", planUrl = "$base/", planToken = "test-token")
        assertEquals("Do it.", ai.provider().complete("p", 50))
        val request = seen.single()
        assertEquals("/api/ai", request.path)
        assertEquals("lifeops_auth=test-token", cookie)
        assertNull(request.apiKey)
        assertEquals("p", request.body.getString("prompt"))
    }

    @Test
    fun `the plan needs an address and a token, and never sends them in the clear`() {
        assertFalse(AiSettings(AiKind.PLAN, planToken = "t").ready)
        assertFalse(AiSettings(AiKind.PLAN, planUrl = "https://x.test").ready)
        assertTrue(AiSettings(AiKind.PLAN, planUrl = "https://x.test", planToken = "t").ready)
        listOf(
            AiSettings(AiKind.PLAN, planUrl = "http://192.168.1.2:8765", planToken = "t"),
            AiSettings(AiKind.PLAN, planUrl = "https://x.test", planToken = "a;b"),
            AiSettings(AiKind.PLAN, planUrl = "https://x.test"),
        ).forEach { ai -> assertTrue(runCatching { ai.provider() }.exceptionOrNull() is AiError) }
    }

    @Test
    fun `errors are short and never carry the key or the reply`() {
        var code = 401
        var body = "bad key test-key"
        val base = serve { it.answer(code, body) }
        val provider = openAi(base).provider()
        fun why() = failure { provider.complete("p", 1) }
        assertEquals("Key rejected", why())
        code = 404
        assertEquals("Wrong address or model", why())
        code = 429
        assertEquals("Rate limited", why())
        code = 503
        assertEquals("Server error 503", why())
        code = 200
        assertEquals("Bad reply", why())
        body = """{"choices":[{"message":{"content":null}}]}"""
        assertEquals("Empty answer", why())
        body = "{}"
        assertEquals("Empty answer", why())
    }

    @Test
    fun `a redirect is not followed, so the key stays put`() {
        val base = serve {
            it.responseHeaders.add("Location", "/elsewhere")
            it.answer(307, "")
        }
        assertEquals("Server error 307", failure { openAi(base).provider().complete("p", 1) })
        assertEquals(1, seen.size)
    }

    @Test
    fun `a silent server times out, and a closed one says so`() {
        val base = serve { release.await(5, TimeUnit.SECONDS) }
        assertEquals("Timed out", failure { openAi(base).provider(readTimeoutMs = 200).complete("p", 1) })
        val port = ServerSocket(0).use { it.localPort }
        assertEquals("No connection", failure { openAi("http://127.0.0.1:$port").provider().complete("p", 1) })
    }

    @Test
    fun `a key goes only over https, or to this device`() {
        assertEquals("https://example.com/v1", safeAiAddress(" https://example.com/v1/ "))
        listOf("http://localhost:11434/v1", "http://127.0.0.1/v1", "http://[::1]:8080/v1").forEach {
            assertEquals(it, safeAiAddress(it))
        }
        listOf(
            "http://example.com", "http://localhost.example.com", "http://localhost@example.com",
            "https://user@example.com", "https://example.com/v1?x=1", "ftp://localhost", "example.com", "", "https://",
            "https://exa mple.com",
        ).forEach { assertNull(it, safeAiAddress(it)) }
        assertEquals("Address must be https", failure { openAi("http://example.com").provider() })
    }

    @Test
    fun `settings that cannot work are refused without quoting the key`() {
        assertFalse(AiSettings(anthropicKey = "  ").ready)
        assertFalse(AiSettings(AiKind.OPENAI, anthropicKey = "test-key").ready)
        assertEquals("No API key", failure { AiSettings().provider() })
        assertEquals("No model set", failure { openAi("https://example.com", model = " ").provider() })
        assertEquals("Bad API key", failure { openAi("https://example.com", key = "a\nb").provider() })
        assertEquals("Bad API key", failure { openAi("https://example.com", key = "a\u0000b").provider() })
        val settings = AiSettings(anthropicKey = "test-secret", openAiKey = "test-secret2")
        assertFalse("test-secret" in settings.toString())
    }

    private fun Refresher.finished(): RefreshState = runBlocking {
        withTimeout(10_000) { state.first { it != RefreshState.Idle && it != RefreshState.Running } }
    }

    @Test
    fun `a refresh reloads, asks and keeps the answer`() {
        val order = mutableListOf<String>()
        var kept: Suggestion? = null
        val refresher = Refresher(now = { 7 })
        refresher.start({ order.add("reload") }, { order.add("judge"); Summary(" Move it. ") }, { kept = it })
        val done = refresher.finished() as RefreshState.Done
        assertEquals(listOf("reload", "judge"), order)
        assertEquals("Move it.", done.suggestion.text)
        assertEquals(7L, done.suggestion.at)
        assertEquals(done.suggestion, kept)
    }

    @Test
    fun `a reply with no line to show keeps a blank one, over the last`() {
        for (reply in listOf(null, "NONE", "x".repeat(41), "One.\nTwo.")) {
            var kept: Suggestion? = null
            val refresher = Refresher(now = { 7 })
            refresher.start({}, { Summary(reply) }, { kept = it })
            refresher.finished()
            assertEquals(reply, "", kept!!.text)
        }
        val refresher = Refresher()
        refresher.start({}, { Summary("  ") }, {})
        assertEquals(RefreshState.Failed("Empty answer"), refresher.finished())
    }

    @Test
    fun `a failed or stuck reload does not stop the question`() {
        val failing = Refresher()
        failing.start({ error("offline") }, { Summary("yes") }, {})
        assertTrue(failing.finished() is RefreshState.Done)
        val stuck = Refresher(reloadTimeoutMs = 100)
        stuck.start({ Thread.sleep(3_000) }, { Summary("yes") }, {})
        assertTrue(stuck.finished() is RefreshState.Done)
    }

    @Test
    fun `a model that never answers ends as timed out and keeps nothing`() {
        var kept = false
        val refresher = Refresher(judgeTimeoutMs = 100)
        refresher.start({}, { release.await(5, TimeUnit.SECONDS); Summary("late") }, { kept = true })
        assertEquals(RefreshState.Failed("Timed out"), refresher.finished())
        release.countDown()
        Thread.sleep(200)
        assertFalse(kept)
        assertEquals(RefreshState.Failed("Timed out"), refresher.state.value)
    }

    @Test
    fun `a second press while running does nothing, and a failure can be retried`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        var asked = 0
        val refresher = Refresher()
        refresher.start({}, { asked++; gate.await(); throw AiError("Key rejected") }, {})
        refresher.start({}, { asked++; Summary("other") }, {})
        gate.complete(Unit)
        assertEquals(RefreshState.Failed("Key rejected"), refresher.finished())
        assertEquals(1, asked)
        refresher.start({}, { Summary("again") }, {})
        withTimeout(10_000) { refresher.state.first { it is RefreshState.Done } }
        Unit
    }

    @Test
    fun `an unexpected error is not shown, and saving that fails is a failure`() {
        val refresher = Refresher()
        refresher.start({}, { error("secret detail") }, {})
        assertEquals(RefreshState.Failed("Failed"), refresher.finished())
        val unsaved = Refresher()
        unsaved.start({}, { Summary("x") }, { error("disk full") })
        assertEquals(RefreshState.Failed("Failed"), unsaved.finished())
    }

    @Test
    fun `only a newer suggestion replaces the one kept`() {
        val dir = File.createTempFile("ai-suggestion", "").also { it.delete() }
        try {
            assertNull(Suggestion.load(dir))
            Suggestion("a", 5, "Mine").saveIfNewer(dir)
            Suggestion("b", 4, "Older").saveIfNewer(dir)
            assertEquals("Mine", Suggestion.load(dir)!!.text)
            // The computer's document also carries other things.
            Suggestion.parse("""{"id":"c","at":6,"text":"Theirs","asks":[]}""")!!.saveIfNewer(dir)
            assertEquals("Theirs", Suggestion.load(dir)!!.text)
            assertNull(Suggestion.parse("""{"asks":[]}"""))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `the model is told about open tasks only`() {
        val now = Instant.parse("2027-01-04T08:00:00Z")
        val prompt = judgePrompt(
            listOf(
                SyncTask("1", "Essay\ndraft", 90 * 60_000, earliestStartEpochMillis = 0,
                    deadlineEpochMillis = now.toEpochMilli() + 86_400_000),
                SyncTask("2", "Laundry", 30 * 60_000, earliestStartEpochMillis = 0, completed = true),
            ),
            emptyList(), now, ZoneId.of("UTC"),
        )
        assertTrue(prompt.contains("- Essay draft | due Tue 2027-01-05 08:00 | 90 min left"))
        assertFalse(prompt.contains("Laundry"))
        assertTrue(judgePrompt(emptyList(), emptyList(), now, ZoneId.of("UTC")).contains("none"))
    }
}
