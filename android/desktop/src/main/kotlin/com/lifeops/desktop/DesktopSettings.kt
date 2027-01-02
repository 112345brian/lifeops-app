package com.lifeops.desktop

import com.lifeops.briefing.ai.AiKind
import com.lifeops.briefing.ai.AiSettings
import com.lifeops.briefing.scheduling.COMING_UP_CHOICES
import com.lifeops.briefing.scheduling.COMING_UP_DAYS
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.daysOffChanges
import com.lifeops.briefing.scheduling.maxSeed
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

/** Light, dark, or as Windows is set. */
enum class ThemeChoice { Auto, Light, Dark }

data class DesktopConfig(
    val flowSavvyUrl: String = "",
    val flowSavvyToken: String = "",
    /** For the "is there enough time" verdicts. */
    val hoursPerDay: Int = 3,
    /** Weekday hours and days off, as [WorkHours.encode] writes them. */
    val hoursByDay: String = "",
    /** The model Refresh asks. */
    val ai: AiSettings = AiSettings(),
    val theme: ThemeChoice = ThemeChoice.Auto,
    /** How many days after today "Coming up" covers. */
    val comingUpDays: Int = COMING_UP_DAYS,
) {
    val workHours: WorkHours get() = workHours(Duration.ofHours(hoursPerDay.toLong()), hoursByDay)
    val canReachFlowSavvy: Boolean get() = flowSavvyUrl.isNotBlank() && flowSavvyToken.isNotBlank()
}

/** Days off and the daily maximum were kept on this computer alone; they are synced now. */
fun moveLocalHours(settings: DesktopSettings, store: TaskStore) {
    val config = settings.load()
    val hours = config.workHours
    // Stamped below the phone's, so that the phone's maximum wins the first time.
    store.changeHours(maxSeed(store.storedHours(), hours), at = 1)
    if (hours.daysOff.isEmpty()) return
    store.changeHours(daysOffChanges(emptySet(), hours.daysOff))
    settings.save(config.copy(hoursByDay = hours.copy(daysOff = emptySet()).encode()))
}

class DesktopSettings(
    private val file: File = defaultSettingsFile(),
    private val cipher: SecretCipher = systemCipher,
) {
    fun load(): DesktopConfig {
        val p = properties()
        return DesktopConfig(
            flowSavvyUrl = p.getProperty(KEY_URL).orEmpty(),
            flowSavvyToken = p.secret(KEY_TOKEN),
            hoursPerDay = p.getProperty(KEY_HOURS)?.toIntOrNull()?.coerceIn(1, 24) ?: 3,
            hoursByDay = p.getProperty(KEY_HOURS_BY_DAY).orEmpty(),
            theme = ThemeChoice.entries.find { it.name == p.getProperty(KEY_THEME) } ?: ThemeChoice.Auto,
            comingUpDays = p.getProperty(KEY_COMING_UP)?.toIntOrNull()?.takeIf { it in COMING_UP_CHOICES }
                ?: COMING_UP_DAYS,
            ai = AiSettings(
                kind = AiKind.entries.find { it.name == p.getProperty(KEY_AI_KIND) } ?: AiKind.ANTHROPIC,
                anthropicKey = p.secret(KEY_ANTHROPIC),
                anthropicModel = p.getProperty(KEY_ANTHROPIC_MODEL).orEmpty(),
                openAiKey = p.secret(KEY_OPENAI),
                openAiBaseUrl = p.getProperty(KEY_OPENAI_URL).orEmpty(),
                openAiModel = p.getProperty(KEY_OPENAI_MODEL).orEmpty(),
                planUrl = p.getProperty(KEY_PLAN_URL).orEmpty(),
                planToken = p.secret(KEY_PLAN_TOKEN),
            ),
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
        p.setSecret(KEY_TOKEN, config.flowSavvyToken)
        p.setProperty(KEY_THEME, config.theme.name)
        p.setProperty(KEY_COMING_UP, config.comingUpDays.toString())
        p.setProperty(KEY_AI_KIND, config.ai.kind.name)
        p.setSecret(KEY_ANTHROPIC, config.ai.anthropicKey)
        p.setProperty(KEY_ANTHROPIC_MODEL, config.ai.anthropicModel)
        p.setSecret(KEY_OPENAI, config.ai.openAiKey)
        p.setProperty(KEY_OPENAI_URL, config.ai.openAiBaseUrl)
        p.setProperty(KEY_OPENAI_MODEL, config.ai.openAiModel)
        p.setProperty(KEY_PLAN_URL, config.ai.planUrl)
        p.setSecret(KEY_PLAN_TOKEN, config.ai.planToken)
        file.parentFile?.mkdirs()
        file.outputStream().use { p.store(it, "LifeOps desktop") }
    }

    // A file copied from another machine or user cannot be decrypted; that
    // reads as "none", so the user can enter it again.
    private fun Properties.secret(key: String): String =
        getProperty(key)?.let { runCatching { cipher.decrypt(it) }.getOrNull() }.orEmpty()

    private fun Properties.setSecret(key: String, value: String) {
        if (value.isNotBlank()) setProperty(key, cipher.encrypt(value)) else remove(key)
    }

    private companion object {
        const val KEY_AI_KIND = "ai.kind"
        const val KEY_ANTHROPIC = "ai.anthropic.key.dpapi"
        const val KEY_ANTHROPIC_MODEL = "ai.anthropic.model"
        const val KEY_OPENAI = "ai.openai.key.dpapi"
        const val KEY_OPENAI_URL = "ai.openai.url"
        const val KEY_OPENAI_MODEL = "ai.openai.model"
        const val KEY_PLAN_URL = "ai.plan.url"
        const val KEY_PLAN_TOKEN = "ai.plan.token.dpapi"
        const val KEY_THEME = "appearance.theme"
        const val KEY_COMING_UP = "comingUp.days"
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
