package com.lifeops.briefing.news

import com.lifeops.briefing.data.WidgetDisplayConfig
import com.lifeops.briefing.WidgetKeys
import com.lifeops.briefing.BriefingWidget
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.GlanceAppWidgetManager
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

    /** Keeps the headlines, and has them read again at the next tick. */
    fun expire(context: Context) = write(context, read(context).copy(fetchedAt = null))

    fun write(context: Context, cache: HeadlineCache) = prefs(context).edit().putString("cache", cache.toJson()).apply()
}

/** Whether anything on a home screen shows headlines: the News widget, or a news cell. */
internal suspend fun newsPlaced(context: Context): Boolean {
    val own = AppWidgetManager.getInstance(context)
        ?.getAppWidgetIds(ComponentName(context, NewsWidgetReceiver::class.java))?.isNotEmpty() == true
    return own || GlanceAppWidgetManager(context).getGlanceIds(BriefingWidget::class.java).any { id ->
        val saved = getAppWidgetState(context, PreferencesGlanceStateDefinition, id)[WidgetKeys.DISPLAY_CONFIG_JSON]
        val config = saved?.let { runCatching { WidgetDisplayConfig.fromJson(it) }.getOrNull() }
        config?.showsHeadline == true
    }
}

internal suspend fun redrawNews(context: Context) {
    // Task widgets first, so that a fault in News cannot hold them back.
    HeadlineStore.version.update { it + 1 }
    BriefingWidget().updateAll(context)
    NewsWidget().updateAll(context)
}

internal suspend fun refreshHeadlinesIfDue(
    context: Context,
    placed: Boolean? = null,
    reader: NewsReader? = null,
    now: Instant = Instant.now(),
) {
    if (!(placed ?: newsPlaced(context))) return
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
