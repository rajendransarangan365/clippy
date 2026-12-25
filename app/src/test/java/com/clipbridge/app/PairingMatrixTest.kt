package com.clipbridge.app

import com.clipbridge.app.pairing.PairingBootstrap
import com.clipbridge.app.pairing.PairingError
import com.clipbridge.app.pairing.PairingManager
import com.clipbridge.app.pairing.PairingResult
import com.clipbridge.app.transport.BleDiscovery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Automated JVM verification for ClipBridge Universal Secure Pairing Redesign (P01–P20):
 * QR bootstrap, NFC URI bootstrap, manual code, expiry, single-use token, SAS mismatch,
 * self-pairing block, replay nonce, brute-force rate limiting, and strict BLE ClipBridge-only filtering.
 */
class PairingMatrixTest {

    @Test fun p01_p02_p04_qr_and_nfc_bootstrap_uri_roundtrip() {
        val mgr = PairingManager()
        val session = mgr.createSession("vivo-uuid", "Vivo X300", "ANDROID", "PHONE", nowMs = 1000L)
        val uri = session.bootstrap.toUriString()
        assertTrue(uri.startsWith("cb://p?"))
        assertTrue("Compact QR URI should stay under 290 chars for fast scanning (got ${uri.length})", uri.length < 290)
        // Ensure zero private key or long-lived secret words appear in QR/NFC bootstrap payload
        assertFalse(uri.contains("priv", ignoreCase = true))

        val parsed = PairingBootstrap.fromUriString(uri)
        assertNotNull(parsed)
        assertEquals("vivo-uuid", parsed!!.deviceId)
        assertEquals("Vivo X300", parsed.deviceName)

        val valid = mgr.validateIncomingBootstrap(uri, localDeviceId = "moto-uuid", nowMs = 2000L)
        assertTrue(valid is PairingResult.Success)
    }

    @Test fun p05_manual_code_verification_succeeds_once() {
        val mgr = PairingManager()
        val session = mgr.createSession("dev-a", "Phone A", nowMs = 1000L)
        val ok = mgr.verifyManualCode(session.manualCode, nowMs = 2000L)
        assertTrue(ok is PairingResult.Success)

        // Second use must be rejected (single-use token P07)
        val reused = mgr.verifyManualCode(session.manualCode, nowMs = 3000L)
        assertTrue(reused is PairingResult.Failure)
        assertEquals(PairingError.TOKEN_ALREADY_USED, (reused as PairingResult.Failure).error)
    }

    @Test fun p06_expired_qr_code_rejected_and_clock_skew_tolerated() {
        val mgr = PairingManager(sessionTtlMs = 120_000L, scannerClockSkewToleranceMs = 15 * 60_000L)
        val session = mgr.createSession("dev-a", "Phone A", nowMs = 1_000_000L)
        val uri = session.bootstrap.toUriString()
        // Simulated 2-minute phone clock drift (Moto Z2 Force behind Vivo X300): valid live scan succeeds!
        val skewOk = mgr.validateIncomingBootstrap(uri, localDeviceId = "dev-b", nowMs = 1_125_000L, strictExpiry = false)
        assertTrue("2-minute phone clock drift must not reject live QR", skewOk is PairingResult.Success)

        // Truly stale QR (>15m past expiry) OR strict host expiry is rejected cleanly!
        val session2 = mgr.createSession("dev-a", "Phone A", nowMs = 1_000_000L)
        val res = mgr.validateIncomingBootstrap(session2.bootstrap.toUriString(), localDeviceId = "dev-b", nowMs = 3_000_000L, strictExpiry = false)
        assertTrue(res is PairingResult.Failure)
        assertEquals(PairingError.SESSION_EXPIRED, (res as PairingResult.Failure).error)
    }

    @Test fun p07_p19_reused_qr_and_replay_nonce_rejected() {
        val mgr = PairingManager()
        val session = mgr.createSession("dev-a", "Phone A", nowMs = 1000L)
        val uri = session.bootstrap.toUriString()

        assertTrue(mgr.validateIncomingBootstrap(uri, "dev-b", nowMs = 2000L) is PairingResult.Success)
        val reuse = mgr.validateIncomingBootstrap(uri, "dev-b", nowMs = 3000L)
        assertTrue(reuse is PairingResult.Failure)
        assertEquals(PairingError.TOKEN_ALREADY_USED, (reuse as PairingResult.Failure).error)

        // Different token but replayed nonce must still be rejected (P19)
        val replayUri = session.bootstrap.copy(singleUseToken = "brandnewtok").toUriString()
        val replay = mgr.validateIncomingBootstrap(replayUri, "dev-b", nowMs = 4000L)
        assertTrue(replay is PairingResult.Failure)
        assertEquals(PairingError.REPLAY_DETECTED, (replay as PairingResult.Failure).error)
    }

