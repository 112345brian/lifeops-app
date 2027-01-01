package com.lifeops.briefing

import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.YnabCategoryBalance
import com.lifeops.briefing.sync.CostSeal
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.TaskOp
import com.lifeops.briefing.sync.costOp
import com.lifeops.briefing.sync.costValues
import com.lifeops.briefing.sync.materialize
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDate
import java.time.ZoneOffset

class CostsTest {
    @get:Rule val folder = TemporaryFolder()

    private val today = LocalDate.of(2027, 1, 10)
    private val zone = ZoneOffset.UTC
    private val fun100 = listOf(YnabCategoryBalance("Fun", 100, 150))

    private fun cost(item: String, dollars: Int, day: LocalDate, category: String = "Fun", paid: Boolean = false, minute: Int? = null) =
        PlannedCost(item, item, dollars, category, day, minute, paid)

    private fun values(vararg costs: PlannedCost) = costs.associate(::costChange)

    private fun fits(values: Map<String, String>, ynab: List<YnabCategoryBalance> = fun100, tasks: List<SyncTask> = emptyList()) =
        costFits(values, tasks, ynab, today, zone).associateBy { it.cost.item }

    @Test
    fun earlierPlannedCostsComeOutFirstAndShortIsFlagged() {
        val fit = fits(values(cost("e:b", 50, today.plusDays(3)), cost("e:a", 70, today.plusDays(1))))
        assertEquals(100, fit.getValue("e:a").available)
        assertEquals(150, fit.getValue("e:a").budgeted)
        assertFalse(fit.getValue("e:a").short)
        assertEquals(30, fit.getValue("e:b").available)
        assertTrue(fit.getValue("e:b").short)
    }

    @Test
    fun paidPastAndOtherCategoriesAreNotTakenFromYnabAgain() {
        val fit = fits(values(
            cost("e:paid", 40, today, paid = true), cost("e:past", 40, today.minusDays(1)),
            cost("e:other", 40, today, category = "Food"), cost("e:z", 10, today.plusDays(1), category = "fun"),
        ))
        assertEquals(100, fit.getValue("e:z").available)
        assertNull(fit.getValue("e:past").available)
        assertFalse(fit.getValue("e:paid").short)
    }

    @Test
    fun aHandBudgetIsAMonthsMoney() {
        val values = values(
            cost("e:past", 40, today.minusDays(5)), cost("e:paid", 10, today, paid = true),
            cost("e:next", 20, today.plusDays(1)), cost("e:feb", 20, today.plusMonths(1)),
        ) + budgetChange("Fun", 60)
        val fit = fits(values, ynab = emptyList())
        assertEquals(60, fit.getValue("e:next").budgeted)
        assertEquals(10, fit.getValue("e:next").available)
        assertTrue(fit.getValue("e:next").short)
        assertEquals(60, fit.getValue("e:feb").available)
    }

    @Test
    fun noBudgetAnywhereSaysNothing() {
        val fit = fits(values(cost("e:a", 5, today)), ynab = emptyList()).getValue("e:a")
        assertNull(fit.available)
        assertNull(fit.budgeted)
        assertFalse(fit.short)
    }

    @Test
    fun aTasksCostFollowsTheTask() {
        val later = today.plusDays(4).atStartOfDay(zone).toInstant().toEpochMilli()
        fun task(id: String, done: Boolean = false, deadline: Long? = later) =
            SyncTask(id, "Dinner $id", 1, earliestStartEpochMillis = 0, deadlineEpochMillis = deadline, completed = done)
        val values = values(
            cost("t:moved", 30, today), cost("t:done", 30, today), cost("t:gone", 30, today),
            cost("t:undated", 30, today.minusDays(3)),
        )
        val fit = fits(values, tasks = listOf(task("moved"), task("done", done = true), task("undated", deadline = null)))
        assertEquals(today.plusDays(4), fit.getValue("t:moved").cost.day)
        assertEquals("Dinner moved", fit.getValue("t:moved").cost.title)
        assertTrue(fit.getValue("t:done").cost.paid)
        assertEquals(today, fit.getValue("t:undated").cost.day)
        assertNull(fit["t:gone"])
    }

