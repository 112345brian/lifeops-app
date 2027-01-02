package com.lifeops.briefing

import com.lifeops.briefing.routines.observeRoutines
import com.lifeops.briefing.routines.routines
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
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.tasteSettings
import com.lifeops.briefing.scheduling.DueBadges
import com.lifeops.briefing.scheduling.eventRank
import com.lifeops.briefing.scheduling.pickUpcoming
import com.lifeops.briefing.scheduling.rankedTasks
import com.lifeops.briefing.scheduling.stillOn
import com.lifeops.briefing.scheduling.topKeepingOrder
import com.lifeops.briefing.scheduling.upcomingEvents
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import com.lifeops.briefing.data.PhoneCalendar
import com.lifeops.briefing.data.WeatherInfo
import com.lifeops.briefing.data.WidgetDisplayConfig
import com.lifeops.briefing.data.WidgetSection
import com.lifeops.briefing.rules.RuleStore
import kotlin.math.min

/**
 * The Glance widget itself: describes what to render for each widget instance.
 *
 * Reads the app-wide [BriefingState] and [NextTasksState] from
 * [BriefingStore], and this instance's [WidgetDisplayConfig]
 * (under [WidgetKeys.DISPLAY_CONFIG_JSON], set via WidgetConfigActivity's
 * per-instance widget-configure screen) and renders: markdown-ish bold/plain
 * briefing text, a small stat row, a "received" timestamp, and up to a few
 * upcoming tasks with a circle to tick each one. Tapping the body (outside a checkbox)
 * opens the control panel.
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
        val routineDb = LifeOpsDatabase.getInstance(context)
        val routinesNow = routineDb.routines()
        val routinesFlow = routineDb.observeRoutines()
        // The summary is app-wide, so a newly placed widget shows it at once.
        val summaryFlow = BriefingStore.flow(context)
        val summaryNow = BriefingStore.read(context)
        // Read once for each drawing: which tags mark an event as important.
        val tagSettings = runCatching { LifeOpsDatabase.getInstance(context).tasteSettings() }.getOrDefault(emptyMap())
        provideContent {
            val summary by summaryFlow.collectAsState(summaryNow)
            val owned by ownedFlow.collectAsState(ownedNow)
            val routines by routinesFlow.collectAsState(routinesNow)
            val prefs = currentState<Preferences>()
            // An unreadable part is empty on its own, so the rest still draws.
            val briefing = summary.briefing ?: BriefingState.empty()
            val synced = summary.nextTasks ?: NextTasksState.empty()
            // Phone events are added at draw time and never persisted, so a
            // moved or unticked one cannot linger.
            val calendarRevision by PhoneCalendar.revision.collectAsState()
            val nextTasks = remember(synced, summary.lastFetchedAt, calendarRevision) {
                PhoneCalendar.addToday(context, synced, tagSettings = tagSettings)
            }
            val configJson = prefs[WidgetKeys.DISPLAY_CONFIG_JSON]
            // Drawn without what is switched off, even before the figures are worked out again.
            val off = routines.filter { it.off }.map { it.id }.toSet()
            val config = try {
                if (configJson != null) WidgetDisplayConfig.fromJson(configJson) else fallbackConfig
            } catch (e: org.json.JSONException) {
                fallbackConfig
            }

            // Plain SharedPreferences read -- see PhoneWeather.kt: a phone-wide cache, written
            // independently of whether the panel is configured at all.
            val phoneWeather = readCachedPhoneWeather(context)

            val ruleLabels = RuleStore(context).labels

            GlanceTheme {
                val hours = planningHours(context)
                val busy = upcomingBusy(context)
                val flowSavvy = WidgetConfigStore.getFlowSavvyBaseUrl(context) != null &&
                    WidgetConfigStore.getFlowSavvyToken(context) != null
                    val ticked = justDone(prefs, System.currentTimeMillis()).mapTo(HashSet()) { it.id }
                    val badges = remember(owned, synced, hours, busy, ticked) {
                    phoneDueBadges(owned, synced, hours, busy, ticked)
                }
                WithTonight(context) {
                    BriefingContent(briefing.withoutRoutines(off).ranked(owned, hours, busy, flowSavvy),
                        // With the ticked rows still in it, so the last one keeps its Undo.
                        withLocalTasks(nextTasks.withoutRoutines(off), owned, hours, busy = busy).keepingTicked(prefs),
                        config, phoneWeather = phoneWeather, ruleLabels = ruleLabels, cadence = socialCadence(routines),
                        badges = badges)
                }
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
    badges: DueBadges = DueBadges(),
) = CompositionLocalProvider(
    LocalRuleLabels provides ruleLabels, LocalSocialCadence provides cadence, LocalDueBadges provides badges,
    LocalSnapshotFetchedAt provides state.fetchedAtEpochMillis,
) {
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

    // One task and one event before more of either: see shared's Upcoming.kt.
    val now = System.currentTimeMillis()
    val zone = ZoneId.systemDefault()
    val done = justDone(currentState<Any?>() as? Preferences, now)
    val doneIds = done.mapTo(HashSet()) { it.id }
    val enabled = sectionPlan(config.sectionOrder, config.hiddenSections).sections
    val today = stillOn(nextTasks.events, nextTasks.upcoming, Instant.ofEpochMilli(now), zone)
    val coming = if (WidgetSection.NOTABLE_EVENTS in enabled) state.notableEvents else emptyList()
    val events = upcomingEvents(if (WidgetSection.TODAY_EVENTS in enabled) today else emptyList(), coming,
        LocalDate.now(zone))
    // The ticked rows go back where they were, so that Undo does not move.
    val tasks = withJustDone(rankedTasks(nextTasks.tasks.filterNot { it.id in doneIds }, now), done)
    val shownNext = nextTasks.copy(tasks = tasks, events = today)
    val both = WidgetSection.UP_NEXT in enabled && tasks.any { it.id !in doneIds } && events.isNotEmpty()
    val holder = if (!both) null else {
        val best = topKeepingOrder(events, 1) { eventRank(it.priority) }.first()
        if (best in coming) WidgetSection.NOTABLE_EVENTS else WidgetSection.TODAY_EVENTS
    }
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
            .then(if (solo) GlanceModifier else GlanceModifier.cornerRadius(WIDGET_OUTER_RADIUS_DP.dp).background(Sign.Screen))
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
        // Nothing here can be measured or scrolled, so height is shared out up front, in the
        // configured order, and a section with no room is left out whole.
        val fontScale = systemFontScale()
        val heightDp = placedSize.height.value.toInt()
        val stale = if (bucket != WidgetSizeBucket.SMALL && state.fetchedAtEpochMillis != null)
            lineDp(DEFAULT_SP, fontScale) else 0
        val header = if (showBadge) headerDp(state, bucket, scale, fontScale) else 0
        val available = heightDp - outerPadding.value.toInt() * 2 - header - stale
        val measured = SectionHeights(state, shownNext, config, bucket, solo, scale, fontScale,
            placedSize.width.value.toInt(), widgetWeather(phoneWeather, nextTasks, state).temperatureF != null,
            holder.takeIf { bucket != WidgetSizeBucket.SMALL })
        // The tasks and events keep their own sections where both fit; else they share one list.
        var groups = plan.groups
        // A lone section is the whole widget and sizes itself to it.
        var fitted = fitBlocks(if (solo) Int.MAX_VALUE / 2 else available, groups.map(measured::of))
        fun missing(section: WidgetSection) = groups.indexOfFirst { section in it }.let {
            it < 0 || fitted.fits[it] == null
        }
        val merged = holder != null &&
            (bucket == WidgetSizeBucket.SMALL || missing(WidgetSection.UP_NEXT) || missing(holder))
        val tallPair = available >= TALL_PAIR_DP
        if (merged) {
            val own = setOf(WidgetSection.UP_NEXT, WidgetSection.TODAY_EVENTS, WidgetSection.NOTABLE_EVENTS)
            val rest = renderableOrder.filterNot { it in own }
            // At the smallest size the list goes first; elsewhere where the first of them was.
            val at = if (bucket == WidgetSizeBucket.SMALL) 0 else
                enabled.takeWhile { it !in own }.count { it in rest }
            groups = groupSectionsForRendering(rest.take(at) + WidgetSection.UP_NEXT + rest.drop(at))
            fitted = fitBlocks(available, groups.map {
                if (WidgetSection.UP_NEXT in it) pairBlock(tasks.size + events.size, tallPair, scale, fontScale)
                else measured.of(it)
            })
        }

        if (showBadge) {
            // Nudges only get what nothing else took.
            val boxDp = if (isQuietSign(state, emptyList())) NUDGE_BOX_DP else 0
            val nudges = nudgeLineCount(bucket, heightDp, fitted.spareDp - boxDp, renderableOrder, state.nudges.size)
                .coerceAtMost(((fitted.spareDp - boxDp) / lineDp(12f * scale, fontScale)).coerceAtLeast(0))
            AttentionHeader(state, compact = bucket == WidgetSizeBucket.SMALL,
                showInlineDots = dotsInline, scale = scale,
                reasonLines = bucket == WidgetSizeBucket.LARGE,
                signLines = state.nudges.take(nudges))
        }

        groups.forEachIndexed { index, group ->
            val fit = fitted.fits[index] ?: return@forEachIndexed
            if (group.size > 1) {
                TileRow(group, state, nextTasks.gymRing, scale, config = config, compact = fit.compact)
                return@forEachIndexed
            }
            if (merged && group.first() == WidgetSection.UP_NEXT) {
                UpcomingPanel(pickUpcoming(tasks, events, fit.rows, now, doneIds), tasks, done, tallPair, scale,
                    placedSize.width.value, badges = !showBadge)
                return@forEachIndexed
            }
            when (val section = group.first()) {
                WidgetSection.NEWS -> Unit // a Combo cell only
                WidgetSection.SEVERITY_DOTS -> StandaloneSeverityDots(state.reasons, scale)
                WidgetSection.GYM_RING, WidgetSection.MONEY_TILE, WidgetSection.COURSEWORK_TILE,
                WidgetSection.SLEEP_TILE ->
                    SoloableTileRow(section, state, nextTasks.gymRing, scale, solo, config, compact = fit.compact)
                WidgetSection.BRIEFING_PARAGRAPH -> {
                    val text = state.text
                    if (bucket == WidgetSizeBucket.LARGE && text != null) BriefingParagraph(text, scale)
                }
                WidgetSection.TODAY_EVENTS ->
                    if ((bucket == WidgetSizeBucket.LARGE || holder == section) && today.isNotEmpty()) {
                        EventsSection(today, fit.rows)
                    }
                WidgetSection.NOTABLE_EVENTS ->
                    // No isNotEmpty() gate -- NotableEventsSection renders
                    // its own empty state now (see its doc), so an empty
                    // list still shows "Nothing scheduled"/"None" instead of
                    // this branch skipping the section (and the standalone
                    // "LifeOps Events" solo preset rendering nothing at all).
                    if (bucket == WidgetSizeBucket.LARGE || solo || holder == section) {
                        NotableEventsSection(state.notableEvents,
                            if (solo) maxOf(fit.rows, soloEventRows(heightDp, scale, fontScale)) else fit.rows, scale)
                    }
                WidgetSection.UP_NEXT ->
                    if (bucket != WidgetSizeBucket.SMALL && tasks.isNotEmpty()) {
                        UpNextSection(tasks, fit.rows, done, badges = !showBadge)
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
                        // The gap is on a wrapper: on the card itself its background would fill it.
                        Column(if (solo) GlanceModifier.fillMaxSize() else GlanceModifier.fillMaxWidth().padding(top = 4.dp)) {
                            WeatherCard(
                                temperatureF, w.highF, w.lowF, w.condition,
                                scale,
                                modifier = if (solo) GlanceModifier.fillMaxSize() else GlanceModifier.fillMaxWidth(),
                                // Alone, the card is the widget's own edge.
                                cornerRadiusDp = (if (solo) WIDGET_OUTER_RADIUS_DP else WIDGET_INNER_RADIUS_DP).dp,
                                appPackage = config.weatherAppPackage,
                                compact = fit.compact || bucket == WidgetSizeBucket.SMALL)
                        }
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
