package com.lifeops.briefing.board

import com.lifeops.briefing.DailyBriefingStore
import com.lifeops.briefing.daily.unmutedTitles
import android.content.Context
import android.util.Log
import com.lifeops.briefing.BriefingStore
import com.lifeops.briefing.WidgetConfigStore
import com.lifeops.briefing.WidgetKeys
import com.lifeops.briefing.authenticatedUrl
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.PhoneCalendar
import com.lifeops.briefing.fetchOneShotLocation
import com.lifeops.briefing.hasLocationPermission
import com.lifeops.briefing.httpRequest
import com.lifeops.briefing.planningHours
import com.lifeops.briefing.readCachedPhoneWeather
import com.lifeops.briefing.reportWeatherIfDue
import com.lifeops.briefing.rules.RoutineRules
import com.lifeops.briefing.scheduling.mergeCalendar
import com.lifeops.briefing.upcomingBusy
import com.lifeops.briefing.withLocalTasks
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Older than this, a travel time is no longer shown: it would pass as current. */
private const val COMMUTE_SHOWN_MS = 45 * 60_000L
private const val COMMUTE_FRESH_MS = 10 * 60_000L
private const val NEWS_FRESH_MS = 50 * 60_000L
private const val LOCATION_FRESH_MS = 10 * 60_000L
private const val TAG = "BoardData"

/** Gathers what a board looks at from this phone, and fetches what only the network has. */
object BoardData {
    val resolver = BoardResolver()

    suspend fun view(
        context: Context,
        board: Board,
        now: LocalDateTime = LocalDateTime.now(),
        pretendAt: Place? = null,
    ): BoardView = withContext(Dispatchers.IO) {
        val moment = moment(context, now).let { if (pretendAt != null) it.copy(location = pretendAt.point) else it }
        resolver.resolve(board, moment, fetched(context))
    }

