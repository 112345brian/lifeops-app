package com.lifeops.briefing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/** The real adapters against a local stand-in for FlowSavvy. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FlowSavvyAdapterTest {

    private fun <T> withServer(reply: (requestLine: String) -> String, call: (FlowSavvyClient) -> T): T =
        ServerSocket(0, 10, InetAddress.getByName("127.0.0.1")).use { server ->
            val serving = thread {
                runCatching {
                    while (true) {
                        server.accept().use { socket ->
                            val reader = socket.getInputStream().bufferedReader()
                            val line = reader.readLine()
                            while (reader.readLine().isNotEmpty()) Unit
                            val body = reply(line).toByteArray()
                            socket.getOutputStream().write(
                                "HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body,
                            )
                        }
                    }
                }
            }
            val result = call(FlowSavvyClient("http://127.0.0.1:${server.localPort}", "t"))
            server.close()
            serving.join()
            result
        }

    private val occurrence = mapOf("title" to "Laundry", "notes" to "[cycle:7d]", "dueDateTime" to "2026-08-02T20:00:00")

    private fun found(completed: Boolean, id: String = "next") = withServer(
        { line ->
            if ("completed=$completed" in line) {
                """{"items":[{"id":"$id","title":"Laundry","notes":"[cycle:7d]","dueDateTime":"2026-08-02T18:00:00"}]}"""
            } else {
                """{"items":[]}"""
            }
        },
    ) { RealChoreTaskCreator(it).exists(occurrence, "source") }

    @Test
    fun choreOccurrence_isFoundOpenOrDone() {
        assertTrue(found(completed = false))
        assertTrue(found(completed = true))
        assertFalse(found(completed = true, id = "source"))
    }

    @Test
    fun gymFetch_readsTickedOffSessions() {
        val fetched = withServer(
            { line ->
                if ("query=Gym" in line && "completed=true" in line) {
                    """{"items":[{"id":"g","title":"Gym","startDateTime":"2026-07-06T19:00:00"}]}"""
                } else {
                    """{"items":[]}"""
                }
            },
        ) { RealGymPlanFetch(it).fetch() }

        assertEquals(listOf("g"), fetched.completedGymTasks.map { it.id })
    }
}
