package com.lifeops.desktop

import com.sun.net.httpserver.HttpServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64

class PushTest {
    private val dir = kotlin.io.path.createTempDirectory("push").toFile()
    private val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val sent = mutableListOf<JSONObject>()
    private var tokens = 0
    private var code = 200
    private var verified = false

    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        createContext("/") { exchange ->
            val body = exchange.requestBody.readBytes().decodeToString()
            val (status, reply) = if (exchange.requestURI.path == "/token") {
                tokens++
                val jwt = URLDecoder.decode(body.substringAfter("assertion="), "UTF-8").split(".")
                verified = Signature.getInstance("SHA256withRSA").run {
                    initVerify(pair.public)
                    update("${jwt[0]}.${jwt[1]}".toByteArray())
                    verify(Base64.getUrlDecoder().decode(jwt[2]))
                } && JSONObject(String(Base64.getUrlDecoder().decode(jwt[1]))).getString("iss") == "push@example.test"
                200 to """{"access_token":"at","expires_in":3600}"""
            } else {
                assertEquals("/v1/projects/demo/messages:send", exchange.requestURI.path)
                assertEquals("Bearer at", exchange.requestHeaders.getFirst("Authorization"))
                sent += JSONObject(body).getJSONObject("message")
                code to "{}"
            }
            val bytes = reply.toByteArray()
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.write(bytes)
            exchange.close()
        }
        start()
    }
    private val url = "http://127.0.0.1:${server.address.port}"
    private val keyFile = File(dir, "key.json")

    private fun push() = Push(keyFile, "$url/token", url)

    private fun writeKey() {
        val pem = "-----BEGIN PRIVATE KEY-----\n" + Base64.getMimeEncoder().encodeToString(pair.private.encoded) +
            "\n-----END PRIVATE KEY-----\n"
        keyFile.writeText(JSONObject().put("project_id", "demo").put("client_email", "push@example.test")
            .put("private_key", pem).toString())
    }

    @After
    fun tearDown() {
        server.stop(0)
        dir.deleteRecursively()
    }

    @Test
    fun `without a key nothing is sent, and with a damaged one it only fails`() {
        assertEquals(Push.Outcome.OFF, push().send("device", true))
        keyFile.writeText("{")
        assertEquals(Push.Outcome.FAILED, push().send("device", true))
        assertEquals(0, tokens)
    }

    @Test
    fun `the key is stored encrypted from the first push, and still works`() {
        writeKey()
        val plain = keyFile.readText()
        assertEquals(Push.Outcome.SENT, push().send("device", true))
        val stored = keyFile.readText()
        assertFalse("PRIVATE KEY" in stored || "push@example.test" in stored)
        assertEquals(plain.trim(), DpapiCipher.decrypt(stored))
        // A new process reads the encrypted file.
        assertEquals(Push.Outcome.SENT, push().send("device", true))
        assertEquals(stored, keyFile.readText())
        assertEquals(listOf("key.json"), dir.list()!!.toList())
    }

    @Test
    fun `a key that cannot be encrypted is left as it was and still works`() {
        writeKey()
        val plain = keyFile.readText()
        val broken = object : SecretCipher {
            override fun encrypt(plain: String): String = error("no DPAPI")
            override fun decrypt(stored: String): String = error("no DPAPI")
        }
        assertEquals(Push.Outcome.SENT, Push(keyFile, "$url/token", url, cipher = broken).send("device", true))
        assertEquals(plain, keyFile.readText())
    }

    @Test
    fun `a signed push carries no content, and one access token serves several`() {
        writeKey()
        val push = push()
        assertEquals(Push.Outcome.SENT, push.send("device", true))
        assertEquals(Push.Outcome.SENT, push.send("device", false))
        assertTrue(verified)
        assertEquals(1, tokens)
        assertEquals("""{"type":"sync"}""", sent[0].getJSONObject("data").toString())
        assertEquals("HIGH", sent[0].getJSONObject("android").getString("priority"))
        assertEquals("NORMAL", sent[1].getJSONObject("android").getString("priority"))
        code = 404
        assertEquals(Push.Outcome.GONE, push.send("device", true))
        code = 500
        assertEquals(Push.Outcome.FAILED, push.send("device", true))
    }
}
