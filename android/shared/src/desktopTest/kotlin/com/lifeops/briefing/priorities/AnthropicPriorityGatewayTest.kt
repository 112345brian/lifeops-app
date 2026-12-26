package com.lifeops.briefing.priorities

import org.junit.Assert.*
import org.junit.Test

class AnthropicPriorityGatewayTest {
    @Test fun parsesStructuredAdvice() {
        val advice = parsePriorityAdvice("""[{"taskId":"a","adjustment":1,"rationale":"Protect study time","preferenceIds":["study"]}]""")
        assertEquals("a", advice.single().taskId)
        assertEquals(1, advice.single().adjustment)
        assertEquals(setOf("study"), advice.single().preferenceIds)
    }

    @Test fun rejectsCoercedAndOutOfRangeAdjustments() {
        listOf("1.5", "2", "\"1\"").forEach { adjustment ->
            try {
                parsePriorityAdvice("""[{"taskId":"a","adjustment":$adjustment,"rationale":"reason","preferenceIds":["p"]}]""")
                fail("Accepted invalid adjustment $adjustment")
            } catch (_: IllegalArgumentException) { }
        }
    }
}
