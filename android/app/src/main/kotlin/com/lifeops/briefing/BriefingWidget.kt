package com.lifeops.briefing

import android.appwidget.AppWidgetManager
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.Preferences
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Column
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.PhoneCalendar
import com.lifeops.briefing.data.WeatherInfo
import com.lifeops.briefing.data.WidgetDisplayConfig
import com.lifeops.briefing.data.WidgetSection
import com.lifeops.briefing.rules.RuleStore
import com.lifeops.briefing.ui.withLocalTasks
import kotlin.math.min

/**
 * The Glance widget itself: describes what to render for each widget instance.
 *
 * Reads the persisted [BriefingState] (serialized JSON under
 * [WidgetKeys.BRIEFING_JSON]), [NextTasksState] (under
 * [WidgetKeys.NEXT_TASKS_JSON]), and this instance's [WidgetDisplayConfig]
 * (under [WidgetKeys.DISPLAY_CONFIG_JSON], set via WidgetConfigActivity's
 * per-instance widget-configure screen) and renders: markdown-ish bold/plain
 * briefing text, a small stat row, a "received" timestamp, and up to a few
 * upcoming tasks with real checkboxes. Tapping the body (outside a checkbox)
 * opens the control panel.
 *
 * Briefing state is written by [BriefingReceiver] whenever ntfy delivers a
 * "briefing-data" push (push-only, no polling). Next-tasks state is written
 * by [LifeOpsComputeWorker]'s periodic pull and by [CompleteTaskAction]'s
 * immediate update after a checkbox tap.
 */
/** Single GlanceAppWidget shared by every receiver -- the full "LifeOps
 * Briefing" widget AND the single-stat presets (GymWidgetReceiver etc., see
 * BriefingWidgetReceiver.kt) all construct a plain no-arg BriefingWidget().
 * Before any WidgetConfigActivity save has persisted a DISPLAY_CONFIG_JSON
 * for a given instance, [presetDefaultConfig] resolves the right starting
 * layout by asking Android which AppWidgetProvider actually placed THIS
 * specific [GlanceId] -- looked up fresh on every render rather than baked
 * into the class at construction time. That used to be a constructor param
 * threaded through each receiver's `BaseBriefingWidgetReceiver(defaultConfig)`
 * call, which meant (a) the receiver-to-preset mapping was hand-duplicated
 * in two files (here and WidgetPresets.defaultConfigFor, with nothing
 * enforcing they matched), and (b) any OTHER code path that constructed a
 * bare `BriefingWidget()` -- e.g. LifeOpsComputeWorker's background
 * update() calls -- silently got the full-widget default instead of the
 * instance's real preset during the window between a widget being placed
 * and its configure screen being saved. Resolving per-render from the
 * actual placed provider fixes both at once (confirmed 2026-07-13). */
class BriefingWidget : GlanceAppWidget() {

