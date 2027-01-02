package com.lifeops.desktop

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

private val onMac = System.getProperty("os.name").startsWith("Mac")

/** What secrets are kept with on this system. */
val systemCipher: SecretCipher = if (onMac) KeychainCipher() else DpapiCipher

private const val IV = 12
/** What `security` exits with when there is no such item. */
private const val NOT_FOUND = 44

/** Runs `security`, giving [input] on standard input; the exit code and what it printed. */
internal fun security(args: List<String>, input: String = ""): Pair<Int, String> {
    val process = ProcessBuilder(listOf("/usr/bin/security") + args).redirectError(ProcessBuilder.Redirect.DISCARD).start()
    process.outputStream.use { it.write(input.toByteArray()) }
    val out = process.inputStream.bufferedReader().readText()
    return process.waitFor() to out.trim()
}

/** AES-GCM under a key kept in the user's login Keychain, made the first time it is needed. */
class KeychainCipher(
    private val run: (List<String>, String) -> Pair<Int, String> = ::security,
) : SecretCipher {
    private val key by lazy {
        val find = listOf("find-generic-password", "-s", "LifeOps", "-a", "secrets", "-w")
        var (code, found) = run(find, "")
        if (code == NOT_FOUND) {
            val fresh = Base64.getEncoder().encodeToString(ByteArray(32).also(SecureRandom()::nextBytes))
            // On standard input, so that the key is never in a process's arguments.
            run(listOf("-i"), "add-generic-password -s LifeOps -a secrets -w $fresh\n")
            run(find, "").let { code = it.first; found = it.second }
        }
        // Any other failure must not make a new key: what the old one sealed would be lost.
        check(code == 0 && found.isNotEmpty()) { "Cannot read the LifeOps key from the Keychain" }
        SecretKeySpec(Base64.getDecoder().decode(found), "AES")
    }

    override fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
        return Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(plain.toByteArray()))
    }

    override fun decrypt(stored: String): String {
        val bytes = Base64.getDecoder().decode(stored)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, IV))
        return String(cipher.doFinal(bytes, IV, bytes.size - IV))
    }
}

/** Copies through AppKit, marked so that clipboard managers do not keep it. */
internal fun copySecretOnMac(text: String): Boolean = runCatching {
    val script = """ObjC.import('AppKit');
        var data = $.NSFileHandle.fileHandleWithStandardInput.readDataToEndOfFile;
        var text = $.NSString.alloc.initWithDataEncoding(data, 4);
        var board = $.NSPasteboard.generalPasteboard;
        board.clearContents;
        board.setStringForType('', 'org.nspasteboard.ConcealedType');
        board.setStringForType(text, 'public.utf8-plain-text');"""
    val process = ProcessBuilder("/usr/bin/osascript", "-l", "JavaScript", "-e", script)
        .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
    process.outputStream.use { it.write(text.toByteArray()) }
    process.waitFor() == 0
}.getOrDefault(false)

/** [copySecret] on whichever system this is. */
internal fun copyPrivately(text: String): Boolean = if (onMac) copySecretOnMac(text) else copySecret(text)
