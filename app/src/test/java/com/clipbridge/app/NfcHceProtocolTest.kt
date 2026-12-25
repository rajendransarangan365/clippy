package com.clipbridge.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM verification of NFC Forum Type 4 Tag HCE APDU helpers:
 * ensures compatibility with BOTH 7-byte and 8-byte (trailing Le=0x00) SELECT commands
 * emitted by Qualcomm/NXP (Moto Z2 Force) and MediaTek/Vivo NFC controllers.
 */
class NfcHceProtocolTest {

    @Test fun select_aid_matches_with_and_without_le() {
        val aid7 = byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, 0x07, 0xD2.toByte(), 0x76, 0x00, 0x00, 0x85.toByte(), 0x01, 0x01)
        val aidWithLe = aid7 + byteArrayOf(0x00)
        val wrongAid = byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, 0x07, 0xA0.toByte(), 0x00, 0x00, 0x00, 0x03, 0x10, 0x10)

        assertTrue(NfcHceService.isSelectAid(aid7))
        assertTrue(NfcHceService.isSelectAid(aidWithLe))
        assertFalse(NfcHceService.isSelectAid(wrongAid))
    }

    @Test fun select_cc_and_ndef_accept_trailing_le_byte() {
        val ccPrefix = byteArrayOf(0x00, 0xA4.toByte(), 0x00, 0x0C, 0x02, 0xE1.toByte(), 0x03)
        val ccWithLe = ccPrefix + byteArrayOf(0x00)
        val ndefPrefix = byteArrayOf(0x00, 0xA4.toByte(), 0x00, 0x0C, 0x02, 0xE1.toByte(), 0x04)
        val ndefWithLe = ndefPrefix + byteArrayOf(0x00)

        assertTrue(NfcHceService.matchesPrefix(ccPrefix, ccPrefix))
        assertTrue(NfcHceService.matchesPrefix(ccWithLe, ccPrefix))
        assertTrue(NfcHceService.matchesPrefix(ndefPrefix, ndefPrefix))
        assertTrue(NfcHceService.matchesPrefix(ndefWithLe, ndefPrefix))
        assertFalse(NfcHceService.matchesPrefix(ccPrefix, ndefPrefix))
    }

    @Test fun wrap_ndef_encodes_big_endian_length_prefix() {
        val payload = "1234567890".toByteArray(Charsets.UTF_8)
        val wrapped = NfcHceService.wrapNdefBytes(payload)
        assertEquals(2 + payload.size, wrapped.size)
        val decodedLen = ((wrapped[0].toInt() and 0xFF) shl 8) or (wrapped[1].toInt() and 0xFF)
        assertEquals(payload.size, decodedLen)
        assertEquals("1234567890", String(wrapped, 2, decodedLen, Charsets.UTF_8))
    }
}
