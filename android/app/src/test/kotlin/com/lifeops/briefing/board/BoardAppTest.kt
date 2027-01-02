package com.lifeops.briefing.board

import org.json.JSONObject
import com.lifeops.briefing.daily.NewsSettings
import com.lifeops.briefing.DailyBriefingStore
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import java.time.Duration
import org.robolectric.shadows.ShadowDialog
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.hasText
import org.robolectric.RuntimeEnvironment
import com.lifeops.briefing.WidgetKeys
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], instrumentedPackages = ["com.lifeops.briefing.board"])
// A Robolectric sandbox of its own: Compose's main-thread dispatcher is one per
// sandbox, and what these screens leave pending on it stalls later screen tests.
class BoardAppTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val home = Place("Home", GeoPoint(40.0, -75.0))
    private val commute = Block(Block.Content.Commute(to = "Home"))
    private val key = commuteKey(commute.content as Block.Content.Commute)
    private val route = """{"routes":[{"duration":900,"distance":1000}]}"""

    @Before
    fun here() {
        context.getSharedPreferences(WidgetKeys.LOCATION_PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putFloat(WidgetKeys.KEY_LAST_LAT, 40.1f).putFloat(WidgetKeys.KEY_LAST_LON, -75.1f).apply()
    }

    @Test
    fun theExampleShowsUntilBoardsAreSavedAndADamagedOneDoesNotLoseTheRest() {
        assertEquals(listOf(exampleBoard()), BoardStore.boards(context))
        val mine = Board("mine", "Mine", listOf(Scene("s")))
        BoardStore.save(context, mine)
        assertEquals(listOf(exampleBoard(), mine), BoardStore.boards(context))
        context.getSharedPreferences("lifeops_boards", Context.MODE_PRIVATE).edit()
            .putString("boards", """[{"id":"x","scenes":[{"blocks":[{"type":"nope"}]}]},${mine.toJson()}]""").apply()
        assertEquals(listOf(mine), BoardStore.boards(context))
        assertEquals(mine, BoardStore.board(context, "gone"))
    }

    @Test
    fun mutedWordsHideBoardHeadlines() {
        DailyBriefingStore.edit(context, NewsSettings(), NewsSettings().mute("crypto"))
        BoardStore.saveCache(context, JSONObject("""{"news":{"f":{"titles":["Crypto falls","Bridge reopens"],"at":1}}}"""))
        assertEquals(listOf("Bridge reopens"), BoardData.fetched(context).news.getValue("f"))
    }

    @Test
    fun aCommuteIsAskedOnceAndKeptWhileFresh() = runBlocking {
        BoardStore.savePlaces(context, listOf(home))
        val asked = mutableListOf<WebRequest>()
        val call = { request: WebRequest -> asked += request; route }
        BoardData.fetch(context, listOf(commute), now = 1_000_000, call = call)
        BoardData.fetch(context, listOf(commute), now = 1_000_000 + 60_000, call = call)
        assertEquals(1, asked.size)
        assertEquals(15, BoardData.fetched(context, 1_000_000).commutes.getValue(key).minutes)
        // Too old to pass as current.
        assertNull(BoardData.fetched(context, 1_000_000 + 46 * 60_000).commutes[key])
    }

    @Test
    fun aFailedReadSaysWhyAndKeepsNoKey() = runBlocking {
        BoardData.fetch(context, listOf(commute), call = { error("not asked") })
        assertEquals("Add a place called \"Home\"", BoardData.fetched(context).errors[key])
        BoardStore.savePlaces(context, listOf(home))
        BoardData.fetch(context, listOf(commute), call = { throw java.io.IOException("https://x?key=secret") })
        assertEquals("Could not reach it", BoardData.fetched(context).errors[key])
        BoardData.fetch(context, listOf(commute), call = { route })
        assertTrue(BoardData.fetched(context).errors.isEmpty())
    }

    @Test
    fun aTypedCommuteNeedsNoNetworkAndChangingSourceDropsOldFigures() = runBlocking {
        val typed = Block(Block.Content.Commute(to = "Home", minutes = 33))
        BoardStore.setCommuteSource(context, CommuteSource.MANUAL)
        BoardData.fetch(context, listOf(typed), call = { error("not asked") })
        assertEquals(33, BoardData.fetched(context).commutes.getValue(key).minutes)
        BoardStore.setCommuteSource(context, CommuteSource.OSRM)
        assertTrue(BoardData.fetched(context).commutes.isEmpty())
    }

    @Test
    fun aPushIsKeptAndNotifiedOnceAndAStaleOneIsDropped() = runBlocking {
        val notices = mutableListOf<PushNotice>()
        suspend fun push(text: String) = BoardPushWorker.receive(context, text) { notices += it }
        assertTrue(push("""{"at":5,"cards":{"door":{"title":"Door"}},"notify":{"title":"Open"}}"""))
        assertTrue(push("""{"at":5,"cards":{},"notify":{"title":"Open"}}"""))
        assertTrue(push("""{"at":4,"cards":{}}"""))
        assertEquals(listOf("Open"), notices.map { it.title })
        assertTrue("door" in BoardData.moment(context).pushed)
        assertTrue(!push("nonsense"))
    }

    @Test
    fun withNoServerNothingIsAsked() = runBlocking {
        BoardData.pull(context) { error("not asked") }
        assertNull(BoardStore.pushed(context))
    }

    @Test
    fun theAlarmIsSetForTheNextSceneChange() = runBlocking {
        val board = Board("a", "a", listOf(Scene("All day")))
        BoardRefresh.schedule(context, listOf(board))
        val alarm = shadowOf(context.getSystemService(AlarmManager::class.java)).nextScheduledAlarm
        val midnight = LocalDateTime.now().toLocalDate().plusDays(1).atStartOfDay(ZoneId.systemDefault())
        assertEquals(midnight.toInstant().toEpochMilli(), alarm!!.triggerAtMs)
    }

    @Test
    fun theWidgetDrawsTheCardsOfTheSceneShowing() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(250.dp, 180.dp))
        provideComposable {
            BoardContent(BoardView(listOf("Going home"),
                listOf(Card("commute", "To Home", "24 min", listOf("Arrive about 5:24 PM"))), listOf("Script: boom")))
        }
        onNode(hasText("Going home")).assertExists()
        onNode(hasText("24 min")).assertExists()
        onNode(hasText("Arrive about 5:24 PM")).assertExists()
        onNode(hasText("Script: boom")).assertExists()
    }

    @Test
    fun aShortWidgetGivesItsRoomToTheAnswer() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(110.dp, 56.dp))
        provideComposable {
            BoardContent(BoardView(listOf("Going home"), listOf(Card("commute", "To Home", "24 min"))))
        }
        onNode(hasText("24 min")).assertExists()
        onNode(hasText("Going home")).assertDoesNotExist()
    }

    @Test
    fun theEditorOpensForAWidgetAndCancelsUntilSaved() {
        val intent = Intent(context, BoardEditorActivity::class.java)
            .putExtra(android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_ID, 7)
        val controller = Robolectric.buildActivity(BoardEditorActivity::class.java, intent).setup()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(android.app.Activity.RESULT_CANCELED, shadowOf(controller.get()).resultCode)
        // A composition left running would reach into later tests.
        controller.pause().stop().destroy()
        shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    private fun root(view: View): RootForTest? = view as? RootForTest
        ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { root(group.getChildAt(it)) } }

    private fun nodes(view: View) = root(view)!!.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)

    private fun SemanticsNode.text() = config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }.orEmpty()

    private fun press(view: View, label: (String) -> Boolean, which: Int = 0) {
        nodes(view).filter { label(it.text()) && it.config.getOrNull(SemanticsActions.OnClick) != null }[which]
            .config[SemanticsActions.OnClick].action!!.invoke()
        idle()
    }

    private fun idle() {
        // An earlier test can leave Compose's own notifier on a looper that no longer runs.
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
    }

    @Test
    fun everyPartOfTheEditorOpens() {
        val controller = Robolectric.buildActivity(BoardEditorActivity::class.java).setup()
        val screen = controller.get().window.decorView
        idle()
        // Every scene, with its conditions and blocks.
        repeat(exampleBoard().scenes.size) { press(screen, { it == "Edit" }) }
        assertTrue(nodes(screen).count { it.text() == "Add a condition" } >= exampleBoard().scenes.size)
        // Each kind of block, added to the first scene.
        BlockKind.entries.forEach { kind -> press(screen, { it == kind.label }) }
        for (dialog in listOf("Places", "Travel times from", "Edit as text", "Edit as JSON")) {
            press(screen, { it.startsWith(dialog) })
            val window = ShadowDialog.getLatestDialog().window!!
            press(window.decorView, { it == "Cancel" || it == "Done" })
        }
        controller.pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun rowsCoverFlatConditionsAndLeaveNestedOnesToJson() {
        val example = exampleBoard().scenes[1].condition
        assertEquals(example, ConditionRows.of(example)!!.join())
        assertNull(ConditionRows.of(Condition.All(listOf(Condition.Any(emptyList())))))
        assertNull(ConditionRows.of(null)!!.join())
    }
}
