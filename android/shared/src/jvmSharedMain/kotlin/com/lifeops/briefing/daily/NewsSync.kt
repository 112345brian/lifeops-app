package com.lifeops.briefing.daily

import com.lifeops.briefing.sync.TaskOp
import com.lifeops.briefing.sync.newsOp
import com.lifeops.briefing.sync.newsValues
import java.time.DayOfWeek

/** Where a device keeps its news settings; [update] lets one writer at a time in. */
interface NewsFile {
    fun update(change: (NewsSettings) -> NewsSettings)
}

private const val ON = "on:"
private const val NAMED = "feed:"
private const val MUTE = "mute:"
private const val WIDGETS = "widgets"
private const val WEEKLY = "weekly"

/** The choices that are not the default, by key. An absent key means the default, sent as "". */
private fun NewsSettings.choices(): Map<String, String> = buildMap {
    switches.forEach { (id, on) -> put(ON + id, if (on) "1" else "0") }
    added.forEach { put(NAMED + it.url, it.name) }
    muted.forEach { put(MUTE + it, "1") }
    // The mark tells "no sources" from "the briefing's".
    widgetSources?.let { put(WIDGETS, "=" + it.sorted().joinToString("\n")) }
    if (weeklyDay != DayOfWeek.SUNDAY) put(WEEKLY, weeklyDay.value.toString())
}

private fun NewsSettings.with(key: String, value: String): NewsSettings = when {
    key.startsWith(ON) -> key.removePrefix(ON).let { id ->
        copy(switches = if (value.isEmpty()) switches - id else switches + (id to (value == "1")))
    }
    key.startsWith(NAMED) -> {
        val url = key.removePrefix(NAMED)
        val others = added.filterNot { it.url == url }
        val safe = feedAddress(url)
        copy(
            added = if (value.isEmpty() || safe != url) others
            else others + NewsSource("added:$url", value, SourceKind.FEED, url, added = true),
        )
    }
    key.startsWith(MUTE) -> key.removePrefix(MUTE).let { if (value.isEmpty()) unmute(it) else mute(it) }
    key == WIDGETS -> copy(
        widgetSources = if (value.isEmpty()) null
        else value.removePrefix("=").split("\n").filter { it.isNotEmpty() }.toSet(),
    )
    key == WEEKLY -> copy(
        weeklyDay = value.toIntOrNull()?.takeIf { it in 1..7 }?.let(DayOfWeek::of) ?: DayOfWeek.SUNDAY,
    )
    else -> this
}

/**
 * This, with what a screen changed from [before] to [after]. Only that is taken
 * over, so a screen still showing older settings undoes nothing that arrived.
 */
fun NewsSettings.edited(before: NewsSettings, after: NewsSettings, now: Long): NewsSettings {
    val was = before.choices()
    val is_ = after.choices()
    var next = this
    (was.keys + is_.keys).filter { was[it] != is_[it] }.forEach { key ->
        // Later than what it replaces, even on a clock that is behind.
        next = next.with(key, is_[key].orEmpty())
            .let { it.copy(stamps = it.stamps + (key to maxOf(now, (stamps[key] ?: 0) + 1))) }
    }
    if (after.deliver != before.deliver) next = next.copy(deliver = after.deliver)
    if (after.minuteOfDay != before.minuteOfDay) next = next.copy(minuteOfDay = after.minuteOfDay)
    if (after.syncOn != before.syncOn) next = next.copy(syncOn = after.syncOn)
    return next
}

private fun NewsSettings.isDefaultSwitch(id: String): Boolean =
    switches[id] == copy(switches = emptyMap()).sources().firstOrNull { it.id == id }?.on

data class NewsSynced(val settings: NewsSettings, val ops: List<TaskOp>)

/** [settings] with what [log] has that is as new, and the operations for what is newer here. */
fun syncNews(settings: NewsSettings, log: Collection<TaskOp>, device: String): NewsSynced {
    if (!settings.syncOn) return NewsSynced(settings, emptyList())
    val theirs = newsValues(log)
    val mine = settings.choices()
    var next = settings
    val ops = mutableListOf<TaskOp>()
    (mine.keys + settings.stamps.keys + theirs.keys).forEach { key ->
        val untouched = key.startsWith(ON) && key !in settings.stamps && settings.isDefaultSwitch(key.removePrefix(ON))
        val own = !untouched && (key in mine || key in settings.stamps)
        // A switch left at its default and never timed is no choice, so it beats none.
        // A choice from before times were kept counts as the oldest there is.
        val at = settings.stamps[key] ?: 1L
        val value = mine[key].orEmpty()
        val there = theirs[key]
        if (own && (there == null || at > there.at)) {
            ops += newsOp(device, at, key, value)
        } else if (there != null && (there.value != value || there.at != settings.stamps[key])) {
            next = next.with(key, there.value).let { it.copy(stamps = it.stamps + (key to there.at)) }
        }
    }
    return NewsSynced(next, ops)
}
