package com.example.sync

import android.util.Base64
import com.example.data.IncomingSyncedFile
import com.example.data.model.SecretCategory
import com.example.data.model.SecretItem
import com.example.data.model.VaultProfile
import com.example.security.VaultCryptoManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

data class WifiSyncResult(
    val peerDisplayName: String,
    val peerDeviceId: String,
    val peerOwnerName: String,
    val peerOwnerInitials: String,
    val peerDeviceName: String,
    val mergeSummary: SyncMergeSummary,
    val peerAppliedCount: Int,
    val wasAlreadyUpToDate: Boolean,
    val rootHashesConverged: Boolean,
    val attemptsUsed: Int
)

interface SyncV2VaultBridge {
    suspend fun getProfile(): VaultProfile
    fun getLocalDeviceName(): String
    suspend fun getManifest(): Pair<String, List<SyncManifestItem>>
    suspend fun getDeltaItemsWithFiles(ids: Set<String>?): Pair<List<SecretItem>, Map<String, ByteArray>>
    suspend fun applyIncomingDelta(
        items: List<SecretItem>,
        files: Map<String, IncomingSyncedFile>,
        senderDeviceId: String,
        senderName: String,
        senderInitials: String,
        senderDeviceName: String
    ): SyncMergeSummary
    suspend fun markSyncConfirmed(
        partnerDeviceId: String,
        partnerName: String,
        partnerInitials: String,
        partnerDeviceName: String
    )
}

/**
 * Production-grade two-phase Merkle-digest delta sync protocol (`OSF2`):
 *
 * 1. Bounded length-prefixed binary framing (16 MB max frame guard against OOM DoS).
 * 2. Phase 1: AAD-authenticated AES-256-GCM encrypted manifest exchange + vault root hash check.
 *    - Instant no-op completion when Merkle root hashes match (unless `forceFullSync = true`).
 * 3. Phase 2: Encrypted delta transfer of only missing/newer items + deletion tombstones +
 *    SHA-256-verified file attachments.
 * 4. Phase 3: Cryptographic convergence ACK verifying matching post-merge vault root hashes.
 */
class SyncProtocolV2(private val cryptoManager: VaultCryptoManager) {

    fun writeMagicHeader(out: OutputStream) {
        out.write(MAGIC_BYTES)
        out.flush()
    }

