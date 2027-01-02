package com.lifeops.briefing.news

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceTheme
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.hasText
import com.lifeops.briefing.DailyBriefingStore
import com.lifeops.briefing.daily.NewsItem
import com.lifeops.briefing.daily.NewsReader
import com.lifeops.briefing.daily.NewsSettings
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

private val NOW = Instant.parse("2026-12-31T12:00:00Z")
private val STORY = NewsItem("kagi", "Kagi News", "Bridge reopens", "https://e.test/a", NOW.minusSeconds(60))

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NewsWidgetTest {
    private val context get() = RuntimeEnvironment.getApplication()

    private fun onlyKagi() = DailyBriefingStore.edit(context, NewsSettings(), NewsSettings(widgetSources = setOf("kagi")))

    @Test fun nothingIsFetchedWithoutAPlacedWidget() = runBlocking {
        onlyKagi()
        refreshHeadlinesIfDue(context, placed = false, reader = { throw AssertionError("read") }, now = NOW)
        assertNull(HeadlineStore.read(context).fetchedAt)
    }

    @Test fun aPlacedWidgetReadsAndKeepsHeadlinesForTwoHours() = runBlocking {
        onlyKagi()
        var reads = 0
        val reader = NewsReader { reads++; listOf(STORY) }
        refreshHeadlinesIfDue(context, placed = true, reader = reader, now = NOW)
        refreshHeadlinesIfDue(context, placed = true, reader = reader, now = NOW.plusSeconds(60))
        assertEquals(1, reads)
        assertEquals(listOf("Bridge reopens"), HeadlineStore.read(context).items.map { it.title })
    }

    @Test fun rowsFollowHeight() {
        assertEquals(1, headlineRows(40f, 1f))
        assertTrue(headlineRows(110f, 1f) < headlineRows(250f, 1f))
        assertTrue(headlineRows(250f, 2f) <= headlineRows(250f, 1f))
        assertEquals(1, headlineRows(0f, 2f))
    }

    @Test fun onlyWebLinksOpen() {
        assertNotNull(openStory("https://e.test/a"))
        assertNotNull(openStory("HTTP://e.test/a"))
        assertNull(openStory("javascript:alert(1)"))
        assertNull(openStory("file:///x"))
        assertNull(openStory(""))
    }

    @Test fun headlinesShowWithTheirSource() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(250.dp, 200.dp))
        provideComposable { GlanceTheme { NewsContent(listOf(STORY), hasSources = true) } }
        onNode(hasText("Bridge reopens")).assertExists()
        onNode(hasText("Kagi News")).assertExists()
    }

    @Test fun noSourceSaysToTurnOneOn() = runGlanceAppWidgetUnitTest {
        setContext(context)
        provideComposable { GlanceTheme { NewsContent(emptyList(), hasSources = false) } }
        onNode(hasText("Turn on a news source")).assertExists()
    }

    @Test fun nothingLeftSaysSo() = runGlanceAppWidgetUnitTest {
        setContext(context)
        provideComposable { GlanceTheme { NewsContent(emptyList(), hasSources = true) } }
        onNode(hasText("Nothing new")).assertExists()
    }

    @Test fun aVeryShortWidgetDropsTheSourceRatherThanCuttingIt() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(250.dp, 40.dp))
        provideComposable { GlanceTheme { NewsContent(listOf(STORY), hasSources = true) } }
        onNode(hasText("Bridge reopens")).assertExists()
        onNode(hasText("Kagi News")).assertDoesNotExist()
    }

    @Test fun beforeTheFirstFetchItSaysItIsWaiting() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(250.dp, 110.dp))
        provideComposable { GlanceTheme { NewsContent(emptyList(), hasSources = true, read = false) } }
        onNode(hasText("Waiting for headlines")).assertExists()
    }

    @Test fun aNewKeyMakesTheHeadlinesDue() = runBlocking {
        onlyKagi()
        refreshHeadlinesIfDue(context, placed = true, reader = { listOf(STORY) }, now = NOW)
        HeadlineStore.expire(context)
        assertNull(HeadlineStore.read(context).fetchedAt)
        assertEquals(1, HeadlineStore.read(context).items.size)
    }
}
