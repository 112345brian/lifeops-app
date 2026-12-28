package com.lifeops.briefing

import com.lifeops.briefing.ui.webAddress
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The panel and FlowSavvy tokens travel in these addresses. */
class WebAddressTest {
    @Test
    fun `only an encrypted address is stored`() {
        assertEquals("", webAddress("  "))
        assertEquals("https://host.example:8765", webAddress(" host.example:8765 "))
        assertEquals("https://host.example/panel", webAddress("HTTPS://host.example/panel"))
        assertEquals("http://localhost:8765", webAddress("http://localhost:8765"))
        assertEquals("http://127.0.0.1", webAddress("http://127.0.0.1"))
        assertNull(webAddress("http://host.example"))
        assertNull(webAddress("http://localhost.example"))
        assertNull(webAddress("ftp://host.example"))
    }

    @Test
    fun `an address saved without https does not put the token in the error`() {
        for (bad in listOf("host.example/api/location?token=s3cret", "localhost:8765/api?token=s3cret")) {
            val error = runCatching { httpRequest(bad, "GET") }.exceptionOrNull()
            assertTrue(error is IOException)
            assertFalse("s3cret" in error!!.stackTraceToString())
        }
    }

    /** Settings has one masked field, which also keeps the keyboard from learning what is typed. */
    @Test
    fun `every secret in Settings uses the password field`() {
        val screen = File("src/main/kotlin/com/lifeops/briefing/ui").walk()
            .filter { it.name.startsWith("Settings") || it.name == "AiConnection.kt" }.joinToString("") { it.readText() }
        assertEquals(1, Regex("""PasswordVisualTransformation\(\)""").findAll(screen).count())
        assertTrue("""Field("Sync key", key, { key = it }, secret = true)""" in screen)
    }
}
