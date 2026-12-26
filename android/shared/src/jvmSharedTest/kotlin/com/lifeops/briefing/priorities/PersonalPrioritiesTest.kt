package com.lifeops.briefing.priorities

import com.lifeops.briefing.scheduling.PriorityAdvice
import com.lifeops.briefing.scheduling.SavedPreference
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class PersonalPrioritiesTest {
    private val tasks = listOf(PriorityTaskContext("report", "Finish report", 2))
    private val preferences = listOf(SavedPreference("school", "Protect study time"))
    private val advice = PriorityAdvice("report", 1, "You asked to protect study time", setOf("school"))

    @Test fun disabledDoesNotCallModel() {
        var called = false
        val service = PersonalPriorityService(PriorityJudgmentGateway { called = true; listOf(advice) })
        assertEquals(PriorityJudgmentStatus.DISABLED, service.propose(false, tasks, preferences).status)
        assertFalse(called)
    }

    @Test fun worksWithoutModelOrKey() {
        val result = PersonalPriorityService(null).propose(true, tasks, preferences)
        assertEquals(PriorityJudgmentStatus.UNAVAILABLE, result.status)
        assertTrue(result.advice.isEmpty())
    }

    @Test fun onlyEnabledExplicitPreferencesAreSent() {
        var sent: PriorityJudgmentRequest? = null
        val service = PersonalPriorityService(PriorityJudgmentGateway { sent = it; listOf(advice) })
        val result = service.propose(true, tasks, preferences + SavedPreference("forgotten", "Old preference", false))
        assertEquals(preferences, sent!!.preferences)
        assertEquals(listOf(advice), result.advice)
        assertEquals(PriorityJudgmentStatus.AVAILABLE, result.status)
    }

    @Test fun noPreferencesMeansNoPersonalityGuessing() {
        val service = PersonalPriorityService(PriorityJudgmentGateway { error("Must not call") })
        assertEquals(PriorityJudgmentStatus.NO_CONTEXT, service.propose(true, tasks, emptyList()).status)
    }

    @Test fun duplicatePreferenceIdsAreNotSentOrAccepted() {
        var sent: PriorityJudgmentRequest? = null
        val duplicate = SavedPreference("school", "Conflicting value", false)
        val service = PersonalPriorityService(PriorityJudgmentGateway { sent = it; listOf(advice) })
        val result = service.propose(true, tasks, preferences + duplicate + SavedPreference("other", "Keep weekends free"))
        assertEquals(listOf("other"), sent!!.preferences.map { it.id })
        assertTrue(result.advice.isEmpty())
        assertEquals(1, result.rejectedCount)
    }

    @Test fun unsupportedUnknownOutOfRangeAndBlankAdviceAreRejected() {
        val bad = listOf(
            advice.copy(taskId = "unknown"),
            advice.copy(preferenceIds = setOf("imagined")),
            advice.copy(adjustment = 2),
            advice.copy(rationale = " "),
        )
        bad.forEach { candidate ->
            val result = PersonalPriorityService(PriorityJudgmentGateway { listOf(candidate) }).propose(true, tasks, preferences)
            assertTrue(result.advice.isEmpty())
            assertEquals(1, result.rejectedCount)
        }
    }

    @Test fun duplicateSuggestionsCannotAmplifyAnAdjustment() {
        val result = PersonalPriorityService(PriorityJudgmentGateway { listOf(advice, advice) }).propose(true, tasks, preferences)
        assertTrue(result.advice.isEmpty())
        assertEquals(2, result.rejectedCount)
    }

    @Test fun providerFailureFallsBackToSavedPriorities() {
        val result = PersonalPriorityService(PriorityJudgmentGateway { throw IOException("offline") }).propose(true, tasks, preferences)
        assertEquals(PriorityJudgmentStatus.UNAVAILABLE, result.status)
        assertTrue(result.advice.isEmpty())
    }

    @Test fun slowProviderDoesNotBlockScheduling() {
        val result = PersonalPriorityService(PriorityJudgmentGateway { Thread.sleep(10_000); listOf(advice) }, 10)
            .propose(true, tasks, preferences)
        assertEquals(PriorityJudgmentStatus.TIMED_OUT, result.status)
        assertTrue(result.advice.isEmpty())
    }

    @Test fun uncooperativeProviderCannotAccumulateRequestsAfterTimeout() {
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val service = PersonalPriorityService(PriorityJudgmentGateway {
            calls.incrementAndGet()
            while (release.count > 0) {
                try { release.await() } catch (_: InterruptedException) { /* fake provider ignores cancellation */ }
            }
            listOf(advice)
        }, 30)
        try {
            assertEquals(PriorityJudgmentStatus.TIMED_OUT, service.propose(true, tasks, preferences).status)
            assertEquals(PriorityJudgmentStatus.UNAVAILABLE, service.propose(true, tasks, preferences).status)
            assertEquals(1, calls.get())
        } finally {
            release.countDown()
            service.close()
        }
    }

    @Test fun interruptedCallerRetainsInterruptFlag() {
        try {
            Thread.currentThread().interrupt()
            val result = PersonalPriorityService(PriorityJudgmentGateway { Thread.sleep(1_000); listOf(advice) })
                .propose(true, tasks, preferences)
            assertEquals(PriorityJudgmentStatus.UNAVAILABLE, result.status)
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
    }
}