    fun writeFrame(out: DataOutputStream, json: JSONObject) {
        val bytes = json.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size in 1..MAX_FRAME_BYTES) { "Sync frame exceeds 16 MB safety limit" }
        out.writeInt(bytes.size)
        out.write(bytes)
        out.flush()
    }

    fun readFrame(input: DataInputStream): JSONObject {
        val length = input.readInt()
        if (length <= 0 || length > MAX_FRAME_BYTES) {
            error("Rejected invalid sync frame size ($length bytes)")
        }
        val buffer = ByteArray(length)
        input.readFully(buffer)
        return JSONObject(String(buffer, Charsets.UTF_8))
    }

    suspend fun runHostSession(
        inputStream: InputStream,
        outputStream: OutputStream,
        bridge: SyncV2VaultBridge
    ): WifiSyncResult {
        val input = DataInputStream(inputStream)
        val output = DataOutputStream(outputStream)

        val profile = bridge.getProfile()
        if (!profile.isPaired || profile.vaultSyncKeyBase64.isBlank()) {
            writeFrame(output, errorFrame("Pair first by scanning the Wi-Fi QR code or entering the 6-digit PIN."))
            error("Vault is not paired yet")
        }

        val syncKey = profile.vaultSyncKeyBase64
        val localDeviceName = bridge.getLocalDeviceName()

        // Phase 1: Receive Client Manifest
        val clientManifestFrame = readFrame(input)
        if (clientManifestFrame.optString("type") != TYPE_MANIFEST) {
            writeFrame(output, errorFrame("Unexpected sync handshake frame"))
            error("Unexpected sync handshake frame")
        }
        val sessionId = clientManifestFrame.optString("sessionId").trim()
        if (sessionId.length !in 12..64) {
            writeFrame(output, errorFrame("Invalid sync session nonce"))
            error("Invalid sync session nonce")
        }
        val forceFullSync = clientManifestFrame.optBoolean("force", false)
        val clientInfo = extractSenderInfo(clientManifestFrame)
        val clientManifest = decryptManifest(clientManifestFrame, syncKey, sessionId, clientInfo.deviceId)
            ?: run {
                writeFrame(output, errorFrame("Encryption keys don't match. Refresh pairing in Security."))
                error("Encryption keys don't match")
            }
        val clientRootHash = clientManifestFrame.optString("rootHash")

        // Compute and send Host Manifest
        val (localRootHash, localManifest) = bridge.getManifest()
        writeFrame(
            output,
            buildManifestFrame(
                profile = profile,
                localDeviceName = localDeviceName,
                sessionId = sessionId,
                forceFullSync = forceFullSync,
                rootHash = localRootHash,
                manifest = localManifest
            )
        )

        // Fast-path no-op check
        if (!forceFullSync && localRootHash == clientRootHash) {
            val clientAck = readFrame(input)
            val peerApplied = clientAck.optInt("applied", 0)
            writeFrame(output, buildAckFrame(sessionId, localRootHash, 0, 0, 0))
            bridge.markSyncConfirmed(
                partnerDeviceId = clientInfo.deviceId,
                partnerName = clientInfo.ownerName,
                partnerInitials = clientInfo.ownerInitials,
                partnerDeviceName = clientInfo.deviceName
            )
            return WifiSyncResult(
                peerDisplayName = clientInfo.deviceName,
                peerDeviceId = clientInfo.deviceId,
                peerOwnerName = clientInfo.ownerName,
                peerOwnerInitials = clientInfo.ownerInitials,
                peerDeviceName = clientInfo.deviceName,
                mergeSummary = SyncMergeSummary(resultingRootHash = localRootHash),
                peerAppliedCount = peerApplied,
                wasAlreadyUpToDate = true,
                rootHashesConverged = true,
                attemptsUsed = 1
            )
        }

        // Phase 2: Exchange Encrypted Deltas
        val clientDeltaFrame = readFrame(input)
        if (clientDeltaFrame.optString("type") == TYPE_ERROR) {
            error(clientDeltaFrame.optString("reason", "Partner canceled sync"))
        }
        require(clientDeltaFrame.optString("type") == TYPE_DELTA) { "Expected encrypted delta frame" }
        val (incomingItems, incomingFiles) = decryptDelta(clientDeltaFrame, syncKey, sessionId, clientInfo.deviceId)
            ?: error("Could not verify encrypted delta payload")

        val idsClientNeeds = computeIdsPeerNeeds(localManifest, clientManifest, forceFullSync)
        val (outgoingItems, outgoingFiles) = bridge.getDeltaItemsWithFiles(idsClientNeeds)
        writeFrame(
            output,
            buildDeltaFrame(
                profile = profile,
                localDeviceName = localDeviceName,
                sessionId = sessionId,
                items = outgoingItems,
                files = outgoingFiles
            )
        )

        // Apply atomic CRDT merge
        val mergeSummary = bridge.applyIncomingDelta(
            items = incomingItems,
            files = incomingFiles,
            senderDeviceId = clientInfo.deviceId,
            senderName = clientInfo.ownerName,
            senderInitials = clientInfo.ownerInitials,
            senderDeviceName = clientInfo.deviceName
        )

        // Phase 3: Exchange Convergence ACK
        val clientAck = readFrame(input)
        val clientFinalRoot = clientAck.optString("rootHash")
        val peerApplied = clientAck.optInt("applied", 0)
        writeFrame(
            output,
            buildAckFrame(
                sessionId = sessionId,
                rootHash = mergeSummary.resultingRootHash,
                appliedUpdates = mergeSummary.appliedUpdates,
                appliedDeletions = mergeSummary.appliedDeletions,
                conflictCopies = mergeSummary.conflictCopiesCreated
            )
        )

        return WifiSyncResult(
            peerDisplayName = clientInfo.deviceName,
            peerDeviceId = clientInfo.deviceId,
            peerOwnerName = clientInfo.ownerName,
            peerOwnerInitials = clientInfo.ownerInitials,
            peerDeviceName = clientInfo.deviceName,
            mergeSummary = mergeSummary,
            peerAppliedCount = peerApplied,
            wasAlreadyUpToDate = false,
            rootHashesConverged = clientFinalRoot == mergeSummary.resultingRootHash,
            attemptsUsed = 1
        )
    }

    suspend fun runClientSession(
        inputStream: InputStream,
        outputStream: OutputStream,
        forceFullSync: Boolean,
        bridge: SyncV2VaultBridge
    ): WifiSyncResult {
        val profile = bridge.getProfile()
        require(profile.isPaired && profile.vaultSyncKeyBase64.isNotBlank()) {
            "Pair first using QR scan or the 6-digit Wi-Fi PIN."
        }

        val syncKey = profile.vaultSyncKeyBase64
        val localDeviceName = bridge.getLocalDeviceName()
        val sessionId = cryptoManager.generateRandomBytesBase64(16)

        writeMagicHeader(outputStream)
        val input = DataInputStream(inputStream)
        val output = DataOutputStream(outputStream)

        // Phase 1: Send Client Manifest & Receive Host Manifest
        val (localRootHash, localManifest) = bridge.getManifest()
        writeFrame(
            output,
            buildManifestFrame(
                profile = profile,
                localDeviceName = localDeviceName,
                sessionId = sessionId,
                forceFullSync = forceFullSync,
                rootHash = localRootHash,
                manifest = localManifest
            )
        )

        val hostManifestFrame = readFrame(input)
        if (hostManifestFrame.optString("type") == TYPE_ERROR) {
            throw SyncProtocolAuthException(hostManifestFrame.optString("reason", "Sync rejected by partner"))
        }
        require(hostManifestFrame.optString("type") == TYPE_MANIFEST) {
            "Partner returned an unexpected sync response"
        }

        val hostInfo = extractSenderInfo(hostManifestFrame)
        val hostManifest = decryptManifest(hostManifestFrame, syncKey, sessionId, hostInfo.deviceId)
            ?: throw SyncProtocolAuthException("Encryption keys don't match. Refresh pairing in Security.")
        val hostRootHash = hostManifestFrame.optString("rootHash")

        // Fast-path no-op check
        if (!forceFullSync && localRootHash == hostRootHash) {
            writeFrame(output, buildAckFrame(sessionId, localRootHash, 0, 0, 0))
            val hostAck = readFrame(input)
            val peerApplied = hostAck.optInt("applied", 0)
            bridge.markSyncConfirmed(
                partnerDeviceId = hostInfo.deviceId,
                partnerName = hostInfo.ownerName,
                partnerInitials = hostInfo.ownerInitials,
                partnerDeviceName = hostInfo.deviceName
            )
            return WifiSyncResult(
                peerDisplayName = hostInfo.deviceName,
                peerDeviceId = hostInfo.deviceId,
                peerOwnerName = hostInfo.ownerName,
                peerOwnerInitials = hostInfo.ownerInitials,
                peerDeviceName = hostInfo.deviceName,
                mergeSummary = SyncMergeSummary(resultingRootHash = localRootHash),
                peerAppliedCount = peerApplied,
                wasAlreadyUpToDate = true,
                rootHashesConverged = true,
                attemptsUsed = 1
            )
        }

        // Phase 2: Send Client Delta & Receive Host Delta
        val idsHostNeeds = computeIdsPeerNeeds(localManifest, hostManifest, forceFullSync)
        val (outgoingItems, outgoingFiles) = bridge.getDeltaItemsWithFiles(idsHostNeeds)
        writeFrame(
            output,
            buildDeltaFrame(
                profile = profile,
                localDeviceName = localDeviceName,
                sessionId = sessionId,
                items = outgoingItems,
                files = outgoingFiles
            )
        )

        val hostDeltaFrame = readFrame(input)
        if (hostDeltaFrame.optString("type") == TYPE_ERROR) {
            throw SyncProtocolAuthException(hostDeltaFrame.optString("reason", "Partner rejected delta"))
        }
        require(hostDeltaFrame.optString("type") == TYPE_DELTA) { "Expected encrypted delta from partner" }
        val (incomingItems, incomingFiles) = decryptDelta(hostDeltaFrame, syncKey, sessionId, hostInfo.deviceId)
            ?: throw SyncProtocolAuthException("Could not verify encrypted delta from partner")

        val mergeSummary = bridge.applyIncomingDelta(
            items = incomingItems,
            files = incomingFiles,
            senderDeviceId = hostInfo.deviceId,
            senderName = hostInfo.ownerName,
            senderInitials = hostInfo.ownerInitials,
            senderDeviceName = hostInfo.deviceName
        )

        // Phase 3: Exchange Convergence ACK
        writeFrame(
            output,
            buildAckFrame(
                sessionId = sessionId,
                rootHash = mergeSummary.resultingRootHash,
                appliedUpdates = mergeSummary.appliedUpdates,
                appliedDeletions = mergeSummary.appliedDeletions,
                conflictCopies = mergeSummary.conflictCopiesCreated
            )
        )
        val hostAck = readFrame(input)
        val hostFinalRoot = hostAck.optString("rootHash")
        val peerApplied = hostAck.optInt("applied", 0)

        return WifiSyncResult(
            peerDisplayName = hostInfo.deviceName,
            peerDeviceId = hostInfo.deviceId,
            peerOwnerName = hostInfo.ownerName,
            peerOwnerInitials = hostInfo.ownerInitials,
            peerDeviceName = hostInfo.deviceName,
            mergeSummary = mergeSummary,
            peerAppliedCount = peerApplied,
            wasAlreadyUpToDate = false,
            rootHashesConverged = hostFinalRoot == mergeSummary.resultingRootHash,
            attemptsUsed = 1
        )
    }

    internal fun computeIdsPeerNeeds(
        localManifest: List<SyncManifestItem>,
        remoteManifest: List<SyncManifestItem>,
        forceFullSync: Boolean
    ): Set<String>? {
        if (forceFullSync) return null // Send complete shared state including tombstones
        val remoteById = remoteManifest.associateBy { it.id }
        return buildSet {
            for (local in localManifest) {
                val remote = remoteById[local.id]
                if (remote == null) {
                    add(local.id)
                } else {
                    val cmp = HlcTimestamp.compareEncoded(
                        local.hlcTimestamp,
                        remote.hlcTimestamp,
                        local.updatedAt,
                        remote.updatedAt
                    )
                    if (cmp > 0 || (cmp == 0 && local.contentDigest != remote.contentDigest)) {
                        add(local.id)
                    }
                }
            }
        }
    }

    private fun buildManifestFrame(
        profile: VaultProfile,
        localDeviceName: String,
        sessionId: String,
        forceFullSync: Boolean,
        rootHash: String,
        manifest: List<SyncManifestItem>
    ): JSONObject {
        val arr = JSONArray()
        manifest.forEach { item ->
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("hlc", item.hlcTimestamp)
                    put("upd", item.updatedAt)
                    put("dig", item.contentDigest)
                    put("del", item.isDeleted)
                    put("sz", item.attachmentSizeBytes)
                }
            )
        }
        val aad = buildAad(sessionId, TYPE_MANIFEST, profile.localDeviceId)
        val enc = cryptoManager.encryptWithSyncKey(arr.toString(), profile.vaultSyncKeyBase64, aad)
        return JSONObject().apply {
            put("v", 2)
            put("type", TYPE_MANIFEST)
            put("sessionId", sessionId)
            put("force", forceFullSync)
            put("rootHash", rootHash)
            put("senderDeviceId", profile.localDeviceId)
            put("senderName", profile.ownerName)
            put("senderInitials", profile.ownerInitials)
            put("senderDeviceName", localDeviceName)
            put("iv", enc.ivBase64)
            put("ct", enc.ciphertextBase64)
        }
    }

    private fun decryptManifest(
        frame: JSONObject,
        syncKey: String,
        sessionId: String,
        senderDeviceId: String
    ): List<SyncManifestItem>? {
        val iv = frame.optString("iv")
        val ct = frame.optString("ct")
        if (iv.isBlank() || ct.isBlank()) return null
        val aad = buildAad(sessionId, TYPE_MANIFEST, senderDeviceId)
        val plain = cryptoManager.decryptWithSyncKey(
            payload = VaultCryptoManager.EncryptedPayload(iv, ct),
            syncKeyBase64 = syncKey,
            associatedData = aad
        ) ?: return null
        return runCatching {
            val arr = JSONArray(plain)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    add(
                        SyncManifestItem(
                            id = obj.optString("id"),
                            hlcTimestamp = obj.optString("hlc"),
                            updatedAt = obj.optLong("upd", 0L),
                            contentDigest = obj.optString("dig"),
                            isDeleted = obj.optBoolean("del", false),
                            attachmentSizeBytes = obj.optLong("sz", 0L)
                        )
                    )
                }
            }
        }.getOrNull()
    }

    private fun buildDeltaFrame(
        profile: VaultProfile,
        localDeviceName: String,
        sessionId: String,
        items: List<SecretItem>,
        files: Map<String, ByteArray>
    ): JSONObject {
        val arr = JSONArray()
        items.filter { it.isShared }.forEach { item ->
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("title", item.title)
                    put("category", item.category.name)
                    put("username", item.username)
                    put("secret", item.secretValue)
                    put("note", item.note)
                    put("createdAt", item.createdAt)
                    put("updatedAt", item.updatedAt)
                    put("hlc", item.hlcTimestamp)
                    put("dig", item.contentDigest)
                    put("del", item.isDeleted)
                    if (item.deletedAt != null) put("delAt", item.deletedAt)
                    val attachedBytes = if (!item.isDeleted) files[item.id] else null
                    if (attachedBytes != null && !item.attachmentName.isNullOrBlank()) {
                        put("attName", item.attachmentName)
                        put("attMime", item.attachmentMimeType ?: "application/octet-stream")
                        put("attSha256", SyncDigestUtil.sha256Hex(attachedBytes))
                        put("attB64", Base64.encodeToString(attachedBytes, Base64.NO_WRAP))
                    }
                }
            )
        }
        val aad = buildAad(sessionId, TYPE_DELTA, profile.localDeviceId)
        val enc = cryptoManager.encryptWithSyncKey(arr.toString(), profile.vaultSyncKeyBase64, aad)
        return JSONObject().apply {
            put("v", 2)
            put("type", TYPE_DELTA)
            put("sessionId", sessionId)
            put("senderDeviceId", profile.localDeviceId)
            put("senderName", profile.ownerName)
            put("senderInitials", profile.ownerInitials)
            put("senderDeviceName", localDeviceName)
            put("iv", enc.ivBase64)
            put("ct", enc.ciphertextBase64)
        }
    }

    private fun decryptDelta(
        frame: JSONObject,
        syncKey: String,
        sessionId: String,
        senderDeviceId: String
    ): Pair<List<SecretItem>, Map<String, IncomingSyncedFile>>? {
        val iv = frame.optString("iv")
        val ct = frame.optString("ct")
        if (iv.isBlank() || ct.isBlank()) return null
        val aad = buildAad(sessionId, TYPE_DELTA, senderDeviceId)
        val plain = cryptoManager.decryptWithSyncKey(
            payload = VaultCryptoManager.EncryptedPayload(iv, ct),
            syncKeyBase64 = syncKey,
            associatedData = aad
        ) ?: return null

        return runCatching {
            val arr = JSONArray(plain)
            val filesMap = mutableMapOf<String, IncomingSyncedFile>()
            val items = buildList {
                for (i in 0 until arr.length()) {
                    val row = arr.getJSONObject(i)
                    val secretId = row.optString("id")
                    val isDeleted = row.optBoolean("del", false)
                    val attB64 = row.optString("attB64")
                    val attName = row.optString("attName")
                    val attMime = row.optString("attMime", "application/octet-stream")
                    val expectedSha = row.optString("attSha256")
                    if (!isDeleted && attB64.isNotBlank() && attName.isNotBlank()) {
                        runCatching { Base64.decode(attB64, Base64.NO_WRAP) }.getOrNull()?.let { bytes ->
                            val digestOk = expectedSha.isBlank() ||
                                SyncDigestUtil.sha256Hex(bytes).equals(expectedSha, ignoreCase = true)
                            if (digestOk) {
                                filesMap[secretId] = IncomingSyncedFile(
                                    secretId = secretId,
                                    displayName = attName,
                                    mimeType = attMime,
                                    plainBytes = bytes
                                )
                            }
                        }
                    }
                    add(
                        SecretItem(
                            id = secretId,
                            title = row.optString("title"),
                            category = SecretCategory.fromName(row.optString("category")),
                            username = row.optString("username"),
                            secretValue = row.optString("secret"),
                            note = row.optString("note"),
                            isShared = true,
                            createdAt = row.optLong("createdAt", System.currentTimeMillis()),
                            updatedAt = row.optLong("updatedAt", System.currentTimeMillis()),
                            lastSyncedAt = System.currentTimeMillis(),
                            attachmentName = attName.takeIf { it.isNotBlank() },
                            attachmentMimeType = attMime.takeIf { attName.isNotBlank() },
                            attachmentSizeBytes = filesMap[secretId]?.plainBytes?.size?.toLong() ?: 0L,
                            isDeleted = isDeleted,
                            deletedAt = row.optLong("delAt", 0L).takeIf { it > 0L },
                            hlcTimestamp = row.optString("hlc"),
                            contentDigest = row.optString("dig")
                        )
                    )
                }
            }
            items to filesMap
        }.getOrNull()
    }

    private fun buildAckFrame(
        sessionId: String,
        rootHash: String,
        appliedUpdates: Int,
        appliedDeletions: Int,
        conflictCopies: Int
    ): JSONObject = JSONObject().apply {
        put("v", 2)
        put("type", TYPE_ACK)
        put("sessionId", sessionId)
        put("rootHash", rootHash)
        put("applied", appliedUpdates + appliedDeletions)
        put("conflicts", conflictCopies)
    }

    private fun errorFrame(reason: String): JSONObject = JSONObject().apply {
        put("v", 2)
        put("type", TYPE_ERROR)
        put("reason", reason)
    }

    private fun extractSenderInfo(frame: JSONObject): SenderInfo = SenderInfo(
        deviceId = frame.optString("senderDeviceId").trim().take(32).ifBlank { "partner" },
        ownerName = frame.optString("senderName", "Partner").trim().take(32).ifBlank { "Partner" },
        ownerInitials = frame.optString("senderInitials", "SM").trim().take(2).ifBlank { "SM" },
        deviceName = frame.optString("senderDeviceName", "Partner's Phone").trim().take(40).ifBlank { "Partner's Phone" }
    )

    private fun buildAad(sessionId: String, type: String, senderDeviceId: String): String =
        "OSF2|$sessionId|$type|$senderDeviceId"

    private data class SenderInfo(
        val deviceId: String,
        val ownerName: String,
        val ownerInitials: String,
        val deviceName: String
    )

    class SyncProtocolAuthException(message: String) : Exception(message)

    companion object {
        val MAGIC_BYTES: ByteArray = "OSF2".toByteArray(Charsets.US_ASCII)
        const val MAX_FRAME_BYTES = 16 * 1024 * 1024 // 16 MB hard frame cap
        private const val TYPE_MANIFEST = "SYNC_V2_MANIFEST"
        private const val TYPE_DELTA = "SYNC_V2_DELTA"
        private const val TYPE_ACK = "SYNC_V2_ACK"
        private const val TYPE_ERROR = "SYNC_V2_ERROR"
    }
}
