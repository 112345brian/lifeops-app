package com.lifeops.desktop

import com.lifeops.briefing.data.YnabCategoryBalance
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MoneyWatchTest {
    @get:Rule val folder = TemporaryFolder()

    private val cipher = object : SecretCipher {
        override fun encrypt(plain: String) = plain.reversed()
        override fun decrypt(stored: String) = stored.reversed()
    }
    private val on = WatcherConfig(enabled = true, judge = true)
    private val hour = 3_600_000L
    private val minute = 60_000L
    private var at = 1_000_000_000L
    private var reads = 0
    private var sends = 0
    private var online = true
    private var answer = ok("$12.00")

    private fun ok(available: String) = JSONObject().put("status", "ok").put(
        "text", """{"categories":[{"categories":[{"category_name":"Fun","available":"$available"}]}]}""",
    ).toString()

    private var held: String? = null

    private val watch by lazy {
        MoneyWatch(folder.root, { reads++; answer }, { sends++; if (online) null else "offline" }, { at }, cipher) { held }
    }

    private fun dollars() = moneyReport(folder.root, cipher)?.reading?.categories

    @Test
    fun readsNowAndThenNotAtEveryLook() {
        assertNull(watch.tick(on))
        assertEquals(listOf(YnabCategoryBalance("Fun", 12)), dollars())
        at += 3 * hour
        watch.tick(on)
        assertEquals(1, reads)
        at += hour
        watch.tick(on)
        assertEquals(2, reads)
        assertEquals(2, sends)
        assertNotNull(JSONObject(outbox(folder.root, cipher)!!).getJSONObject("money"))
    }

    @Test
    fun nothingIsReadWhileClaudeIsOff() {
        watch.tick(WatcherConfig(enabled = true))
        watch.tick(on.copy(moneyHours = 0))
        assertEquals(0, reads)
        assertNull(moneyReport(folder.root, cipher))
    }

    @Test
    fun turningClaudeOffTakesTheFiguresBack() {
        watch.tick(on)
        watch.tick(on.copy(judge = false))
        assertNull(dollars())
        assertEquals(2, sends)
        watch.tick(on.copy(judge = false))
        assertEquals(2, sends)
    }

    @Test
    fun aFailedReadKeepsTheOlderFiguresAndTriesLater() {
        watch.tick(on)
        val first = moneyReport(folder.root, cipher)
        at += 4 * hour
        answer = """{"status":"failed","reason":"Claude did not answer."}"""
        assertEquals("Money: Claude did not answer.", watch.tick(on))
        assertEquals(first, moneyReport(folder.root, cipher))
        // A first failure is often a passing one: looked at again soon, then hourly.
        at += 5 * minute - 1
        watch.tick(on)
        assertEquals(2, reads)
        at += 1
        watch.tick(on)
        assertEquals(3, reads)
        at += hour - 1
        watch.tick(on)
        assertEquals(3, reads)
        at += 1
        watch.tick(on)
        assertEquals(4, reads)
    }

    @Test
    fun aReadThatWorksStartsTheShortRetryAgain() {
        answer = """{"status":"failed"}"""
        watch.tick(on)
        at += 5 * minute
        watch.tick(on)
        at += hour
        answer = ok("$1.00")
        watch.tick(on)
        at += 4 * hour
        answer = """{"status":"failed"}"""
        watch.tick(on)
        at += 5 * minute
        watch.tick(on)
        assertEquals(5, reads)
    }

    @Test
    fun figuresThatAreNotSentAreSaidOnceForEachRead() {
        held = "not sent"
        assertEquals("Money: not sent", watch.tick(on))
        assertNull(watch.tick(on))
        at += 4 * hour
        assertEquals("Money: not sent", watch.tick(on))
    }

    @Test
    fun aScriptThatCannotRunSaysWhy() {
        val missing = readMoneyByScript(folder.root.resolve("Read-Money.ps1"), folder.root)
        assertEquals("Read-Money.ps1 is missing", JSONObject(missing).getString("reason"))
        val script = folder.newFile("Read-Money.ps1")
        val noShell = readMoneyByScript(script, folder.root, shell = "no-such-shell")
        assertEquals("PowerShell could not be started", JSONObject(noShell).getString("reason"))
    }

    @Test
    fun rubbishIsAFailureNotAnEmptyBudget() {
        listOf("", "boom", """{"status":"ok","text":"done"}""", ok("12,00 €")).forEach {
            folder.root.resolve("money.json").delete()
            answer = it
            assertNotNull(it, watch.tick(on))
            assertNull(it, moneyReport(folder.root, cipher))
        }
    }

    @Test
    fun noConnectorSaysSo() {
        watch.tick(on)
        at += 4 * hour
        answer = """{"status":"unavailable","reason":"Connect YNAB in Claude."}"""
        watch.tick(on)
        assertNotNull(moneyReport(folder.root, cipher))
        assertNull(dollars())
    }

    @Test
    fun aSendThatFailedIsRepeated() {
        online = false
        watch.tick(on)
        online = true
        watch.tick(on)
        watch.tick(on)
        assertEquals(2, sends)
        assertEquals(1, reads)
    }
}
