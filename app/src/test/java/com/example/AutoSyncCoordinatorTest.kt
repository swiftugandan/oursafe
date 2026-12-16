package com.example

import com.example.sync.AutoSyncCoordinator
import com.example.sync.AutoSyncPhase
import com.example.sync.AutoSyncRuntimeContext
import com.example.sync.AutoSyncTrigger
import com.example.sync.DiscoveredLanPeer
import com.example.sync.SyncMergeSummary
import com.example.sync.SyncProtocolV2
import com.example.sync.WifiSyncResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AutoSyncCoordinatorTest {

    private val partnerPeer = DiscoveredLanPeer(
        serviceName = "OurSafe-Sarah",
        displayName = "Sarah",
        hostAddress = "192.168.1.25",
        port = 41234
    )

    private fun successResult(
        rootHash: String = "root-v1",
        appliedUpdates: Int = 1,
        wasUpToDate: Boolean = false
    ) = WifiSyncResult(
        peerDisplayName = "Sarah",
        peerDeviceId = "DEV_SARAH",
        peerOwnerName = "Sarah",
        peerOwnerInitials = "SM",
        peerDeviceName = "Sarah's Phone",
        mergeSummary = SyncMergeSummary(
            appliedUpdates = appliedUpdates,
            appliedDeletions = 0,
            conflictCopiesCreated = 0,
            skippedUnchanged = 0,
            resultingRootHash = rootHash
        ),
        peerAppliedCount = 0,
        wasAlreadyUpToDate = wasUpToDate,
        rootHashesConverged = true,
        attemptsUsed = 1
    )

    @Test
    fun `rapid local vault edits debounce into a single delta sync`() = runBlocking {
        val testScope = CoroutineScope(coroutineContext + SupervisorJob())
        val syncCalls = AtomicInteger(0)
        var currentRoot = "root-1"
        val ctx = AutoSyncRuntimeContext(
            isUnlocked = true,
            isPaired = true,
            isEnabled = true,
            isOnWifi = true,
            isPairingInProgress = false,
            localEndpoint = "192.168.1.10:40000",
            discoveredPeers = listOf(partnerPeer)
        )

        val coordinator = AutoSyncCoordinator(
            scope = testScope,
            readContext = { ctx },
            computeLocalRootHash = { currentRoot },
            executeSyncWithPeer = {
                syncCalls.incrementAndGet()
                Result.success(successResult(rootHash = currentRoot))
            },
            mutationDebounceMs = 80L,
            primarySettleDelayMs = 10L,
            secondaryGraceDelayMs = 120L,
            driftCheckIntervalMs = 0L
        )

        coordinator.onLocalVaultChanged()
        delay(25L)
        currentRoot = "root-2"
        coordinator.onLocalVaultChanged()
        delay(25L)
        currentRoot = "root-3"
        coordinator.onLocalVaultChanged()

        delay(180L)
        assertEquals(1, syncCalls.get())
        assertEquals(AutoSyncPhase.UP_TO_DATE, coordinator.status.value.phase)
        testScope.cancel()
    }

    @Test
    fun `deterministic anti-glare defers secondary peer and skips when host sync converges first`() = runBlocking {
        val testScope = CoroutineScope(coroutineContext + SupervisorJob())
        val syncCalls = AtomicInteger(0)
        var peers = emptyList<DiscoveredLanPeer>()
        // Local endpoint 192.168.1.90 > peer 192.168.1.25 -> this device is secondary
        val coordinator = AutoSyncCoordinator(
            scope = testScope,
            readContext = {
                AutoSyncRuntimeContext(
                    isUnlocked = true,
                    isPaired = true,
                    isEnabled = true,
                    isOnWifi = true,
                    isPairingInProgress = false,
                    localEndpoint = "192.168.1.90:41234",
                    discoveredPeers = peers
                )
            },
            computeLocalRootHash = { "shared-root-abc" },
            executeSyncWithPeer = {
                syncCalls.incrementAndGet()
                Result.success(successResult(rootHash = "shared-root-abc", appliedUpdates = 0, wasUpToDate = true))
            },
            primarySettleDelayMs = 15L,
            secondaryGraceDelayMs = 200L,
            driftCheckIntervalMs = 0L
        )

        assertEquals(
            15L,
            coordinator.computeInitiationDelayMs(
                AutoSyncTrigger.PEER_DISCOVERED,
                localEndpoint = "192.168.1.10:40000",
                peerEndpoint = "192.168.1.25:41234"
            )
        )
        assertEquals(
            200L,
            coordinator.computeInitiationDelayMs(
                AutoSyncTrigger.PEER_DISCOVERED,
                localEndpoint = "192.168.1.90:41234",
                peerEndpoint = "192.168.1.25:41234"
            )
        )

        peers = listOf(partnerPeer)
        coordinator.onStateUpdated()
        delay(50L)

        // Primary phone connects to us as host during the secondary grace window
        coordinator.recordHostSyncCompleted(successResult(rootHash = "shared-root-abc"))

        delay(220L)
        assertEquals(0, syncCalls.get())
        assertEquals(AutoSyncPhase.UP_TO_DATE, coordinator.status.value.phase)
        testScope.cancel()
    }

    @Test
    fun `auth mismatch trips circuit breaker until key health is reset`() = runBlocking {
        val testScope = CoroutineScope(coroutineContext + SupervisorJob())
        val syncCalls = AtomicInteger(0)
        var shouldFailAuth = true
        val ctx = AutoSyncRuntimeContext(
            isUnlocked = true,
            isPaired = true,
            isEnabled = true,
            isOnWifi = true,
            isPairingInProgress = false,
            localEndpoint = "192.168.1.10:40000",
            discoveredPeers = listOf(partnerPeer)
        )

        val coordinator = AutoSyncCoordinator(
            scope = testScope,
            readContext = { ctx },
            computeLocalRootHash = { "root-x" },
            executeSyncWithPeer = {
                syncCalls.incrementAndGet()
                if (shouldFailAuth) {
                    Result.failure(SyncProtocolV2.SyncProtocolAuthException("Key mismatch"))
                } else {
                    Result.success(successResult(rootHash = "root-x"))
                }
            },
            mutationDebounceMs = 10L,
            primarySettleDelayMs = 10L,
            driftCheckIntervalMs = 0L
        )

        coordinator.onLocalVaultChanged()
        delay(80L)
        assertEquals(1, syncCalls.get())
        assertEquals(AutoSyncPhase.KEY_MISMATCH, coordinator.status.value.phase)

        // Further automatic triggers must NOT hammer the peer while auth-blocked
        coordinator.onLocalVaultChanged()
        delay(80L)
        assertEquals(1, syncCalls.get())

        // After re-pairing / key refresh, health resets and auto-sync resumes cleanly
        shouldFailAuth = false
        coordinator.resetHealthAndConvergence()
        coordinator.onLocalVaultChanged()
        delay(80L)
        assertEquals(2, syncCalls.get())
        assertEquals(AutoSyncPhase.UP_TO_DATE, coordinator.status.value.phase)
        testScope.cancel()
    }

    @Test
    fun `transient failures back off and wifi reconnect clears backoff immediately`() = runBlocking {
        val testScope = CoroutineScope(coroutineContext + SupervisorJob())
        val syncCalls = AtomicInteger(0)
        var virtualClock = 1_000L
        var shouldFailNetwork = true
        var peers = emptyList<DiscoveredLanPeer>()

        val coordinator = AutoSyncCoordinator(
            scope = testScope,
            readContext = {
                AutoSyncRuntimeContext(
                    isUnlocked = true,
                    isPaired = true,
                    isEnabled = true,
                    isOnWifi = true,
                    isPairingInProgress = false,
                    localEndpoint = "192.168.1.10:40000",
                    discoveredPeers = peers
                )
            },
            computeLocalRootHash = { "root-net" },
            executeSyncWithPeer = {
                syncCalls.incrementAndGet()
                if (shouldFailNetwork) Result.failure(IOException("Connection reset"))
                else Result.success(successResult(rootHash = "root-net"))
            },
            nowMs = { virtualClock },
            primarySettleDelayMs = 10L,
            backoffScheduleMs = longArrayOf(30_000L, 60_000L),
            driftCheckIntervalMs = 0L
        )

        peers = listOf(partnerPeer)
        coordinator.onStateUpdated()
        delay(80L)
        assertEquals(1, syncCalls.get())
        assertEquals(AutoSyncPhase.BACKING_OFF, coordinator.status.value.phase)

        // Wi-Fi reconnect clears backoff and retries promptly
        shouldFailNetwork = false
        virtualClock += 1_000L
        coordinator.onWifiReconnected()
        delay(80L)
        assertEquals(2, syncCalls.get())
        assertEquals(AutoSyncPhase.UP_TO_DATE, coordinator.status.value.phase)
        testScope.cancel()
    }

    @Test
    fun `single-flight mutex prevents manual force sync and auto sync overlap`() = runBlocking {
        val testScope = CoroutineScope(coroutineContext + SupervisorJob())
        val inFlight = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val ctx = AutoSyncRuntimeContext(
            isUnlocked = true,
            isPaired = true,
            isEnabled = true,
            isOnWifi = true,
            isPairingInProgress = false,
            localEndpoint = "192.168.1.10:40000",
            discoveredPeers = listOf(partnerPeer)
        )

        val coordinator = AutoSyncCoordinator(
            scope = testScope,
            readContext = { ctx },
            computeLocalRootHash = { "root-mutex" },
            executeSyncWithPeer = {
                val active = inFlight.incrementAndGet()
                maxConcurrent.accumulateAndGet(active, ::maxOf)
                try {
                    delay(60L)
                } finally {
                    inFlight.decrementAndGet()
                }
                Result.success(successResult(rootHash = "root-mutex"))
            },
            mutationDebounceMs = 5L,
            driftCheckIntervalMs = 0L
        )

        coordinator.onLocalVaultChanged()
        val manualJob = launch {
            delay(15L)
            coordinator.runExclusiveManualSync {
                val active = inFlight.incrementAndGet()
                maxConcurrent.accumulateAndGet(active, ::maxOf)
                try {
                    delay(40L)
                } finally {
                    inFlight.decrementAndGet()
                }
            }
        }
        manualJob.join()
        delay(80L)
        assertTrue(maxConcurrent.get() <= 1)
        testScope.cancel()
    }
}
