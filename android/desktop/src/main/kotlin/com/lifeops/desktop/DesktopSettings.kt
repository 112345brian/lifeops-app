package com.lifeops.desktop

import com.lifeops.briefing.data.SNAPSHOT_FILE_NAME
import com.sun.jna.platform.win32.Crypt32Util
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
    val snapshotPath: String,
    val flowSavvyUrl: String = "",
    val flowSavvyToken: String = "",
    /** For the "is there enough time" verdicts. */
    val hoursPerDay: Int = 3,
) {
    /** The synced folder is the one the snapshot arrives in. */
    val syncDir: File get() = File(snapshotPath).absoluteFile.parentFile ?: File(snapshotPath).absoluteFile
    val canReachFlowSavvy: Boolean get() = flowSavvyUrl.isNotBlank() && flowSavvyToken.isNotBlank()
}

class DesktopSettings(
    private val file: File = defaultSettingsFile(),
    private val cipher: SecretCipher = DpapiCipher,
) {
    fun load(): DesktopConfig {
        val p = Properties()
        if (file.isFile) file.inputStream().use(p::load)
        val token = p.getProperty(KEY_TOKEN)?.let {
            // A file copied from another machine or user cannot be decrypted;
            // treat that as "no token" so the user can enter it again.
            runCatching { cipher.decrypt(it) }.getOrNull()
        }
        return DesktopConfig(
            snapshotPath = p.getProperty(KEY_SNAPSHOT) ?: defaultSnapshotPath(),
            flowSavvyUrl = p.getProperty(KEY_URL).orEmpty(),
            flowSavvyToken = token.orEmpty(),
            hoursPerDay = p.getProperty(KEY_HOURS)?.toIntOrNull()?.coerceIn(1, 24) ?: 3,
        )
    }

    fun save(config: DesktopConfig) {
        val p = Properties()
        p.setProperty(KEY_SNAPSHOT, config.snapshotPath)
        p.setProperty(KEY_URL, config.flowSavvyUrl)
        p.setProperty(KEY_HOURS, config.hoursPerDay.toString())
        if (config.flowSavvyToken.isNotBlank()) p.setProperty(KEY_TOKEN, cipher.encrypt(config.flowSavvyToken))
        file.parentFile?.mkdirs()
        file.outputStream().use { p.store(it, "LifeOps desktop") }
    }

    private companion object {
        const val KEY_SNAPSHOT = "snapshot.path"
        const val KEY_HOURS = "hours.per.day"
        const val KEY_URL = "flowsavvy.url"
        const val KEY_TOKEN = "flowsavvy.token.dpapi"

        fun defaultSettingsFile() = File(
            System.getenv("APPDATA") ?: System.getProperty("user.home"),
            "LifeOps/desktop.properties",
        )

        fun defaultSnapshotPath() =
            File(System.getProperty("user.home"), "MEGA/lifeops/$SNAPSHOT_FILE_NAME").path
    }
}
