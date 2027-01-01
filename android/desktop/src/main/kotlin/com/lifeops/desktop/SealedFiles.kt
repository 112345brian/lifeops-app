package com.lifeops.desktop

import com.lifeops.briefing.sync.writeAtomically
import java.io.File
import java.io.IOException

/*
 * Files that hold money figures are kept encrypted for this Windows user (DPAPI).
 * A file written by an earlier version is read as it is, and sealed in place.
 */

private const val SEALED = "dpapi:"

fun writeSealed(file: File, content: String, cipher: SecretCipher) =
    writeAtomically(file, SEALED + cipher.encrypt(content))

/** Throws IOException for a file sealed by another user or machine; it is then read again from its source. */
fun readSealed(file: File, cipher: SecretCipher): String {
    val stored = file.readText()
    if (!stored.startsWith(SEALED)) return stored
    return try {
        cipher.decrypt(stored.removePrefix(SEALED).trim())
    } catch (e: Exception) {
        throw IOException("Cannot read ${file.name}", e)
    }
}

/** Seals a file left readable. On any failure it stays as it was. */
fun sealFile(file: File, cipher: SecretCipher) {
    runCatching {
        if (!file.isFile) return
        val content = file.readText()
        if (!content.startsWith(SEALED)) writeSealed(file, content, cipher)
    }
}
