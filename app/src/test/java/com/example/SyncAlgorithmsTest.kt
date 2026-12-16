package com.example

import android.content.Intent
import android.net.Uri
import com.example.data.IncomingSyncedFile
import com.example.data.model.SecretCategory
import com.example.data.model.SecretItem
import com.example.data.model.VaultProfile
import com.example.security.VaultCryptoManager
import com.example.sync.HlcTimestamp
import com.example.sync.HybridLogicalClock
import com.example.sync.ParsedOurSafeCode
import com.example.sync.SyncDigestUtil
import com.example.sync.SyncManifestItem
import com.example.sync.SyncMergeSummary
import com.example.sync.SyncPayloadCodec
import com.example.sync.SyncProtocolV2
import com.example.sync.SyncV2VaultBridge
import com.example.ui.IncomingSecretIntentParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.PipedInputStream
import java.io.PipedOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SyncAlgorithmsTest {

    @Test
    fun `hybrid logical clock stays monotonic and clamps extreme remote skew`() {
        val clock = HybridLogicalClock { "DEV_A" }
        val t1 = clock.tick(nowMs = 1_700_000_000_000L)
        // Wall clock moves backwards — HLC must still strictly advance via counter
        val t2 = clock.tick(nowMs = 1_699_999_999_000L)
        assertTrue(t2 > t1)
        assertEquals(t1.wallTimeMs, t2.wallTimeMs)
        assertEquals(t1.counter + 1, t2.counter)

        // Remote phone is 2 hours ahead; observe must clamp to +5 minutes ahead of local wall clock
        val now = 1_700_000_010_000L
        val skewedRemote = HlcTimestamp(now + 2 * 60 * 60_000L, 42, "DEV_B")
        val observed = clock.observe(skewedRemote, nowMs = now)
        assertEquals(now + 5 * 60_000L, observed.wallTimeMs)
        assertEquals(43, observed.counter)

        // Encoded representation round-trips and preserves lexicographic total order
        val encodedA = HlcTimestamp(1_700_000_000_000L, 1, "NODE_A").encode()
        val encodedB = HlcTimestamp(1_700_000_000_000L, 1, "NODE_B").encode()
        assertEquals(HlcTimestamp.parse(encodedA), HlcTimestamp(1_700_000_000_000L, 1, "NODE_A"))
        assertTrue(HlcTimestamp.compareEncoded(encodedA, encodedB) < 0)
    }

    @Test
    fun `merkle vault root hash is order-independent and sensitive to tombstones`() {
        val item1 = SyncManifestItem("id-1", "0001700000000001-0000-A", 1L, "dig-1", isDeleted = false)
        val item2 = SyncManifestItem("id-2", "0001700000000002-0000-B", 2L, "dig-2", isDeleted = false)

        val rootForward = SyncDigestUtil.computeVaultRootHash(listOf(item1, item2))
        val rootReversed = SyncDigestUtil.computeVaultRootHash(listOf(item2, item1))
        assertEquals(rootForward, rootReversed)

        val rootWithTombstone = SyncDigestUtil.computeVaultRootHash(
            listOf(item1, item2.copy(isDeleted = true, contentDigest = "dig-2-del"))
        )
        assertNotEquals(rootForward, rootWithTombstone)
    }

    @Test
    fun `delta diff sends only missing or newer items unless forceFullSync is set`() {
        val protocol = SyncProtocolV2(VaultCryptoManager())
        val local = listOf(
            SyncManifestItem("same", "0001700000000010-0000-A", 10L, "d1", false),
            SyncManifestItem("local-newer", "0001700000000020-0000-A", 20L, "d2", false),
            SyncManifestItem("remote-newer", "0001700000000005-0000-A", 5L, "d3", false),
            SyncManifestItem("only-local", "0001700000000030-0000-A", 30L, "d4", false)
        )
        val remote = listOf(
            SyncManifestItem("same", "0001700000000010-0000-A", 10L, "d1", false),
            SyncManifestItem("local-newer", "0001700000000015-0000-B", 15L, "d2-old", false),
            SyncManifestItem("remote-newer", "0001700000000025-0000-B", 25L, "d3-new", false)
        )

        val deltaIds = protocol.computeIdsPeerNeeds(local, remote, forceFullSync = false)
        assertEquals(setOf("local-newer", "only-local"), deltaIds)

        val forced = protocol.computeIdsPeerNeeds(local, remote, forceFullSync = true)
        assertNull(forced)
    }

    @Test
    fun `sync protocol v2 converges deltas, deletions, attachments, and no-op fast path`() = runBlocking {
        val crypto = VaultCryptoManager()
        val sharedKey = crypto.generateNewSyncKeyBase64()
        val protocol = SyncProtocolV2(crypto)

        val attachmentBytes = "PDF-LEASE-CONTENT-2026".toByteArray(Charsets.UTF_8)
        val aliceItem = SecretItem(
            id = "s-wifi",
            title = "Home Wi-Fi",
            category = SecretCategory.HOME_WIFI,
            username = "OurHome5G",
            secretValue = "s3cr3t-pass",
            note = "Guest password",
            isShared = true,
            createdAt = 100L,
            updatedAt = 200L,
            lastSyncedAt = null,
            attachmentName = "lease.pdf",
            attachmentMimeType = "application/pdf",
            attachmentSizeBytes = attachmentBytes.size.toLong(),
            hlcTimestamp = HlcTimestamp(200L, 0, "ALICE").encode(),
            contentDigest = SyncDigestUtil.computeSecretContentDigest(
                "Home Wi-Fi", "HOME_WIFI", "OurHome5G", "s3cr3t-pass", "Guest password",
                false, "lease.pdf", "application/pdf", attachmentBytes.size.toLong()
            )
        )
        val bobTombstone = SecretItem(
            id = "s-old",
            title = "",
            category = SecretCategory.HOME,
            username = "",
            secretValue = "",
            note = "",
            isShared = true,
            createdAt = 50L,
            updatedAt = 300L,
            lastSyncedAt = null,
            isDeleted = true,
            deletedAt = 300L,
            hlcTimestamp = HlcTimestamp(300L, 0, "BOB").encode(),
            contentDigest = SyncDigestUtil.computeSecretContentDigest(
                "", "HOME", "", "", "", true, null, null, 0L
            )
        )
        val aliceStaleOld = SecretItem(
            id = "s-old",
            title = "Old Bank",
            category = SecretCategory.LOGINS,
            username = "u",
            secretValue = "p",
            note = "",
            isShared = true,
            createdAt = 50L,
            updatedAt = 100L,
            lastSyncedAt = null,
            hlcTimestamp = HlcTimestamp(100L, 0, "ALICE").encode(),
            contentDigest = SyncDigestUtil.computeSecretContentDigest(
                "Old Bank", "LOGINS", "u", "p", "", false, null, null, 0L
            )
        )

        val hostVault = InMemorySyncBridge(
            profile = VaultProfile(
                ownerName = "Alice",
                ownerInitials = "AL",
                partnerName = "Bob",
                partnerInitials = "BO",
                isPaired = true,
                localDeviceId = "ALICE",
                vaultSyncKeyBase64 = sharedKey
            ),
            deviceName = "Alice Pixel",
            items = mutableMapOf(aliceItem.id to aliceItem, aliceStaleOld.id to aliceStaleOld),
            files = mutableMapOf(aliceItem.id to attachmentBytes)
        )
        val clientVault = InMemorySyncBridge(
            profile = VaultProfile(
                ownerName = "Bob",
                ownerInitials = "BO",
                partnerName = "Alice",
                partnerInitials = "AL",
                isPaired = true,
                localDeviceId = "BOB",
                vaultSyncKeyBase64 = sharedKey
            ),
            deviceName = "Bob Galaxy",
            items = mutableMapOf(bobTombstone.id to bobTombstone),
            files = mutableMapOf()
        )

        // First sync: full delta exchange
        val (hostResult1, clientResult1) = runPairedPipeSync(protocol, hostVault, clientVault, forceFullSync = false)
        assertFalse(hostResult1.wasAlreadyUpToDate)
        assertFalse(clientResult1.wasAlreadyUpToDate)
        assertTrue(hostResult1.rootHashesConverged)
        assertTrue(clientResult1.rootHashesConverged)
        assertEquals(1, hostResult1.mergeSummary.appliedDeletions)
        assertEquals(1, clientResult1.mergeSummary.appliedUpdates)
        assertTrue(hostVault.items["s-old"]!!.isDeleted)
        assertEquals("Home Wi-Fi", clientVault.items["s-wifi"]!!.title)
        assertEquals(
            SyncDigestUtil.sha256Hex(attachmentBytes),
            SyncDigestUtil.sha256Hex(clientVault.files["s-wifi"]!!)
        )

        // Second sync: identical Merkle root hashes -> instant no-op fast path
        val (hostResult2, clientResult2) = runPairedPipeSync(protocol, hostVault, clientVault, forceFullSync = false)
        assertTrue(hostResult2.wasAlreadyUpToDate)
        assertTrue(clientResult2.wasAlreadyUpToDate)
        assertTrue(hostResult2.rootHashesConverged)
        assertTrue(clientResult2.rootHashesConverged)
    }

    @Test
    fun `sync protocol v2 rejects mismatched encryption keys`() = runBlocking {
        val crypto = VaultCryptoManager()
        val protocol = SyncProtocolV2(crypto)
        val hostVault = InMemorySyncBridge(
            profile = VaultProfile(
                ownerName = "Alice",
                ownerInitials = "AL",
                partnerName = "Bob",
                partnerInitials = "BO",
                isPaired = true,
                localDeviceId = "ALICE",
                vaultSyncKeyBase64 = crypto.generateNewSyncKeyBase64()
            ),
            deviceName = "Alice Pixel"
        )
        val clientVault = InMemorySyncBridge(
            profile = VaultProfile(
                ownerName = "Bob",
                ownerInitials = "BO",
                partnerName = "Alice",
                partnerInitials = "AL",
                isPaired = true,
                localDeviceId = "BOB",
                vaultSyncKeyBase64 = crypto.generateNewSyncKeyBase64()
            ),
            deviceName = "Bob Galaxy"
        )

        val clientToHostOut = PipedOutputStream()
        val clientToHostIn = PipedInputStream(clientToHostOut, 65536)
        val hostToClientOut = PipedOutputStream()
        val hostToClientIn = PipedInputStream(hostToClientOut, 65536)

        val hostJob = async(Dispatchers.IO) {
            runCatching {
                val magic = ByteArray(4)
                clientToHostIn.read(magic)
                protocol.runHostSession(clientToHostIn, hostToClientOut, hostVault)
            }
        }
        val clientJob = async(Dispatchers.IO) {
            runCatching {
                protocol.runClientSession(hostToClientIn, clientToHostOut, forceFullSync = false, bridge = clientVault)
            }
        }

        val hostOutcome = hostJob.await()
        val clientOutcome = clientJob.await()
        assertTrue(hostOutcome.isFailure)
        assertTrue(clientOutcome.isFailure)
        assertTrue(clientOutcome.exceptionOrNull() is SyncProtocolV2.SyncProtocolAuthException)
    }

    @Test
    fun `pairing invite rejects non-256-bit sync keys`() {
        val crypto = VaultCryptoManager()
        val codec = SyncPayloadCodec(crypto)
        val shortKeyPayload = """OURSAFE1:{"type":"PAIR","deviceId":"D1","ownerName":"Alex","ownerInitials":"AL","deviceName":"Phone","syncKey":"c2hvcnQ="}"""
        val decoded = codec.decodeOurSafeCode(shortKeyPayload, crypto.generateNewSyncKeyBase64())
        assertTrue(decoded is ParsedOurSafeCode.Invalid)
    }

    @Test
    fun `incoming share intent rejects file scheme URIs and accepts content scheme URIs`() {
        val maliciousFileIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, Uri.parse("file:///data/data/com.aistudio.oursafe.vqnxkp/files/vault_files/secret.enc"))
        }
        assertNull(IncomingSecretIntentParser.parse(maliciousFileIntent))

        val validContentIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, Uri.parse("content://com.android.providers.downloads.documents/document/42"))
        }
        val parsed = IncomingSecretIntentParser.parse(validContentIntent)
        assertEquals("content", parsed?.attachmentUri?.scheme)
    }

    private suspend fun runPairedPipeSync(
        protocol: SyncProtocolV2,
        hostVault: SyncV2VaultBridge,
        clientVault: SyncV2VaultBridge,
        forceFullSync: Boolean
    ) = kotlinx.coroutines.coroutineScope {
        val clientToHostOut = PipedOutputStream()
        val clientToHostIn = PipedInputStream(clientToHostOut, 262_144)
        val hostToClientOut = PipedOutputStream()
        val hostToClientIn = PipedInputStream(hostToClientOut, 262_144)

        val hostDeferred = async(Dispatchers.IO) {
            val magic = ByteArray(4)
            var offset = 0
            while (offset < 4) {
                val read = clientToHostIn.read(magic, offset, 4 - offset)
                if (read <= 0) break
                offset += read
            }
            assertEquals("OSF2", String(magic, Charsets.US_ASCII))
            protocol.runHostSession(clientToHostIn, hostToClientOut, hostVault)
        }
        val clientDeferred = async(Dispatchers.IO) {
            protocol.runClientSession(hostToClientIn, clientToHostOut, forceFullSync, clientVault)
        }

        hostDeferred.await() to clientDeferred.await()
    }

    private class InMemorySyncBridge(
        private val profile: VaultProfile,
        private val deviceName: String,
        val items: MutableMap<String, SecretItem> = mutableMapOf(),
        val files: MutableMap<String, ByteArray> = mutableMapOf()
    ) : SyncV2VaultBridge {

        override suspend fun getProfile(): VaultProfile = profile
        override fun getLocalDeviceName(): String = deviceName

        override suspend fun getManifest(): Pair<String, List<SyncManifestItem>> {
            val manifest = items.values.map {
                SyncManifestItem(
                    id = it.id,
                    hlcTimestamp = it.hlcTimestamp,
                    updatedAt = it.updatedAt,
                    contentDigest = it.contentDigest,
                    isDeleted = it.isDeleted,
                    attachmentSizeBytes = it.attachmentSizeBytes
                )
            }
            return SyncDigestUtil.computeVaultRootHash(manifest) to manifest
        }

        override suspend fun getDeltaItemsWithFiles(ids: Set<String>?): Pair<List<SecretItem>, Map<String, ByteArray>> {
            val selected = if (ids == null) items.values.toList() else ids.mapNotNull { items[it] }
            val attached = selected.mapNotNull { item -> files[item.id]?.let { item.id to it } }.toMap()
            return selected to attached
        }

        override suspend fun applyIncomingDelta(
            items: List<SecretItem>,
            files: Map<String, IncomingSyncedFile>,
            senderDeviceId: String,
            senderName: String,
            senderInitials: String,
            senderDeviceName: String
        ): SyncMergeSummary {
            var updates = 0
            var deletions = 0
            var skipped = 0
            for (incoming in items) {
                val local = this.items[incoming.id]
                val incomingWins = local == null ||
                    HlcTimestamp.compareEncoded(incoming.hlcTimestamp, local.hlcTimestamp, incoming.updatedAt, local.updatedAt) > 0
                if (!incomingWins) {
                    skipped++
                    continue
                }
                this.items[incoming.id] = incoming
                if (incoming.isDeleted) {
                    this.files.remove(incoming.id)
                    deletions++
                } else {
                    files[incoming.id]?.let { this.files[incoming.id] = it.plainBytes }
                    updates++
                }
            }
            val (rootHash, _) = getManifest()
            return SyncMergeSummary(
                appliedUpdates = updates,
                appliedDeletions = deletions,
                conflictCopiesCreated = 0,
                skippedUnchanged = skipped,
                resultingRootHash = rootHash
            )
        }

        override suspend fun markSyncConfirmed(
            partnerDeviceId: String,
            partnerName: String,
            partnerInitials: String,
            partnerDeviceName: String
        ) = Unit
    }
}
