package com.clipbridge.app

import android.content.ClipboardManager
import android.content.Context
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.cardemulation.HostApduService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.clipbridge.app.core.ContentType
import com.clipbridge.app.core.ModePolicy
import com.clipbridge.app.core.SmartClassifier
import com.clipbridge.app.pairing.PairingHub

/**
 * Reliable NFC Forum Type 4 Tag HCE service (AID D2760000850101) working BOTH ways
 * between Android 9 (Moto Z2 Force) and Android 17 (Vivo X300) without Android Beam!
 *
 * Fixes:
 *   1. Prefix-matches SELECT CC/NDEF APDUs so stacks appending Le=0x00 succeed.
 *   2. Only emits pairing bootstrap when AddDeviceActivity is actively in NFC pairing mode.
 *   3. Persists & falls back to live clipboard read (Android 9) so copied numbers are never blank.
 *   4. Uses custom `application/vnd.clipbridge.clip` MIME type for instant zero-chooser handoff
 *      (also bypasses broken third-party TAG_DISCOVERED handlers on Android 9).
 */
class NfcHceService : HostApduService() {

    companion object {
        const val CLIP_MIME_TYPE = "application/vnd.clipbridge.clip"

        private val SELECT_APDU_PREFIX = byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00)
        private val NDEF_AID = byteArrayOf(0xD2.toByte(), 0x76, 0x00, 0x00, 0x85.toByte(), 0x01, 0x01)
        private val SELECT_CC_PREFIX = byteArrayOf(0x00, 0xA4.toByte(), 0x00, 0x0C, 0x02, 0xE1.toByte(), 0x03)
        private val SELECT_NDEF_PREFIX = byteArrayOf(0x00, 0xA4.toByte(), 0x00, 0x0C, 0x02, 0xE1.toByte(), 0x04)

        val STATUS_OK = byteArrayOf(0x90.toByte(), 0x00)
        val STATUS_NOT_FOUND = byteArrayOf(0x6A, 0x82.toByte())
        val STATUS_WRONG_LEN = byteArrayOf(0x67, 0x00)
        val STATUS_INS_NOT_SUPPORTED = byteArrayOf(0x6D, 0x00)

        // NFC Forum Type 4 Tag v2.0 Capability Container (15 bytes):
        // CCLEN=000F, Mapping=2.0, MLe=00F0 (240 B fast chunks), MLc=0034 (52),
        // NDEF File Control TLV: FileID=E104, MaxSize=1000 (4096 B!), Read=00 (free), Write=FF (read-only)
        val CC_FILE = byteArrayOf(
            0x00, 0x0F,
            0x20,
            0x00, 0x3B,
            0x00, 0x34,
            0x04, 0x06,
            0xE1.toByte(), 0x04,
            0x10, 0x00,
            0x00,
            0xFF.toByte(),
        )

        /** Optional live listener when NfcTapActivity is open to trigger fluid blob merge animation! */
        @Volatile var onTagReadListener: ((String) -> Unit)? = null

        fun matchesPrefix(apdu: ByteArray, prefix: ByteArray): Boolean {
            if (apdu.size < prefix.size) return false
            for (i in prefix.indices) {
                if (apdu[i] != prefix[i]) return false
            }
            return true
        }

        fun isSelectAid(apdu: ByteArray): Boolean {
            if (apdu.size < 5 + NDEF_AID.size) return false
            if (!matchesPrefix(apdu, SELECT_APDU_PREFIX)) return false
            val lc = apdu[4].toInt() and 0xFF
            if (lc != NDEF_AID.size) return false
            for (i in NDEF_AID.indices) {
                if (apdu[5 + i] != NDEF_AID[i]) return false
            }
            return true
        }

        /** Builds a raw Type 4 NDEF file (2-byte big-endian length prefix + NDEF bytes). */
        fun wrapNdefBytes(ndefBytes: ByteArray): ByteArray {
            val len = ndefBytes.size.coerceAtMost(4094)
            val out = ByteArray(2 + len)
            out[0] = ((len shr 8) and 0xFF).toByte()
            out[1] = (len and 0xFF).toByte()
            System.arraycopy(ndefBytes, 0, out, 2, len)
            return out
        }

