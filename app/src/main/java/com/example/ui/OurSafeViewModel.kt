package com.example.ui

import android.app.Application
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.IncomingSyncedFile
import com.example.data.VaultRepository
import com.example.data.local.OurSafeDatabase
import com.example.data.local.VaultPreferencesRepository
import com.example.data.model.PairedDevice
import com.example.data.model.SecretCategory
import com.example.data.model.SecretItem
import com.example.data.model.SyncTransport
import com.example.data.model.VaultProfile
import com.example.security.EncryptedFileStore
import com.example.security.StoredFileMeta
import com.example.security.VaultCryptoManager
import com.example.sync.AutoSyncCoordinator
import com.example.sync.AutoSyncRuntimeContext
import com.example.sync.AutoSyncStatus
import com.example.sync.BluetoothPeerInfo
import com.example.sync.BluetoothSyncManager
import com.example.sync.BluetoothSyncState
import com.example.sync.DiscoveredLanPeer
import com.example.sync.HomeNetworkState
import com.example.sync.HomeNetworkSyncManager
import com.example.sync.ParsedOurSafeCode
import com.example.sync.SyncManifestItem
import com.example.sync.SyncMergeSummary
import com.example.sync.SyncPayloadCodec
import com.example.sync.SyncV2VaultBridge
import com.example.sync.WifiHostIdentity
import com.example.sync.WifiSyncResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class ScopeFilter(val label: String) {
    ALL("All"),
    SHARED("Shared"),
    PERSONAL("Personal")
}

data class VaultUiState(
    val isInitialized: Boolean = false,
    val profile: VaultProfile = VaultProfile(),
    val secrets: List<SecretItem> = emptyList(),
    val searchQuery: String = "",
    val selectedCategoryFilter: SecretCategory? = null,
    val selectedScopeFilter: ScopeFilter = ScopeFilter.ALL,
    val homeNetworkState: HomeNetworkState = HomeNetworkState(),
    val bluetoothState: BluetoothSyncState = BluetoothSyncState(),
    val autoSyncStatus: AutoSyncStatus = AutoSyncStatus(),
    val syncFeedbackMessage: String? = null
) {
    val categoryCounts: Map<SecretCategory, Int>
        get() = SecretCategory.entries.associateWith { cat ->
            secrets.count { it.category == cat }
        }

    val filteredSecrets: List<SecretItem>
        get() = secrets.filter { item ->
            val matchesScope = when (selectedScopeFilter) {
                ScopeFilter.ALL -> true
                ScopeFilter.SHARED -> item.isShared
                ScopeFilter.PERSONAL -> !item.isShared
            }
            val matchesCategory = selectedCategoryFilter == null || item.category == selectedCategoryFilter
            val q = searchQuery.trim()
            val matchesQuery = q.isEmpty() ||
                item.title.contains(q, ignoreCase = true) ||
                item.username.contains(q, ignoreCase = true) ||
                item.note.contains(q, ignoreCase = true) ||
                item.attachmentName.orEmpty().contains(q, ignoreCase = true) ||
                item.category.displayName.contains(q, ignoreCase = true)
            matchesScope && matchesCategory && matchesQuery
        }
}

class OurSafeViewModel(application: Application) : AndroidViewModel(application) {

    val cryptoManager = VaultCryptoManager()
    val fileStore = EncryptedFileStore(application, cryptoManager)
    val syncCodec = SyncPayloadCodec(cryptoManager)
    val homeNetworkSyncManager = HomeNetworkSyncManager(application, cryptoManager)
    val bluetoothSyncManager = BluetoothSyncManager(application)

    private val database = OurSafeDatabase.getInstance(application)
    private val preferencesRepository = VaultPreferencesRepository(application, cryptoManager)
    private val repository = VaultRepository(
        database = database,
        secretDao = database.secretDao(),
        cryptoManager = cryptoManager,
        preferences = preferencesRepository,
        fileStore = fileStore
    )

    private val syncV2Bridge = object : SyncV2VaultBridge {
        override suspend fun getProfile(): VaultProfile = repository.ensureInitialized()

        override fun getLocalDeviceName(): String = deviceDisplayName

        override suspend fun getManifest(): Pair<String, List<SyncManifestItem>> =
            repository.getSharedSyncManifest()

        override suspend fun getDeltaItemsWithFiles(ids: Set<String>?): Pair<List<SecretItem>, Map<String, ByteArray>> {
            val items = repository.getSharedSecretsForIds(ids)
            val fileMap = buildMap<String, ByteArray> {
                items.forEach { item ->
                    val fid = item.attachmentFileId
                    if (!item.isDeleted && !fid.isNullOrBlank() && item.attachmentSizeBytes in 1..EncryptedFileStore.MAX_SYNC_FILE_BYTES) {
                        fileStore.readDecryptedBytes(fid)?.let { bytes -> put(item.id, bytes) }
                    }
                }
            }
            return items to fileMap
        }

        override suspend fun applyIncomingDelta(
            items: List<SecretItem>,
            files: Map<String, IncomingSyncedFile>,
            senderDeviceId: String,
            senderName: String,
            senderInitials: String,
            senderDeviceName: String
        ): SyncMergeSummary = repository.mergeSyncedSecrets(
            incomingSecrets = items,
            incomingFiles = files,
            partnerDeviceId = senderDeviceId,
            partnerName = senderName,
            partnerInitials = senderInitials,
            partnerDeviceName = senderDeviceName,
            transport = SyncTransport.HOME_WIFI
        )

        override suspend fun markSyncConfirmed(
            partnerDeviceId: String,
            partnerName: String,
            partnerInitials: String,
            partnerDeviceName: String
        ) {
            repository.markSyncedNow(
                partnerDeviceId = partnerDeviceId,
                partnerName = partnerName,
                partnerInitials = partnerInitials,
                partnerDeviceName = partnerDeviceName,
                transport = SyncTransport.HOME_WIFI
            )
        }
    }

