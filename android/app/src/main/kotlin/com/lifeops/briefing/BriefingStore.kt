package com.lifeops.briefing

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.updateAll
import androidx.glance.state.PreferencesGlanceStateDefinition
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.GymRing
import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.NextTasksState
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONObject

/** What the store holds. A missing or unreadable part is null. */
internal data class StoredSummary(
    val briefing: BriefingState?,
    val nextTasks: NextTasksState?,
    val lastFetchedAt: Long?,
    /** A summary has been worked out and can be read, so an empty list means nothing is due. */
    val computed: Boolean,
)

private const val FILE = "lifeops_briefing"
private val COMPUTED_AT = longPreferencesKey("computed_at")
private val MIGRATED = booleanPreferencesKey("widget_state_migrated")

/**
 * The computed summary, kept for the whole app: the screens, the desktop snapshot and every
 * widget read it, with or without a widget placed. Widgets keep only their own display
 * settings. Each change is one atomic read-modify-write, then the widgets are redrawn.
 */
internal object BriefingStore {
    private var opened: Pair<Context, DataStore<Preferences>>? = null

    @Synchronized
    private fun dataStore(context: Context): DataStore<Preferences> {
        val app = context.applicationContext
        opened?.takeIf { it.first === app }?.let { return it.second }
        val store = PreferenceDataStoreFactory.create(
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
            migrations = listOf(WidgetStateMigration(app)),
            produceFile = { app.preferencesDataStoreFile(FILE) },
        )
        opened = app to store
        return store
    }

    fun flow(context: Context): Flow<StoredSummary> = dataStore(context).data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it.summary() }

    suspend fun read(context: Context): StoredSummary = flow(context).first()

    /** A server push. It replaces the briefing but keeps the phone's own YNAB figures. */
    suspend fun persistBriefing(context: Context, state: BriefingState) = change(context) { prefs ->
        // A push cannot bring money back to a phone that has no source of its own.
        val pushed = if (ComputerMoney.available(context)) state else state.withoutMoney()
        putBriefing(prefs, pushed.withLocalYnabFallback(briefingIn(prefs)))
    }

    suspend fun updateBriefing(context: Context, transform: (BriefingState) -> BriefingState) = change(context) { prefs ->
        putBriefing(prefs, transform(briefingIn(prefs) ?: BriefingState.empty()))
    }

    /** A fresh task list, less what was ticked here and not yet confirmed. */
    suspend fun persistNextTasks(context: Context, state: NextTasksState) = change(context) { prefs ->
        // The panel's answers know nothing of what is coming, so what was known stays.
        putNextTasks(prefs, state.copy(
            upcoming = state.upcoming.ifEmpty { nextTasksIn(prefs)?.upcoming.orEmpty() },
            remoteDue = state.remoteDue.ifEmpty { nextTasksIn(prefs)?.remoteDue.orEmpty() },
        ))
    }

    /** The one write that marks the summary as worked out. */
    suspend fun applyTick(context: Context, nextTasks: NextTasksState, merge: (BriefingState) -> BriefingState) =
        change(context) { prefs ->
            val now = System.currentTimeMillis()
            putNextTasks(prefs, nextTasks)
            putBriefing(prefs, merge(briefingIn(prefs) ?: BriefingState.empty()))
            prefs[WidgetKeys.LAST_FETCHED_AT] = now
            prefs[COMPUTED_AT] = now
        }

    /** Changes the gym figures only; the task list is not a fresh one, so it confirms nothing. */
    suspend fun setGym(context: Context, ring: GymRing?) = change(context) { prefs ->
        val next = nextTasksIn(prefs) ?: NextTasksState(tasks = emptyList())
        prefs[WidgetKeys.NEXT_TASKS_JSON] = next.copy(gymRing = ring).toJson()
        val briefing = briefingIn(prefs) ?: BriefingState.empty()
        putBriefing(prefs, briefing.copy(gymLast7d = ring?.gymLast7d, gymTarget = ring?.gymTarget))
    }

    /** Hides a ticked task until the completion is confirmed -- see PendingRemovals. */
    suspend fun removeTask(context: Context, taskId: String) = change(context) { prefs ->
        val current = nextTasksIn(prefs)
        // The title and start are needed to restore the row; an id alone is still maskable.
        val task = current?.tasks?.firstOrNull { it.id == taskId }
            ?: NextTask(id = taskId, title = taskId, start = null)
        PendingRemovals.add(prefs, task, System.currentTimeMillis())
        if (current != null) {
            prefs[WidgetKeys.NEXT_TASKS_JSON] = current.copy(
                tasks = current.tasks.filterNot { it.id == taskId },
                remoteDue = current.remoteDue.filterNot { it.id == taskId },
            ).toJson()
        }
    }

    /** Puts back ticked tasks that were never confirmed. */
    suspend fun restoreExpired(context: Context, nowMillis: Long = System.currentTimeMillis()) {
        var restoredAny = false
        dataStore(context).edit { prefs ->
            val expired = PendingRemovals.takeExpired(prefs, nowMillis)
            val current = nextTasksIn(prefs) ?: return@edit
            val there = current.tasks.map { it.id }.toSet()
            val restored = expired.filterNot { it.id in there }
            if (restored.isEmpty()) return@edit
            prefs[WidgetKeys.NEXT_TASKS_JSON] = current.copy(tasks = current.tasks + restored).toJson()
            restoredAny = true
        }
        if (restoredAny) redraw(context)
    }

    /** Draws every placed widget again; does nothing when there are none. */
    suspend fun redraw(context: Context) {
        try {
            BriefingWidget().updateAll(context)
            com.lifeops.briefing.board.BoardRefresh.redraw(context)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("BriefingStore", "could not redraw the widgets", e)
        }
    }

    private suspend fun change(context: Context, block: (MutablePreferences) -> Unit) {
        dataStore(context).edit { block(it) }
        redraw(context)
    }
}

