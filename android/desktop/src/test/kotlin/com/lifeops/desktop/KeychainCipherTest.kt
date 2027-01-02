package com.lifeops.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class KeychainCipherTest {
    private var stored: String? = null
    private val calls = mutableListOf<List<String>>()
    private var failWith: Int? = null

    private fun run(args: List<String>, input: String): Pair<Int, String> {
        calls += args
        failWith?.let { return it to "" }
        if (args == listOf("-i")) {
            stored = input.trim().substringAfterLast(' ')
            return 0 to ""
        }
        return stored?.let { 0 to it } ?: (44 to "")
    }

    @Test fun `one key is made, kept and never passed as an argument`() {
        val sealed = KeychainCipher(::run).encrypt("token ü")
        assertFalse("token" in sealed)
        assertEquals("token ü", KeychainCipher(::run).decrypt(sealed))
        assertEquals(1, calls.count { it == listOf("-i") })
        assertFalse(calls.flatten().any { it == stored })
    }

    @Test fun `a keychain that cannot be read does not get a new key`() {
        failWith = 51
        assertThrows(IllegalStateException::class.java) { KeychainCipher(::run).encrypt("x") }
        assertFalse(listOf("-i") in calls)
    }

    @Test fun `empty text comes back empty`() {
        val cipher = KeychainCipher(::run)
        assertEquals("", cipher.decrypt(cipher.encrypt("")))
    }
}
