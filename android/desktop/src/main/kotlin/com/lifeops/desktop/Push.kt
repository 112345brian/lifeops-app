package com.lifeops.desktop

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64

/*
 * A push to the phone through Firebase Cloud Messaging's HTTP v1 API, signed
 * with a service-account key the user downloads. The message only says "look":
 * no task text leaves this way. Without the key file nothing is sent.
 */

private const val SCOPE = "https://www.googleapis.com/auth/firebase.messaging"

fun interface Pusher {
    fun send(deviceToken: String, urgent: Boolean): Push.Outcome
}

class Push(
    private val fixedKey: File? = null,
    private val tokenEndpoint: String = "https://oauth2.googleapis.com/token",
    private val sendEndpoint: String = "https://fcm.googleapis.com",
    private val now: () -> Long = System::currentTimeMillis,
    private val cipher: SecretCipher = systemCipher,
) : Pusher {
    private var access: String? = null
    private var accessUntil = 0L

    /** Looked up each time: the watcher may move an old key while this runs. */
    private val keyFile: File get() = fixedKey ?: defaultKeyFile()

    /** Whether there is a key at all; its content is not checked. */
    val configured: Boolean get() = keyFile.isFile

    enum class Outcome { SENT, OFF, GONE, FAILED }

    /**
     * [urgent] is high priority, for what the phone will show at once. [Outcome.GONE]
     * means the phone's address no longer works. Never throws.
     */
    @Synchronized
    override fun send(deviceToken: String, urgent: Boolean): Outcome {
        if (!configured) return Outcome.OFF
        return try {
            val key = readKey(keyFile)
            val project = key.getString("project_id")
            require(project.matches(Regex("[a-z0-9-]+"))) { "Bad project id" }
            val message = JSONObject().put("token", deviceToken)
                .put("data", JSONObject().put("type", "sync"))
                .put("android", JSONObject().put("priority", if (urgent) "HIGH" else "NORMAL")
                    // Waiting pushes of one kind are one push.
                    .put("collapse_key", if (urgent) "lifeops-answer" else "lifeops-sync"))
            val (code, body) = post(
                "$sendEndpoint/v1/projects/$project/messages:send", "application/json; charset=utf-8",
                JSONObject().put("message", message).toString(), access(key),
            )
            when {
                code == 200 -> Outcome.SENT
                code == 404 || "UNREGISTERED" in body -> Outcome.GONE
                else -> Outcome.FAILED.also { if (code == 401) access = null }
            }
        } catch (e: Exception) {
            Outcome.FAILED
        }
    }

    /**
     * The key as downloaded is plain JSON. The first push stores it encrypted for
     * this Windows user, in the same file.
     */
    private fun readKey(file: File): JSONObject {
        val text = file.readText().removePrefix("\uFEFF").trim()
        if (!text.startsWith("{")) return JSONObject(cipher.decrypt(text))
        val key = JSONObject(text)
        if (key.has("private_key")) protect(file, text)
        return key
    }

    /** Leaves the plain file, which still works, if anything here fails. */
    private fun protect(file: File, plain: String) {
        var part: File? = null
        try {
            val stored = cipher.encrypt(plain)
            if (cipher.decrypt(stored) != plain) return
            part = File.createTempFile("fcm", ".tmp", file.absoluteFile.parentFile).apply { writeText(stored) }
            Files.move(part.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: Exception) {
            // Tried again at the next push.
        } finally {
            part?.delete()
        }
    }

    private fun access(key: JSONObject): String {
        access?.takeIf { now() < accessUntil }?.let { return it }
        val seconds = now() / 1000
        val head = encode(JSONObject().put("alg", "RS256").put("typ", "JWT").toString().toByteArray())
        val claims = encode(
            JSONObject().put("iss", key.getString("client_email")).put("scope", SCOPE)
                // The fixed address, not the one in the file.
                .put("aud", "https://oauth2.googleapis.com/token").put("iat", seconds).put("exp", seconds + 3600)
                .toString().toByteArray(),
        )
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(privateKey(key.getString("private_key")))
            update("$head.$claims".toByteArray())
            encode(sign())
        }
        val form = "grant_type=" + URLEncoder.encode("urn:ietf:params:oauth:grant-type:jwt-bearer", "UTF-8") +
            "&assertion=$head.$claims.$signature"
        val (code, body) = post(tokenEndpoint, "application/x-www-form-urlencoded", form, null)
        if (code != 200) throw IOException("No access token ($code)")
        val reply = JSONObject(body)
        accessUntil = now() + (reply.optLong("expires_in", 3600) - 60) * 1000
        return reply.getString("access_token").also { access = it }
    }

    private fun privateKey(pem: String): PrivateKey {
        val bytes = Base64.getMimeDecoder().decode(pem.replace(Regex("-----[A-Z ]+-----"), "").replace("\\n", "").trim())
        return KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(bytes))
    }

    private fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private fun post(url: String, type: String, body: String, bearer: String?): Pair<Int, String> {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 5_000
            connection.readTimeout = 10_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Content-Type", type)
            bearer?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
            connection.doOutput = true
            connection.outputStream.use { it.write(body.toByteArray()) }
            val code = connection.responseCode
            val stream = if (code < 400) connection.inputStream else connection.errorStream
            return code to stream?.use { it.readBytes().decodeToString() }.orEmpty()
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        private const val KEY_NAME = "fcm-service-account.json"
        private fun assistantDir(): File = WatcherConfig.defaultFile().absoluteFile.parentFile

        /**
         * In `assistant-keys`, beside the assistant's folder: unattended Claude runs
         * in that folder and may not attach files from outside it. A key still in
         * the old place is used until [moveOldKey] moves it.
         */
        fun defaultKeyFile(assistant: File = assistantDir()): File {
            val new = File(assistant.path + "-keys", KEY_NAME)
            val old = File(assistant, KEY_NAME)
            return if (!new.isFile && old.isFile) old else new
        }

        /** Never replaces a key already in the new place. A failed move leaves the old one working. */
        fun moveOldKey(assistant: File = assistantDir()) {
            val new = File(assistant.path + "-keys", KEY_NAME)
            val old = File(assistant, KEY_NAME)
            if (new.exists() || !old.isFile) return
            try {
                new.parentFile.mkdirs()
                Files.move(old.toPath(), new.toPath())
            } catch (e: IOException) {
                // Tried again at the next start.
            }
        }
    }
}