    @Test
    fun badAndRemovedValuesAreSkipped() {
        val values = mapOf(
            "c:e:a" to "", "c:e:b" to "{", "c:e:c" to """{"usd":-1,"day":"2027-01-10"}""",
            "c:e:d" to """{"usd":1,"day":"soon"}""", "b:fun" to "",
        )
        assertTrue(fits(values).isEmpty())
        assertTrue(handBudgets(values).isEmpty())
    }

    @Test
    fun aDaysTotal() {
        val all = fits(values(cost("e:a", 70, today), cost("e:b", 50, today, minute = 600))).values.toList()
        assertEquals(DayCost(120, true), dayCost(all, today))
        assertNull(dayCost(all, today.plusDays(1)))
    }

    private fun past(n: Int, title: String, dollars: Int, category: String = "Food", spent: Int? = null) =
        PlannedCost("e:$n", title, dollars, category, today.minusDays(30L - n), spent = spent)

    @Test
    fun theUsersOwnHistoryGivesARoughRangeFromFewAndTrustsWhatWasSpent() {
        val one = values(past(1, "Dinner with Sam", 40), past(2, "Movie night", 15, "Fun"))
        assertEquals(CostGuess(30, 40, 50, "Food", 1), historyEstimate(one, "e:new", "Dinner with Alex"))
        assertNull(historyEstimate(one, "e:new", "Dentist"))
        assertNull(historyEstimate(one, "e:1", "Dinner with Sam"))
        val three = values(past(1, "Dinner out", 40, spent = 62), past(2, "Dinner out", 30), past(3, "Dinner out", 20))
        val found = historyEstimate(three, "e:new", "Dinner out")!!
        assertEquals(CostGuess(20, 30, 62, "Food", 3), found)
        assertFalse(found.rough)
    }

    @Test
    fun theCategoryChangesOnlyWhenTwoOfTheLastThreeAgree() {
        fun categoryOf(vararg categories: String) = historyEstimate(
            values(*categories.mapIndexed { i, it -> past(i, "Lunch", 10, it) }.toTypedArray()), "e:new", "Lunch",
        )!!.category
        assertEquals("Food", categoryOf("Food", "Food", "Food", "Work", "Fun"))
        assertEquals("Work", categoryOf("Food", "Food", "Food", "Work", "Work"))
    }

    @Test
    fun theModelIsSentOnlyNameDateAndCategoriesAndItsReplyIsChecked() {
        val prompt = estimatePrompt("Dinner", today, 19 * 60, listOf("Food"))
        assertTrue("Dinner" in prompt && "2027-01-10 19:00" in prompt && "Food" in prompt)
        assertEquals(CostGuess(10, 20, 30, "Food", 0), parseEstimate("""ok {"low":30,"typical":20,"high":10,"category":"food"}""", listOf("Food")))
        assertEquals("", parseEstimate("""{"low":1,"typical":2,"high":3,"category":"Other"}""", listOf("Food"))!!.category)
        assertNull(parseEstimate("about twenty", emptyList()))
        assertNull(parseEstimate("}{", emptyList()))
        assertNull(parseEstimate("""{"low":-1,"typical":2,"high":3}""", emptyList()))
    }

