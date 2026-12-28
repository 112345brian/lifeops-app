package com.lifeops.briefing

import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.YnabCategoryBalance
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MoneySourceTest {
    private val fun40 = YnabCategoryBalance("Fun", 40)

    private fun month(vararg available: Pair<String, String>) = """
        {"categories":[{"category_group_name":"Wants","categories":[${available.joinToString(",") {
        """{"category_name":"${it.first}","available":"${it.second}"}"""
    }}]}]}"""

    @Test
    fun theTokenWinsAndShowsNoAge() {
        val report = MoneyReport(5, MoneyReading(listOf(YnabCategoryBalance("Old", 1)), 5))
        val reading = moneySource("t", "b", report) { token, budget ->
            assertEquals("t" to "b", token to budget)
            listOf(fun40)
        }!!.read()
        assertEquals(MoneyReading(listOf(fun40), null), reading)
    }

    @Test
    fun theComputerIsUsedWithoutAToken() {
        val report = MoneyReport(5, MoneyReading(listOf(fun40), 5))
        assertEquals(report.reading, moneySource(null, "b", report) { _, _ -> error("no fetch") }!!.read())
    }

    @Test
    fun neitherMeansNoSource() {
        assertNull(moneySource(null, "b", null))
        assertNull(moneySource(null, "b", MoneyReport(5, null)))
    }

    @Test
    fun connectorAmountsReadLikeTheApis() {
        assertEquals(
            listOf(YnabCategoryBalance("a", 1235), YnabCategoryBalance("b", -3), YnabCategoryBalance("c", 0)),
            parseConnectorMonth(month("b" to "-$2.99", "a" to "$1,234.50", "c" to "$0.00")),
        )
    }

    @Test
    fun anUnreadableAmountRefusesTheWholeMonth() {
        listOf("", "1.234,56 €", "$", "twelve").forEach {
            assertNull(it, parseConnectorMonth(month("a" to "$1.00", "b" to it)))
        }
        assertNull(parseConnectorMonth("not json"))
        assertNull(parseConnectorMonth("""{"categories":[]}"""))
        assertNull(parseConnectorMonth("""{"categories":[{"categories":[{"category_name":"a"}]}]}"""))
    }

    @Test
    fun theSpendingMoneyIsTheChosenCategories() {
        val reading = MoneyReading(listOf(fun40, YnabCategoryBalance("Rent", 900)), 7)
        val state = BriefingState.empty().withMoney(reading, setOf("fun"))
        assertEquals(40, state.discretionaryCurrentDollars)
        assertEquals(7L, state.moneyAsOfEpochMillis)
        assertEquals(7L, BriefingState.fromJson(state.toJson()).moneyAsOfEpochMillis)
    }

    @Test
    fun withoutMoneyLeavesNothingToDraw() {
        val bare = BriefingState.empty().withMoney(MoneyReading(listOf(fun40), 7), setOf("fun"))
            .copy(discretionaryDollars = 30, discretionaryTodayDollars = 5).withoutMoney()
        assertEquals(BriefingState.empty(), bare)
    }

    @Test
    fun aReportSurvivesTheTrip() {
        val report = MoneyReport(5, MoneyReading(listOf(fun40), 5))
        assertEquals(report, MoneyReport.fromJson(JSONObject(report.toJson().toString())))
        assertEquals(MoneyReport(6, null), MoneyReport.fromJson(MoneyReport(6, null).toJson()))
        assertNull(MoneyReport.fromJson(JSONObject()))
        assertNull(MoneyReport.fromJson(JSONObject("""{"at":1,"categories":[{"name":"a"}]}""")))
    }

    @Test
    fun ageIsShort() {
        assertEquals("0m", moneyAge(10, 0))
        assertEquals("3h", moneyAge(0, 3 * 3_600_000L + 5))
        assertEquals("2d", moneyAge(0, 49 * 3_600_000L))
    }
}
