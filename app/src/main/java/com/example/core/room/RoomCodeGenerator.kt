package com.example.core.room

import java.security.SecureRandom

/**
 * Generates and validates high-entropy 8-character uppercase room codes excluding
 * visually ambiguous characters (0, 1, I, O), plus ephemeral non-PII session tokens.
 */
object RoomCodeGenerator {
    const val ROOM_CODE_LENGTH = 8
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private const val TOKEN_ALPHABET = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
    private val VALID_REGEX = Regex("^[A-HJ-NP-Z2-9]{8}$")
    private val secureRandom = SecureRandom()

    fun generate(): String {
        val chars = CharArray(ROOM_CODE_LENGTH) {
            ALPHABET[secureRandom.nextInt(ALPHABET.length)]
        }
        return String(chars)
    }

    fun generateCallerTag(): String {
        val suffix = CharArray(4) {
            ALPHABET[secureRandom.nextInt(ALPHABET.length)]
        }
        return "Holo-${String(suffix)}"
    }

    fun generateReceiverToken(): String {
        val chars = CharArray(16) {
            TOKEN_ALPHABET[secureRandom.nextInt(TOKEN_ALPHABET.length)]
        }
        return "rx_${String(chars)}"
    }

    fun normalize(raw: String): String =
        raw.uppercase()
            .filter { it.isLetterOrDigit() }
            .take(ROOM_CODE_LENGTH)

    fun isValid(code: String): Boolean =
        VALID_REGEX.matches(code)

    fun formatForDisplay(code: String): String {
        val clean = normalize(code)
        return if (clean.length > 4) {
            "${clean.substring(0, 4)}-${clean.substring(4)}"
        } else {
            clean
        }
    }
}
