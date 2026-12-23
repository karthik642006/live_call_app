package com.example

import com.example.core.room.RoomCodeGenerator
import com.example.core.signalling.IceCandidateModel
import com.example.core.signalling.RoomStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomCodeGeneratorTest {

    @Test
    fun generatedCodesMatchStrictFormatAndLength() {
        val codes = (1..200).map { RoomCodeGenerator.generate() }
        assertTrue(codes.all { it.length == RoomCodeGenerator.ROOM_CODE_LENGTH })
        assertTrue(codes.all { RoomCodeGenerator.isValid(it) })
        assertTrue("Generated codes should be unique", codes.toSet().size > 195)
    }

    @Test
    fun generatedCallerTagsAndReceiverTokensHaveExpectedFormat() {
        val tag = RoomCodeGenerator.generateCallerTag()
        val token = RoomCodeGenerator.generateReceiverToken()
        assertTrue(tag.startsWith("Holo-"))
        assertEquals(9, tag.length)
        assertTrue(token.startsWith("rx_"))
        assertEquals(19, token.length)
    }

    @Test
    fun normalizeAndValidateHandleDashesAndLowercase() {
        val normalized = RoomCodeGenerator.normalize("h7k9-m2p4")
        assertEquals("H7K9M2P4", normalized)
        assertTrue(RoomCodeGenerator.isValid(normalized))
        assertEquals("H7K9-M2P4", RoomCodeGenerator.formatForDisplay(normalized))
    }

    @Test
    fun ambiguousAndShortCodesFailValidation() {
        assertFalse(RoomCodeGenerator.isValid("H7K9"))
        assertFalse(RoomCodeGenerator.isValid("01IOABCD"))
        assertFalse(RoomCodeGenerator.isValid("H7K9M2P4!"))
    }

    @Test
    fun iceCandidateFingerprintDeduplicatesIdenticalCandidates() {
        val first = IceCandidateModel(id = "a", sdpMid = "0", sdpMLineIndex = 0, candidate = "cand:1")
        val second = IceCandidateModel(id = "b", sdpMid = "0", sdpMLineIndex = 0, candidate = "cand:1")
        assertEquals(first.fingerprint, second.fingerprint)
    }

    @Test
    fun roomStatusWireRoundTripSupportsAllPhase2States() {
        RoomStatus.entries.forEach { status ->
            assertEquals(status, RoomStatus.fromWire(status.wireValue))
        }
    }
}
