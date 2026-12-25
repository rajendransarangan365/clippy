package com.clipbridge.app

import com.clipbridge.app.core.CryptoEngine
import com.clipbridge.app.core.RemoteCallGateResult
import com.clipbridge.app.core.RemoteCallPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteCallPolicyTest {

    @Test
    fun sanitizeDialNumber_acceptsValidAndRejectsInvalid() {
        assertEquals("+919876543210", RemoteCallPolicy.sanitizeDialNumber("+91 98765-43210"))
        assertEquals("08047112233", RemoteCallPolicy.sanitizeDialNumber("(080) 4711 2233"))
        assertEquals("*121#", RemoteCallPolicy.sanitizeDialNumber("*121#"))
        assertNull(RemoteCallPolicy.sanitizeDialNumber("12"))
        assertNull(RemoteCallPolicy.sanitizeDialNumber("call me now"))
        assertNull(RemoteCallPolicy.sanitizeDialNumber("+91 98765;DROP TABLE"))
    }

    @Test
    fun shouldInterceptOutgoingCall_onlyWhenEnabledAndConnectedToTrustedPeer() {
        assertTrue(RemoteCallPolicy.shouldInterceptOutgoingCall(true, true, true))
        assertFalse(RemoteCallPolicy.shouldInterceptOutgoingCall(false, true, true))
        assertFalse(RemoteCallPolicy.shouldInterceptOutgoingCall(true, false, true))
        assertFalse(RemoteCallPolicy.shouldInterceptOutgoingCall(true, true, false))
    }

    @Test
    fun evaluateIncomingDial_enforcesAllSecurityGates() {
        assertEquals(RemoteCallGateResult.ALLOW, RemoteCallPolicy.evaluateIncomingDial(true, true, true, "+91 9876543210"))
        assertEquals(RemoteCallGateResult.UNAUTHORIZED, RemoteCallPolicy.evaluateIncomingDial(true, false, true, "+919876543210"))
        assertEquals(RemoteCallGateResult.HOST_DISABLED, RemoteCallPolicy.evaluateIncomingDial(false, true, true, "+919876543210"))
        assertEquals(RemoteCallGateResult.NO_PERMISSION, RemoteCallPolicy.evaluateIncomingDial(true, true, false, "+919876543210"))
        assertEquals(RemoteCallGateResult.INVALID_NUMBER, RemoteCallPolicy.evaluateIncomingDial(true, true, true, "abc"))
    }

    @Test
    fun dialRequestFrame_roundTripsWithAesGcmEncryption() {
        val alice = CryptoEngine.generateIdentityKeyPair()
        val bob = CryptoEngine.generateIdentityKeyPair()
        val keyA = CryptoEngine.deriveSessionKey(alice.private, bob.public, "alice", "bob")
        val keyB = CryptoEngine.deriveSessionKey(bob.private, alice.public, "bob", "alice")

        val frame = BridgeProtocol.buildDialRequestFrame("alice", "bob", "+919442435655", seq = 7L, sessionKey = keyA)
        val encoded = BridgeProtocol.encodeFrame(frame)
        val decoded = BridgeProtocol.decodeFrame(encoded)

        assertNotNull(decoded)
        assertEquals(FrameKind.DIAL_REQ, decoded!!.kind)
        assertEquals(BridgeProtocol.ENC_AES_GCM, decoded.enc)
        assertEquals("+919442435655", BridgeProtocol.extractAndVerifyPayload(decoded, keyB))
    }

    @Test
    fun incomingCallAndActionFrames_roundTrip() {
        val inc = ProtocolFrame(
            version = BridgeProtocol.PROTOCOL_VERSION_V2,
            kind = FrameKind.INCOMING_CALL,
            senderDeviceId = "devA",
            recipientDeviceId = "devB",
            ackStatus = "RINGING",
            deviceName = "Alex",
            payload = "+919876543210",
        )
        val decInc = BridgeProtocol.decodeFrame(BridgeProtocol.encodeFrame(inc))
        assertNotNull(decInc)
        assertEquals(FrameKind.INCOMING_CALL, decInc!!.kind)
        assertEquals("RINGING", decInc.ackStatus)
        assertEquals("Alex", decInc.deviceName)

        val act = ProtocolFrame(
            version = BridgeProtocol.PROTOCOL_VERSION_V2,
            kind = FrameKind.CALL_ACTION,
            senderDeviceId = "devB",
            recipientDeviceId = "devA",
            ackStatus = "ANSWER",
        )
        val decAct = BridgeProtocol.decodeFrame(BridgeProtocol.encodeFrame(act))
        assertNotNull(decAct)
        assertEquals(FrameKind.CALL_ACTION, decAct!!.kind)
        assertEquals("ANSWER", decAct.ackStatus)
    }
}
