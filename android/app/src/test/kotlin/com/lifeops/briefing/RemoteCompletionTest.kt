package com.lifeops.briefing

import android.app.Application
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RemoteCompletionTest {
    private val context = RuntimeEnvironment.getApplication()
    private val used = mutableListOf<String>()

    private fun routes(flowSavvyFails: Boolean = false, panelFails: Boolean = false, signalFails: Boolean = false) =
        object : CompletionRoutes {
            override fun flowSavvy(url: String, token: String, taskId: String) {
                used += "flowsavvy:$taskId"
                if (flowSavvyFails) throw IOException("down")
            }
            override fun panel(url: String, token: String, taskId: String): String {
                used += "panel:$taskId"
                if (panelFails) throw IOException("down")
                return """{"tasks":[]}"""
            }
            override fun signal(taskId: String) {
                used += "signal:$taskId"
                if (signalFails) throw IOException("down")
            }
        }

    private var accounts = CompletionAccounts(null, null)

    private fun complete(routes: CompletionRoutes) = runBlocking { completeRemoteTask(context, "7", routes, accounts) }

    private fun setUpAccounts(flowSavvy: Boolean, panel: Boolean) {
        accounts = CompletionAccounts(
            ("https://flowsavvy.test" to "t").takeIf { flowSavvy },
            ("https://panel.test" to "p").takeIf { panel },
        )
    }

    @Before fun clear() {
        used.clear()
    }

    @Test fun `with a token FlowSavvy is called and nothing else`() {
        setUpAccounts(flowSavvy = true, panel = true)
        complete(routes())
        assertEquals(listOf("flowsavvy:7"), used)
    }

    @Test fun `without a token the panel then the signal are tried`() {
        setUpAccounts(flowSavvy = false, panel = true)
        complete(routes(panelFails = true))
        assertEquals(listOf("panel:7", "signal:7"), used)
    }

    @Test fun `a failing FlowSavvy with no panel reports the failure and signals nothing`() {
        setUpAccounts(flowSavvy = true, panel = false)
        assertThrows(IOException::class.java) { complete(routes(flowSavvyFails = true)) }
        assertEquals(listOf("flowsavvy:7"), used)
    }

    @Test fun `nothing reachable is a failure`() {
        setUpAccounts(flowSavvy = false, panel = false)
        assertThrows(IOException::class.java) { complete(routes(signalFails = true)) }
    }
}
