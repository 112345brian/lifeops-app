package com.lifeops.briefing

import com.lifeops.briefing.sync.Fetched
import com.lifeops.briefing.sync.OpsRemote
import com.lifeops.briefing.sync.TaskOp
import com.lifeops.briefing.sync.shareOps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class ShareOpsTest {
    private val op = TaskOp("phone", 1, "local:a", mapOf("title" to "A"))
    private val steps = mutableListOf<String>()

    private fun remote(failing: Boolean = false) = object : OpsRemote {
        override val id = "r"
        override fun paired() = true
        override fun fetch(since: String?) = Fetched(emptyList(), emptySet(), "c").also { steps += "fetch $since" }
        override fun create(ops: List<TaskOp>) {
            if (failing) throw IOException("offline")
            steps += "create ${ops.size}"
        }
    }

    private fun share(remote: OpsRemote, unsent: List<TaskOp>) =
        shareOps(remote, "s", take = { steps += "take"; unsent }, sent = { steps += "sent ${it.size}" })

    @Test
    fun whatIsSentIsMarkedOnlyAfterItWentOut() {
        assertEquals(1, share(remote(), listOf(op)))
        assertEquals(listOf("fetch s", "take", "create 1", "sent 1"), steps)
    }

    @Test
    fun nothingToSendSendsNothing() {
        assertEquals(0, share(remote(), emptyList()))
        assertEquals(listOf("fetch s", "take"), steps)
    }

    @Test
    fun aFailedSendIsNotMarked() {
        assertThrows(IOException::class.java) { share(remote(failing = true), listOf(op)) }
        assertEquals(listOf("fetch s", "take"), steps)
    }
}
