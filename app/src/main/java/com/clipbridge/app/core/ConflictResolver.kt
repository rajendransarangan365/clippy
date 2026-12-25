package com.clipbridge.app.core

/**
 * Policy for handling incoming clipboard transfers (Section 7).
 */
enum class IncomingClipboardPolicy {
    AUTO_APPLY,
    HISTORY_ONLY,
    ASK_BEFORE_APPLY,
}

enum class ConflictAction {
    ACCEPT_AND_APPLY,
    ACCEPT_HISTORY_ONLY,
    ASK_USER,
    IGNORE_DUPLICATE,
    IGNORE_OUTDATED,
}

data class CausalEventKey(
    val seq: Long,
    val createdAt: Long,
    val senderDeviceId: String,
) : Comparable<CausalEventKey> {
    /**
     * Immune to skewed device clocks (S55): compares logical Lamport sequence first,
     * then timestamp, then deterministic sender ID tie-breaker.
     */
    override fun compareTo(other: CausalEventKey): Int {
        val bySeq = seq.compareTo(other.seq)
        if (bySeq != 0) return bySeq
        val byTime = createdAt.compareTo(other.createdAt)
        if (byTime != 0) return byTime
        return senderDeviceId.compareTo(other.senderDeviceId)
    }
}

/**
 * Manages monotonic Lamport logical clock, idempotent transferId + nonce deduplication (S30, S48, S84),
 * and deterministic conflict resolution for out-of-order / simultaneous clipboard events (S50–S55).
 */
class ConflictResolver(
    initialSeq: Long = 0L,
    private val maxSeenIds: Int = 512,
) {
    private var lamportSeq: Long = initialSeq
    private var latestAppliedKey: CausalEventKey? = null
    private val seenTransferIds = object : LinkedHashMap<String, Boolean>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean =
            size > maxSeenIds
    }
    private val seenNonces = object : LinkedHashMap<String, Boolean>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean =
            size > maxSeenIds
    }

    @Synchronized
    fun nextLocalSeq(): Long {
        lamportSeq += 1L
        return lamportSeq
    }

    @Synchronized
    fun currentSeq(): Long = lamportSeq

    @Synchronized
    fun isDuplicateOrReplay(transferId: String, nonce: String?): Boolean {
        if (seenTransferIds.containsKey(transferId)) return true
        if (!nonce.isNullOrBlank() && seenNonces.containsKey(nonce)) return true
        return false
    }

    @Synchronized
    fun evaluateIncoming(
        transferId: String,
        nonce: String?,
        incomingSeq: Long,
        createdAt: Long,
        senderDeviceId: String,
        policy: IncomingClipboardPolicy,
        isSensitive: Boolean,
        blockSensitiveAutoApply: Boolean = true,
    ): ConflictAction {
        if (isDuplicateOrReplay(transferId, nonce)) {
            return ConflictAction.IGNORE_DUPLICATE
        }
        seenTransferIds[transferId] = true
        if (!nonce.isNullOrBlank()) seenNonces[nonce] = true

        // Advance Lamport clock deterministically
        lamportSeq = maxOf(lamportSeq, incomingSeq) + 1L

        val incomingKey = CausalEventKey(incomingSeq, createdAt, senderDeviceId)
        val latest = latestAppliedKey
        if (latest != null && incomingKey < latest) {
            // Delayed / out-of-order event — keep in history without overwriting newer clipboard!
            return ConflictAction.IGNORE_OUTDATED
        }
        latestAppliedKey = incomingKey

        if (isSensitive && blockSensitiveAutoApply && policy == IncomingClipboardPolicy.AUTO_APPLY) {
            return ConflictAction.ASK_USER
        }
        return when (policy) {
            IncomingClipboardPolicy.AUTO_APPLY -> ConflictAction.ACCEPT_AND_APPLY
            IncomingClipboardPolicy.HISTORY_ONLY -> ConflictAction.ACCEPT_HISTORY_ONLY
            IncomingClipboardPolicy.ASK_BEFORE_APPLY -> ConflictAction.ASK_USER
        }
    }

    @Synchronized
    fun markLocalApplied(seq: Long, createdAt: Long, localDeviceId: String) {
        lamportSeq = maxOf(lamportSeq, seq)
        val key = CausalEventKey(seq, createdAt, localDeviceId)
        if (latestAppliedKey == null || key >= latestAppliedKey!!) {
            latestAppliedKey = key
        }
    }

    @Synchronized
    fun clearSeen() {
        seenTransferIds.clear()
        seenNonces.clear()
        latestAppliedKey = null
    }
}