    @Test
    fun onlySpendingIsReadAndAClearMatchIsRecordedOnce() {
        val body = """{"data":{"transactions":[
            {"id":"a","date":"2027-01-08","amount":-34200,"payee_name":"Sam's Diner","category_name":"Food","transfer_account_id":null},
            {"id":"b","date":"2027-01-08","amount":-9000,"payee_name":"Shell","category_name":"Gas","transfer_account_id":null},
            {"id":"in","date":"2027-01-08","amount":5000,"payee_name":"Job","transfer_account_id":null},
            {"id":"move","date":"2027-01-08","amount":-5000,"payee_name":"Savings","transfer_account_id":"x"},
            {"id":"gone","date":"2027-01-08","amount":-5000,"deleted":true,"transfer_account_id":null}]}}"""
        val spending = parseYnabSpending(body)
        assertEquals(listOf("a", "b"), spending.map { it.id })
        val day = LocalDate.of(2027, 1, 8)
        val dinner = PlannedCost("e:d", "Dinner with Sam", 30, "Food", day)
        val again = dinner.copy(item = "e:d2")
        val changes = autoMatches(values(dinner, again), spending, today)
        assertEquals(1, changes.size)
        val kept = PlannedCost.decode("e:d", changes.getValue("c:e:d"))!!
        assertEquals(listOf(34, "Sam's Diner", "a", true), listOf(kept.spent, kept.payee, kept.txn, kept.paid))
        // Said to be none of them, it is left alone.
        assertTrue(autoMatches(values(matched(kept, null)), spending, today).isEmpty())
        assertNull(confidentMatch(dinner.copy(title = "Outing", category = "Fun"), spending))
    }

    @Test
    fun historyCanBeSeenAndForgotten() {
        val values = values(past(1, "Old", 5), cost("e:next", 5, today.plusDays(2)))
        assertEquals(listOf("e:1"), costHistory(values, today).map { it.item })
        assertTrue(costHistory(values + forget(costHistory(values, today)), today).isEmpty())
    }

    @Test
    fun namesAndAmountsAreSealedAndKeysSpellNeitherOut() {
        val item = eventCostItem(today, "Dinner with Sam")
        assertFalse("sam" in item.lowercase())
        CostSeal.seal = { "sealed:" + it.reversed() }
        CostSeal.open = { if (it.startsWith("sealed:")) it.removePrefix("sealed:").reversed() else null }
        try {
            val line = costOp("phone", 1, "c:$item", "Dinner with Sam").toLine()
            assertFalse("Dinner" in line)
            assertEquals("Dinner with Sam", costValues(listOf(TaskOp.parse(line)!!)).values.single().value)
            val file = folder.root.resolve("sealed.json")
            CostFile(file).change(mapOf("k" to "Dinner"), now = 1)
            assertFalse("Dinner" in file.readText())
            assertEquals("Dinner", CostFile(file).values()["k"])
        } finally {
            CostSeal.seal = { it }
            CostSeal.open = { it }
        }
    }

    @Test
    fun costsTravelInTheLogAndMakeNoTask() {
        val ops = listOf(costOp("phone", 1, "c:e:a", "x"), costOp("desk", 2, "c:e:a", "y"), costOp("desk", 2, "b:fun", ""))
        val read = ops.map { TaskOp.parse(it.toLine())!! }
        assertEquals("y", costValues(read).getValue("c:e:a").value)
        assertEquals("", costValues(read).getValue("b:fun").value)
        assertTrue(materialize(read).isEmpty())
    }

    @Test
    fun theCostFileKeepsTheNewerValue() {
        val file = CostFile(folder.root.resolve("costs.json"))
        file.change(mapOf("k" to "mine"), now = 100)
        val older = com.lifeops.briefing.sync.HourValue("old", 50)
        assertFalse(file.take(mapOf("k" to older)))
        assertTrue(file.take(mapOf("k" to com.lifeops.briefing.sync.HourValue("theirs", 200))))
        // A change here wins even with a clock behind the other device's.
        file.change(mapOf("k" to "again"), now = 100)
        assertEquals("again", file.values()["k"])
        assertEquals(201, file.load().getValue("k").at)
    }

    @Test
    fun whatWasBudgetedSurvivesEveryWayTheFiguresAreKept() {
        val month = """{"categories":[{"categories":[{"category_name":"Fun","assigned":"$150.00","available":"$100.00"}]}]}"""
        assertEquals(fun100, parseConnectorMonth(month))
        val report = MoneyReport(1, MoneyReading(fun100 + YnabCategoryBalance("Old", 1), 1))
        assertEquals(report, MoneyReport.fromJson(JSONObject(report.toJson().toString())))
        val state = BriefingState.empty().copy(ynabCategoryBalances = report.reading!!.categories)
        assertEquals(state.ynabCategoryBalances, BriefingState.fromJson(state.toJson()).ynabCategoryBalances)
    }
}
