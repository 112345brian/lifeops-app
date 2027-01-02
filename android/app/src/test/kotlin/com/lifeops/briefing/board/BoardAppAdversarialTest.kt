package com.lifeops.briefing.board

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.ExperimentalGlanceRemoteViewsApi
import androidx.glance.appwidget.GlanceRemoteViews
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.hasText
import com.lifeops.briefing.rules.ScriptRuntime
import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BoardAppAdversarialTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val mine = Board("mine", "Mine", listOf(Scene("s")))
    private val newer = """{"id":"newer","name":"N","scenes":[{"blocks":[{"type":"from-a-later-version"}]}]}"""

    private fun prefs() = context.getSharedPreferences("lifeops_boards", Context.MODE_PRIVATE)
    private fun stored() = prefs().getString("boards", "")!!
    private fun store() = prefs().edit().putString("boards", "[$newer,${mine.toJson()}]").commit()

    private fun board(content: Block.Content) = Board("a", "a", listOf(Scene("s", blocks = listOf(Block(content)))))

    @Test
    fun savingAnotherBoardKeepsTheOneThatCannotBeRead() {
        store()
        BoardStore.save(context, mine.copy(name = "Renamed"))
        assertTrue(stored(), "from-a-later-version" in stored())
    }

    @Test
    fun deletingAnotherBoardKeepsTheOneThatCannotBeRead() {
        store()
        BoardStore.delete(context, "mine")
        assertTrue(stored(), "from-a-later-version" in stored())
    }

    @Test
    fun savingOverAnUnreadableStoreDoesNotThrowItAway() {
        // One stray character, as from a bad restore.
        prefs().edit().putString("boards", "[${mine.toJson()},").commit()
        BoardStore.save(context, Board("other", "Other", emptyList()))
        assertTrue(prefs().all.values.any { "\"mine\"" in it.toString() })
    }

    @Test
    fun oneDamagedFetchedResultDoesNotStopTheWidgetDrawing() {
        BoardStore.saveCache(context, org.json.JSONObject("""{"commutes":{"k":{}},"news":{"f":{}}}"""))
        BoardData.fetched(context)
    }

    // "Here" is accepted as the phone's position when fetching, so it must be located too.
    @Test
    fun hereInAnyCaseAsksForTheLocation() = with(BoardRefresh) {
        assertTrue(board(Block.Content.Commute(from = "Here", to = "Home")).looksAtPlace())
    }

    @Test
    fun aScriptBlockThatCanReadPlaceAndWeatherGetsThem() = with(BoardRefresh) {
        val script = board(Block.Content.Script("function show(input) { return input.near.concat(input.weather.temp) }"))
        assertTrue("place", script.looksAtPlace())
        assertTrue("weather", script.looksAtWeather())
    }

    @Test
    fun textThatQuotesTheWeatherGetsTheWeather() = with(BoardRefresh) {
        assertTrue(board(Block.Content.Text("It is {temp} and {condition}")).looksAtWeather())
    }

    // Android's org.json reads a JSON null as the text "null"; desktop's does not.
    // Unit tests here have no QuickJS, so the script's answer is given as it would come back.
    @Test
    fun aScriptWithNoHeadlineShowsNone() = runBlocking {
        val answer = ScriptRuntime { _, _ -> """{"v":{"title":"T","headline":null,"lines":["a"]}}""" }
        val view = BoardResolver(answer).resolve(
            board(Block.Content.Script("function show() {}")), Moment(LocalDateTime.parse("2027-01-04T12:00")),
        )
        assertFalse(view.cards.single().headline == "null")
    }

    @Test
    fun aShortWidgetWithNothingToShowIsNotBlank() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(250.dp, 56.dp))
        provideComposable { BoardContent(BoardView(emptyList(), emptyList())) }
        onNode(hasText("Nothing scheduled now")).assertExists()
    }

    // The unit-test environment above does not apply Glance's limit of 10 children to a
    // Column; only real RemoteViews do.
    @OptIn(ExperimentalGlanceRemoteViewsApi::class)
    @Test
    fun everyLineOfAFullCardReachesTheWidget() = runBlocking {
        val lines = (1..10).map { "line $it" }
        val view = BoardView(listOf("s"), listOf(Card("tasks", "Tasks", "10", lines)))
        val remote = GlanceRemoteViews().compose(context, DpSize(300.dp, 800.dp)) { BoardContent(view) }.remoteViews
        val parent = FrameLayout(context)
        val root = remote.apply(context, parent)
        parent.addView(root)
        fun layout() {
            parent.measure(
                View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(4000, View.MeasureSpec.EXACTLY),
            )
            parent.layout(0, 0, 1200, 4000)
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }
        layout()
        layout()
        fun texts(v: View): List<String> = when (v) {
            is TextView -> listOf(v.text.toString())
            // The cards are a list's rows, which exist only when its adapter is asked.
            is AdapterView<*> -> (0 until v.adapter.count).flatMap { texts(v.adapter.getView(it, null, v)) }
            is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
            else -> emptyList()
        }
        val drawn = texts(parent)
        assertTrue("the card did not inflate: $drawn", "line 1" in drawn)
        assertTrue("drawn: $drawn", drawn.containsAll(lines))
    }
}
