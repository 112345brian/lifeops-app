package com.lifeops.briefing.news

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.glance.appwidget.updateAll
import com.lifeops.briefing.DailyBriefingStore
import com.lifeops.briefing.WidgetConfigStore
import com.lifeops.briefing.daily.HeadlineCache
import com.lifeops.briefing.daily.HttpDownload
import com.lifeops.briefing.daily.NewsReader
import com.lifeops.briefing.daily.webReader
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/** The headlines this phone keeps for its widgets. */
internal object HeadlineStore {
    /** Moves when what the widgets show may have, so that a running one reads again. */
    val version = MutableStateFlow(0)

    private fun prefs(context: Context) = context.getSharedPreferences("lifeops_headlines", Context.MODE_PRIVATE)

    fun read(context: Context) = HeadlineCache.fromJson(prefs(context).getString("cache", null))

    fun write(context: Context, cache: HeadlineCache) = prefs(context).edit().putString("cache", cache.toJson()).apply()
}

internal fun newsPlaced(context: Context): Boolean = AppWidgetManager.getInstance(context)
    ?.getAppWidgetIds(ComponentName(context, NewsWidgetReceiver::class.java))?.isNotEmpty() == true

internal suspend fun redrawNews(context: Context) {
    HeadlineStore.version.update { it + 1 }
    NewsWidget().updateAll(context)
}

internal suspend fun refreshHeadlinesIfDue(
    context: Context,
    placed: Boolean = newsPlaced(context),
    reader: NewsReader? = null,
    now: Instant = Instant.now(),
) {
    if (!placed) return
    withContext(Dispatchers.IO) {
        val settings = DailyBriefingStore.settings(context)
        val cache = HeadlineStore.read(context)
        if (!cache.due(settings, now)) return@withContext
        val next = cache.refreshed(
            settings, reader ?: webReader(HttpDownload, WidgetConfigStore.getGuardianKey(context), now, weekly = false), now,
        )
        if (next != cache) HeadlineStore.write(context, next)
    }
    // Also when nothing was read: headlines age out and words are muted meanwhile.
    redrawNews(context)
}

/** Opens a story, or null for anything but a web address: feeds are not trusted. */
internal fun openStory(url: String): Intent? {
    val uri = Uri.parse(url)
    if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.host.isNullOrEmpty()) return null
    return Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
