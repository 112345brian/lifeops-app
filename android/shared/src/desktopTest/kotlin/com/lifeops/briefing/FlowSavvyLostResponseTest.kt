package com.lifeops.briefing

import org.junit.Assert.assertEquals
import org.junit.Test

// Desktop only: the Android host test classpath has a stubbed org.json.
class FlowSavvyLostResponseTest {

    // ---- a POST the server received is never re-sent ----

    /** Reads each request, then hangs up without answering. Returns how many arrived. */
    private fun requestsSeen(call: (FlowSavvyClient) -> Unit): Int {
        val seen = java.util.concurrent.atomic.AtomicInteger()
        java.net.ServerSocket(0, 10, java.net.InetAddress.getByName("127.0.0.1")).use { server ->
            val thread = kotlin.concurrent.thread {
                runCatching {
                    while (true) {
                        server.accept().use { socket ->
                            socket.getInputStream().read(ByteArray(8192))
                            seen.incrementAndGet()
                        }
                    }
                }
            }
            runCatching { call(FlowSavvyClient("http://127.0.0.1:${server.localPort}", "t", sleep = {})) }
            server.close()
            thread.join()
        }
        return seen.get()
    }

    @Test
    fun lostResponse_doesNotRepeatAPost() {
        assertEquals(1, requestsSeen { it.createTask(mapOf("title" to "x")) })
        assertEquals(1, requestsSeen { it.completeTask("1") })
    }
}
