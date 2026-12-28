package com.lifeops.briefing

import com.lifeops.briefing.ai.AiError
import com.lifeops.briefing.ai.AiProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CategorizePayeeTest {
    private val names = listOf("Eating Out", "Rent")
    private fun ask(payee: String = "Cafe", answer: (String) -> String) =
        categorizePayee(AiProvider { prompt, _ -> answer(prompt) }, payee, -4.5, names)

    @Test
    fun takesOnlyAnAllowedName() {
        assertEquals("Eating Out", ask { "Sure: {\"category\": \"Eating Out\"}" })
        assertNull(ask { "{\"category\": \"Travel\"}" })
        assertNull(ask { "{\"category\": null}" })
        assertNull(ask { "no idea" })
    }

    @Test
    fun aFailedOrOddQuestionIsNoAnswer() {
        assertNull(ask { throw AiError("Empty answer") })
        assertNull(ask(payee = "") { "{}" })
        assertNull(ask(payee = "a\u0000\"b") { "{}" })
    }
}
