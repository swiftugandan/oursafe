package com.example.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class AutoSyncTrigger {
    VAULT_UNLOCKED,
    PEER_DISCOVERED,
    LOCAL_MUTATION,
    WIFI_RECONNECTED,
    PERIODIC_DRIFT_CHECK
}

enum class AutoSyncPhase {
    DISABLED,
    LOCKED,
    WAITING_FOR_WIFI,
    LISTENING_FOR_PARTNER,
    SYNCING,
    UP_TO_DATE,
    BACKING_OFF,
    KEY_MISMATCH
}

data class AutoSyncStatus(
    val phase: AutoSyncPhase = AutoSyncPhase.LOCKED,
    val detail: String = "Vault locked",
    val lastSuccessAtMs: Long? = null,
    val consecutiveFailures: Int = 0
)

data class AutoSyncRuntimeContext(
    val isUnlocked: Boolean,
    val isPaired: Boolean,
    val isEnabled: Boolean,
    val isOnWifi: Boolean,
    val isPairingInProgress: Boolean,
    val localEndpoint: String?,
    val discoveredPeers: List<DiscoveredLanPeer>
)

/**
 * Production-grade P2P LAN Auto-Sync Coordinator.
 *
 * Engineered for reliable, battery-friendly, collision-free synchronization on home Wi-Fi:
 * - Single-flight [Mutex] serialization across manual Force Sync and all automatic triggers.
 * - Deterministic endpoint tie-breaking (anti-glare) so two phones unlocking together don't
 *   open simultaneous competing TCP sessions; the secondary waits a grace window and skips
 *   if the primary's incoming host sync already converged the Merkle root.
 * - Debounced local mutation coalescing (rapid edits collapse into one delta sync).
 * - Per-peer Merkle root convergence cache (avoids redundant handshakes when nothing changed).
 * - Adaptive exponential backoff on transient failures, reset on Wi-Fi reconnect or new edits.
 * - Circuit breaker on encryption key mismatch ([SyncProtocolV2.SyncProtocolAuthException])
 *   to halt futile retries until keys are refreshed or re-paired.
 * - Lightweight periodic drift-check heartbeat while unlocked on Wi-Fi.
 */
