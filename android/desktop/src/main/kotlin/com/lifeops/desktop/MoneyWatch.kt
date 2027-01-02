package com.lifeops.desktop

import com.lifeops.briefing.MoneyReading
import com.lifeops.briefing.MoneyReport
import com.lifeops.briefing.parseConnectorMonth
import com.lifeops.briefing.sync.writeAtomically
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

private const val MONEY_FILE = "money.json"
private const val HOUR_MS = 60 * 60_000L

/** A first failed read is tried again this much later, and further ones hourly. */
private const val FIRST_RETRY_MS = 5 * 60_000L
private const val RETRY_MS = HOUR_MS

private data class MoneyFile(
    val triedAt: Long,
    val failed: Boolean,
    val sent: Boolean,
    val report: MoneyReport?,
    /** Failed reads in a row. */
    val failures: Int = 0,
) {
    fun toJson(): String = JSONObject().put("triedAt", triedAt).put("failed", failed).put("sent", sent)
        .put("failures", failures).putOpt("report", report?.toJson()).toString()
}

private fun loadMoney(dir: File, cipher: SecretCipher): MoneyFile? = try {
    val o = JSONObject(readSealed(File(dir, MONEY_FILE), cipher))
    MoneyFile(o.getLong("triedAt"), o.getBoolean("failed"), o.getBoolean("sent"),
        o.optJSONObject("report")?.let(MoneyReport::fromJson), o.optInt("failures"))
} catch (e: IOException) {
    null
} catch (e: JSONException) {
    null
}

/** What the phone is told about money; null when nothing has been found out. */
fun moneyReport(dir: File, cipher: SecretCipher = systemCipher): MoneyReport? = loadMoney(dir, cipher)?.report

/**
 * The computer's money source: reads the YNAB categories through Claude's
 * connector now and then and sends them to the phone. It only hands over the
 * category balances; the phone picks the categories and does the sums.
 *
 * [read] is Read-Money.ps1's one line of output; [publish] returns null when it worked.
 * [held] says why a publish that worked left the figures out, or null.
 */
class MoneyWatch(
    private val dir: File,
    private val read: () -> String,
    private val publish: () -> String?,
    private val now: () -> Long = System::currentTimeMillis,
    private val cipher: SecretCipher = systemCipher,
    private val held: () -> String? = { null },
) {
    /** Reads when due. Returns what to log, or null. */
    fun tick(config: WatcherConfig): String? {
        sealFile(File(dir, MONEY_FILE), cipher)
        val before = loadMoney(dir, cipher)
        val at = now()
        val on = config.judge && config.moneyHours > 0
        val wait = when {
            before?.failed != true -> config.moneyHours * HOUR_MS
            before.failures <= 1 -> FIRST_RETRY_MS
            else -> RETRY_MS
        }
        val (file, problem) = when {
            // Turned off: the phone is told to stop showing what was read before.
            !on -> if (before?.report?.reading == null) return null else {
                MoneyFile(0, false, false, MoneyReport(at, null)) to null
            }
            before != null && at - before.triedAt in 0 until wait -> before to null
            else -> attempt(before, at)
        }
        if (file != before) save(file)
        // Publishing reads the file, so it is saved first; a failed send is tried at the next look.
        var unsent: String? = null
        if (file.report != null && !file.sent && publish() == null) {
            save(file.copy(sent = true))
            if (file.report.reading != null) unsent = held()?.let { "Money: $it" }
        }
        return listOfNotNull(problem, unsent).joinToString(" ").ifEmpty { null }
    }

    private fun save(file: MoneyFile) {
        dir.mkdirs()
        writeSealed(File(dir, MONEY_FILE), file.toJson(), cipher)
    }

    private fun attempt(before: MoneyFile?, at: Long): Pair<MoneyFile, String?> {
        val result = try {
            JSONObject(read().trim().lines().last())
        } catch (e: JSONException) {
            JSONObject()
        }
        val categories = if (result.optString("status") == "ok") parseConnectorMonth(result.optString("text")) else null
        return when {
            categories != null ->
                MoneyFile(at, false, false, MoneyReport(at, MoneyReading(categories, at))) to null
            result.optString("status") == "unavailable" ->
                MoneyFile(at, false, false, MoneyReport(at, null)) to "Money: ${result.optString("reason")}"
            // The older figures stay, and show their age.
            else -> MoneyFile(at, true, before?.sent ?: false, before?.report, (before?.failures ?: 0) + 1) to
                "Money: ${result.optString("reason").ifEmpty { "could not be read" }}"
        }
    }
}

/** Runs Read-Money.ps1, which sits beside the judgment script. */
fun readMoneyByScript(script: File, workDir: File, shell: String = "pwsh", timeoutSeconds: Long = 240): String {
    // A reason of its own for each way the script gives no answer.
    fun failed(reason: String) = JSONObject().put("status", "failed").put("reason", reason).toString()
    if (!script.isFile) return failed("Read-Money.ps1 is missing")
    workDir.mkdirs()
    val output = File(workDir, "money-output.txt")
    output.delete()
    val process = try {
        ProcessBuilder(shell, "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File", script.absolutePath)
            .redirectOutput(output).redirectError(ProcessBuilder.Redirect.DISCARD).start()
    } catch (e: IOException) {
        return failed("PowerShell could not be started")
    }
    val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
    if (!finished) {
        process.descendants().forEach { it.destroyForcibly() }
        process.destroyForcibly()
    }
    // The figures are kept in money.json only.
    val printed = (if (output.isFile) output.readText() else "").also { output.delete() }
    return printed.ifBlank {
        failed(
            if (finished) "Read-Money.ps1 printed nothing (exit ${process.exitValue()})"
            else "Read-Money.ps1 did not finish in $timeoutSeconds s",
        )
    }
}
