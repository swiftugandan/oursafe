package com.example.data

import androidx.room.withTransaction
import com.example.data.local.OurSafeDatabase
import com.example.data.local.SecretDao
import com.example.data.local.SecretEntity
import com.example.data.local.VaultPreferencesRepository
import com.example.data.model.PairedDevice
import com.example.data.model.SecretCategory
import com.example.data.model.SecretItem
import com.example.data.model.SyncTransport
import com.example.data.model.VaultProfile
import com.example.security.EncryptedFileStore
import com.example.security.StoredFileMeta
import com.example.security.VaultCryptoManager
import com.example.sync.HlcTimestamp
import com.example.sync.HybridLogicalClock
import com.example.sync.SyncDigestUtil
import com.example.sync.SyncManifestItem
import com.example.sync.SyncMergeSummary
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID

data class IncomingSyncedFile(
    val secretId: String,
    val displayName: String,
    val mimeType: String,
    val plainBytes: ByteArray
)

class VaultRepository(
    private val database: OurSafeDatabase,
    private val secretDao: SecretDao,
    private val cryptoManager: VaultCryptoManager,
    private val preferences: VaultPreferencesRepository,
    private val fileStore: EncryptedFileStore
) {
    @Volatile
    private var cachedNodeId: String = "local"

    private val hlc = HybridLogicalClock { cachedNodeId }

    val secrets: Flow<List<SecretItem>> = secretDao.observeAllSecrets().map { entities ->
        entities.map { it.toDomain() }
    }

    val profile: Flow<VaultProfile> = preferences.profileFlow

    fun observeSecret(id: String): Flow<SecretItem?> =
        secretDao.observeSecretById(id).map { it?.toDomain() }

    suspend fun ensureInitialized(): VaultProfile {
        val p = preferences.ensureInitialized()
        if (p.localDeviceId.isNotBlank()) {
            cachedNodeId = p.localDeviceId
        }
        return p
    }

    suspend fun saveSecret(
        existingId: String? = null,
        title: String,
        category: SecretCategory,
        username: String,
        secretValue: String,
        note: String,
        isShared: Boolean,
        attachment: StoredFileMeta? = null,
        clearExistingAttachment: Boolean = false
    ): String {
        ensureInitialized()
        val now = System.currentTimeMillis()
        val existing = existingId?.let { secretDao.getSecretById(it) }
        val unsharingPreviouslyShared = existing != null && !existing.isDeleted && existing.isShared && !isShared
        val id = if (unsharingPreviouslyShared || existing == null) UUID.randomUUID().toString() else existing.id

        val oldFileId = existing?.attachmentFileId
        val finalFileId: String?
        val finalNamePlain: String?
        val finalNameCipher: String?
        val finalMime: String?
        val finalSize: Long
        val fileToDeleteAfterCommit: String?

        when {
            attachment != null -> {
                fileToDeleteAfterCommit = oldFileId?.takeIf { it != attachment.fileId }
                finalFileId = attachment.fileId
                finalNamePlain = attachment.displayName
                finalNameCipher = cryptoManager.encryptLocal(attachment.displayName)
                finalMime = attachment.mimeType
                finalSize = attachment.sizeBytes
            }
            clearExistingAttachment -> {
                fileToDeleteAfterCommit = oldFileId
                finalFileId = null
                finalNamePlain = null
                finalNameCipher = null
                finalMime = null
                finalSize = 0L
            }
            else -> {
                fileToDeleteAfterCommit = null
                finalFileId = existing?.attachmentFileId
                finalNameCipher = existing?.attachmentNameCipher
                finalNamePlain = finalNameCipher?.let { cryptoManager.decryptLocal(it) }?.ifBlank { null }
                finalMime = existing?.attachmentMimeType
                finalSize = existing?.attachmentSizeBytes ?: 0L
            }
        }

        val cleanTitle = title.trim()
        val cleanUser = username.trim()
        val cleanNote = note.trim()
        val stamp = hlc.tick(now).encode()
        val digest = SyncDigestUtil.computeSecretContentDigest(
            title = cleanTitle,
            category = category.name,
            username = cleanUser,
            secretValue = secretValue,
            note = cleanNote,
            isDeleted = false,
            attachmentName = finalNamePlain,
            attachmentMimeType = finalMime,
            attachmentSizeBytes = finalSize
        )

        val entity = SecretEntity(
            id = id,
            title = encryptTitle(cleanTitle),
            category = category.name,
            usernameCipher = cryptoManager.encryptLocal(cleanUser),
            secretValueCipher = cryptoManager.encryptLocal(secretValue),
            noteCipher = cryptoManager.encryptLocal(cleanNote),
            isShared = isShared,
            createdAt = existing?.createdAt ?: now,
            updatedAt = now,
            lastSyncedAt = if (unsharingPreviouslyShared) null else existing?.lastSyncedAt,
            attachmentFileId = finalFileId,
            attachmentNameCipher = finalNameCipher,
            attachmentMimeType = finalMime,
            attachmentSizeBytes = finalSize,
            isDeleted = false,
            deletedAt = null,
            hlcTimestamp = stamp,
            contentDigest = digest
        )

        database.withTransaction {
            if (unsharingPreviouslyShared && existing != null) {
                val tombstoneStamp = hlc.tick(now).encode()
                val tombstoneDigest = SyncDigestUtil.computeSecretContentDigest(
                    title = "",
                    category = existing.category,
                    username = "",
                    secretValue = "",
                    note = "",
                    isDeleted = true,
                    attachmentName = null,
                    attachmentMimeType = null,
                    attachmentSizeBytes = 0L
                )
                secretDao.upsertSecret(
                    existing.copy(
                        title = "",
                        usernameCipher = "",
                        secretValueCipher = "",
                        noteCipher = "",
                        updatedAt = now,
                        attachmentFileId = null,
                        attachmentNameCipher = null,
                        attachmentMimeType = null,
                        attachmentSizeBytes = 0L,
                        isDeleted = true,
                        deletedAt = now,
                        hlcTimestamp = tombstoneStamp,
                        contentDigest = tombstoneDigest
                    )
                )
            }
            secretDao.upsertSecret(entity)
        }
        if (fileToDeleteAfterCommit != null) {
            runCatching { fileStore.deleteEncryptedFile(fileToDeleteAfterCommit) }
        }
        return id
    }

    /**
     * Deletes a secret. For shared items, immediately wipes all encrypted secret material
     * and attached files, retaining only a minimal soft-delete tombstone with a fresh HLC
     * so deletions propagate reliably to the partner's phone.
     */
    suspend fun deleteSecret(id: String) {
        ensureInitialized()
        val existing = secretDao.getSecretById(id) ?: return
        existing.attachmentFileId?.let { fileStore.deleteEncryptedFile(it) }

        if (!existing.isShared) {
            secretDao.deleteSecretById(id)
            return
        }

        val now = System.currentTimeMillis()
        val stamp = hlc.tick(now).encode()
        val tombstoneDigest = SyncDigestUtil.computeSecretContentDigest(
            title = "",
            category = existing.category,
            username = "",
            secretValue = "",
            note = "",
            isDeleted = true,
            attachmentName = null,
            attachmentMimeType = null,
            attachmentSizeBytes = 0L
        )
        secretDao.upsertSecret(
            existing.copy(
                title = "",
                usernameCipher = "",
                secretValueCipher = "",
                noteCipher = "",
                updatedAt = now,
                attachmentFileId = null,
                attachmentNameCipher = null,
                attachmentMimeType = null,
                attachmentSizeBytes = 0L,
                isDeleted = true,
                deletedAt = now,
                hlcTimestamp = stamp,
                contentDigest = tombstoneDigest
            )
        )
    }

    suspend fun getSharedSecretsSnapshot(includeTombstones: Boolean = true): List<SecretItem> {
        ensureInitialized()
        return secretDao.getSharedSecretsSnapshot()
            .filter { includeTombstones || !it.isDeleted }
            .map { it.toDomainWithNormalizedMetadata() }
    }

    suspend fun getSharedSecretsForIds(ids: Set<String>?): List<SecretItem> {
        ensureInitialized()
        val entities = if (ids == null) {
            secretDao.getSharedSecretsSnapshot()
        } else if (ids.isEmpty()) {
            emptyList()
        } else {
            ids.chunked(250).flatMap { chunk -> secretDao.getSharedSecretsByIds(chunk) }
        }
        return entities.map { it.toDomainWithNormalizedMetadata() }
    }

    suspend fun getSharedSyncManifest(): Pair<String, List<SyncManifestItem>> {
        val items = getSharedSecretsSnapshot(includeTombstones = true)
        val manifest = items.map { item ->
            SyncManifestItem(
                id = item.id,
                hlcTimestamp = item.hlcTimestamp,
                updatedAt = item.updatedAt,
                contentDigest = item.contentDigest,
                isDeleted = item.isDeleted,
                attachmentSizeBytes = item.attachmentSizeBytes
            )
        }
        val rootHash = SyncDigestUtil.computeVaultRootHash(manifest)
        return rootHash to manifest
    }

    /**
     * Atomically applies a deterministic HLC CRDT merge inside a Room transaction:
     * - Converges identically on both phones even with skewed clocks.
     * - Propagates deletions cleanly via tombstones (wiping local secret & attachment).
     * - Preserves true concurrent offline edits as a personal conflict copy so zero edits are lost.
     */
    suspend fun mergeSyncedSecrets(
        incomingSecrets: List<SecretItem>,
        incomingFiles: Map<String, IncomingSyncedFile> = emptyMap(),
        partnerDeviceId: String? = null,
        partnerName: String?,
        partnerInitials: String?,
        partnerDeviceName: String?,
        transport: SyncTransport? = null,
        sharedSyncKeyBase64: String? = null,
        trustedNetwork: String? = null,
        recordSyncMetadata: Boolean = true
    ): SyncMergeSummary {
        ensureInitialized()
        val now = System.currentTimeMillis()
        var appliedUpdates = 0
        var appliedDeletions = 0
        var conflictCopiesCreated = 0
        var skippedUnchanged = 0
        val filesToDeleteAfterCommit = mutableListOf<String>()
        val newlyWrittenFiles = mutableListOf<String>()

        try {
            database.withTransaction {
                for (incoming in incomingSecrets) {
                    if (!incoming.isShared || incoming.id.isBlank()) continue

                    val remoteHlc = incoming.hlcTimestamp.ifBlank {
                        HlcTimestamp.fallback(incoming.updatedAt, partnerDeviceId ?: "partner").encode()
                    }
                    hlc.observeEncoded(remoteHlc, now)

                    val remoteDigest = incoming.contentDigest.ifBlank {
                        SyncDigestUtil.computeSecretContentDigest(
                            title = if (incoming.isDeleted) "" else incoming.title.trim(),
                            category = incoming.category.name,
                            username = if (incoming.isDeleted) "" else incoming.username,
                            secretValue = if (incoming.isDeleted) "" else incoming.secretValue,
                            note = if (incoming.isDeleted) "" else incoming.note,
                            isDeleted = incoming.isDeleted,
                            attachmentName = if (incoming.isDeleted) null else incoming.attachmentName,
                            attachmentMimeType = if (incoming.isDeleted) null else incoming.attachmentMimeType,
                            attachmentSizeBytes = if (incoming.isDeleted) 0L else incoming.attachmentSizeBytes
                        )
                    }

                    val local = secretDao.getSecretById(incoming.id)
                    val localDomain = local?.toDomainWithNormalizedMetadata()

                    // Identical content & deletion status -> no-op
                    if (localDomain != null &&
                        localDomain.isDeleted == incoming.isDeleted &&
                        localDomain.contentDigest == remoteDigest &&
                        incomingFiles[incoming.id] == null
                    ) {
                        val winningHlc = if (HlcTimestamp.compareEncoded(remoteHlc, localDomain.hlcTimestamp, incoming.updatedAt, localDomain.updatedAt) > 0) {
                            remoteHlc
                        } else {
                            localDomain.hlcTimestamp
                        }
                        secretDao.upsertSecret(
                            local.copy(
                                hlcTimestamp = winningHlc,
                                contentDigest = remoteDigest,
                                lastSyncedAt = now
                            )
                        )
                        skippedUnchanged++
                        continue
                    }

                    val remoteWins = if (localDomain == null) {
                        true
                    } else {
                        HlcTimestamp.compareEncoded(
                            first = remoteHlc,
                            second = localDomain.hlcTimestamp,
                            firstFallbackMs = incoming.updatedAt,
                            secondFallbackMs = localDomain.updatedAt
                        ) > 0
                    }

                    if (!remoteWins) {
                        // Local is newer; if remote also had an un-synced concurrent edit on an active item, preserve remote as personal conflict copy
                        if (localDomain != null &&
                            !localDomain.isDeleted &&
                            !incoming.isDeleted &&
                            localDomain.contentDigest != remoteDigest &&
                            localDomain.updatedAt > (localDomain.lastSyncedAt ?: 0L)
                        ) {
                            saveConflictCopy(
                                losingTitle = incoming.title,
                                category = incoming.category,
                                username = incoming.username,
                                secretValue = incoming.secretValue,
                                note = incoming.note,
                                label = "${partnerName ?: "Partner"}'s offline edit",
                                now = now
                            )
                            conflictCopiesCreated++
                        } else {
                            skippedUnchanged++
                        }
                        continue
                    }

                    // Remote wins! Check if we had an un-synced concurrent local edit to preserve
                    if (localDomain != null &&
                        !localDomain.isDeleted &&
                        !incoming.isDeleted &&
                        localDomain.contentDigest != remoteDigest &&
                        localDomain.updatedAt > (localDomain.lastSyncedAt ?: 0L)
                    ) {
                        saveConflictCopy(
                            losingTitle = localDomain.title,
                            category = localDomain.category,
                            username = localDomain.username,
                            secretValue = localDomain.secretValue,
                            note = localDomain.note,
                            label = "Your offline edit",
                            now = now
                        )
                        conflictCopiesCreated++
                    }

                    if (incoming.isDeleted) {
                        local?.attachmentFileId?.let { filesToDeleteAfterCommit.add(it) }
                        secretDao.upsertSecret(
                            SecretEntity(
                                id = incoming.id,
                                title = "",
                                category = incoming.category.name,
                                usernameCipher = "",
                                secretValueCipher = "",
                                noteCipher = "",
                                isShared = true,
                                createdAt = local?.createdAt ?: incoming.createdAt,
                                updatedAt = incoming.updatedAt,
                                lastSyncedAt = now,
                                attachmentFileId = null,
                                attachmentNameCipher = null,
                                attachmentMimeType = null,
                                attachmentSizeBytes = 0L,
                                isDeleted = true,
                                deletedAt = incoming.deletedAt ?: incoming.updatedAt,
                                hlcTimestamp = remoteHlc,
                                contentDigest = remoteDigest
                            )
                        )
                        appliedDeletions++
                    } else {
                        val syncedFile = incomingFiles[incoming.id]
                        val savedMeta = syncedFile?.let {
                            runCatching {
                                fileStore.saveEncryptedBytes(
                                    plainBytes = it.plainBytes,
                                    displayName = it.displayName,
                                    mimeType = it.mimeType
                                ).also { meta -> newlyWrittenFiles.add(meta.fileId) }
                            }.getOrNull()
                        }

                        val incomingRemovedAttachment = incoming.attachmentName.isNullOrBlank() && savedMeta == null
                        val mergedFileId: String?
                        val mergedNameCipher: String?
                        val mergedMime: String?
                        val mergedSize: Long

                        when {
                            savedMeta != null -> {
                                local?.attachmentFileId?.let { filesToDeleteAfterCommit.add(it) }
                                mergedFileId = savedMeta.fileId
                                mergedNameCipher = cryptoManager.encryptLocal(savedMeta.displayName)
                                mergedMime = savedMeta.mimeType
                                mergedSize = savedMeta.sizeBytes
                            }
                            incomingRemovedAttachment -> {
                                local?.attachmentFileId?.let { filesToDeleteAfterCommit.add(it) }
                                mergedFileId = null
                                mergedNameCipher = null
                                mergedMime = null
                                mergedSize = 0L
                            }
                            else -> {
                                // Incoming references an existing attachment without resending bytes
                                mergedFileId = local?.attachmentFileId
                                mergedNameCipher = local?.attachmentNameCipher
                                    ?: incoming.attachmentName?.let { cryptoManager.encryptLocal(it) }
                                mergedMime = local?.attachmentMimeType ?: incoming.attachmentMimeType
                                mergedSize = local?.attachmentSizeBytes ?: incoming.attachmentSizeBytes
                            }
                        }

                        secretDao.upsertSecret(
                            SecretEntity(
                                id = incoming.id,
                                title = encryptTitle(incoming.title.trim()),
                                category = incoming.category.name,
                                usernameCipher = cryptoManager.encryptLocal(incoming.username),
                                secretValueCipher = cryptoManager.encryptLocal(incoming.secretValue),
                                noteCipher = cryptoManager.encryptLocal(incoming.note),
                                isShared = true,
                                createdAt = incoming.createdAt,
                                updatedAt = incoming.updatedAt,
                                lastSyncedAt = now,
                                attachmentFileId = mergedFileId,
                                attachmentNameCipher = mergedNameCipher,
                                attachmentMimeType = mergedMime,
                                attachmentSizeBytes = mergedSize,
                                isDeleted = false,
                                deletedAt = null,
                                hlcTimestamp = remoteHlc,
                                contentDigest = remoteDigest
                            )
                        )
                        appliedUpdates++
                    }
                }

                secretDao.markSharedSecretsSynced(now)
                secretDao.pruneSyncedTombstonesBefore(now - TOMBSTONE_RETENTION_MILLIS)
            }
        } catch (t: Throwable) {
            // Roll back any newly written encrypted files if the Room transaction aborted
            newlyWrittenFiles.forEach { fileId ->
                runCatching { fileStore.deleteEncryptedFile(fileId) }
            }
            throw t
        }

        // Clean up superseded encrypted files only after transaction commits
        filesToDeleteAfterCommit.forEach { fileId ->
            runCatching { fileStore.deleteEncryptedFile(fileId) }
        }

        if (recordSyncMetadata) {
            preferences.recordPairAndSync(
                partnerDeviceId = partnerDeviceId,
                partnerName = partnerName,
                partnerInitials = partnerInitials,
                partnerDeviceName = partnerDeviceName,
                transport = transport,
                sharedSyncKeyBase64 = sharedSyncKeyBase64,
                trustedNetwork = trustedNetwork,
                syncTimestamp = now
            )
        }

        val (resultingRootHash, _) = getSharedSyncManifest()
        return SyncMergeSummary(
            appliedUpdates = appliedUpdates,
            appliedDeletions = appliedDeletions,
            conflictCopiesCreated = conflictCopiesCreated,
            skippedUnchanged = skippedUnchanged,
            resultingRootHash = resultingRootHash
        )
    }

    private suspend fun saveConflictCopy(
        losingTitle: String,
        category: SecretCategory,
        username: String,
        secretValue: String,
        note: String,
        label: String,
        now: Long
    ) {
        val copyTitle = "${losingTitle.trim().ifBlank { "Secret" }} ($label)"
        val copyNote = buildString {
            if (note.isNotBlank()) {
                append(note.trim())
                append("\n\n")
            }
            append("Saved automatically when both phones edited this item offline.")
        }
        val digest = SyncDigestUtil.computeSecretContentDigest(
            title = copyTitle,
            category = category.name,
            username = username,
            secretValue = secretValue,
            note = copyNote,
            isDeleted = false,
            attachmentName = null,
            attachmentMimeType = null,
            attachmentSizeBytes = 0L
        )
        secretDao.upsertSecret(
            SecretEntity(
                id = UUID.randomUUID().toString(),
                title = encryptTitle(copyTitle),
                category = category.name,
                usernameCipher = cryptoManager.encryptLocal(username),
                secretValueCipher = cryptoManager.encryptLocal(secretValue),
                noteCipher = cryptoManager.encryptLocal(copyNote),
                isShared = false, // Kept personal so it doesn't bounce back and multiply
                createdAt = now,
                updatedAt = now,
                lastSyncedAt = null,
                isDeleted = false,
                deletedAt = null,
                hlcTimestamp = hlc.tick(now).encode(),
                contentDigest = digest
            )
        )
    }

    suspend fun markSyncedNow(
        partnerDeviceId: String? = null,
        partnerName: String? = null,
        partnerInitials: String? = null,
        partnerDeviceName: String? = null,
        transport: SyncTransport? = null
    ) {
        val now = System.currentTimeMillis()
        secretDao.markSharedSecretsSynced(now)
        preferences.recordPairAndSync(
            partnerDeviceId = partnerDeviceId,
            partnerName = partnerName,
            partnerInitials = partnerInitials,
            partnerDeviceName = partnerDeviceName,
            transport = transport,
            syncTimestamp = now
        )
    }

    suspend fun seedStarterVault() {
        ensureInitialized()
        val now = System.currentTimeMillis()
        val existingCount = secretDao.countSecrets()
        if (existingCount == 0) {
            val starterItems = listOf(
                Triple(
                    "Home Wi-Fi",
                    SecretCategory.HOME_WIFI,
                    Triple("OurHome", "pine-cabin-sunrise-24", "Main home network")
                ),
                Triple(
                    "Guest Wi-Fi",
                    SecretCategory.HOME_WIFI,
                    Triple("OurHome_Guest", "welcome-friends-88", "Guest network for visitors")
                ),
                Triple(
                    "Flight & Lounge Access",
                    SecretCategory.TRAVEL,
                    Triple("PNR: K8R4M2", "Lounge PIN 4920", "Booking reference and lounge PIN")
                ),
                Triple(
                    "Backup Recovery Codes",
                    SecretCategory.RECOVERY_CODES,
                    Triple("family@ourhome.org", "7K9P-M3VQ-8X2L-4RNT", "Store offline only — do not email")
                ),
                Triple(
                    "Front Door Smart Lock",
                    SecretCategory.HOME,
                    Triple("Main Entrance", "248910#", "Updated front entrance code")
                ),
                Triple(
                    "Garage Keypad",
                    SecretCategory.HOME,
                    Triple("Side Gate", "6042*", "Press * after entering code")
                ),
                Triple(
                    "Netflix",
                    SecretCategory.HOME,
                    Triple("sarah@example.com", "cozy-movie-night-99", "Living room TV login")
                )
            )

            val entities = starterItems.mapIndexed { idx, (title, category, details) ->
                val (username, secret, note) = details
                val ts = now - (idx * 60_000L)
                val digest = SyncDigestUtil.computeSecretContentDigest(
                    title = title,
                    category = category.name,
                    username = username,
                    secretValue = secret,
                    note = note,
                    isDeleted = false,
                    attachmentName = null,
                    attachmentMimeType = null,
                    attachmentSizeBytes = 0L
                )
                SecretEntity(
                    id = UUID.randomUUID().toString(),
                    title = encryptTitle(title),
                    category = category.name,
                    usernameCipher = cryptoManager.encryptLocal(username),
                    secretValueCipher = cryptoManager.encryptLocal(secret),
                    noteCipher = cryptoManager.encryptLocal(note),
                    isShared = true,
                    createdAt = ts,
                    updatedAt = ts,
                    lastSyncedAt = now,
                    isDeleted = false,
                    deletedAt = null,
                    hlcTimestamp = HlcTimestamp.fallback(ts, cachedNodeId).encode(),
                    contentDigest = digest
                )
            }
            secretDao.upsertAll(entities)
        }
        preferences.completeOnboarding(
            isPaired = true,
            partnerName = "Sarah",
            partnerInitials = "SM",
            partnerDeviceName = "Sarah's Phone",
            trustedNetwork = "OurHome",
            syncTimestamp = now
        )
    }

    suspend fun completeEmptyOnboarding(isPaired: Boolean = false) {
        preferences.completeOnboarding(
            isPaired = isPaired,
            partnerName = "Sarah",
            partnerInitials = "SM",
            partnerDeviceName = if (isPaired) "Partner's Phone" else "",
            trustedNetwork = "OurHome",
            syncTimestamp = if (isPaired) System.currentTimeMillis() else null
        )
    }

    suspend fun updateProfileNames(
        ownerName: String,
        ownerInitials: String,
        partnerName: String,
        partnerInitials: String,
        trustedHomeNetwork: String
    ) = preferences.updateNames(ownerName, ownerInitials, partnerName, partnerInitials, trustedHomeNetwork)

    suspend fun updateDefaultSyncTransport(transport: SyncTransport) =
        preferences.updateDefaultSyncTransport(transport)

    suspend fun setAutoSyncOnWifi(enabled: Boolean) =
        preferences.setAutoSyncOnWifi(enabled)

    suspend fun computeSharedRootHash(): String = getSharedSyncManifest().first

    suspend fun revokePairedDevice(deviceId: String): PairedDevice? =
        preferences.revokePairedDevice(deviceId)

    suspend fun rotateSyncKeyForRefresh() =
        preferences.rotateSyncKeyForRefresh()

    suspend fun revokePartnerAccess() = preferences.revokePartnerAccess()

    suspend fun restoreSyncKey(syncKeyBase64: String) = preferences.restoreSyncKey(syncKeyBase64)

    suspend fun saveVaultPin(pin: String, enableBiometric: Boolean? = null) =
        preferences.saveVaultPin(pin, enableBiometric)

    suspend fun verifyVaultPin(candidatePin: String): Boolean =
        preferences.verifyVaultPin(candidatePin)

    suspend fun setBiometricEnabled(enabled: Boolean) =
        preferences.setBiometricEnabled(enabled)

    suspend fun resetPinLockoutState() =
        preferences.resetPinLockoutState()

    private fun encryptTitle(plainTitle: String): String {
        if (plainTitle.isEmpty()) return ""
        return "$TITLE_ENC_PREFIX${cryptoManager.encryptLocal(plainTitle)}"
    }

    private fun decryptTitle(storedTitle: String): String {
        if (storedTitle.isEmpty()) return ""
        return if (storedTitle.startsWith(TITLE_ENC_PREFIX)) {
            cryptoManager.decryptLocal(storedTitle.removePrefix(TITLE_ENC_PREFIX))
        } else {
            storedTitle
        }
    }

    private fun SecretEntity.toDomain(): SecretItem = SecretItem(
        id = id,
        title = decryptTitle(title),
        category = SecretCategory.fromName(category),
        username = cryptoManager.decryptLocal(usernameCipher),
        secretValue = cryptoManager.decryptLocal(secretValueCipher),
        note = cryptoManager.decryptLocal(noteCipher),
        isShared = isShared,
        createdAt = createdAt,
        updatedAt = updatedAt,
        lastSyncedAt = lastSyncedAt,
        attachmentFileId = attachmentFileId,
        attachmentName = attachmentNameCipher?.let { cryptoManager.decryptLocal(it) }?.ifBlank { null },
        attachmentMimeType = attachmentMimeType,
        attachmentSizeBytes = attachmentSizeBytes,
        isDeleted = isDeleted,
        deletedAt = deletedAt,
        hlcTimestamp = hlcTimestamp,
        contentDigest = contentDigest
    )

    private fun SecretEntity.toDomainWithNormalizedMetadata(): SecretItem {
        val domain = toDomain()
        val normalizedHlc = domain.hlcTimestamp.ifBlank {
            HlcTimestamp.fallback(domain.updatedAt, cachedNodeId).encode()
        }
        val normalizedDigest = domain.contentDigest.ifBlank {
            SyncDigestUtil.computeSecretContentDigest(
                title = if (domain.isDeleted) "" else domain.title,
                category = domain.category.name,
                username = if (domain.isDeleted) "" else domain.username,
                secretValue = if (domain.isDeleted) "" else domain.secretValue,
                note = if (domain.isDeleted) "" else domain.note,
                isDeleted = domain.isDeleted,
                attachmentName = if (domain.isDeleted) null else domain.attachmentName,
                attachmentMimeType = if (domain.isDeleted) null else domain.attachmentMimeType,
                attachmentSizeBytes = if (domain.isDeleted) 0L else domain.attachmentSizeBytes
            )
        }
        return domain.copy(
            hlcTimestamp = normalizedHlc,
            contentDigest = normalizedDigest
        )
    }

    companion object {
        private const val TITLE_ENC_PREFIX = "enc1:"
        private const val TOMBSTONE_RETENTION_MILLIS = 90L * 24L * 60L * 60L * 1000L
    }
}