class AutoSyncCoordinator(
    private val scope: CoroutineScope,
    private val readContext: () -> AutoSyncRuntimeContext,
    private val computeLocalRootHash: suspend () -> String,
    private val executeSyncWithPeer: suspend (peer: DiscoveredLanPeer) -> Result<WifiSyncResult>,
    private val onAutoSyncChangesApplied: (WifiSyncResult) -> Unit = {},
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val mutationDebounceMs: Long = DEFAULT_MUTATION_DEBOUNCE_MS,
    private val primarySettleDelayMs: Long = DEFAULT_PRIMARY_SETTLE_DELAY_MS,
    private val secondaryGraceDelayMs: Long = DEFAULT_SECONDARY_GRACE_DELAY_MS,
    private val convergenceCooldownMs: Long = DEFAULT_CONVERGENCE_COOLDOWN_MS,
    private val driftCheckIntervalMs: Long = DEFAULT_DRIFT_CHECK_INTERVAL_MS,
    private val backoffScheduleMs: LongArray = DEFAULT_BACKOFF_SCHEDULE_MS
) {
    private val syncMutex = Mutex()

    private val _status = MutableStateFlow(AutoSyncStatus())
    val status: StateFlow<AutoSyncStatus> = _status.asStateFlow()

    private val convergedRootByPeer = mutableMapOf<String, Pair<String, Long>>()
    private val failureCountByPeer = mutableMapOf<String, Int>()
    private val nextRetryAllowedAtByPeer = mutableMapOf<String, Long>()
    private val authBlockedPeers = mutableSetOf<String>()

    private var scheduledJob: Job? = null
    private var heartbeatJob: Job? = null
    private var lastKnownPeerEndpoints: Set<String> = emptySet()

    /**
     * Serializes manual Force Sync / direct peer sync under the same single-flight mutex
     * as automatic sync so two transfers never race on the vault or sockets.
     */
    suspend fun <T> runExclusiveManualSync(
        clearPeerHealth: Boolean = true,
        block: suspend () -> T
    ): T {
        return syncMutex.withLock {
            scheduledJob?.cancel()
            scheduledJob = null
            if (clearPeerHealth) {
                failureCountByPeer.clear()
                nextRetryAllowedAtByPeer.clear()
                authBlockedPeers.clear()
            }
            block()
        }
    }

    /**
     * Re-evaluates runtime prerequisites (unlocked, paired, enabled, Wi-Fi, peers)
     * and manages the periodic drift-check heartbeat cleanly.
     */
    fun onStateUpdated() {
        val ctx = readContext()
        if (!ctx.isUnlocked) {
            stopInternal(AutoSyncPhase.LOCKED, "Vault locked")
            return
        }
        if (!ctx.isPaired) {
            stopInternal(AutoSyncPhase.DISABLED, "Pair a partner phone to enable auto-sync")
            return
        }
        if (!ctx.isEnabled) {
            stopInternal(AutoSyncPhase.DISABLED, "Auto-sync paused · manual sync only")
            return
        }
        if (!ctx.isOnWifi) {
            heartbeatJob?.cancel()
            heartbeatJob = null
            scheduledJob?.cancel()
            scheduledJob = null
            lastKnownPeerEndpoints = emptySet()
            updateStatus(AutoSyncPhase.WAITING_FOR_WIFI, "Waiting for home Wi-Fi")
            return
        }

        ensureHeartbeatRunning()

        val currentEndpoints = ctx.discoveredPeers.map { endpointKey(it) }.toSet()
        val newlyDiscovered = currentEndpoints - lastKnownPeerEndpoints
        lastKnownPeerEndpoints = currentEndpoints

        if (newlyDiscovered.isNotEmpty() && !ctx.isPairingInProgress) {
            // Reset transient backoff when a peer freshly announces itself (possibly on a new port)
            newlyDiscovered.forEach { ep ->
                failureCountByPeer.remove(ep)
                nextRetryAllowedAtByPeer.remove(ep)
            }
            scheduleTrigger(AutoSyncTrigger.PEER_DISCOVERED)
        } else if (currentEndpoints.isEmpty()) {
            if (_status.value.phase != AutoSyncPhase.SYNCING) {
                updateStatus(AutoSyncPhase.LISTENING_FOR_PARTNER, "Watching home Wi-Fi for partner")
            }
        } else if (_status.value.phase == AutoSyncPhase.LOCKED ||
            _status.value.phase == AutoSyncPhase.DISABLED ||
            _status.value.phase == AutoSyncPhase.WAITING_FOR_WIFI
        ) {
            scheduleTrigger(AutoSyncTrigger.VAULT_UNLOCKED)
        }
    }

    /**
     * Called when the user saves, edits, un-shares, or deletes a shared secret locally.
     * Debounces rapid edits so multiple consecutive changes coalesce into one delta push.
     */
    fun onLocalVaultChanged() {
        val ctx = readContext()
        if (!canAutoSync(ctx)) return
        // New user data justifies clearing transient backoff (but never auth key mismatch)
        failureCountByPeer.clear()
        nextRetryAllowedAtByPeer.clear()
        scheduleTrigger(AutoSyncTrigger.LOCAL_MUTATION)
    }

    /**
     * Called when Android reports Wi-Fi connectivity became available while unlocked.
     */
    fun onWifiReconnected() {
        failureCountByPeer.clear()
        nextRetryAllowedAtByPeer.clear()
        lastKnownPeerEndpoints = emptySet()
        onStateUpdated()
        val ctx = readContext()
        if (canAutoSync(ctx) && ctx.discoveredPeers.isNotEmpty()) {
            scheduleTrigger(AutoSyncTrigger.WIFI_RECONNECTED)
        }
    }

    /**
     * Called when keys are rotated, restored, or a device is re-paired, resetting all circuit breakers.
     */
    fun resetHealthAndConvergence() {
        convergedRootByPeer.clear()
        failureCountByPeer.clear()
        nextRetryAllowedAtByPeer.clear()
        authBlockedPeers.clear()
        onStateUpdated()
    }

    /**
     * Records a completed incoming host sync so this phone skips any redundant pending
     * secondary initiation for the same Merkle root.
     */
    fun recordHostSyncCompleted(result: WifiSyncResult, peerEndpoint: String? = null) {
        val ts = nowMs()
        val root = result.mergeSummary.resultingRootHash
        if (root.isNotBlank()) {
            if (peerEndpoint != null) {
                convergedRootByPeer[peerEndpoint] = root to ts
                failureCountByPeer.remove(peerEndpoint)
                nextRetryAllowedAtByPeer.remove(peerEndpoint)
                authBlockedPeers.remove(peerEndpoint)
            } else {
                // Mark currently discovered peers as converged with this root
                readContext().discoveredPeers.forEach { peer ->
                    val ep = endpointKey(peer)
                    convergedRootByPeer[ep] = root to ts
                    failureCountByPeer.remove(ep)
                    nextRetryAllowedAtByPeer.remove(ep)
                    authBlockedPeers.remove(ep)
                }
            }
        }
        scheduledJob?.cancel()
        scheduledJob = null
        updateStatus(
            phase = AutoSyncPhase.UP_TO_DATE,
            detail = "Auto-synced with ${result.peerOwnerName}",
            lastSuccessAtMs = ts,
            consecutiveFailures = 0
        )
    }

    /**
     * Records a successful manual sync so auto-sync knows the peer is already converged.
     */
    fun recordManualSyncCompleted(peer: DiscoveredLanPeer, result: WifiSyncResult) {
        val ep = endpointKey(peer)
        val ts = nowMs()
        val root = result.mergeSummary.resultingRootHash
        if (root.isNotBlank() && result.rootHashesConverged) {
            convergedRootByPeer[ep] = root to ts
        }
        failureCountByPeer.remove(ep)
        nextRetryAllowedAtByPeer.remove(ep)
        authBlockedPeers.remove(ep)
        updateStatus(
            phase = AutoSyncPhase.UP_TO_DATE,
            detail = "Verified up to date with ${result.peerOwnerName}",
            lastSuccessAtMs = ts,
            consecutiveFailures = 0
        )
    }

    fun stop() {
        stopInternal(AutoSyncPhase.LOCKED, "Vault locked")
    }

    /**
     * Deterministic anti-glare delay calculation.
     * Exposed internally for unit testing.
     */
    internal fun computeInitiationDelayMs(
        trigger: AutoSyncTrigger,
        localEndpoint: String?,
        peerEndpoint: String
    ): Long = when (trigger) {
        AutoSyncTrigger.LOCAL_MUTATION -> 0L // Debounce already applied before execution
        AutoSyncTrigger.PERIODIC_DRIFT_CHECK -> 0L
        AutoSyncTrigger.PEER_DISCOVERED,
        AutoSyncTrigger.VAULT_UNLOCKED,
        AutoSyncTrigger.WIFI_RECONNECTED -> {
            if (localEndpoint.isNullOrBlank() || localEndpoint < peerEndpoint) {
                primarySettleDelayMs
            } else {
                secondaryGraceDelayMs
            }
        }
    }

    private fun scheduleTrigger(trigger: AutoSyncTrigger) {
        val ctx = readContext()
        if (!canAutoSync(ctx)) return

        scheduledJob?.cancel()
        scheduledJob = scope.launch {
            if (trigger == AutoSyncTrigger.LOCAL_MUTATION && mutationDebounceMs > 0L) {
                delay(mutationDebounceMs)
            }
            executeCycle(trigger)
        }
    }

    private suspend fun executeCycle(trigger: AutoSyncTrigger) {
        val initialCtx = readContext()
        if (!canAutoSync(initialCtx)) return

        val peers = initialCtx.discoveredPeers
        if (peers.isEmpty()) {
            updateStatus(AutoSyncPhase.LISTENING_FOR_PARTNER, "Watching home Wi-Fi for partner")
            return
        }

        // Compute minimum anti-glare delay across candidate peers before acquiring the mutex
        val firstPeer = peers.first()
        val antiGlareDelay = computeInitiationDelayMs(
            trigger = trigger,
            localEndpoint = initialCtx.localEndpoint,
            peerEndpoint = endpointKey(firstPeer)
        )
        if (antiGlareDelay > 0L) {
            delay(antiGlareDelay)
        }

        // Skip cleanly if a manual sync or another auto-sync already holds the mutex
        if (!syncMutex.tryLock()) return
        try {
            val ctx = readContext()
            if (!canAutoSync(ctx) || ctx.discoveredPeers.isEmpty()) return

            val localRootHash = computeLocalRootHash()
            val currentTime = nowMs()

            for (peer in ctx.discoveredPeers) {
                val ep = endpointKey(peer)

                if (ep in authBlockedPeers) {
                    updateStatus(
                        phase = AutoSyncPhase.KEY_MISMATCH,
                        detail = "Encryption key mismatch — re-pair to resume auto-sync"
                    )
                    continue
                }

                val retryAfter = nextRetryAllowedAtByPeer[ep] ?: 0L
                if (currentTime < retryAfter && trigger != AutoSyncTrigger.LOCAL_MUTATION) {
                    val failures = failureCountByPeer[ep] ?: 1
                    updateStatus(
                        phase = AutoSyncPhase.BACKING_OFF,
                        detail = "Waiting to retry ${peer.displayName}",
                        consecutiveFailures = failures
                    )
                    continue
                }

                val lastConverged = convergedRootByPeer[ep]
                val recentlyConvergedSameRoot = lastConverged != null &&
                    lastConverged.first == localRootHash &&
                    (currentTime - lastConverged.second) < convergenceCooldownMs
                if (recentlyConvergedSameRoot && trigger != AutoSyncTrigger.PERIODIC_DRIFT_CHECK) {
                    updateStatus(
                        phase = AutoSyncPhase.UP_TO_DATE,
                        detail = "Up to date with ${peer.displayName}",
                        lastSuccessAtMs = lastConverged.second,
                        consecutiveFailures = 0
                    )
                    continue
                }

                updateStatus(
                    phase = AutoSyncPhase.SYNCING,
                    detail = "Auto-syncing with ${peer.displayName}…"
                )

                val result = executeSyncWithPeer(peer)
                result.onSuccess { syncResult ->
                    val completedAt = nowMs()
                    val finalRoot = syncResult.mergeSummary.resultingRootHash.ifBlank { localRootHash }
                    if (syncResult.rootHashesConverged) {
                        convergedRootByPeer[ep] = finalRoot to completedAt
                    }
                    failureCountByPeer.remove(ep)
                    nextRetryAllowedAtByPeer.remove(ep)
                    authBlockedPeers.remove(ep)

                    updateStatus(
                        phase = AutoSyncPhase.UP_TO_DATE,
                        detail = "Verified up to date with ${syncResult.peerOwnerName}",
                        lastSuccessAtMs = completedAt,
                        consecutiveFailures = 0
                    )

                    val hasMeaningfulChanges = syncResult.mergeSummary.totalChanges > 0 ||
                        syncResult.mergeSummary.conflictCopiesCreated > 0 ||
                        syncResult.peerAppliedCount > 0
                    if (hasMeaningfulChanges) {
                        onAutoSyncChangesApplied(syncResult)
                    }
                }.onFailure { err ->
                    if (err is SyncProtocolV2.SyncProtocolAuthException) {
                        authBlockedPeers.add(ep)
                        updateStatus(
                            phase = AutoSyncPhase.KEY_MISMATCH,
                            detail = "Encryption key mismatch — re-pair to resume auto-sync",
                            consecutiveFailures = (failureCountByPeer[ep] ?: 0) + 1
                        )
                    } else {
                        val failures = (failureCountByPeer[ep] ?: 0) + 1
                        failureCountByPeer[ep] = failures
                        val backoffIdx = (failures - 1).coerceIn(0, backoffScheduleMs.lastIndex)
                        val delayMs = backoffScheduleMs[backoffIdx]
                        nextRetryAllowedAtByPeer[ep] = nowMs() + delayMs
                        updateStatus(
                            phase = AutoSyncPhase.BACKING_OFF,
                            detail = "Will retry ${peer.displayName} in ${delayMs / 1_000}s",
                            consecutiveFailures = failures
                        )
                    }
                }
            }
        } finally {
            syncMutex.unlock()
        }
    }

    private fun ensureHeartbeatRunning() {
        if (heartbeatJob?.isActive == true || driftCheckIntervalMs <= 0L) return
        heartbeatJob = scope.launch {
            while (true) {
                delay(driftCheckIntervalMs)
                val ctx = readContext()
                if (!canAutoSync(ctx)) {
                    break
                }
                if (ctx.discoveredPeers.isNotEmpty()) {
                    executeCycle(AutoSyncTrigger.PERIODIC_DRIFT_CHECK)
                }
            }
        }
    }

    private fun stopInternal(phase: AutoSyncPhase, detail: String) {
        scheduledJob?.cancel()
        scheduledJob = null
        heartbeatJob?.cancel()
        heartbeatJob = null
        lastKnownPeerEndpoints = emptySet()
        updateStatus(phase, detail)
    }

    private fun canAutoSync(ctx: AutoSyncRuntimeContext): Boolean =
        ctx.isUnlocked && ctx.isPaired && ctx.isEnabled && ctx.isOnWifi && !ctx.isPairingInProgress

    private fun updateStatus(
        phase: AutoSyncPhase,
        detail: String,
        lastSuccessAtMs: Long? = _status.value.lastSuccessAtMs,
        consecutiveFailures: Int = _status.value.consecutiveFailures
    ) {
        _status.value = AutoSyncStatus(
            phase = phase,
            detail = detail,
            lastSuccessAtMs = lastSuccessAtMs,
            consecutiveFailures = consecutiveFailures
        )
    }

    companion object {
        const val DEFAULT_MUTATION_DEBOUNCE_MS = 1_500L
        const val DEFAULT_PRIMARY_SETTLE_DELAY_MS = 400L
        const val DEFAULT_SECONDARY_GRACE_DELAY_MS = 3_500L
        const val DEFAULT_CONVERGENCE_COOLDOWN_MS = 20_000L
        const val DEFAULT_DRIFT_CHECK_INTERVAL_MS = 45_000L
        val DEFAULT_BACKOFF_SCHEDULE_MS = longArrayOf(5_000L, 15_000L, 45_000L, 120_000L)

        fun endpointKey(peer: DiscoveredLanPeer): String = "${peer.hostAddress}:${peer.port}"
    }
}