    @Test fun p08_mutual_sas_matches_both_peers_and_rejects_mitm() {
        val mgr = PairingManager()
        val alice = mgr.createSession("alice", "Vivo X300", nowMs = 1000L)
        val bob = mgr.createSession("bob", "Moto Z2 Force", nowMs = 1000L)
        val eve = mgr.createSession("eve", "Unknown", nowMs = 1000L)

        val secretA = mgr.computeSharedSecret(alice.ephemeralKeyPair, bob.ephemeralKeyPair.public)
        val secretB = mgr.computeSharedSecret(bob.ephemeralKeyPair, alice.ephemeralKeyPair.public)
        val secretE = mgr.computeSharedSecret(eve.ephemeralKeyPair, bob.ephemeralKeyPair.public)

        val sasA = mgr.deriveVerificationSas("alice", "bob", secretA, alice.bootstrap.nonce)
        val sasB = mgr.deriveVerificationSas("bob", "alice", secretB, alice.bootstrap.nonce)
        val sasE = mgr.deriveVerificationSas("eve", "bob", secretE, alice.bootstrap.nonce)

        assertEquals("SAS must match identically on both peers", sasA, sasB)
        assertFalse("MITM must produce different SAS", sasA == sasE)
    }

    @Test fun p20_rate_limiting_locks_after_five_failed_attempts() {
        val mgr = PairingManager(maxFailedAttempts = 5, lockoutWindowMs = 60_000L)
        mgr.createSession("dev-a", "Phone A", nowMs = 1000L)
        for (i in 1..4) {
            val r = mgr.verifyManualCode("000000", nowMs = 1000L + i)
            assertTrue(r is PairingResult.Failure)
            assertEquals(PairingError.INVALID_CODE, (r as PairingResult.Failure).error)
        }
        val fifth = mgr.verifyManualCode("000000", nowMs = 1005L)
        assertTrue(fifth is PairingResult.Failure)
        assertEquals(PairingError.RATE_LIMITED, (fifth as PairingResult.Failure).error)

        // Even a valid code is blocked during lockout window!
        val blocked = mgr.verifyManualCode(mgr.currentHostedSession!!.manualCode, nowMs = 5000L)
        assertEquals(PairingError.RATE_LIMITED, (blocked as PairingResult.Failure).error)
    }

    @Test fun invalid_qr_scans_never_lock_out_user() {
        val mgr = PairingManager(maxFailedAttempts = 2)
        repeat(6) {
            val r = mgr.validateIncomingBootstrap("not-a-clipbridge-qr", "dev-b", nowMs = 2000L + it)
            assertEquals(PairingError.INVALID_PAYLOAD, (r as PairingResult.Failure).error)
        }
        val session = mgr.createSession("dev-a", "Phone A", nowMs = 3000L)
        val ok = mgr.validateIncomingBootstrap(session.bootstrap.toUriString(), "dev-b", nowMs = 4000L)
        assertTrue("Valid QR must still succeed after accidental bad camera scans", ok is PairingResult.Success)
    }

    @Test fun p14_p15_ble_discovery_excludes_unrelated_devices() {
        val clipBridgeUuid = ClipBridgeService.SERVICE_UUID.toString()
        val headphoneUuid = "0000110b-0000-1000-8000-00805f9b34fb" // A2DP Audio Sink
        val tvUuid = "0000fe2c-0000-1000-8000-00805f9b34fb"
        val scooterUuid = "0000fee7-0000-1000-8000-00805f9b34fb"

        assertTrue(BleDiscovery.isClipBridgeAdvertisement(listOf(clipBridgeUuid)))
        assertFalse(BleDiscovery.isClipBridgeAdvertisement(listOf(headphoneUuid)))
        assertFalse(BleDiscovery.isClipBridgeAdvertisement(listOf(tvUuid, scooterUuid)))
        assertFalse(BleDiscovery.isClipBridgeAdvertisement(emptyList()))
    }
}
