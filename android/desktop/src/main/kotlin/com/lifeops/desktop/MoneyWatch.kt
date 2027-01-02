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

/** A read that failed is tried again this much later. */
private const val RETRY_MS = HOUR_MS

private data class MoneyFile(val triedAt: Long, val failed: Boolean, val sent: Boolean, val report: MoneyReport?) {
    fun toJson(): String = JSONObject().put("triedAt", triedAt).put("failed", failed).put("sent", sent)
        .putOpt("report", report?.toJson()).toString()
}

private fun loadMoney(dir: File, cipher: SecretCipher): MoneyFile? = try {
    val o = JSONObject(readSealed(File(dir, MONEY_FILE), cipher))
    MoneyFile(o.getLong("triedAt"), o.getBoolean("failed"), o.getBoolean("sent"),
        o.optJSONObject("report")?.let(MoneyReport::fromJson))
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
 */
class MoneyWatch(
    private val dir: File,
    private val read: () -> String,
    private val publish: () -> String?,
    private val now: () -> Long = System::currentTimeMillis,
    private val cipher: SecretCipher = systemCipher,
) {
    /** Reads when due. Returns what to log, or null. */
    fun tick(config: WatcherConfig): String? {
        sealFile(File(dir, MONEY_FILE), cipher)
        val before = loadMoney(dir, cipher)
        val at = now()
        val on = config.judge && config.moneyHours > 0
        val wait = if (before?.failed == true) RETRY_MS else config.moneyHours * HOUR_MS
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
        if (file.report != null && !file.sent && publish() == null) save(file.copy(sent = true))
        return problem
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
            else -> MoneyFile(at, true, before?.sent ?: false, before?.report) to
                "Money: ${result.optString("reason").ifEmpty { "could not be read" }}"
        }
    }
}

/** Runs Read-Money.ps1, which sits beside the judgment script. */
fun readMoneyByScript(script: File, workDir: File, shell: String = "pwsh", timeoutSeconds: Long = 240): String {
    if (!script.isFile) return ""
    workDir.mkdirs()
    val output = File(workDir, "money-output.txt")
    output.delete()
    val process = try {
        ProcessBuilder(shell, "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File", script.absolutePath)
            .redirectOutput(output).redirectError(ProcessBuilder.Redirect.DISCARD).start()
    } catch (e: IOException) {
        return ""
    }
    if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
        process.descendants().forEach { it.destroyForcibly() }
        process.destroyForcibly()
    }
    // The figures are kept in money.json only.
    return (if (output.isFile) output.readText() else "").also { output.delete() }
}
