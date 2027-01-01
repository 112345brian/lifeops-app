package com.lifeops.briefing.ui

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelSaveResultTest {
    private fun result(
        url: String = "https://panel.example.test",
        token: String = "test-token",
        fcm: String? = "test-fcm",
        register: (String, String, String) -> Unit = { _, _, _ -> },
    ) = runBlocking { panelSaveResult(url, token, { fcm }, register) }

    @Test fun saysRegisteredOnlyWhenTheServerAnswered() {
        assertEquals("Saved. This phone is registered with the server.", result())
    }

    @Test fun saysNotRegisteredWhenTheServerFails() {
        val said = result(register = { _, _, _ -> throw IOException("refused") })
        assertTrue(said.startsWith("Saved. Phone not registered"))
    }

    @Test fun nothingIsSentWithoutAnAddressATokenOrAPhoneToken() {
        val register = { _: String, _: String, _: String -> throw AssertionError("sent") }
        listOf(
            result(url = "", register = register),
            result(token = "", register = register),
            result(fcm = null, register = register),
        ).forEach { assertTrue(it.startsWith("Saved. Phone not registered")) }
    }
}
