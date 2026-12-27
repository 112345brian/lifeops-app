package com.lifeops.desktop

import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.daysOffChanges
import com.lifeops.briefing.scheduling.workHours
import com.sun.jna.platform.win32.Crypt32Util
import java.time.Duration
import java.io.File
import java.util.Base64
import java.util.Properties

/** Turns a secret into what is stored on disk, and back. */
interface SecretCipher {
    fun encrypt(plain: String): String
    fun decrypt(stored: String): String
}

/** Windows DPAPI: only this Windows user on this machine can decrypt. */
object DpapiCipher : SecretCipher {
    override fun encrypt(plain: String): String =
        Base64.getEncoder().encodeToString(Crypt32Util.cryptProtectData(plain.toByteArray()))

    override fun decrypt(stored: String): String =
        String(Crypt32Util.cryptUnprotectData(Base64.getDecoder().decode(stored)))
}

data class DesktopConfig(
    val flowSavvyUrl: String = "",
    val flowSavvyToken: String = "",
    /** For the "is there enough time" verdicts. */
    val hoursPerDay: Int = 3,
    /** Weekday hours and days off, as [WorkHours.encode] writes them. */
    val hoursByDay: String = "",
) {
    val workHours: WorkHours get() = workHours(Duration.ofHours(hoursPerDay.toLong()), hoursByDay)
    val canReachFlowSavvy: Boolean get() = flowSavvyUrl.isNotBlank() && flowSavvyToken.isNotBlank()
}

/** Days off were kept on this computer alone; they are synced now. */
fun moveDaysOff(settings: DesktopSettings, store: TaskStore) {
    val config = settings.load()
    val hours = config.workHours
    if (hours.daysOff.isEmpty()) return
    store.changeHours(daysOffChanges(emptySet(), hours.daysOff))
    settings.save(config.copy(hoursByDay = hours.copy(daysOff = emptySet()).encode()))
}

class DesktopSettings(
    private val file: File = defaultSettingsFile(),
    private val cipher: SecretCipher = DpapiCipher,
) {
    fun load(): DesktopConfig {
        val p = properties()
        val token = p.getProperty(KEY_TOKEN)?.let {
            // A file copied from another machine or user cannot be decrypted;
            // treat that as "no token" so the user can enter it again.
            runCatching { cipher.decrypt(it) }.getOrNull()
        }
        return DesktopConfig(
            flowSavvyUrl = p.getProperty(KEY_URL).orEmpty(),
            flowSavvyToken = token.orEmpty(),
            hoursPerDay = p.getProperty(KEY_HOURS)?.toIntOrNull()?.coerceIn(1, 24) ?: 3,
            hoursByDay = p.getProperty(KEY_HOURS_BY_DAY).orEmpty(),
        )
    }

    /** Where the earlier folder-based sync kept its files; see [TaskStore.importFolder]. */
    fun oldSyncDir(): File =
        properties().getProperty(KEY_SNAPSHOT)?.let { File(it).absoluteFile.parentFile }
            ?: File(System.getProperty("user.home"), "MEGA/lifeops")

    private fun properties() = Properties().also { p -> if (file.isFile) file.inputStream().use(p::load) }

    fun save(config: DesktopConfig) {
        // Keys no longer edited, such as the old folder, are kept.
        val p = properties()
        p.setProperty(KEY_URL, config.flowSavvyUrl)
        p.setProperty(KEY_HOURS, config.hoursPerDay.toString())
        p.setProperty(KEY_HOURS_BY_DAY, config.hoursByDay)
        if (config.flowSavvyToken.isNotBlank()) {
            p.setProperty(KEY_TOKEN, cipher.encrypt(config.flowSavvyToken))
        } else {
            p.remove(KEY_TOKEN)
        }
        file.parentFile?.mkdirs()
        file.outputStream().use { p.store(it, "LifeOps desktop") }
    }

    private companion object {
        const val KEY_HOURS_BY_DAY = "hours.byDay"
        const val KEY_SNAPSHOT = "snapshot.path"
        const val KEY_HOURS = "hours.per.day"
        const val KEY_URL = "flowsavvy.url"
        const val KEY_TOKEN = "flowsavvy.token.dpapi"

        fun defaultSettingsFile() = File(
            System.getenv("APPDATA") ?: System.getProperty("user.home"),
            "LifeOps/desktop.properties",
        )
    }
}
