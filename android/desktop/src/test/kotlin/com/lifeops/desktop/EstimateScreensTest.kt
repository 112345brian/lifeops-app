package com.lifeops.desktop

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.Learning
import com.lifeops.briefing.STEPS
import com.lifeops.briefing.attach.Proposal
import com.lifeops.briefing.attach.ProposedStep
import com.lifeops.briefing.attach.acceptProposal
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.ui.AskTotal
import com.lifeops.briefing.ui.BreakdownActions
import com.lifeops.briefing.ui.BreakdownPanel
import com.lifeops.briefing.ui.LifeOpsTheme
import com.lifeops.briefing.ui.TaskBreakdown
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Draws the proposal and the broken down task, to look at. */
class EstimateScreensTest {
    private val own = SyncTask("t", "Problem set", 600 * 60_000L, earliestStartEpochMillis = 0)
    private val steps = listOf(ProposedStep("Question 1", 60), ProposedStep("Question 2", 120), ProposedStep("Question 3", 540))
    private val none = object : BreakdownActions {
        override fun breakDown() = Unit
        override fun pickFiles() = Unit
        override fun addLink(url: String) = Unit
        override fun addNote(text: String) = Unit
        override fun remove(id: String) = Unit
        override fun accept(proposal: Proposal, kept: List<ProposedStep>, keepTotal: Boolean) = Unit
        override fun askTotal() = Unit
        override fun reject(proposal: Proposal) = Unit
    }

    @Test
    fun `the proposal, the total and the undo render`() {
        val broken = acceptProposal(own, STEPS, steps, keepTotal = true)
        val scene = ImageComposeScene(520, 820, Density(1f)) {
            LifeOpsTheme(darkTheme = true) {
                Surface {
                    Column(Modifier.padding(16.dp)) {
                        AskTotal {}
                        BreakdownPanel(own, emptyList(), Proposal("p", "t", 1, STEPS, steps), null, null, none)
                        TaskBreakdown(broken, Learning(listOf(broken)).plan(broken), {}, {}, {})
                    }
                }
            }
        }
        var time = 0L
        repeat(20) { time += 16_000_000L; scene.render(time) }
        val png = scene.render(time + 16_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes
        assertTrue(png.size > 1_000)
        File("build/screens").apply { mkdirs() }.resolve("estimate-proposal.png").writeBytes(png)
        scene.close()
    }
}
