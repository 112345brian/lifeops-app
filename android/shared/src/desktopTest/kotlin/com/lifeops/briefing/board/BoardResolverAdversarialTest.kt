package com.lifeops.briefing.board

import com.lifeops.briefing.rules.JavaScriptRuntime
import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Hand-written boards that are slightly wrong, or say more than a widget can carry. */
class BoardResolverAdversarialTest {
    private val resolver = BoardResolver(JavaScriptRuntime())
    private val moment = Moment(LocalDateTime.parse("2027-01-04T12:00"))

    private fun cards(block: Block) =
        runBlocking { resolver.resolve(Board("a", "a", listOf(Scene("s", blocks = listOf(block)))), moment).cards }

    private fun refused(scene: String) {
        assertThrows(scene, IllegalArgumentException::class.java) {
            Board.fromJson("""{"id":"a","scenes":[$scene]}""")
        }
    }

    // A dropped condition makes the scene or block show always.
    @Test
    fun aConditionThatIsNotAnObjectIsRefusedNotDropped() {
        refused("""{"when":"weekdays"}""")
        refused("""{"when":[{"type":"days","days":["sat"]}]}""")
        refused("""{"blocks":[{"type":"weather","showIf":"rain"}]}""")
    }

    @Test
    fun blocksThatAreNotAListAreRefusedNotDropped() {
        refused("""{"blocks":{"type":"weather"}}""")
    }

    @Test
    fun aScriptsMissingValuesDoNotShowAsTheWordNull() {
        val card = cards(Block(Block.Content.Script("function show() { return ['a', null, undefined] }"))).single()
        assertFalse(card.lines.toString(), "null" in card.lines)
    }

    // Every string goes into one RemoteViews transaction, which has a size limit; past it the
    // launcher keeps the old picture.
    @Test
    fun aHugeLineIsCutBeforeItReachesTheWidget() {
        val card = cards(Block(Block.Content.Script(
            "function show() { return {title: 'x'.repeat(600000), headline: 'y'.repeat(600000), lines: ['z'.repeat(600000)]} }",
        ))).single()
        val longest = (card.lines + card.title + card.headline.orEmpty()).maxOf { it.length }
        assertTrue("a card carries a string of $longest characters", longest <= 5_000)
    }
}