    // Exact (not Responsive's 3 fixed snapshots) so LocalSize.current reports
    // the widget's true continuous placed size -- needed for the LARGE
    // bucket to scale how many upcoming tasks it shows to the actual room
    // available, instead of a placed-larger-than-4x4 widget just showing the
    // same fixed content with dead space below it (2026-07-13).
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        // Only needed as a fallback when nothing's been persisted yet (or
        // the persisted JSON is malformed) -- computed once up front rather
        // than inside provideContent{}, since provideContent's block can
        // recompose repeatedly and this does a cross-process AppWidgetManager
        // lookup that shouldn't run on every recomposition.
        val fallbackConfig = presetDefaultConfig(context, id)
        // Collected inside the composition so a running widget session sees task changes.
        val ownedDao = LifeOpsDatabase.getInstance(context).ownedTaskDao()
        val ownedNow = ownedDao.getAll()
        val ownedFlow = ownedDao.observeAll()
        val routineDao = LifeOpsDatabase.getInstance(context).routineDao()
        val routinesNow = routineDao.getAll()
        val routinesFlow = routineDao.observeAll()
        provideContent {
            val owned by ownedFlow.collectAsState(ownedNow)
            val routines by routinesFlow.collectAsState(routinesNow)
            val prefs = currentState<Preferences>()
            // One malformed persisted field (e.g. a task object missing its
            // required "id") must not blank the ENTIRE widget -- fall back
            // to empty for just that piece rather than letting a JSONException
            // escape provideContent and take down title/text/stats/events too.
            val briefingJson = prefs[WidgetKeys.BRIEFING_JSON]
            val briefing = try {
                if (briefingJson != null) BriefingState.fromJson(briefingJson) else BriefingState.empty()
            } catch (e: org.json.JSONException) {
                BriefingState.empty()
            }
            val nextTasksJson = prefs[WidgetKeys.NEXT_TASKS_JSON]
            val synced = try {
                if (nextTasksJson != null) NextTasksState.fromJson(nextTasksJson) else NextTasksState.empty()
            } catch (e: org.json.JSONException) {
                NextTasksState.empty()
            }
            // Phone events are added at draw time and never persisted, so a
            // moved or unticked one cannot linger.
            val calendarRevision by PhoneCalendar.revision.collectAsState()
            val nextTasks = remember(nextTasksJson, prefs[WidgetKeys.LAST_FETCHED_AT], calendarRevision) {
                PhoneCalendar.addToday(context, synced)
            }
            val configJson = prefs[WidgetKeys.DISPLAY_CONFIG_JSON]
            val config = try {
                if (configJson != null) WidgetDisplayConfig.fromJson(configJson) else fallbackConfig
            } catch (e: org.json.JSONException) {
                fallbackConfig
            }

            // Plain SharedPreferences read (not the per-GlanceId Preferences
            // DataStore above) -- see PhoneWeather.kt: this is a global,
            // phone-wide cache, not per-widget-instance state, written
            // independently of whether the panel is configured at all.
            val phoneWeather = readCachedPhoneWeather(context)

            val ruleLabels = RuleStore(context).labels

            GlanceTheme {
                BriefingContent(briefing, withLocalTasks(nextTasks, owned, planningHours(context)), config, phoneWeather = phoneWeather, ruleLabels = ruleLabels,
                    cadence = socialCadence(routines))
            }
        }
    }
}

/** Resolves which AppWidgetProvider (BriefingWidgetReceiver vs. one of the
 * single-stat presets) actually placed this [id], then looks up its default
 * config via [WidgetPresets] -- the same lookup WidgetConfigActivity does
 * for the configure screen, so both stay in sync automatically. Falls back
 * to the full default if the provider can't be resolved (e.g. a transient
 * AppWidgetManager lookup failure) rather than throwing. */
private suspend fun presetDefaultConfig(context: Context, id: GlanceId): WidgetDisplayConfig {
    val providerClassName = try {
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        AppWidgetManager.getInstance(context).getAppWidgetInfo(appWidgetId)?.provider?.className
    } catch (e: Exception) {
        null
    }
    return WidgetPresets.defaultConfigFor(providerClassName)
}

/** Renders progressively more content as the placed widget size grows --
 * SMALL shows only the status badge (+ severity dots, if left in their
 * default inline position) -- the minimum "am I OK, and what's my next
 * move" signal -- MEDIUM adds the gym/money/coursework tiles + freshness
 * line, LARGE (the 4x3 target size) adds the full briefing paragraph,
 * today's events, and the up-next task list. Every bucket still gets the
 * attention badge -- that's the one thing that must never get squeezed out,
 * no matter how small the widget is resized.
 *
 * [config] (per-widget-instance, set via WidgetConfigActivity) controls
 * which of the 7 [WidgetSection]s show, in what order, and at what
 * font/icon scale -- see [WidgetDisplayConfig]'s docstring. Existing
 * size-bucket gating (what fits at this placed size) and the config's
 * user-visibility (what the user wants to see) combine with a plain AND:
 * a section only ever renders if the bucket allows it here AND the user
 * hasn't hidden it. */