    private val _isInitialized = MutableStateFlow(false)
    private val _isVaultUnlocked = MutableStateFlow(false)
    val isVaultUnlocked: StateFlow<Boolean> = _isVaultUnlocked.asStateFlow()
    private var suppressAutoLockUntilElapsedMs: Long = 0L

    private val _searchQuery = MutableStateFlow("")
    private val _selectedCategoryFilter = MutableStateFlow<SecretCategory?>(null)
    private val _selectedScopeFilter = MutableStateFlow(ScopeFilter.ALL)
    private val _syncFeedbackMessage = MutableStateFlow<String?>(null)
    private val _pendingIncomingDraft = MutableStateFlow<IncomingSecretDraft?>(null)
    val pendingIncomingDraft: StateFlow<IncomingSecretDraft?> = _pendingIncomingDraft.asStateFlow()

    private val filterState = combine(
        _searchQuery,
        _selectedCategoryFilter,
        _selectedScopeFilter,
        _syncFeedbackMessage
    ) { query, cat, scope, feedback ->
        FilterBundle(query, cat, scope, feedback)
    }

    private val autoSyncCoordinator = AutoSyncCoordinator(
        scope = viewModelScope,
        readContext = {
            val profile = uiState.value.profile
            val lan = homeNetworkSyncManager.state.value
            val localEp = if (!lan.localIpAddress.isNullOrBlank() && lan.hostingPort > 0) {
                "${lan.localIpAddress}:${lan.hostingPort}"
            } else {
                null
            }
            AutoSyncRuntimeContext(
                isUnlocked = _isVaultUnlocked.value,
                isPaired = profile.isPaired,
                isEnabled = profile.autoSyncOnWifi,
                isOnWifi = lan.isOnWifi,
                isPairingInProgress = lan.isPairingInProgress || lan.pairingSession != null,
                localEndpoint = localEp,
                discoveredPeers = lan.discoveredPeers
            )
        },
        computeLocalRootHash = { repository.computeSharedRootHash() },
        executeSyncWithPeer = { peer ->
            homeNetworkSyncManager.syncWithPeerV2(
                peer = peer,
                forceFullSync = false,
                bridge = syncV2Bridge,
                silentOnError = true
            )
        },
        onAutoSyncChangesApplied = { result ->
            _syncFeedbackMessage.value = formatAutoSyncResultMessage(result)
        }
    )

    private val syncBundleFlow = combine(
        homeNetworkSyncManager.state,
        bluetoothSyncManager.state,
        autoSyncCoordinator.status
    ) { lan, bt, autoStatus ->
        SyncBundle(lan, bt, autoStatus)
    }