        /** Extracts readable clipboard text from any ClipBridge MIME, text/plain, or tel: NDEF record. */
        fun extractClipFromNdef(msg: NdefMessage): String? {
            val rec = msg.records.firstOrNull() ?: return null
            if (rec.tnf == NdefRecord.TNF_MIME_MEDIA &&
                String(rec.type, Charsets.US_ASCII).equals(CLIP_MIME_TYPE, ignoreCase = true)
            ) {
                return String(rec.payload, Charsets.UTF_8)
            }
            if (rec.tnf == NdefRecord.TNF_WELL_KNOWN && rec.type.contentEquals(NdefRecord.RTD_TEXT)) {
                val p = rec.payload
                if (p.isEmpty()) return null
                val enc = if ((p[0].toInt() and 0x80) == 0) Charsets.UTF_8 else Charsets.UTF_16
                val langLen = p[0].toInt() and 0x3F
                if (1 + langLen > p.size) return null
                return String(p, 1 + langLen, p.size - 1 - langLen, enc)
            }
            rec.toUri()?.let { uri ->
                val s = uri.toString()
                return if (s.startsWith("tel:", ignoreCase = true)) {
                    SmartClassifier.normalizePhoneNumber(s.substring(4))
                } else s
            }
            return if (rec.payload.isNotEmpty()) String(rec.payload, Charsets.UTF_8) else null
        }
    }

    private enum class SelectedFile { NONE, CC, NDEF }

    private var selectedFile = SelectedFile.NONE
    private var cachedNdefFile: ByteArray = ByteArray(0)
    private var lastNotifiedTs = 0L
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun processCommandApdu(commandApdu: ByteArray?, extras: Bundle?): ByteArray {
        if (commandApdu == null || commandApdu.size < 4) return STATUS_INS_NOT_SUPPORTED

        // 1. SELECT NDEF Tag Application (AID D2760000850101)
        if (isSelectAid(commandApdu)) {
            // In RECEIVE mode (and not actively pairing via NFC), decline HCE selection so two
            // phones tapping backs NEVER collide or send the receiver's clipboard back to the sender!
            if (baseContext != null && !PairingHub.nfcPairingModeActive) {
                val mode = ClipBridgePrefs.getDeviceMode(this)
                val nfcEnabled = ClipBridgePrefs.isNfcShareEnabled(this)
                if (!ModePolicy.canServeNfcHce(mode, nfcEnabled)) {
                    selectedFile = SelectedFile.NONE
                    cachedNdefFile = ByteArray(0)
                    return STATUS_NOT_FOUND
                }
            }
            selectedFile = SelectedFile.NONE
            cachedNdefFile = buildNdefFile()
            return STATUS_OK
        }

        // 2. SELECT CC file (E103) — accepts 7-byte or 8-byte (with trailing Le)
        if (matchesPrefix(commandApdu, SELECT_CC_PREFIX)) {
            selectedFile = SelectedFile.CC
            return STATUS_OK
        }

        // 3. SELECT NDEF file (E104) — accepts 7-byte or 8-byte (with trailing Le)
        if (matchesPrefix(commandApdu, SELECT_NDEF_PREFIX)) {
            selectedFile = SelectedFile.NDEF
            if (cachedNdefFile.isEmpty()) cachedNdefFile = buildNdefFile()
            return STATUS_OK
        }

        // 4. READ BINARY (00 B0 P1 P2 Le)
        if (commandApdu[0] == 0x00.toByte() && commandApdu[1] == 0xB0.toByte()) {
            val offset = ((commandApdu[2].toInt() and 0xFF) shl 8) or (commandApdu[3].toInt() and 0xFF)
            val length = if (commandApdu.size >= 5) {
                val le = commandApdu[4].toInt() and 0xFF
                if (le == 0) 256 else le
            } else {
                return STATUS_WRONG_LEN
            }
            if (selectedFile == SelectedFile.NDEF && cachedNdefFile.isEmpty()) {
                cachedNdefFile = buildNdefFile()
            }
            val source = when (selectedFile) {
                SelectedFile.CC -> CC_FILE
                SelectedFile.NDEF -> cachedNdefFile
                SelectedFile.NONE -> return STATUS_NOT_FOUND
            }
            if (offset > source.size) return STATUS_WRONG_LEN
            val end = (offset + length).coerceAtMost(source.size)
            val slice = source.copyOfRange(offset, end)

            // Trigger fluid blob send animation once the peer actually reads the NDEF payload bytes!
            if (selectedFile == SelectedFile.NDEF && offset >= 2 && end > 2) {
                notifySentOnce()
            }
            return slice + STATUS_OK
        }

        return STATUS_INS_NOT_SUPPORTED
    }

    override fun onDeactivated(reason: Int) {
        selectedFile = SelectedFile.NONE
        cachedNdefFile = ByteArray(0)
    }

    private fun notifySentOnce() {
        val now = System.currentTimeMillis()
        if (now - lastNotifiedTs < 1500L) return
        lastNotifiedTs = now
        val text = resolveCurrentShareText() ?: return
        ClipBridgeService.addLog("NFC sent (len=${text.length})")
        mainHandler.post {
            val listener = onTagReadListener
            if (listener != null) {
                listener.invoke(text)
            } else {
                val isPhone = SmartClassifier.classify(text).contentType == ContentType.PHONE
                com.clipbridge.app.ui.NfcTapActivity.launchResult(this, text, isSent = true, isPhone = isPhone)
            }
        }
    }

    private fun resolveCurrentShareText(): String? {
        if (baseContext == null) return null
        if (!ModePolicy.canServeNfcHce(ClipBridgePrefs.getDeviceMode(this), ClipBridgePrefs.isNfcShareEnabled(this))) {
            return null
        }
        // On Android 9 and below (Moto Z2 Force), reading live clipboard works right inside HCE!
        if (Build.VERSION.SDK_INT < 29) {
            try {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val live = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim()
                if (!live.isNullOrBlank()) {
                    ClipBridgePrefs.setNfcStagedClip(
                        this,
                        live,
                        if (SmartClassifier.looksLikePhoneNumber(live)) BridgeProtocol.TYPE_CALL else BridgeProtocol.TYPE_CLIP,
                    )
                    RecentClipStore.record(
                        live,
                        if (SmartClassifier.looksLikePhoneNumber(live)) BridgeProtocol.TYPE_CALL else BridgeProtocol.TYPE_CLIP,
                        "clipboard",
                        status = "Staged",
                    )
                    return live
                }
            } catch (_: Throwable) {}
        }
        return RecentClipStore.getNfcItem()?.text?.takeIf { it.isNotBlank() }
            ?: ClipBridgePrefs.getNfcStagedText(this)?.takeIf { it.isNotBlank() }
    }

    private fun buildNdefFile(): ByteArray {
        // Only serve pairing bootstrap when AddDeviceActivity is actively waiting for an NFC pairing tap!
        if (PairingHub.nfcPairingModeActive) {
            val pendingPairing = PairingHub.manager.pendingNfcBootstrap
            if (pendingPairing != null && !pendingPairing.isExpired()) {
                val pairMsg = NdefMessage(arrayOf(NdefRecord.createUri(pendingPairing.toUriString())))
                return wrapNdefBytes(pairMsg.toByteArray())
            }
        }

        val text = resolveCurrentShareText()
        val nfcEnabled = if (baseContext != null) ClipBridgePrefs.isNfcShareEnabled(this) else true
        val msg = if (text.isNullOrBlank() || !nfcEnabled) {
            NdefMessage(arrayOf(NdefRecord.createTextRecord("en", "Copy text in ClipBridge first")))
        } else {
            val mode = if (baseContext != null) ClipBridgePrefs.getNfcPayloadMode(this) else ClipBridgePrefs.NFC_MODE_TEXT
            val isPhone = SmartClassifier.classify(text).contentType == ContentType.PHONE
            if (isPhone && mode == ClipBridgePrefs.NFC_MODE_TEL) {
                val norm = SmartClassifier.normalizePhoneNumber(text)
                // Primary MIME record launches ClipBridge directly on ClipBridge phones, plus tel: fallback!
                NdefMessage(
                    arrayOf(
                        NdefRecord.createMime(CLIP_MIME_TYPE, text.toByteArray(Charsets.UTF_8)),
                        NdefRecord.createUri("tel:$norm"),
                    ),
                )
            } else {
                // Primary ClipBridge MIME record (zero-chooser handoff on BOTH Android 9 & Android 17!)
                NdefMessage(
                    arrayOf(
                        NdefRecord.createMime(CLIP_MIME_TYPE, text.toByteArray(Charsets.UTF_8)),
                        NdefRecord.createTextRecord("en", text),
                    ),
                )
            }
        }
        return wrapNdefBytes(msg.toByteArray())
    }
}
