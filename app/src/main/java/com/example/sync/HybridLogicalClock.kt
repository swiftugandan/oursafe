package com.example.sync

import java.security.MessageDigest

/**
 * Production-grade Hybrid Logical Clock (HLC) for offline-first local CRDT convergence.
 *
 * Combines physical wall-clock milliseconds with a logical counter and deterministic
 * node ID tie-breaker so concurrent edits across phones with skewed clocks always
 * resolve to a strict, identical total order on every device.
 */
data class HlcTimestamp(
    val wallTimeMs: Long,
    val counter: Int,
    val nodeId: String
) : Comparable<HlcTimestamp> {

    override fun compareTo(other: HlcTimestamp): Int {
        val wallCmp = wallTimeMs.compareTo(other.wallTimeMs)
        if (wallCmp != 0) return wallCmp
        val counterCmp = counter.compareTo(other.counter)
        if (counterCmp != 0) return counterCmp
        return nodeId.compareTo(other.nodeId)
    }

    /**
     * Canonical fixed-width string representation suitable for lexicographical sorting
     * and wire serialization (e.g., "0001734350000000-0001-A1B2C3D4").
     */
    fun encode(): String = "%016d-%04d-%s".format(wallTimeMs.coerceAtLeast(0L), counter.coerceIn(0, 9999), nodeId)

    companion object {
        fun parse(encoded: String?): HlcTimestamp? {
            if (encoded.isNullOrBlank()) return null
            val parts = encoded.split("-", limit = 3)
            if (parts.size != 3) return null
            val wall = parts[0].toLongOrNull() ?: return null
            val cnt = parts[1].toIntOrNull() ?: return null
            val node = parts[2].trim()
            if (node.isBlank()) return null
            return HlcTimestamp(wall, cnt, node)
        }

        fun fallback(updatedAtMs: Long, nodeId: String = "legacy"): HlcTimestamp =
            HlcTimestamp(wallTimeMs = updatedAtMs.coerceAtLeast(0L), counter = 0, nodeId = nodeId)

        fun compareEncoded(first: String?, second: String?, firstFallbackMs: Long = 0L, secondFallbackMs: Long = 0L): Int {
            val a = parse(first) ?: fallback(firstFallbackMs)
            val b = parse(second) ?: fallback(secondFallbackMs)
            return a.compareTo(b)
        }
    }
}

/**
 * Thread-safe Hybrid Logical Clock generator.
 */
class HybridLogicalClock(
    private val localNodeIdProvider: () -> String
) {
    private var lastWallTimeMs: Long = 0L
    private var lastCounter: Int = 0
    private val lock = Any()

    fun tick(nowMs: Long = System.currentTimeMillis()): HlcTimestamp = synchronized(lock) {
        val node = localNodeIdProvider().ifBlank { "local" }
        if (nowMs > lastWallTimeMs) {
            lastWallTimeMs = nowMs
            lastCounter = 0
        } else {
            lastCounter = (lastCounter + 1).coerceAtMost(9999)
        }
        HlcTimestamp(lastWallTimeMs, lastCounter, node)
    }

    fun observe(remote: HlcTimestamp, nowMs: Long = System.currentTimeMillis()): HlcTimestamp = synchronized(lock) {
        val node = localNodeIdProvider().ifBlank { "local" }
        // Clamp extreme clock skew from a misconfigured remote device to +5 minutes ahead
        val boundedRemoteWall = remote.wallTimeMs.coerceAtMost(nowMs + MAX_FUTURE_DRIFT_MS)
        val nextWall = maxOf(nowMs, lastWallTimeMs, boundedRemoteWall)
        val nextCounter = when {
            nextWall == lastWallTimeMs && nextWall == boundedRemoteWall ->
                maxOf(lastCounter, remote.counter) + 1
            nextWall == lastWallTimeMs -> lastCounter + 1
            nextWall == boundedRemoteWall -> remote.counter + 1
            else -> 0
        }.coerceAtMost(9999)

        lastWallTimeMs = nextWall
        lastCounter = nextCounter
        HlcTimestamp(lastWallTimeMs, lastCounter, node)
    }

    fun observeEncoded(encoded: String?, nowMs: Long = System.currentTimeMillis()) {
        val parsed = HlcTimestamp.parse(encoded) ?: return
        observe(parsed, nowMs)
    }

    companion object {
        private const val MAX_FUTURE_DRIFT_MS = 5 * 60_000L
    }
}

/**
 * Deterministic SHA-256 content and Merkle-style vault root digest helpers
 * for zero-cost no-op detection, delta diffing, and post-sync verification.
 */
object SyncDigestUtil {

    fun computeSecretContentDigest(
        title: String,
        category: String,
        username: String,
        secretValue: String,
        note: String,
        isDeleted: Boolean,
        attachmentName: String?,
        attachmentMimeType: String?,
        attachmentSizeBytes: Long
    ): String {
        val canonical = buildString {
            append(if (isDeleted) "DEL" else "ACT")
            append('\u001F')
            append(title)
            append('\u001F')
            append(category)
            append('\u001F')
            append(username)
            append('\u001F')
            append(secretValue)
            append('\u001F')
            append(note)
            append('\u001F')
            append(attachmentName.orEmpty())
            append('\u001F')
            append(attachmentMimeType.orEmpty())
            append('\u001F')
            append(attachmentSizeBytes)
        }
        return sha256Hex(canonical.toByteArray(Charsets.UTF_8))
    }

    fun computeVaultRootHash(entries: List<SyncManifestItem>): String {
        if (entries.isEmpty()) return sha256Hex("EMPTY_VAULT".toByteArray(Charsets.UTF_8))
        val digest = MessageDigest.getInstance("SHA-256")
        entries.sortedBy { it.id }.forEach { entry ->
            val line = "${entry.id}|${entry.hlcTimestamp}|${entry.contentDigest}|${entry.isDeleted}\n"
            digest.update(line.toByteArray(Charsets.UTF_8))
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun sha256Hex(bytes: ByteArray): String {
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes)
        return hash.joinToString("") { "%02x".format(it) }
    }
}

data class SyncManifestItem(
    val id: String,
    val hlcTimestamp: String,
    val updatedAt: Long,
    val contentDigest: String,
    val isDeleted: Boolean,
    val attachmentSizeBytes: Long = 0L
)

data class SyncMergeSummary(
    val appliedUpdates: Int = 0,
    val appliedDeletions: Int = 0,
    val conflictCopiesCreated: Int = 0,
    val skippedUnchanged: Int = 0,
    val resultingRootHash: String = ""
) {
    val totalChanges: Int
        get() = appliedUpdates + appliedDeletions
}