    suspend fun moment(context: Context, now: LocalDateTime = LocalDateTime.now()): Moment {
        val zone = ZoneId.systemDefault()
        fun local(millis: Long) = LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), zone)
        val at = now.atZone(zone).toInstant()
        val stored = part("the synced tasks") { BriefingStore.read(context) }
        val synced = stored?.nextTasks ?: NextTasksState.empty()
        val briefing = stored?.briefing
        val events = part("the calendar") {
            mergeCalendar(PhoneCalendar.ahead(context, now.toLocalDate(), 15), synced.upcoming)
                .map { BoardEvent(it.title, local(it.span.start.toEpochMilli()), local(it.span.end.toEpochMilli())) }
                .sortedBy { it.start }
        }.orEmpty()
        val tasks = part("tasks") {
            val owned = LifeOpsDatabase.getInstance(context).ownedTaskDao().getAll()
            val placed = withLocalTasks(synced, owned, planningHours(context), at.toEpochMilli(), busy = upcomingBusy(context))
                .tasks.associate { it.id to it.start }
            fun start(text: String?) = text?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() }
            val mine = owned.map { it.id }.toSet()
            owned.filterNot { it.completed }.map {
                BoardTask(it.title, it.deadlineEpochMillis?.let(::local), start(placed[it.id]), it.priority, it.id)
            } + synced.tasks.filterNot { it.id in mine }.map { BoardTask(it.title, start = start(it.start), id = it.id) }
        }.orEmpty()
        val habits = part("habits") {
            RoutineRules.load(context, now = now).first.map { view ->
                val today = now.toLocalDate()
                BoardHabit(
                    view.routine.title,
                    due = view.status.due && !view.skipped && view.isOpen(now),
                    doneToday = today in view.doneDays,
                    note = view.summary(today).label,
                )
            }
        }.orEmpty()
        val weather = (readCachedPhoneWeather(context) ?: synced.weather)?.let { w ->
            w.temperatureF?.let { BoardWeather(it, w.highF, w.lowF, w.condition) }
        }
        val notable = briefing?.notableEvents.orEmpty().mapNotNull { event ->
            runCatching { BoardEvent(event.title, LocalDate.parse(event.date).atStartOfDay()) }.getOrNull()
        }
        return Moment(now, events, tasks, habits, weather, lastLocation(context), BoardStore.places(context),
            BoardStore.pushed(context)?.showing(now, zone).orEmpty(),
            money = briefing?.discretionaryDollars ?: briefing?.discretionaryCurrentDollars,
            gymDone = briefing?.gymLast7d, gymTarget = briefing?.gymTarget, notable = notable)
    }

    /** One unreadable source leaves the rest of the widget drawing. */
    private suspend fun <T> part(what: String, read: suspend () -> T): T? = try {
        read()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "could not read $what", e)
        null
    }

    fun lastLocation(context: Context): GeoPoint? {
        val prefs = context.getSharedPreferences(WidgetKeys.LOCATION_PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.contains(WidgetKeys.KEY_LAST_LAT) || !prefs.contains(WidgetKeys.KEY_LAST_LON)) return null
        return GeoPoint(prefs.getFloat(WidgetKeys.KEY_LAST_LAT, 0f).toDouble(),
            prefs.getFloat(WidgetKeys.KEY_LAST_LON, 0f).toDouble())
    }

    /** A new fix when the last one this asked for is old; a board that looks at place needs it current. */
    suspend fun locate(context: Context, now: Long = System.currentTimeMillis()) {
        if (!hasLocationPermission(context)) return
        val cache = BoardStore.cache(context)
        if (now - cache.optLong("locatedAt") < LOCATION_FRESH_MS) return
        val fix = part("the location") { fetchOneShotLocation(context) } ?: return
        context.getSharedPreferences(WidgetKeys.LOCATION_PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putFloat(WidgetKeys.KEY_LAST_LAT, fix.first.toFloat())
            .putFloat(WidgetKeys.KEY_LAST_LON, fix.second.toFloat())
            .apply()
        BoardStore.saveCache(context, cache.put("locatedAt", now))
    }

    fun fetched(context: Context, now: Long = System.currentTimeMillis()): Fetched {
        val cache = BoardStore.cache(context)
        val commutes = cache.optJSONObject("commutes") ?: JSONObject()
        val news = cache.optJSONObject("news") ?: JSONObject()
        val errors = cache.optJSONObject("errors") ?: JSONObject()
        val muted = DailyBriefingStore.settings(context).muted
        return Fetched(
            // A damaged entry is left out; the next fetch writes it again.
            commutes = commutes.keys().asSequence().mapNotNull { key ->
                runCatching {
                    val c = commutes.getJSONObject(key)
                    if (now - c.getLong("at") > COMMUTE_SHOWN_MS) null
                    else key to CommuteReading(c.getInt("minutes"), c.intOrNull("delay"), c.intOrNull("meters"))
                }.getOrNull()
            }.toMap(),
            news = news.keys().asSequence().mapNotNull { key ->
                runCatching { key to unmutedTitles(news.getJSONObject(key).getJSONArray("titles").strings(), muted) }
                    .getOrNull()
            }.toMap(),
            errors = errors.keys().asSequence().associateWith { errors.optString(it) },
        )
    }

    /** Reads again whatever of [blocks] has gone stale. [call] is the network. */
    suspend fun fetch(
        context: Context,
        blocks: List<Block>,
        force: Boolean = false,
        now: Long = System.currentTimeMillis(),
        call: (WebRequest) -> String = ::send,
    ) = withContext(Dispatchers.IO) {
        val cache = BoardStore.cache(context)
        fun section(name: String) = cache.optJSONObject(name) ?: JSONObject().also { cache.put(name, it) }
        val commutes = section("commutes")
        val news = section("news")
        val errors = section("errors")
        val source = BoardStore.commuteSource(context)
        val places = BoardStore.places(context)
        val here = lastLocation(context)

        fun stale(entry: JSONObject?, after: Long) = force || entry == null || now - entry.optLong("at") >= after

        fun attempt(key: String, what: () -> Unit) {
            try {
                what()
                errors.remove(key)
            } catch (e: Exception) {
                // The class and message carry no key: httpRequest drops the query, and Google's is a header.
                Log.w(TAG, "fetch failed: ${e.javaClass.simpleName}")
                errors.put(key, if (e is IllegalArgumentException) e.message else "Could not reach it")
            }
        }

        for (content in blocks.map { it.content }) {
            when (content) {
                is Block.Content.Commute -> {
                    val key = commuteKey(content)
                    if (source == CommuteSource.MANUAL) {
                        if (content.minutes > 0) {
                            commutes.put(key, JSONObject().put("minutes", content.minutes).put("at", now))
                            errors.remove(key)
                        } else errors.put(key, "Type this commute's minutes")
                        continue
                    }
                    if (!stale(commutes.optJSONObject(key), COMMUTE_FRESH_MS)) continue
                    attempt(key) {
                        fun point(name: String): GeoPoint = if (name.equals(HERE, ignoreCase = true)) {
                            requireNotNull(here) { "No location yet: allow it in the app" }
                        } else {
                            requireNotNull(places.find { it.name.equals(name.trim(), ignoreCase = true) }) {
                                "Add a place called \"$name\""
                            }.point
                        }
                        val request = Commute.request(source, point(content.from), point(content.to), content.mode,
                            BoardStore.commuteKey(context, source))
                        val read = Commute.parse(source, call(request))
                        commutes.put(key, JSONObject().put("minutes", read.minutes).put("delay", read.delayMinutes)
                            .put("meters", read.meters).put("at", now))
                    }
                }
                is Block.Content.News -> content.feeds.forEach { feed ->
                    if (!stale(news.optJSONObject(feed), NEWS_FRESH_MS)) return@forEach
                    attempt(feed) {
                        val titles = News.titles(call(News.request(feed)), 20)
                        news.put(feed, JSONObject().put("titles", JSONArray(titles)).put("at", now))
                    }
                }
                Block.Content.Weather -> part("the weather") { reportWeatherIfDue(context) }
                else -> Unit
            }
        }
        BoardStore.saveCache(context, cache)
    }

    /** Asks the server for its cards, in case a push was lost. No server, no request. */
    suspend fun pull(context: Context, call: (WebRequest) -> String = ::send) = withContext(Dispatchers.IO) {
        val base = WidgetConfigStore.getBaseUrl(context) ?: return@withContext
        val token = WidgetConfigStore.getToken(context) ?: return@withContext
        part("the server's cards") {
            PushSnapshot.parse(call(WebRequest(authenticatedUrl(base, "/api/board", token))))
                ?.let { BoardStore.keepPushed(context, it) }
        }
    }

    private fun send(request: WebRequest): String =
        httpRequest(request.url, request.method, body = request.body, headers = request.headers)
}
