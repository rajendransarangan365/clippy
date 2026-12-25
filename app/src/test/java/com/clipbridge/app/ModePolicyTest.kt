package com.clipbridge.app

import com.clipbridge.app.core.DeviceMode
import com.clipbridge.app.core.ModePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModePolicyTest {

    @Test
    fun sendMode_allowsOutboundAndHce_blocksIncomingAndReader() {
        assertTrue(ModePolicy.canAutoSendOutbound(DeviceMode.SEND))
        assertTrue(ModePolicy.canServeNfcHce(DeviceMode.SEND, nfcShareEnabled = true))
        assertFalse(ModePolicy.canServeNfcHce(DeviceMode.SEND, nfcShareEnabled = false))
        assertFalse(ModePolicy.shouldEnableNfcReader(DeviceMode.SEND))
        assertFalse(ModePolicy.shouldAcceptIncomingBt(DeviceMode.SEND))
        assertTrue(ModePolicy.shouldStageForNfc(DeviceMode.SEND, "clipboard"))
        assertTrue(ModePolicy.shouldStageForNfc(DeviceMode.SEND, "dialer"))
        assertFalse(ModePolicy.shouldStageForNfc(DeviceMode.SEND, "received"))
        assertFalse(ModePolicy.shouldStageForNfc(DeviceMode.SEND, "nfc"))
    }

    @Test
    fun receiveMode_blocksAllOutboundAndHce_allowsIncomingAndReader() {
        assertFalse(ModePolicy.canAutoSendOutbound(DeviceMode.RECEIVE))
        assertFalse(ModePolicy.canServeNfcHce(DeviceMode.RECEIVE, nfcShareEnabled = true))
        assertTrue(ModePolicy.shouldEnableNfcReader(DeviceMode.RECEIVE))
        assertTrue(ModePolicy.shouldAcceptIncomingBt(DeviceMode.RECEIVE))
        assertFalse(ModePolicy.shouldStageForNfc(DeviceMode.RECEIVE, "clipboard"))
        assertFalse(ModePolicy.shouldStageForNfc(DeviceMode.RECEIVE, "manual"))
    }

    @Test
    fun vcardExtraction_extractsPhoneFromVivoContactShare() {
        val vcard = """
            BEGIN:VCARD
            VERSION:3.0
            FN:Arjun
            TEL;TYPE=CELL:+91 98765 43210
            END:VCARD
        """.trimIndent()
        assertEquals("+919876543210", ModePolicy.extractPhoneFromVcard(vcard))

        val plainTel = "BEGIN:VCARD\nTEL:9442435655\nEND:VCARD"
        assertEquals("9442435655", ModePolicy.extractPhoneFromVcard(plainTel))

        val noTel = "BEGIN:VCARD\nFN:Note Only\nEND:VCARD"
        assertNull(ModePolicy.extractPhoneFromVcard(noTel))
    }
}