@Composable
internal fun BriefingContent(
    state: BriefingState,
    nextTasks: NextTasksState,
    config: WidgetDisplayConfig = WidgetDisplayConfig.default(),
    // The phone's own directly-fetched NOAA reading (see PhoneWeather.kt) --
    // independent of the server entirely, so this is now the PRIMARY weather
    // source; nextTasks.weather (server, ~15-min refresh) and state's own
    // weather fields (server, once/day) are progressively staler fallbacks.
    phoneWeather: WeatherInfo? = null,
    ruleLabels: Map<String, String> = emptyMap(),
    cadence: SocialCadence = SocialCadence(),
) = CompositionLocalProvider(LocalRuleLabels provides ruleLabels, LocalSocialCadence provides cadence) {
    @Suppress("NAME_SHADOWING")
    val state = quietGym(state, nextTasks.gymRing)
    if (config.comboGrid) {
        ComboGridContent(state, nextTasks, config, phoneWeather)
        return@CompositionLocalProvider
    }
    val placedSize = LocalSize.current
    val bucket = bucketFor(placedSize)
    val plan = sectionPlan(config.sectionOrder, config.hiddenSections, bucket)
    val dotsInline = plan.dotsInline
    val showBadge = plan.showBadge
    val renderableOrder = plan.sections
    // Badge hidden AND exactly one section left to show -- this single
    // tile IS the entire widget (a single-stat preset like "LifeOps
    // Weather"), so it should fill and center in the widget's actual
    // placed space rather than keep the fixed compact width meant for
    // sharing a row with 2-3 siblings on the full combo widget. Computed
    // here (not inside the Column below) so the Column's own padding can
    // react to it too -- a single-stat preset's true 1x1 footprint (e.g.
    // 70dp) has much less room to give away than the full widget's, and
    // the flat 12dp padding this Column used unconditionally was eating
    // enough of that footprint to clip the 48dp gym ring against its own
    // edge (confirmed 2026-07-14, live device: "getting clipped by an
    // invisible border").
    val solo = !showBadge && renderableOrder.size == 1
    val scale = effectiveWidgetScale(placedSize, config, solo = solo)
    val outerPadding = when {
        // Solo presets should use the whole launcher cell. Their tile/card
        // children already own their internal padding; adding a root inset
        // makes the widget look undersized next to native widgets.
        solo -> 0.dp
        bucket == WidgetSizeBucket.SMALL -> 4.dp
        else -> 8.dp
    }
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .then(if (solo) GlanceModifier else GlanceModifier.cornerRadius(22.dp).background(Sign.Screen))
            .padding(outerPadding)
            .clickable(actionRunCallback<OpenPanelAction>()),
    ) {
        // Gated behind the "Severity dots" toggle, not unconditional --
        // singleStat() presets (e.g. "LifeOps Weather") hide every section
        // including SEVERITY_DOTS, but this call used to run regardless,
        // so a weather-only widget still showed an unexplained "FUCKED"
        // badge about unrelated coursework/money severity with no dots to
        // give it context (confirmed 2026-07-13, live device: user's
        // weather-only widget said "FUCKED" for no visible reason).
        // SMALL used to hard-stop right here, showing ONLY the badge --
        // correct for the full 7-section widget shrunk down, wrong for a
        // single-stat preset (e.g. "LifeOps Gym"), whose entire purpose is
        // showing its one compact tile even at the smallest size Android
        // allows. TILE_SECTIONS (gym/money/coursework/sleep) are already
        // ~100dp-wide-or-less single-row tiles, so they're let through at
        // SMALL below; the richer/wider sections (paragraph, events,
        // up-next, weather, social) still require at least MEDIUM via
        // their own bucket checks (confirmed 2026-07-13: a placed preset
        // widget couldn't be resized down to its declared 2x1 minimum
        // because this branch discarded its only content at that size).
        // Not shown at SMALL -- no room for it, and it's about the
        // paragraph specifically, which never renders below MEDIUM anyway.
        // Shared height budget across every dynamic (unboundedly-sized) list
        // section enabled in THIS instance -- see allocateDynamicListCounts's
        // docstring for why this must be computed ONCE, jointly, rather than
        // each section (as TODAY_EVENTS/NOTABLE_EVENTS/UP_NEXT each
        // independently would) assuming it alone owns all the extra height.
        // NOTABLE_EVENTS also participates when solo at MEDIUM+ (its own
        // dedicated "LifeOps Events" preset, not sharing room with anything
        // else) -- not at SMALL, where NotableEventsSection collapses to a
        // single compact line with no list/budget involved at all.
        val heightDp = LocalSize.current.height.value.toInt()
        val dynamicSpecs = buildList {
            if (bucket == WidgetSizeBucket.LARGE && WidgetSection.TODAY_EVENTS in renderableOrder &&
                nextTasks.events.isNotEmpty()) {
                add(DynamicListSpec(WidgetSection.TODAY_EVENTS, nextTasks.events.size,
                    EVENT_ROW_HEIGHT_DP, MIN_EVENTS_SHOWN, EVENTS_HARD_CEILING))
            }
            if (WidgetSection.NOTABLE_EVENTS in renderableOrder && state.notableEvents.isNotEmpty() &&
                (bucket == WidgetSizeBucket.LARGE || (solo && bucket != WidgetSizeBucket.SMALL))) {
                add(DynamicListSpec(WidgetSection.NOTABLE_EVENTS, state.notableEvents.size,
                    EVENT_ROW_HEIGHT_DP, MIN_EVENTS_SHOWN, EVENTS_HARD_CEILING))
            }
            if (bucket == WidgetSizeBucket.LARGE && WidgetSection.UP_NEXT in renderableOrder &&
                nextTasks.tasks.isNotEmpty()) {
                val ceiling = listOfNotNull(config.maxTasksOverride, MAX_TASKS_HARD_CEILING).min()
                add(DynamicListSpec(WidgetSection.UP_NEXT, nextTasks.tasks.size,
                    TASK_ROW_HEIGHT_DP, MIN_TASKS_SHOWN, ceiling))
            }
        }
        val dynamicListCounts = allocateDynamicListCounts(
            heightDp - signChromeDp(state, bucket, dynamicSpecs.size), dynamicSpecs, reserveForStaleIndicator = state.fetchedAtEpochMillis != null)

        if (showBadge) {
            // The base layout assumes each list's minimum rows; a shorter or empty one leaves room.
            val listSpare = listOf(
                Triple(WidgetSection.TODAY_EVENTS, MIN_EVENTS_SHOWN, EVENT_ROW_HEIGHT_DP),
                Triple(WidgetSection.UP_NEXT, MIN_TASKS_SHOWN, TASK_ROW_HEIGHT_DP),
                Triple(WidgetSection.NOTABLE_EVENTS, MIN_EVENTS_SHOWN, EVENT_ROW_HEIGHT_DP),
            ).filter { it.first in renderableOrder }
                .sumOf { (section, min, row) -> (min - (dynamicListCounts[section] ?: 0)) * row }
            val spare = heightDp - signChromeDp(state, bucket, dynamicSpecs.size) - LARGE_BASE_HEIGHT_DP + listSpare -
                (if (state.fetchedAtEpochMillis != null) STALE_INDICATOR_RESERVED_DP else 0)
            AttentionHeader(state, compact = bucket == WidgetSizeBucket.SMALL,
                showInlineDots = dotsInline, scale = scale,
                reasonLines = bucket == WidgetSizeBucket.LARGE,
                signLines = state.nudges.take(
                    nudgeLineCount(bucket, heightDp, spare, renderableOrder, state.nudges.size)))
        }

        for (group in plan.groups) {
            if (group.size > 1) {
                TileRow(group, state, nextTasks.gymRing, scale, config = config)
                continue
            }
            when (val section = group.first()) {
                WidgetSection.SEVERITY_DOTS -> StandaloneSeverityDots(state.reasons, scale)
                WidgetSection.GYM_RING, WidgetSection.MONEY_TILE, WidgetSection.COURSEWORK_TILE,
                WidgetSection.SLEEP_TILE ->
                    SoloableTileRow(section, state, nextTasks.gymRing, scale, solo, config)
                WidgetSection.BRIEFING_PARAGRAPH -> {
                    val text = state.text
                    if (bucket == WidgetSizeBucket.LARGE && text != null) BriefingParagraph(text, scale)
                }
                WidgetSection.TODAY_EVENTS ->
                    if (bucket == WidgetSizeBucket.LARGE && nextTasks.events.isNotEmpty()) {
                        EventsSection(nextTasks.events,
                            dynamicListCounts[WidgetSection.TODAY_EVENTS] ?: MIN_EVENTS_SHOWN)
                    }
                WidgetSection.NOTABLE_EVENTS ->
                    // No isNotEmpty() gate -- NotableEventsSection renders
                    // its own empty state now (see its doc), so an empty
                    // list still shows "Nothing scheduled"/"None" instead of
                    // this branch skipping the section (and the standalone
                    // "LifeOps Events" solo preset rendering nothing at all).
                    if (bucket == WidgetSizeBucket.LARGE || solo) {
                        NotableEventsSection(state.notableEvents,
                            dynamicListCounts[WidgetSection.NOTABLE_EVENTS] ?: MIN_EVENTS_SHOWN, scale)
                    }
                WidgetSection.UP_NEXT ->
                    if (bucket == WidgetSizeBucket.LARGE && nextTasks.tasks.isNotEmpty()) {
                        UpNextSection(nextTasks.tasks,
                            dynamicListCounts[WidgetSection.UP_NEXT] ?: MIN_TASKS_SHOWN)
                    }
                WidgetSection.WEATHER -> {
                    val w = widgetWeather(phoneWeather, nextTasks, state)
                    val temperatureF = w.temperatureF
                    if (temperatureF != null) {
                        // fillMaxSize() when solo (this card IS the entire
                        // widget) so the blue background actually fills the
                        // real placed area instead of just wrapping its own
                        // content height and leaving dead space around it
                        // (confirmed 2026-07-13: "keep the blue shit as
                        // filled out to 2x1 as you can"); a plain top margin
                        // otherwise, when it's sharing the widget with a
                        // badge/other sections above it.
                        WeatherCard(
                            temperatureF, w.highF, w.lowF, w.condition,
                            scale,
                            modifier = if (solo) GlanceModifier.fillMaxSize() else GlanceModifier.padding(top = 4.dp),
                            appPackage = config.weatherAppPackage)
                    } else if (solo) {
                        NoDataTile("WEATHER", scale)
                    }
                }
                WidgetSection.SOCIAL ->
                    if (state.partnerDaysSince != null || state.friendDaysSince != null) {
                        // Stacked only for the standalone "LifeOps Social"
                        // preset (solo) -- the two chips side by side needed
                        // real width to avoid crowding, so the widget
                        // defaulted wider than gym/money/etc; stacking them
                        // lets it go back to that same narrow 2x1 footprint
                        // instead (confirmed 2026-07-13: "friends and social
                        // widgets should stack on each other ... could easily
                        // just be a 2x1"). The full combo widget keeps the
                        // existing side-by-side row -- it's tuned to fit a
                        // lot of vertical content already, and stacking
                        // there would cost an extra row it doesn't need.
                        SocialSection(state, scale, stacked = solo)
                    } else if (solo) {
                        NoDataTile("SOCIAL", scale)
                    }
            }
        }
        if (bucket != WidgetSizeBucket.SMALL && state.fetchedAtEpochMillis != null) {
            StaleIndicator(state.fetchedAtEpochMillis)
        }
    }
}