    val uiState: StateFlow<VaultUiState> = combine(
        _isInitialized,
        repository.profile,
        repository.secrets,
        filterState,
        syncBundleFlow
    ) { initialized, profile, secrets, filters, syncStates ->
        VaultUiState(
            isInitialized = initialized,
            profile = profile,
            secrets = secrets,
            searchQuery = filters.query,
            selectedCategoryFilter = filters.category,
            selectedScopeFilter = filters.scope,
            homeNetworkState = syncStates.lan,
            bluetoothState = syncStates.bt,
            autoSyncStatus = syncStates.autoStatus,
            syncFeedbackMessage = filters.feedback
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = VaultUiState()
    )

    val deviceDisplayName: String
        get() = Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android Phone"

    init {
        viewModelScope.launch {
            repository.ensureInitialized()
            homeNetworkSyncManager.refreshNetworkStatus()
            bluetoothSyncManager.refreshStatus()
            _isInitialized.value = true
        }

        // Reactively drive the pro-grade auto-sync engine whenever unlock state, pairing,
        // user toggle, Wi-Fi state, or discovered LAN peers change.
        viewModelScope.launch {
            combine(
                _isVaultUnlocked,
                repository.profile,
                homeNetworkSyncManager.state
            ) { unlocked, profile, lan ->
                Triple(unlocked, profile.isPaired && profile.autoSyncOnWifi, lan.discoveredPeers to lan.isOnWifi)
            }.collect {
                autoSyncCoordinator.onStateUpdated()
            }
        }
    }

    fun observeSecret(id: String): Flow<SecretItem?> = repository.observeSecret(id)

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun setCategoryFilter(category: SecretCategory?) {
        _selectedCategoryFilter.value = category
    }

    fun setScopeFilter(scope: ScopeFilter) {
        _selectedScopeFilter.value = scope
    }

    fun clearSyncFeedback() {
        _syncFeedbackMessage.value = null
    }

    fun showFeedbackMessage(message: String) {
        _syncFeedbackMessage.value = message
    }

    /**
     * Temporarily suppresses the next background auto-lock transition (for up to 15 seconds)
     * when intentionally opening a system file picker, permission dialog, or external viewer.
     */
    fun suppressNextAutoLock() {
        suppressAutoLockUntilElapsedMs = SystemClock.elapsedRealtime() + 15_000L
    }

    fun onAppBackgrounded() {
        val now = SystemClock.elapsedRealtime()
        if (now < suppressAutoLockUntilElapsedMs) {
            suppressAutoLockUntilElapsedMs = 0L
            return
        }
        suppressAutoLockUntilElapsedMs = 0L
        if (uiState.value.profile.hasPinLock) {
            _isVaultUnlocked.value = false
            autoSyncCoordinator.stop()
            homeNetworkSyncManager.stopObservingWifiConnectivity()
            homeNetworkSyncManager.stop()
            bluetoothSyncManager.stop()
            fileStore.clearTemporaryPreviews()
        }
    }

    fun lockVaultNow() {
        if (uiState.value.profile.hasPinLock) {
            _isVaultUnlocked.value = false
            autoSyncCoordinator.stop()
            homeNetworkSyncManager.stopObservingWifiConnectivity()
            homeNetworkSyncManager.stop()
            bluetoothSyncManager.stop()
            fileStore.clearTemporaryPreviews()
        }
    }

    suspend fun verifyPinAndUnlock(candidatePin: String): Boolean {
        val ok = repository.verifyVaultPin(candidatePin)
        if (ok) {
            _isVaultUnlocked.value = true
        }
        return ok
    }

    suspend fun verifyCurrentPin(candidatePin: String): Boolean =
        repository.verifyVaultPin(candidatePin)

    fun saveNewVaultPin(
        pin: String,
        enableBiometric: Boolean?,
        isChanging: Boolean,
        onComplete: () -> Unit = {}
    ) {
        viewModelScope.launch {
            repository.saveVaultPin(pin = pin, enableBiometric = enableBiometric)
            _isVaultUnlocked.value = true
            _syncFeedbackMessage.value = if (isChanging) {
                "Vault PIN updated"
            } else if (enableBiometric == true) {
                "Vault protected with PIN and fingerprint"
            } else {
                "Vault protected with 6-digit PIN"
            }
            onComplete()
        }
    }

    fun unlockViaBiometric() {
        viewModelScope.launch {
            repository.resetPinLockoutState()
            _isVaultUnlocked.value = true
        }
    }

    fun setBiometricUnlockEnabled(enabled: Boolean) {
        viewModelScope.launch {
            repository.setBiometricEnabled(enabled)
            _syncFeedbackMessage.value = if (enabled) {
                "Fingerprint unlock enabled"
            } else {
                "Fingerprint unlock turned off (PIN only)"
            }
        }
    }

    fun submitIncomingSecretDraft(draft: IncomingSecretDraft) {
        viewModelScope.launch {
            val profile = repository.ensureInitialized()
            if (!profile.hasCompletedOnboarding) {
                repository.completeEmptyOnboarding(isPaired = false)
            }
            val uri = draft.attachmentUri
            if (uri != null) {
                val staged = fileStore.importFromUri(uri)
                staged.onSuccess { meta ->
                    val defaultTitle = draft.title.ifBlank {
                        meta.displayName.substringBeforeLast('.').ifBlank { meta.displayName }
                    }
                    _pendingIncomingDraft.value = draft.copy(
                        title = defaultTitle,
                        attachmentUri = null,
                        stagedAttachment = meta
                    )
                }.onFailure { err ->
                    _syncFeedbackMessage.value = err.message ?: "Could not import shared file"
                }
            } else {
                _pendingIncomingDraft.value = draft
            }
        }
    }

    fun clearIncomingSecretDraft(discardStagedFile: Boolean = false) {
        val current = _pendingIncomingDraft.value
        _pendingIncomingDraft.value = null
        if (discardStagedFile && current?.stagedAttachment != null) {
            viewModelScope.launch {
                fileStore.deleteEncryptedFile(current.stagedAttachment.fileId)
            }
        }
    }

    fun stageAttachmentFromUri(uri: Uri, onResult: (Result<StoredFileMeta>) -> Unit) {
        viewModelScope.launch {
            val result = fileStore.importFromUri(uri)
            onResult(result)
        }
    }

    fun discardStagedFile(fileId: String) {
        viewModelScope.launch {
            fileStore.deleteEncryptedFile(fileId)
        }
    }

    suspend fun readDecryptedAttachmentBytes(fileId: String): ByteArray? =
        fileStore.readDecryptedBytes(fileId)

    fun exportAttachmentToUri(fileId: String, destinationUri: Uri, onComplete: (Result<Unit>) -> Unit) {
        viewModelScope.launch {
            val result = fileStore.exportToUri(fileId, destinationUri)
            onComplete(result)
        }
    }

    fun prepareOpenAttachmentUri(fileId: String, displayName: String, onReady: (Result<Uri>) -> Unit) {
        viewModelScope.launch {
            val result = fileStore.createTemporaryOpenUri(fileId, displayName)
            onReady(result)
        }
    }

    fun loadStarterVault(onComplete: () -> Unit) {
        viewModelScope.launch {
            repository.seedStarterVault()
            onComplete()
        }
    }

    fun startEmptyVault(onComplete: () -> Unit) {
        viewModelScope.launch {
            repository.completeEmptyOnboarding(isPaired = false)
            onComplete()
        }
    }

    fun saveSecret(
        existingId: String?,
        title: String,
        category: SecretCategory,
        username: String,
        secretValue: String,
        note: String,
        isShared: Boolean,
        attachment: StoredFileMeta? = null,
        clearExistingAttachment: Boolean = false,
        onSaved: (String) -> Unit
    ) {
        viewModelScope.launch {
            val wasShared = existingId != null && uiState.value.secrets.any { it.id == existingId && it.isShared }
            val id = repository.saveSecret(
                existingId = existingId,
                title = title,
                category = category,
                username = username,
                secretValue = secretValue,
                note = note,
                isShared = isShared,
                attachment = attachment,
                clearExistingAttachment = clearExistingAttachment
            )
            if (isShared || wasShared) {
                autoSyncCoordinator.onLocalVaultChanged()
            }
            onSaved(id)
        }
    }

    fun deleteSecret(id: String, onDeleted: () -> Unit) {
        viewModelScope.launch {
            val wasShared = uiState.value.secrets.any { it.id == id && it.isShared }
            repository.deleteSecret(id)
            if (wasShared) {
                autoSyncCoordinator.onLocalVaultChanged()
            }
            onDeleted()
        }
    }

    fun updateProfileNames(
        ownerName: String,
        ownerInitials: String,
        partnerName: String,
        partnerInitials: String,
        trustedHomeNetwork: String
    ) {
        viewModelScope.launch {
            repository.updateProfileNames(
                ownerName = ownerName,
                ownerInitials = ownerInitials,
                partnerName = partnerName,
                partnerInitials = partnerInitials,
                trustedHomeNetwork = trustedHomeNetwork
            )
            _syncFeedbackMessage.value = "Vault profile updated"
        }
    }

    fun setDefaultSyncTransport(transport: SyncTransport) {
        viewModelScope.launch {
            repository.updateDefaultSyncTransport(transport)
        }
    }

    fun setAutoSyncOnWifi(enabled: Boolean) {
        viewModelScope.launch {
            repository.setAutoSyncOnWifi(enabled)
            if (enabled) {
                ensurePassiveWifiListener()
                autoSyncCoordinator.resetHealthAndConvergence()
                _syncFeedbackMessage.value = "Auto-sync on home Wi-Fi enabled"
            } else {
                autoSyncCoordinator.stop()
                _syncFeedbackMessage.value = "Auto-sync paused — use Force sync whenever you like"
            }
        }
    }

    fun startHomeWifiDiscovery(allowPairingHost: Boolean = !uiState.value.profile.isPaired) {
        val profile = uiState.value.profile
        homeNetworkSyncManager.startSession(
            scope = viewModelScope,
            hostIdentity = WifiHostIdentity(
                deviceId = profile.localDeviceId,
                ownerName = profile.ownerName,
                ownerInitials = profile.ownerInitials,
                deviceName = deviceDisplayName
            ),
            allowPairingHost = allowPairingHost,
            syncBridge = syncV2Bridge,
            onHostSyncCompleted = { result ->
                autoSyncCoordinator.recordHostSyncCompleted(result)
                val hasChanges = result.mergeSummary.totalChanges > 0 ||
                    result.mergeSummary.conflictCopiesCreated > 0 ||
                    result.peerAppliedCount > 0
                if (hasChanges) {
                    _syncFeedbackMessage.value = formatSyncResultMessage(result, wasForced = false)
                }
            },
            pairingInviteProvider = {
                val current = repository.ensureInitialized()
                syncCodec.encodePairingInvite(current, deviceDisplayName)
            },
            onHostPairedWithJoiner = { partnerDeviceId, partnerName, partnerInitials, partnerDeviceName ->
                repository.mergeSyncedSecrets(
                    incomingSecrets = emptyList(),
                    partnerDeviceId = partnerDeviceId,
                    partnerName = partnerName,
                    partnerInitials = partnerInitials,
                    partnerDeviceName = partnerDeviceName,
                    transport = SyncTransport.HOME_WIFI
                )
                autoSyncCoordinator.resetHealthAndConvergence()
                _syncFeedbackMessage.value = "Paired securely on home Wi-Fi with $partnerName"
            },
            outgoingSyncEnvelopeProvider = { buildPairedSyncEnvelopeOrNull() },
            onIncomingSyncEnvelope = { raw -> processIncomingEnvelope(raw, transport = SyncTransport.HOME_WIFI) }
        )
    }

    /**
     * Keeps a passive Home Wi-Fi listener and Wi-Fi connectivity observer active while the
     * vault is unlocked and paired, enabling both incoming syncs and pro-grade auto-sync.
     */
    fun ensurePassiveWifiListener() {
        val state = uiState.value
        if (!isVaultUnlocked.value || !state.profile.isPaired) return
        homeNetworkSyncManager.startObservingWifiConnectivity(
            onWifiAvailable = {
                viewModelScope.launch {
                    if (isVaultUnlocked.value && uiState.value.profile.isPaired) {
                        if (!homeNetworkSyncManager.state.value.isHosting) {
                            startHomeWifiDiscovery(allowPairingHost = false)
                        }
                        autoSyncCoordinator.onWifiReconnected()
                    }
                }
            },
            onWifiLost = {
                viewModelScope.launch {
                    autoSyncCoordinator.onStateUpdated()
                }
            }
        )
        if (state.homeNetworkState.isHosting) {
            autoSyncCoordinator.onStateUpdated()
            return
        }
        homeNetworkSyncManager.refreshNetworkStatus()
        if (homeNetworkSyncManager.state.value.isOnWifi) {
            startHomeWifiDiscovery(allowPairingHost = false)
        }
        autoSyncCoordinator.onStateUpdated()
    }

    fun restorePassiveWifiIfPaired() {
        val state = uiState.value
        if (isVaultUnlocked.value && state.profile.isPaired && state.homeNetworkState.isOnWifi) {
            startHomeWifiDiscovery(allowPairingHost = false)
            autoSyncCoordinator.onStateUpdated()
        } else {
            homeNetworkSyncManager.stop()
            autoSyncCoordinator.onStateUpdated()
        }
    }

    fun regenerateWifiPairingCode() {
        homeNetworkSyncManager.regeneratePairingCode()
    }

    fun buildWifiPairingQrPayload(): String? {
        val lan = uiState.value.homeNetworkState
        val host = lan.localIpAddress ?: return null
        val port = lan.hostingPort.takeIf { it in 1024..65535 } ?: return null
        val pin = lan.pairingSession?.pairingPin ?: return null
        return syncCodec.encodeWifiPairingQr(
            hostAddress = host,
            port = port,
            pairingPin = pin,
            profile = uiState.value.profile,
            deviceName = deviceDisplayName
        )
    }

    fun pairWithHomeWifiUsingPin(
        hostAddress: String,
        port: Int,
        pairingPin: String,
        onResult: (Result<Unit>) -> Unit
    ) {
        viewModelScope.launch {
            val profile = repository.ensureInitialized()
            val pairResult = homeNetworkSyncManager.pairWithHostUsingPin(
                hostAddress = hostAddress,
                port = port,
                pairingPin = pairingPin,
                localDeviceId = profile.localDeviceId,
                localOwnerName = profile.ownerName,
                localOwnerInitials = profile.ownerInitials,
                localDeviceName = deviceDisplayName
            )
            pairResult.onSuccess { decryptedInvite ->
                var pairedOk = false
                processIncomingEnvelope(decryptedInvite, transport = SyncTransport.HOME_WIFI) {
                    pairedOk = true
                }
                if (pairedOk) {
                    onResult(Result.success(Unit))
                } else {
                    onResult(Result.failure(IllegalStateException("Could not complete pairing invite.")))
                }
            }.onFailure { err ->
                onResult(Result.failure(err))
            }
        }
    }

    fun stopHomeWifiDiscovery() {
        homeNetworkSyncManager.stop()
    }

    fun refreshNearbyDevicesStatus() {
        homeNetworkSyncManager.refreshNetworkStatus()
        bluetoothSyncManager.refreshStatus()
        if (homeNetworkSyncManager.state.value.isOnWifi) {
            startHomeWifiDiscovery(allowPairingHost = false)
            _syncFeedbackMessage.value = "Refreshed nearby Wi-Fi device status"
        } else {
            _syncFeedbackMessage.value = "Connect to your home Wi-Fi to check nearby devices"
        }
    }

    /**
     * Forces a full two-phase verified reconciliation over Home Wi-Fi (including deletions,
     * attachments, HLC resolution, and Merkle root verification) with automatic retry.
     */
    fun forceSyncNow(onNeedsManualSheet: () -> Unit = {}) {
        viewModelScope.launch {
            val profile = repository.ensureInitialized()
            if (!profile.isPaired) {
                _syncFeedbackMessage.value = "Pair a partner phone first to sync"
                onNeedsManualSheet()
                return@launch
            }
            homeNetworkSyncManager.refreshNetworkStatus()
            if (!homeNetworkSyncManager.state.value.isOnWifi) {
                _syncFeedbackMessage.value = "Not on Wi-Fi — connect to home Wi-Fi or use Bluetooth / QR"
                onNeedsManualSheet()
                return@launch
            }
            if (!homeNetworkSyncManager.state.value.isHosting) {
                startHomeWifiDiscovery(allowPairingHost = false)
            }

            // Wait briefly for mDNS discovery if no peer is cached yet
            var peers = homeNetworkSyncManager.state.value.discoveredPeers
            var waitedMs = 0
            while (peers.isEmpty() && waitedMs < 1_800) {
                delay(300L)
                waitedMs += 300
                peers = homeNetworkSyncManager.state.value.discoveredPeers
            }

            if (peers.isEmpty()) {
                _syncFeedbackMessage.value = "Partner not found yet — open OurSafe on your partner's phone on the same Wi-Fi"
                onNeedsManualSheet()
                return@launch
            }

            val targetPeer = peers.first()
            val result = autoSyncCoordinator.runExclusiveManualSync(clearPeerHealth = true) {
                homeNetworkSyncManager.syncWithPeerV2(
                    peer = targetPeer,
                    forceFullSync = true,
                    bridge = syncV2Bridge
                )
            }
            result.onSuccess { syncResult ->
                autoSyncCoordinator.recordManualSyncCompleted(targetPeer, syncResult)
                _syncFeedbackMessage.value = formatSyncResultMessage(syncResult, wasForced = true)
            }.onFailure { err ->
                _syncFeedbackMessage.value = err.message ?: "Force sync could not reach ${targetPeer.displayName}"
            }
        }
    }

    fun syncPairedDeviceNow(device: PairedDevice, onOpenSyncSheet: () -> Unit) {
        val matchingPeer = uiState.value.homeNetworkState.discoveredPeers.firstOrNull { peer ->
            peer.displayName.equals(device.ownerName, ignoreCase = true) ||
                peer.displayName.equals(device.deviceName, ignoreCase = true) ||
                device.deviceName.contains(peer.displayName, ignoreCase = true)
        }
        if (matchingPeer != null) {
            syncWithHomeWifiPeer(matchingPeer, forceFullSync = false)
        } else {
            onOpenSyncSheet()
        }
    }

    fun renewPairedDeviceKey(device: PairedDevice, onOpenPairingSheet: () -> Unit) {
        viewModelScope.launch {
            autoSyncCoordinator.stop()
            homeNetworkSyncManager.stop()
            bluetoothSyncManager.stop()
            repository.rotateSyncKeyForRefresh()
            autoSyncCoordinator.resetHealthAndConvergence()
            _syncFeedbackMessage.value = "New encryption key ready — finish pairing with ${device.deviceName}"
            onOpenPairingSheet()
        }
    }

    fun revokePairedDevice(deviceId: String) {
        viewModelScope.launch {
            autoSyncCoordinator.stop()
            homeNetworkSyncManager.stopObservingWifiConnectivity()
            homeNetworkSyncManager.stop()
            bluetoothSyncManager.stop()
            val removed = repository.revokePairedDevice(deviceId)
            autoSyncCoordinator.resetHealthAndConvergence()
            val label = removed?.deviceName ?: "Paired device"
            val remainingCount = uiState.value.profile.pairedDevices.count { it.deviceId != deviceId }
            _syncFeedbackMessage.value = if (remainingCount > 0) {
                "Revoked $label and rotated your encryption key — refresh remaining devices to sync"
            } else {
                "Revoked $label and rotated your encryption key"
            }
        }
    }

    fun syncWithHomeWifiPeer(peer: DiscoveredLanPeer, forceFullSync: Boolean = false) {
        viewModelScope.launch {
            val result = autoSyncCoordinator.runExclusiveManualSync(clearPeerHealth = true) {
                homeNetworkSyncManager.syncWithPeerV2(
                    peer = peer,
                    forceFullSync = forceFullSync,
                    bridge = syncV2Bridge
                )
            }
            result.onSuccess { syncResult ->
                autoSyncCoordinator.recordManualSyncCompleted(peer, syncResult)
                _syncFeedbackMessage.value = formatSyncResultMessage(syncResult, wasForced = forceFullSync)
            }.onFailure { err ->
                _syncFeedbackMessage.value = err.message ?: "Home Wi-Fi sync failed"
            }
        }
    }

    private fun formatAutoSyncResultMessage(result: WifiSyncResult): String {
        val summary = result.mergeSummary
        val conflictNote = if (summary.conflictCopiesCreated > 0) {
            " · ${summary.conflictCopiesCreated} offline edit saved as copy"
        } else {
            ""
        }
        return when {
            summary.appliedDeletions > 0 && summary.appliedUpdates > 0 ->
                "Auto-synced with ${result.peerOwnerName} (${summary.appliedUpdates} updated, ${summary.appliedDeletions} removed)$conflictNote"
            summary.appliedDeletions > 0 ->
                "Auto-synced with ${result.peerOwnerName} (${summary.appliedDeletions} ${if (summary.appliedDeletions == 1) "item" else "items"} removed)$conflictNote"
            summary.appliedUpdates > 0 ->
                "Auto-synced with ${result.peerOwnerName} (${summary.appliedUpdates} ${if (summary.appliedUpdates == 1) "item" else "items"} updated)$conflictNote"
            else ->
                "Auto-synced ${result.peerAppliedCount} ${if (result.peerAppliedCount == 1) "change" else "changes"} to ${result.peerOwnerName}$conflictNote"
        }
    }

    private fun formatSyncResultMessage(result: WifiSyncResult, wasForced: Boolean): String {
        val summary = result.mergeSummary
        val verifiedTag = if (result.rootHashesConverged) "Verified" else "Synced"
        val conflictNote = if (summary.conflictCopiesCreated > 0) {
            " · ${summary.conflictCopiesCreated} offline edit saved as copy"
        } else {
            ""
        }
        return when {
            result.wasAlreadyUpToDate || (summary.totalChanges == 0 && result.peerAppliedCount == 0) ->
                "${if (wasForced) "Force sync verified" else "Already up to date"} with ${result.peerOwnerName}$conflictNote"
            summary.appliedDeletions > 0 && summary.appliedUpdates > 0 ->
                "$verifiedTag with ${result.peerOwnerName} (${summary.appliedUpdates} updated, ${summary.appliedDeletions} removed)$conflictNote"
            summary.appliedDeletions > 0 ->
                "$verifiedTag with ${result.peerOwnerName} (${summary.appliedDeletions} ${if (summary.appliedDeletions == 1) "item" else "items"} removed)$conflictNote"
            summary.appliedUpdates > 0 ->
                "$verifiedTag with ${result.peerOwnerName} (${summary.appliedUpdates} ${if (summary.appliedUpdates == 1) "item" else "items"} updated)$conflictNote"
            else ->
                "$verifiedTag with ${result.peerOwnerName} (pushed ${result.peerAppliedCount} ${if (result.peerAppliedCount == 1) "change" else "changes"})$conflictNote"
        }
    }

    fun refreshBluetoothStatus() {
        bluetoothSyncManager.refreshStatus()
    }

    fun startBluetoothListening() {
        bluetoothSyncManager.startListening(
            scope = viewModelScope,
            outgoingEnvelopeProvider = { buildOutgoingEnvelope() },
            onIncomingEnvelope = { raw -> processIncomingEnvelope(raw, transport = SyncTransport.BLUETOOTH) }
        )
    }

    fun stopBluetoothListening() {
        bluetoothSyncManager.stop()
    }

    fun syncWithBluetoothPeer(peer: BluetoothPeerInfo) {
        viewModelScope.launch {
            val outgoing = buildOutgoingEnvelope()
            var mergedIncoming = false
            val result = bluetoothSyncManager.syncWithPeer(
                peer = peer,
                outgoingEnvelope = outgoing,
                onIncomingEnvelope = { raw ->
                    mergedIncoming = true
                    processIncomingEnvelope(raw, transport = SyncTransport.BLUETOOTH)
                }
            )
            if (result.isSuccess) {
                if (!mergedIncoming) {
                    repository.markSyncedNow(transport = SyncTransport.BLUETOOTH)
                    _syncFeedbackMessage.value = "Synced over Bluetooth with ${peer.name}"
                }
            } else {
                _syncFeedbackMessage.value = result.exceptionOrNull()?.message ?: "Bluetooth sync failed"
            }
        }
    }

    fun buildPairingQrPayload(): String =
        syncCodec.encodePairingInvite(uiState.value.profile, deviceDisplayName)

    fun buildEncryptedSyncQrPayload(singleSecret: SecretItem? = null): String {
        val items = singleSecret?.let { listOf(it) } ?: uiState.value.secrets.filter { it.isShared }
        return syncCodec.encodeEncryptedSyncEnvelope(uiState.value.profile, deviceDisplayName, items)
    }

    fun processScannedOrPastedCode(raw: String, onPaired: (() -> Unit)? = null) {
        viewModelScope.launch {
            processIncomingEnvelope(raw, transport = SyncTransport.QR_CODE, onPaired = onPaired)
        }
    }

    fun getRecoveryCode(): String =
        cryptoManager.formatRecoveryCode(uiState.value.profile.vaultSyncKeyBase64)

    fun restoreFromRecoveryCode(formattedCode: String): Boolean {
        val parsed = cryptoManager.parseRecoveryCode(formattedCode) ?: return false
        viewModelScope.launch {
            repository.restoreSyncKey(parsed)
            autoSyncCoordinator.resetHealthAndConvergence()
            _syncFeedbackMessage.value = "Recovery key restored — ready to sync on home Wi-Fi"
        }
        return true
    }

    fun revokePartnerAccess() {
        viewModelScope.launch {
            autoSyncCoordinator.stop()
            homeNetworkSyncManager.stopObservingWifiConnectivity()
            homeNetworkSyncManager.stop()
            bluetoothSyncManager.stop()
            repository.revokePartnerAccess()
            autoSyncCoordinator.resetHealthAndConvergence()
            _syncFeedbackMessage.value = "All paired devices revoked and encryption key rotated"
        }
    }

    private suspend fun buildPairedSyncEnvelopeOrNull(): String? {
        val profile = repository.ensureInitialized()
        if (!profile.isPaired) return null
        val shared = repository.getSharedSecretsSnapshot()
        val fileMap = buildMap<String, ByteArray> {
            shared.forEach { item ->
                val fid = item.attachmentFileId
                if (!fid.isNullOrBlank() && item.attachmentSizeBytes in 1..EncryptedFileStore.MAX_SYNC_FILE_BYTES) {
                    fileStore.readDecryptedBytes(fid)?.let { bytes ->
                        put(item.id, bytes)
                    }
                }
            }
        }
        return syncCodec.encodeEncryptedSyncEnvelope(profile, deviceDisplayName, shared, fileMap)
    }

    private suspend fun buildOutgoingEnvelope(): String {
        val profile = repository.ensureInitialized()
        val shared = repository.getSharedSecretsSnapshot()
        return if (!profile.isPaired) {
            syncCodec.encodePairingInvite(profile, deviceDisplayName)
        } else {
            val fileMap = buildMap<String, ByteArray> {
                shared.forEach { item ->
                    val fid = item.attachmentFileId
                    if (!fid.isNullOrBlank() && item.attachmentSizeBytes in 1..EncryptedFileStore.MAX_SYNC_FILE_BYTES) {
                        fileStore.readDecryptedBytes(fid)?.let { bytes ->
                            put(item.id, bytes)
                        }
                    }
                }
            }
            syncCodec.encodeEncryptedSyncEnvelope(profile, deviceDisplayName, shared, fileMap)
        }
    }

    private suspend fun processIncomingEnvelope(
        raw: String,
        transport: SyncTransport = SyncTransport.HOME_WIFI,
        onPaired: (() -> Unit)? = null
    ) {
        val profile = repository.ensureInitialized()
        when (val parsed = syncCodec.decodeOurSafeCode(raw, profile.vaultSyncKeyBase64)) {
            is ParsedOurSafeCode.WifiPairingQr -> {
                val qr = parsed.payload
                val pairResult = homeNetworkSyncManager.pairWithHostUsingPin(
                    hostAddress = qr.hostAddress,
                    port = qr.port,
                    pairingPin = qr.pairingPin,
                    localDeviceId = profile.localDeviceId,
                    localOwnerName = profile.ownerName,
                    localOwnerInitials = profile.ownerInitials,
                    localDeviceName = deviceDisplayName
                )
                pairResult.onSuccess { decryptedInvite ->
                    processIncomingEnvelope(decryptedInvite, transport = SyncTransport.HOME_WIFI, onPaired = onPaired)
                }.onFailure { err ->
                    _syncFeedbackMessage.value = err.message ?: "Could not finish Wi-Fi pairing. Make sure both phones are on the same Wi-Fi."
                }
            }

            is ParsedOurSafeCode.Pairing -> {
                val invite = parsed.invite
                repository.mergeSyncedSecrets(
                    incomingSecrets = emptyList(),
                    partnerDeviceId = invite.deviceId,
                    partnerName = invite.ownerName,
                    partnerInitials = invite.ownerInitials,
                    partnerDeviceName = invite.deviceName,
                    transport = transport,
                    sharedSyncKeyBase64 = invite.syncKeyBase64,
                    trustedNetwork = invite.trustedNetwork
                )
                autoSyncCoordinator.resetHealthAndConvergence()
                _syncFeedbackMessage.value = "Paired securely with ${invite.ownerName} (${invite.deviceName})"
                onPaired?.invoke()
            }

            is ParsedOurSafeCode.Sync -> {
                val payload = parsed.payload
                val summary = repository.mergeSyncedSecrets(
                    incomingSecrets = payload.secrets,
                    incomingFiles = payload.files,
                    partnerDeviceId = payload.senderDeviceId.takeIf { it.isNotBlank() },
                    partnerName = payload.senderName,
                    partnerInitials = payload.senderInitials,
                    partnerDeviceName = payload.senderDeviceName,
                    transport = transport
                )
                val conflictSuffix = if (summary.conflictCopiesCreated > 0) {
                    " · ${summary.conflictCopiesCreated} offline edit saved as copy"
                } else {
                    ""
                }
                _syncFeedbackMessage.value = when {
                    summary.totalChanges == 0 -> "Already up to date with ${payload.senderName}$conflictSuffix"
                    summary.appliedDeletions > 0 && summary.appliedUpdates > 0 ->
                        "Synced ${summary.appliedUpdates} updated & ${summary.appliedDeletions} removed with ${payload.senderName}$conflictSuffix"
                    summary.appliedDeletions > 0 ->
                        "Removed ${summary.appliedDeletions} synced ${if (summary.appliedDeletions == 1) "item" else "items"} with ${payload.senderName}$conflictSuffix"
                    else ->
                        "Synced ${summary.appliedUpdates} shared ${if (summary.appliedUpdates == 1) "item" else "items"} with ${payload.senderName}$conflictSuffix"
                }
                onPaired?.invoke()
            }

            is ParsedOurSafeCode.Invalid -> {
                _syncFeedbackMessage.value = parsed.reason
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        autoSyncCoordinator.stop()
        homeNetworkSyncManager.stopObservingWifiConnectivity()
        homeNetworkSyncManager.stop()
        bluetoothSyncManager.stop()
        fileStore.clearTemporaryPreviews()
    }

    private data class SyncBundle(
        val lan: HomeNetworkState,
        val bt: BluetoothSyncState,
        val autoStatus: AutoSyncStatus
    )

    private data class FilterBundle(
        val query: String,
        val category: SecretCategory?,
        val scope: ScopeFilter,
        val feedback: String?
    )
}