private fun parseBriefing(raw: String?): BriefingState? =
    raw?.let { runCatching { BriefingState.fromJson(it) }.getOrNull() }

private fun parseNextTasks(raw: String?): NextTasksState? =
    raw?.let { runCatching { NextTasksState.fromJson(it) }.getOrNull() }

private fun briefingIn(prefs: Preferences) = parseBriefing(prefs[WidgetKeys.BRIEFING_JSON])

private fun nextTasksIn(prefs: Preferences) = parseNextTasks(prefs[WidgetKeys.NEXT_TASKS_JSON])

internal fun Preferences.summary(): StoredSummary {
    val briefing = briefingIn(this)
    val nextTasks = nextTasksIn(this)
    return StoredSummary(
        briefing, nextTasks, this[WidgetKeys.LAST_FETCHED_AT],
        computed = this[COMPUTED_AT] != null && briefing != null && nextTasks != null,
    )
}

private fun putBriefing(prefs: MutablePreferences, state: BriefingState) {
    prefs[WidgetKeys.BRIEFING_JSON] = state.toJson()
    state.fetchedAtEpochMillis?.let { prefs[WidgetKeys.LAST_FETCHED_AT] = it }
}

private fun putNextTasks(prefs: MutablePreferences, state: NextTasksState) {
    val now = System.currentTimeMillis()
    val pending = PendingRemovals.readActive(prefs, now)
    val incomingIds = state.tasks.map { it.id }.toSet()
    val confirmedComplete = pending.keys.filterNot { it in incomingIds }.toSet()
    val stillPresent = pending.keys - confirmedComplete
    val confirmedFailed = stillPresent.filter { id -> pending.getValue(id).isPastGrace(now) }.toSet()
    PendingRemovals.clearConfirmed(prefs, confirmedComplete + confirmedFailed)
    val toMask = stillPresent - confirmedFailed
    val shown = if (toMask.isEmpty()) state else state.copy(tasks = state.tasks.filterNot { it.id in toMask })
    prefs[WidgetKeys.NEXT_TASKS_JSON] = shown.toJson()
}

/**
 * The summary used to live in each widget's own state. Takes the newest readable copy of
 * each part; anything the store already has wins.
 */
internal fun migratedFromWidgets(current: Preferences, widgets: List<Preferences>): Preferences {
    val out = current.toMutablePreferences()
    if (WidgetKeys.BRIEFING_JSON !in current) {
        widgets.mapNotNull { briefingIn(it) }.maxByOrNull { it.fetchedAtEpochMillis ?: 0L }
            ?.let { putBriefing(out, it) }
    }
    if (WidgetKeys.NEXT_TASKS_JSON !in current) {
        widgets.mapNotNull { nextTasksIn(it) }.maxByOrNull { it.fetchedAtEpochMillis ?: 0L }
            ?.let { out[WidgetKeys.NEXT_TASKS_JSON] = it.toJson() }
    }
    val pending = JSONObject()
    for (prefs in listOf(current) + widgets) {
        val entries = prefs[WidgetKeys.PENDING_REMOVED_JSON]?.let { runCatching { JSONObject(it) }.getOrNull() } ?: continue
        for (id in entries.keys()) if (!pending.has(id)) pending.put(id, entries.get(id))
    }
    if (pending.length() > 0) out[WidgetKeys.PENDING_REMOVED_JSON] = pending.toString()
    if (COMPUTED_AT !in current && briefingIn(out)?.attentionState != null && nextTasksIn(out) != null) {
        out[COMPUTED_AT] = System.currentTimeMillis()
    }
    out[MIGRATED] = true
    return out.toPreferences()
}

private class WidgetStateMigration(private val context: Context) : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences) = currentData[MIGRATED] != true

    override suspend fun migrate(currentData: Preferences): Preferences = try {
        val widgets = GlanceAppWidgetManager(context).getGlanceIds(BriefingWidget::class.java)
            .map { getAppWidgetState(context, PreferencesGlanceStateDefinition, it) }
        migratedFromWidgets(currentData, widgets)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Left unmarked, so the next start tries again; failing here would break every read.
        Log.w("BriefingStore", "could not read the widget state", e)
        currentData
    }

    override suspend fun cleanUp() = Unit
}
