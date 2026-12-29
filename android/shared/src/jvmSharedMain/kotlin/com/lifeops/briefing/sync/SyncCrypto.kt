package com.lifeops.briefing.sync

import com.google.crypto.tink.subtle.AesGcmJce
import com.google.crypto.tink.subtle.Hkdf
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.withoutMoney
import org.json.JSONException
import org.json.JSONObject
import java.security.GeneralSecurityException

/*
 * What the phone and the computer paste between them is either the old sync key,
 * or "key.secret". The key names the place in Firestore and the server sees it;
 * the secret is never sent anywhere, and everything written under the key is
 * encrypted with it (AES-256-GCM from Google Tink).
 */

private const val PART = "[A-Za-z0-9_-]{32,128}"
private val SYNC_KEY = Regex("$PART(\\.$PART)?")

/** Whether [key] is a pairing code, old or encrypted. */
fun isSyncKey(key: String): Boolean = SYNC_KEY.matches(key)

/** Whether what is synced under [key] is encrypted. */
fun isEncryptedSyncKey(key: String): Boolean = isSyncKey(key) && '.' in key

/** A new key with a new secret. */
fun newPairingCode(): String = "${newSyncKey()}.${newSyncKey()}"

/**
 * Encrypts what one secret protects. The [place] a thing is stored is bound to
 * it, so the server cannot move one document's content to another.
 */
internal class SyncCipher(secret: String) {
    private val aead = AesGcmJce(
        Hkdf.computeHkdf("HMACSHA256", secret.toByteArray(), ByteArray(0), "lifeops sync 1".toByteArray(), 32),
    )

    fun seal(plain: ByteArray, place: String): ByteArray = aead.encrypt(plain, place.toByteArray())

    fun open(sealed: ByteArray, place: String): ByteArray = try {
        aead.decrypt(sealed, place.toByteArray())
    } catch (e: GeneralSecurityException) {
        throw SyncException(WRONG_KEY, e)
    }

    companion object {
        const val WRONG_KEY = "Wrong sync key"
    }
}

/*
 * Money never leaves a device unencrypted: under an old key, which has no
 * secret, it is taken out of what would be sent.
 */

/**
 * The id of the operations that carry planned costs (names, amounts, payees).
 * Under an old key they stay on the device; a new key sends everything again.
 */
internal const val MONEY_OPS_ID = COSTS_ID

/** The computer's document for the phone, without its money figures. */
internal fun outboxWithoutMoney(json: String): String = try {
    JSONObject(json).apply { remove("money") }.toString()
} catch (e: JSONException) {
    json
}

/** The phone's snapshot, without any money in its briefing. */
internal fun snapshotWithoutMoney(json: String): String {
    val snapshot = try {
        JSONObject(json)
    } catch (e: JSONException) {
        return json
    }
    val briefing = snapshot.optJSONObject("briefing") ?: return json
    val without = BriefingState.fromJson(briefing.toString()).withoutMoney()
    return snapshot.put("briefing", JSONObject(without.toJson())).toString()
}
