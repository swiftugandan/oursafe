package com.example.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import com.example.security.PostQuantumPairingCrypto
import com.example.security.VaultCryptoManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.io.PushbackInputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket

data class DiscoveredLanPeer(
    val serviceName: String,
    val displayName: String,
    val hostAddress: String,
    val port: Int
)

data class WifiPairingSession(
    val pairingPin: String,
    val saltBase64: String,
    val expiresAtMillis: Long,
    val remainingAttempts: Int = MAX_PAIRING_ATTEMPTS
) {
    companion object {
        const val MAX_PAIRING_ATTEMPTS = 5
        const val SESSION_TTL_MILLIS = 5 * 60_000L
    }
}

data class WifiHostIdentity(
    val deviceId: String,
    val ownerName: String,
    val ownerInitials: String,
    val deviceName: String
)

data class HomeNetworkState(
    val isOnWifi: Boolean = false,
    val localIpAddress: String? = null,
    val isHosting: Boolean = false,
    val hostingPort: Int = 0,
    val isDiscovering: Boolean = false,
    val isTransferring: Boolean = false,
    val isPairingInProgress: Boolean = false,
    val pairingSession: WifiPairingSession? = null,
    val lastPairedPartnerName: String? = null,
    val discoveredPeers: List<DiscoveredLanPeer> = emptyList(),
    val statusMessage: String = "Ready on your shared home Wi-Fi",
    val lastError: String? = null
)

/**
 * Default local-only sync and pairing transport over a shared home Wi-Fi network.
 *
 * - Uses Android NsdManager (mDNS `_oursafe._tcp.`) to discover the partner's phone on the LAN.
 * - Initial pairing requires scanning the Host's Wi-Fi Pairing QR code or typing the
 *   Host's short-lived 6-digit Pairing PIN (HMAC-SHA256 challenge-response + PBKDF2 AES-256-GCM).
 * - Sync uses SyncProtocolV2 (`OSF2` bounded length-prefixed framing, two-phase Merkle digest
 *   delta exchange, HLC CRDT merge with tombstones, convergence ACK, and automatic retries).
 */
class HomeNetworkSyncManager(
    private val context: Context,
    private val cryptoManager: VaultCryptoManager
) {
    private val syncProtocolV2 = SyncProtocolV2(cryptoManager)
    private val pqPairingCrypto = PostQuantumPairingCrypto()
    private val nsdManager: NsdManager? =
        context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val wifiManager: WifiManager? =
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val connectivityManager: ConnectivityManager? =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val _state = MutableStateFlow(HomeNetworkState())
    val state: StateFlow<HomeNetworkState> = _state.asStateFlow()

    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var registeredServiceName: String? = null
    private val activeServiceCallbacks = mutableListOf<Any>()
    private var wifiNetworkCallback: ConnectivityManager.NetworkCallback? = null
    private val pairingLock = Any()

    /**
     * Registers a lightweight Android ConnectivityManager callback for Wi-Fi transitions while
     * the vault is unlocked and paired. Automatically refreshes status and notifies callbacks
     * so OurSafe can restart local mDNS discovery and auto-sync when returning home.
     */
    fun startObservingWifiConnectivity(
        onWifiAvailable: () -> Unit,
        onWifiLost: () -> Unit
    ) {
        if (wifiNetworkCallback != null) return
        val cm = connectivityManager ?: return
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                refreshNetworkStatus()
                onWifiAvailable()
            }

            override fun onLost(network: Network) {
                refreshNetworkStatus()
                if (!isConnectedToWifi()) {
                    onWifiLost()
                }
            }
        }
        runCatching {
            cm.registerNetworkCallback(request, callback)
            wifiNetworkCallback = callback
        }
    }

    fun stopObservingWifiConnectivity() {
        val cb = wifiNetworkCallback ?: return
        wifiNetworkCallback = null
        runCatching {
            connectivityManager?.unregisterNetworkCallback(cb)
        }
    }

    fun refreshNetworkStatus() {
        val onWifi = isConnectedToWifi()
        val ip = findLocalIpv4Address()
        _state.update {
            it.copy(
                isOnWifi = onWifi,
                localIpAddress = ip,
                statusMessage = if (onWifi) {
                    "Ready on shared home Wi-Fi${ip?.let { addr -> " ($addr)" } ?: ""}"
                } else {
                    "Connect both phones to your shared home Wi-Fi"
                }
            )
        }
    }

    fun startSession(
        scope: CoroutineScope,
        hostIdentity: WifiHostIdentity,
        allowPairingHost: Boolean,
        syncBridge: SyncV2VaultBridge,
        onHostSyncCompleted: (WifiSyncResult) -> Unit,
        pairingInviteProvider: suspend () -> String,
        onHostPairedWithJoiner: suspend (partnerDeviceId: String, partnerName: String, partnerInitials: String, partnerDeviceName: String) -> Unit,
        outgoingSyncEnvelopeProvider: suspend () -> String?,
        onIncomingSyncEnvelope: suspend (String) -> Unit
    ) {
        stop()
        refreshNetworkStatus()
        if (!isConnectedToWifi()) {
            _state.update {
                it.copy(
                    lastError = "Not connected to Wi-Fi. Connect both phones to your home Wi-Fi or use Bluetooth / offline QR.",
                    statusMessage = "Waiting for home Wi-Fi"
                )
            }
            return
        }

        val initialSession = if (allowPairingHost) createFreshPairingSession() else null
        _state.update {
            it.copy(
                pairingSession = initialSession,
                lastPairedPartnerName = null,
                lastError = null
            )
        }

        acquireMulticastLock()
        startLanServerAndRegister(
            scope = scope,
            hostIdentity = hostIdentity,
            syncBridge = syncBridge,
            onHostSyncCompleted = onHostSyncCompleted,
            pairingInviteProvider = pairingInviteProvider,
            onHostPairedWithJoiner = onHostPairedWithJoiner,
            outgoingSyncEnvelopeProvider = outgoingSyncEnvelopeProvider,
            onIncomingSyncEnvelope = onIncomingSyncEnvelope
        )
        startDiscovery()
    }

    fun regeneratePairingCode() {
        val fresh = createFreshPairingSession()
        synchronized(pairingLock) {
            _state.update {
                it.copy(
                    pairingSession = fresh,
                    lastPairedPartnerName = null,
                    lastError = null,
                    statusMessage = "New Wi-Fi pairing code ready"
                )
            }
        }
    }

    private fun createFreshPairingSession(): WifiPairingSession = WifiPairingSession(
        pairingPin = cryptoManager.generatePairingPin(),
        saltBase64 = cryptoManager.generateRandomBytesBase64(16),
        expiresAtMillis = System.currentTimeMillis() + WifiPairingSession.SESSION_TTL_MILLIS,
        remainingAttempts = WifiPairingSession.MAX_PAIRING_ATTEMPTS
    )

    private fun startLanServerAndRegister(
        scope: CoroutineScope,
        hostIdentity: WifiHostIdentity,
        syncBridge: SyncV2VaultBridge,
        onHostSyncCompleted: (WifiSyncResult) -> Unit,
        pairingInviteProvider: suspend () -> String,
        onHostPairedWithJoiner: suspend (String, String, String, String) -> Unit,
        outgoingSyncEnvelopeProvider: suspend () -> String?,
        onIncomingSyncEnvelope: suspend (String) -> Unit
    ) {
        acceptJob = scope.launch(Dispatchers.IO) {
            try {
                val socket = ServerSocket(0)
                serverSocket = socket
                val port = socket.localPort
                val safeServiceName = "OurSafe-${
                    hostIdentity.ownerName.filter { it.isLetterOrDigit() }.take(12).ifBlank { "Vault" }
                }"

                _state.update {
                    it.copy(
                        isHosting = true,
                        hostingPort = port,
                        lastError = null,
                        statusMessage = if (it.pairingSession != null) {
                            "Ready to pair on home Wi-Fi"
                        } else {
                            "Ready on home Wi-Fi · Listening for partner"
                        }
                    )
                }

                registerNsdService(safeServiceName, port)

                while (isActive && !socket.isClosed) {
                    val client = try {
                        socket.accept()
                    } catch (_: Exception) {
                        break
                    }
                    handleIncomingClient(
                        client = client,
                        hostIdentity = hostIdentity,
                        syncBridge = syncBridge,
                        onHostSyncCompleted = onHostSyncCompleted,
                        pairingInviteProvider = pairingInviteProvider,
                        onHostPairedWithJoiner = onHostPairedWithJoiner,
                        outgoingSyncEnvelopeProvider = outgoingSyncEnvelopeProvider,
                        onIncomingSyncEnvelope = onIncomingSyncEnvelope
                    )
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        isHosting = false,
                        lastError = "Could not start local Wi-Fi listener: ${e.message ?: "unknown error"}"
                    )
                }
            }
        }
    }

    private suspend fun handleIncomingClient(
        client: Socket,
        hostIdentity: WifiHostIdentity,
        syncBridge: SyncV2VaultBridge,
        onHostSyncCompleted: (WifiSyncResult) -> Unit,
        pairingInviteProvider: suspend () -> String,
        onHostPairedWithJoiner: suspend (String, String, String, String) -> Unit,
        outgoingSyncEnvelopeProvider: suspend () -> String?,
        onIncomingSyncEnvelope: suspend (String) -> Unit
    ) {
        try {
            client.soTimeout = SYNC_TRANSFER_TIMEOUT_MS
            if (!isPrivateLanAddress(client.inetAddress)) {
                client.close()
                return
            }

            val pushback = PushbackInputStream(client.getInputStream(), 4)
            val magic = ByteArray(4)
            var bytesRead = 0
            while (bytesRead < 4) {
                val n = pushback.read(magic, bytesRead, 4 - bytesRead)
                if (n <= 0) break
                bytesRead += n
            }
            if (bytesRead <= 0) return

            if (bytesRead == 4 && magic.contentEquals(SyncProtocolV2.MAGIC_BYTES)) {
                _state.update {
                    it.copy(
                        isTransferring = true,
                        lastError = null,
                        statusMessage = "Syncing encrypted delta over home Wi-Fi…"
                    )
                }
                val result = syncProtocolV2.runHostSession(
                    inputStream = pushback,
                    outputStream = client.getOutputStream(),
                    bridge = syncBridge
                )
                _state.update {
                    it.copy(
                        isTransferring = false,
                        statusMessage = if (result.wasAlreadyUpToDate) {
                            "Vault verified up to date with ${result.peerOwnerName}"
                        } else {
                            "Synced privately with ${result.peerOwnerName}"
                        }
                    )
                }
                onHostSyncCompleted(result)
                return
            }

            // Push back bytes for JSON line protocol (PAIR_HELLO or legacy V1 SYNC)
            pushback.unread(magic, 0, bytesRead)
            val reader = BufferedReader(InputStreamReader(pushback, Charsets.UTF_8))
            val writer = PrintWriter(client.getOutputStream(), true)
            val firstLine = readBoundedLine(reader, MAX_LEGACY_LINE_CHARS)?.trim()
            if (firstLine.isNullOrBlank()) return

            if (firstLine.startsWith("{")) {
                val json = runCatching { JSONObject(firstLine) }.getOrNull()
                if (json?.optString("type") == TYPE_PAIR_HELLO) {
                    handlePinPairingHandshake(
                        hello = json,
                        reader = reader,
                        writer = writer,
                        hostIdentity = hostIdentity,
                        pairingInviteProvider = pairingInviteProvider,
                        onHostPairedWithJoiner = onHostPairedWithJoiner
                    )
                    return
                }
            }

            // Legacy V1 already-paired encrypted SYNC fallback: require valid envelope prefix before responding
            if (!firstLine.startsWith("OURSAFE1:")) return

            val outgoing = outgoingSyncEnvelopeProvider()
            if (outgoing.isNullOrBlank()) {
                writer.println(
                    JSONObject().apply {
                        put("v", 1)
                        put("type", TYPE_PAIR_REQUIRED)
                        put("reason", "Pair first by scanning the Wi-Fi QR code or entering the 6-digit PIN.")
                    }.toString()
                )
                writer.flush()
                return
            }

            _state.update { it.copy(isTransferring = true, statusMessage = "Syncing over home Wi-Fi…") }
            writer.println(outgoing)
            writer.flush()
            onIncomingSyncEnvelope(firstLine)
            _state.update {
                it.copy(
                    isTransferring = false,
                    statusMessage = "Synced privately over home Wi-Fi"
                )
            }
        } catch (e: Exception) {
            _state.update {
                it.copy(
                    isTransferring = false,
                    isPairingInProgress = false,
                    lastError = "Wi-Fi sync interrupted: ${e.message ?: "connection closed"}"
                )
            }
        } finally {
            runCatching { client.close() }
        }
    }

    private suspend fun handlePinPairingHandshake(
        hello: JSONObject,
        reader: BufferedReader,
        writer: PrintWriter,
        hostIdentity: WifiHostIdentity,
        pairingInviteProvider: suspend () -> String,
        onHostPairedWithJoiner: suspend (String, String, String, String) -> Unit
    ) {
        val activeSession = synchronized(pairingLock) { _state.value.pairingSession }
        val now = System.currentTimeMillis()
        if (activeSession == null || now >= activeSession.expiresAtMillis || activeSession.remainingAttempts <= 0) {
            sendPairRejected(
                writer = writer,
                reason = "Pairing code expired. Tap New code on your partner's phone.",
                attemptsLeft = 0
            )
            return
        }

        // Strict downgrade resistance: require post-quantum ML-KEM-1024 v2 pairing
        val protocolVersion = hello.optInt("v", 1)
        val requestedKem = hello.optString("kem").trim()
        if (protocolVersion < PostQuantumPairingCrypto.PROTOCOL_VERSION ||
            requestedKem != PostQuantumPairingCrypto.KEM_ALGORITHM_ID
        ) {
            sendPairRejected(
                writer = writer,
                reason = "Update both phones to use post-quantum ML-KEM-1024 Wi-Fi pairing.",
                attemptsLeft = activeSession.remainingAttempts
            )
            return
        }

        val clientNonce = hello.optString("clientNonce").trim()
        if (clientNonce.length !in 12..64) {
            sendPairRejected(writer, "Invalid pairing handshake request.", activeSession.remainingAttempts)
            return
        }

        val joinerDeviceId = hello.optString("deviceId").trim().take(32)
        val joinerOwnerName = hello.optString("ownerName", "Partner").trim().take(32).ifBlank { "Partner" }
        val joinerInitials = hello.optString("ownerInitials", "SM").trim().take(2).ifBlank { "SM" }
        val joinerDeviceName = hello.optString("deviceName", "Partner's Phone").trim().take(40).ifBlank { "Partner's Phone" }

        _state.update { it.copy(isPairingInProgress = true, statusMessage = "Running ML-KEM-1024 handshake with $joinerOwnerName…") }

        val hostKemKeyPair = withContext(Dispatchers.Default) {
            pqPairingCrypto.generateEphemeralKeyPair()
        }
        val hostNonce = cryptoManager.generateRandomBytesBase64(16)
        writer.println(
            JSONObject().apply {
                put("v", PostQuantumPairingCrypto.PROTOCOL_VERSION)
                put("type", TYPE_PAIR_CHALLENGE)
                put("kem", PostQuantumPairingCrypto.KEM_ALGORITHM_ID)
                put("kemEk", hostKemKeyPair.encapsulationKeyBase64)
                put("salt", activeSession.saltBase64)
                put("hostNonce", hostNonce)
                put("hostDeviceId", hostIdentity.deviceId)
                put("ownerName", hostIdentity.ownerName)
                put("ownerInitials", hostIdentity.ownerInitials)
                put("deviceName", hostIdentity.deviceName)
            }.toString()
        )
        writer.flush()

        val authLine = readBoundedLine(reader, MAX_PAIRING_LINE_CHARS)?.trim()
        val authJson = authLine?.let { runCatching { JSONObject(it) }.getOrNull() }
        if (authJson?.optString("type") != TYPE_PAIR_AUTH ||
            authJson.optInt("v", 1) < PostQuantumPairingCrypto.PROTOCOL_VERSION
        ) {
            _state.update { it.copy(isPairingInProgress = false) }
            sendPairRejected(writer, "Pairing canceled before PIN confirmation.", activeSession.remainingAttempts)
            return
        }

        val kemCtBase64 = authJson.optString("kemCt").trim()
        val clientProof = authJson.optString("proof").trim()
        if (kemCtBase64.isBlank() || clientProof.isBlank()) {
            _state.update { it.copy(isPairingInProgress = false) }
            sendPairRejected(writer, "Incomplete post-quantum pairing confirmation.", activeSession.remainingAttempts)
            return
        }

        val kemSharedSecret = runCatching {
            withContext(Dispatchers.Default) {
                pqPairingCrypto.decapsulate(hostKemKeyPair.privateKey, kemCtBase64)
            }
        }.getOrElse {
            _state.update { it.copy(isPairingInProgress = false) }
            sendPairRejected(writer, "Invalid post-quantum key encapsulation.", activeSession.remainingAttempts)
            return
        }

        val pinKey = withContext(Dispatchers.Default) {
            cryptoManager.deriveEphemeralPairingKey(activeSession.pairingPin, activeSession.saltBase64)
        }
        val transcriptHash = pqPairingCrypto.computeTranscriptHash(
            hostDeviceId = hostIdentity.deviceId,
            hostNonce = hostNonce,
            clientNonce = clientNonce,
            saltBase64 = activeSession.saltBase64,
            kemEkBase64 = hostKemKeyPair.encapsulationKeyBase64,
            kemCtBase64 = kemCtBase64
        )

        val sessionKeys = try {
            pqPairingCrypto.derivePairingSessionKeys(
                kemSharedSecret = kemSharedSecret,
                pinKeyBase64 = pinKey,
                transcriptHash = transcriptHash
            )
        } finally {
            kemSharedSecret.fill(0)
        }

        try {
            val expectedClientProof = pqPairingCrypto.computeMacBase64(sessionKeys.clientMacKey, transcriptHash)
            val pinMatches = cryptoManager.constantTimeEqualsBase64(clientProof, expectedClientProof)

            if (!pinMatches) {
                val attemptsLeft = synchronized(pairingLock) {
                    val current = _state.value.pairingSession
                    val left = ((current?.remainingAttempts ?: 1) - 1).coerceAtLeast(0)
                    _state.update {
                        it.copy(
                            isPairingInProgress = false,
                            pairingSession = if (left > 0) current?.copy(remainingAttempts = left) else createFreshPairingSession(),
                            lastError = if (left > 0) {
                                "Wrong pairing PIN entered ($left ${if (left == 1) "try" else "tries"} left)"
                            } else {
                                "Too many wrong PIN tries — generated a new pairing code"
                            }
                        )
                    }
                    left
                }
                sendPairRejected(
                    writer = writer,
                    reason = if (attemptsLeft > 0) {
                        "Wrong pairing PIN ($attemptsLeft ${if (attemptsLeft == 1) "try" else "tries"} left)"
                    } else {
                        "Too many wrong tries. Check your partner's phone for the new PIN."
                    },
                    attemptsLeft = attemptsLeft
                )
                return
            }

            // PIN + ML-KEM-1024 verified! Send server mutual-auth proof + AEAD-encrypted vault invite.
            val inviteEnvelope = pairingInviteProvider()
            val serverProof = pqPairingCrypto.computeMacBase64(sessionKeys.serverMacKey, transcriptHash)
            val encryptedInvite = cryptoManager.encryptWithSyncKey(
                plaintext = inviteEnvelope,
                syncKeyBase64 = sessionKeys.aeadKeyBase64,
                associatedData = sessionKeys.transcriptHashHex
            )
            writer.println(
                JSONObject().apply {
                    put("v", PostQuantumPairingCrypto.PROTOCOL_VERSION)
                    put("type", TYPE_PAIR_GRANTED)
                    put("kem", PostQuantumPairingCrypto.KEM_ALGORITHM_ID)
                    put("serverProof", serverProof)
                    put("iv", encryptedInvite.ivBase64)
                    put("ct", encryptedInvite.ciphertextBase64)
                }.toString()
            )
            writer.flush()
        } finally {
            sessionKeys.wipe()
        }

        synchronized(pairingLock) {
            _state.update {
                it.copy(
                    isPairingInProgress = false,
                    pairingSession = null,
                    lastPairedPartnerName = joinerOwnerName,
                    lastError = null,
                    statusMessage = "Paired securely (ML-KEM-1024) with $joinerOwnerName"
                )
            }
        }
        onHostPairedWithJoiner(joinerDeviceId, joinerOwnerName, joinerInitials, joinerDeviceName)
    }

    private fun sendPairRejected(writer: PrintWriter, reason: String, attemptsLeft: Int) {
        writer.println(
            JSONObject().apply {
                put("v", PostQuantumPairingCrypto.PROTOCOL_VERSION)
                put("type", TYPE_PAIR_REJECTED)
                put("reason", reason)
                put("attemptsLeft", attemptsLeft)
            }.toString()
        )
        writer.flush()
    }

    /**
     * Connects to a host phone on the same private home Wi-Fi and completes the
     * post-quantum **NIST FIPS 203 ML-KEM-1024** + 6-digit PIN mutually-authenticated
     * handshake to receive the encrypted pairing invite.
     */
    suspend fun pairWithHostUsingPin(
        hostAddress: String,
        port: Int,
        pairingPin: String,
        localDeviceId: String,
        localOwnerName: String,
        localOwnerInitials: String,
        localDeviceName: String
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanPin = pairingPin.filter { it.isDigit() }
            require(cleanPin.length == 6) { "Enter the 6-digit pairing PIN shown on your partner's phone." }
            require(port in 1024..65535) { "Invalid local Wi-Fi port." }

            val address = InetAddress.getByName(hostAddress.trim())
            require(isPrivateLanAddress(address)) {
                "Blocked non-local address for offline privacy."
            }

            _state.update {
                it.copy(
                    isPairingInProgress = true,
                    lastError = null,
                    statusMessage = "Starting ML-KEM-1024 handshake on home Wi-Fi…"
                )
            }

            Socket().use { socket ->
                socket.connect(InetSocketAddress(address, port), SOCKET_TIMEOUT_MS)
                socket.soTimeout = SOCKET_TIMEOUT_MS
                val writer = PrintWriter(socket.getOutputStream(), true)
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))

                val decryptedInvite = executeJoinerPqPairing(
                    reader = reader,
                    writer = writer,
                    cleanPin = cleanPin,
                    localDeviceId = localDeviceId,
                    localOwnerName = localOwnerName,
                    localOwnerInitials = localOwnerInitials,
                    localDeviceName = localDeviceName
                )

                _state.update {
                    it.copy(
                        isPairingInProgress = false,
                        lastError = null,
                        statusMessage = "Paired securely (ML-KEM-1024) over home Wi-Fi"
                    )
                }
                decryptedInvite
            }
        }.onFailure { err ->
            _state.update {
                it.copy(
                    isPairingInProgress = false,
                    lastError = err.message ?: "Unable to finish Wi-Fi pairing"
                )
            }
        }
    }

    internal suspend fun executeJoinerPqPairing(
        reader: BufferedReader,
        writer: PrintWriter,
        cleanPin: String,
        localDeviceId: String,
        localOwnerName: String,
        localOwnerInitials: String,
        localDeviceName: String
    ): String {
        val clientNonce = cryptoManager.generateRandomBytesBase64(16)
        writer.println(
            JSONObject().apply {
                put("v", PostQuantumPairingCrypto.PROTOCOL_VERSION)
                put("type", TYPE_PAIR_HELLO)
                put("kem", PostQuantumPairingCrypto.KEM_ALGORITHM_ID)
                put("clientNonce", clientNonce)
                put("deviceId", localDeviceId)
                put("ownerName", localOwnerName)
                put("ownerInitials", localOwnerInitials)
                put("deviceName", localDeviceName)
            }.toString()
        )
        writer.flush()

        val challengeLine = readBoundedLine(reader, MAX_PAIRING_LINE_CHARS)?.trim()
            ?: error("Partner closed the connection before pairing started.")
        val challenge = JSONObject(challengeLine)
        if (challenge.optString("type") == TYPE_PAIR_REJECTED) {
            error(challenge.optString("reason", "Pairing request was declined."))
        }
        require(challenge.optString("type") == TYPE_PAIR_CHALLENGE) {
            "Unexpected response from partner's phone."
        }
        require(
            challenge.optInt("v", 1) >= PostQuantumPairingCrypto.PROTOCOL_VERSION &&
                challenge.optString("kem") == PostQuantumPairingCrypto.KEM_ALGORITHM_ID
        ) {
            "Partner phone does not support post-quantum ML-KEM-1024 pairing. Please update both phones."
        }

        val salt = challenge.optString("salt")
        val hostNonce = challenge.optString("hostNonce")
        val hostDeviceId = challenge.optString("hostDeviceId")
        val kemEkBase64 = challenge.optString("kemEk").trim()
        require(salt.isNotBlank() && hostNonce.isNotBlank() && kemEkBase64.isNotBlank()) {
            "Incomplete post-quantum pairing challenge from partner."
        }

        val encap = withContext(Dispatchers.Default) {
            pqPairingCrypto.encapsulate(kemEkBase64)
        }
        val pinKey = withContext(Dispatchers.Default) {
            cryptoManager.deriveEphemeralPairingKey(cleanPin, salt)
        }
        val transcriptHash = pqPairingCrypto.computeTranscriptHash(
            hostDeviceId = hostDeviceId,
            hostNonce = hostNonce,
            clientNonce = clientNonce,
            saltBase64 = salt,
            kemEkBase64 = kemEkBase64,
            kemCtBase64 = encap.ciphertextBase64
        )
        val sessionKeys = try {
            pqPairingCrypto.derivePairingSessionKeys(
                kemSharedSecret = encap.sharedSecret,
                pinKeyBase64 = pinKey,
                transcriptHash = transcriptHash
            )
        } finally {
            encap.sharedSecret.fill(0)
        }

        return try {
            val clientProof = pqPairingCrypto.computeMacBase64(sessionKeys.clientMacKey, transcriptHash)
            writer.println(
                JSONObject().apply {
                    put("v", PostQuantumPairingCrypto.PROTOCOL_VERSION)
                    put("type", TYPE_PAIR_AUTH)
                    put("kem", PostQuantumPairingCrypto.KEM_ALGORITHM_ID)
                    put("kemCt", encap.ciphertextBase64)
                    put("proof", clientProof)
                }.toString()
            )
            writer.flush()

            val resultLine = readBoundedLine(reader, MAX_PAIRING_LINE_CHARS)?.trim()
                ?: error("Partner closed the connection while verifying the PIN.")
            val resultJson = JSONObject(resultLine)
            when (resultJson.optString("type")) {
                TYPE_PAIR_REJECTED -> {
                    error(resultJson.optString("reason", "Wrong pairing PIN."))
                }
                TYPE_PAIR_GRANTED -> {
                    val serverProof = resultJson.optString("serverProof").trim()
                    val expectedServerProof = pqPairingCrypto.computeMacBase64(sessionKeys.serverMacKey, transcriptHash)
                    require(cryptoManager.constantTimeEqualsBase64(serverProof, expectedServerProof)) {
                        "Could not authenticate partner's post-quantum pairing proof."
                    }

                    val iv = resultJson.optString("iv")
                    val ct = resultJson.optString("ct")
                    cryptoManager.decryptWithSyncKey(
                        payload = VaultCryptoManager.EncryptedPayload(iv, ct),
                        syncKeyBase64 = sessionKeys.aeadKeyBase64,
                        associatedData = sessionKeys.transcriptHashHex
                    ) ?: error("Could not verify encrypted pairing response. Double-check the PIN.")
                }
                else -> error("Unexpected pairing reply from partner's phone.")
            }
        } finally {
            sessionKeys.wipe()
        }
    }

    internal suspend fun executeHostPqPairingForTest(
        hello: JSONObject,
        reader: BufferedReader,
        writer: PrintWriter,
        hostIdentity: WifiHostIdentity,
        session: WifiPairingSession,
        pairingInviteProvider: suspend () -> String,
        onHostPairedWithJoiner: suspend (String, String, String, String) -> Unit
    ) {
        synchronized(pairingLock) {
            _state.update { it.copy(pairingSession = session) }
        }
        handlePinPairingHandshake(
            hello = hello,
            reader = reader,
            writer = writer,
            hostIdentity = hostIdentity,
            pairingInviteProvider = pairingInviteProvider,
            onHostPairedWithJoiner = onHostPairedWithJoiner
        )
    }

    /**
     * Production-grade reliable Home Wi-Fi delta sync (`OSF2`) with automatic
     * exponential-backoff retry (up to 3 attempts) on transient network blips.
     */
    suspend fun syncWithPeerV2(
        peer: DiscoveredLanPeer,
        forceFullSync: Boolean,
        bridge: SyncV2VaultBridge,
        silentOnError: Boolean = false
    ): Result<WifiSyncResult> = withContext(Dispatchers.IO) {
        val address = runCatching { InetAddress.getByName(peer.hostAddress) }.getOrElse { err ->
            return@withContext Result.failure(err)
        }
        if (!isPrivateLanAddress(address)) {
            return@withContext Result.failure(IllegalArgumentException("Blocked non-local address for offline privacy"))
        }

        val backoffDelaysMs = if (silentOnError) longArrayOf(0L, 600L) else longArrayOf(0L, 600L, 1_400L)
        var lastException: Throwable? = null

        for (attempt in 1..backoffDelaysMs.size) {
            if (backoffDelaysMs[attempt - 1] > 0L) {
                _state.update {
                    it.copy(
                        isTransferring = true,
                        statusMessage = "Retrying Wi-Fi sync with ${peer.displayName} ($attempt/${backoffDelaysMs.size})…"
                    )
                }
                delay(backoffDelaysMs[attempt - 1])
            } else {
                _state.update {
                    it.copy(
                        isTransferring = true,
                        lastError = if (silentOnError) it.lastError else null,
                        statusMessage = when {
                            forceFullSync -> "Running full verified sync with ${peer.displayName}…"
                            silentOnError -> "Auto-syncing with ${peer.displayName}…"
                            else -> "Syncing with ${peer.displayName} over home Wi-Fi…"
                        }
                    )
                }
            }

            try {
                val result = Socket().use { socket ->
                    socket.connect(InetSocketAddress(address, peer.port), CONNECT_TIMEOUT_MS)
                    socket.soTimeout = SYNC_TRANSFER_TIMEOUT_MS
                    syncProtocolV2.runClientSession(
                        inputStream = socket.getInputStream(),
                        outputStream = socket.getOutputStream(),
                        forceFullSync = forceFullSync,
                        bridge = bridge
                    )
                }.copy(attemptsUsed = attempt)

                _state.update {
                    it.copy(
                        isTransferring = false,
                        lastError = null,
                        statusMessage = if (result.wasAlreadyUpToDate) {
                            "Vault verified up to date with ${peer.displayName}"
                        } else {
                            "Synced with ${peer.displayName} over home Wi-Fi"
                        }
                    )
                }
                return@withContext Result.success(result)
            } catch (authErr: SyncProtocolV2.SyncProtocolAuthException) {
                // Never retry key mismatch / auth rejections
                _state.update {
                    it.copy(
                        isTransferring = false,
                        lastError = authErr.message ?: "Encryption keys don't match"
                    )
                }
                return@withContext Result.failure(authErr)
            } catch (err: Exception) {
                lastException = err
            }
        }

        val finalError = lastException ?: IllegalStateException("Unable to reach ${peer.displayName} on home Wi-Fi")
        _state.update {
            it.copy(
                isTransferring = false,
                lastError = if (silentOnError) it.lastError else (finalError.message ?: "Unable to reach partner on home Wi-Fi")
            )
        }
        Result.failure(finalError)
    }

    suspend fun syncWithPeer(
        peer: DiscoveredLanPeer,
        outgoingEnvelope: String,
        onIncomingEnvelope: suspend (String) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val address = InetAddress.getByName(peer.hostAddress)
            require(isPrivateLanAddress(address)) {
                "Blocked non-local address for offline privacy"
            }
            _state.update {
                it.copy(
                    isTransferring = true,
                    lastError = null,
                    statusMessage = "Connecting to ${peer.displayName} on home Wi-Fi…"
                )
            }
            Socket().use { socket ->
                socket.connect(InetSocketAddress(address, peer.port), CONNECT_TIMEOUT_MS)
                socket.soTimeout = SYNC_TRANSFER_TIMEOUT_MS
                val writer = PrintWriter(socket.getOutputStream(), true)
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))

                writer.println(outgoingEnvelope)
                writer.flush()

                val response = readBoundedLine(reader, MAX_LEGACY_LINE_CHARS)?.trim()
                if (!response.isNullOrBlank()) {
                    if (response.startsWith("{")) {
                        val obj = runCatching { JSONObject(response) }.getOrNull()
                        if (obj?.optString("type") == TYPE_PAIR_REQUIRED) {
                            error(obj.optString("reason", "Pair with QR or 6-digit PIN first."))
                        }
                    }
                    onIncomingEnvelope(response)
                }
            }
            _state.update {
                it.copy(
                    isTransferring = false,
                    statusMessage = "Synced with ${peer.displayName} over home Wi-Fi"
                )
            }
        }.onFailure { err ->
            _state.update {
                it.copy(
                    isTransferring = false,
                    lastError = err.message ?: "Unable to reach partner on home Wi-Fi"
                )
            }
        }
    }

    private fun buildPairingTranscript(
        hostNonce: String,
        clientNonce: String,
        hostDeviceId: String
    ): String = "OURSAFE_PAIR_V1|$hostNonce|$clientNonce|$hostDeviceId"

    private fun registerNsdService(serviceName: String, port: Int) {
        val manager = nsdManager ?: return
        val info = NsdServiceInfo().apply {
            this.serviceName = serviceName
            this.serviceType = SERVICE_TYPE
            this.port = port
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                registeredServiceName = serviceInfo.serviceName
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                _state.update { it.copy(lastError = "Home Wi-Fi broadcast failed (code $errorCode)") }
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                registeredServiceName = null
            }

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
        }
        registrationListener = listener
        runCatching {
            manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        }
    }

    private fun startDiscovery() {
        val manager = nsdManager ?: return
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {
                _state.update { it.copy(isDiscovering = true) }
            }

            override fun onServiceFound(service: NsdServiceInfo) {
                if (service.serviceType != SERVICE_TYPE && !service.serviceType.startsWith("_oursafe._tcp")) {
                    return
                }
                if (service.serviceName == registeredServiceName) {
                    return
                }
                resolveDiscoveredService(manager, service)
            }

            override fun onServiceLost(service: NsdServiceInfo) {
                _state.update { current ->
                    current.copy(
                        discoveredPeers = current.discoveredPeers.filterNot {
                            it.serviceName == service.serviceName
                        }
                    )
                }
            }

            override fun onDiscoveryStopped(serviceType: String) {
                _state.update { it.copy(isDiscovering = false) }
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                _state.update {
                    it.copy(
                        isDiscovering = false,
                        lastError = "Home Wi-Fi scan unavailable (code $errorCode)"
                    )
                }
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }
        discoveryListener = listener
        runCatching {
            manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveDiscoveredService(manager: NsdManager, service: NsdServiceInfo) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val callback = object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                    synchronized(activeServiceCallbacks) { activeServiceCallbacks.remove(this) }
                }
                override fun onServiceUpdated(serviceInfo: NsdServiceInfo) {
                    val host = serviceInfo.hostAddresses.firstOrNull { isPrivateLanAddress(it) }
                        ?: return
                    addOrUpdatePeer(serviceInfo.serviceName, host.hostAddress ?: return, serviceInfo.port)
                    synchronized(activeServiceCallbacks) { activeServiceCallbacks.remove(this) }
                    runCatching { manager.unregisterServiceInfoCallback(this) }
                }
                override fun onServiceLost() = Unit
                override fun onServiceInfoCallbackUnregistered() {
                    synchronized(activeServiceCallbacks) { activeServiceCallbacks.remove(this) }
                }
            }
            synchronized(activeServiceCallbacks) { activeServiceCallbacks.add(callback) }
            runCatching {
                manager.registerServiceInfoCallback(service, { it.run() }, callback)
            }.onFailure {
                synchronized(activeServiceCallbacks) { activeServiceCallbacks.remove(callback) }
            }
        } else {
            runCatching {
                manager.resolveService(
                    service,
                    object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
                        override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                            val host = serviceInfo.host ?: return
                            if (!isPrivateLanAddress(host)) return
                            addOrUpdatePeer(
                                serviceInfo.serviceName,
                                host.hostAddress ?: return,
                                serviceInfo.port
                            )
                        }
                    }
                )
            }
        }
    }

    private fun addOrUpdatePeer(serviceName: String, hostAddress: String, port: Int) {
        val label = serviceName.removePrefix("OurSafe-").ifBlank { "Partner's Phone" }
        val peer = DiscoveredLanPeer(
            serviceName = serviceName,
            displayName = label,
            hostAddress = hostAddress,
            port = port
        )
        _state.update { current ->
            val updated = current.discoveredPeers
                .filterNot { it.serviceName == serviceName } + peer
            current.copy(
                discoveredPeers = updated,
                statusMessage = "Found ${updated.size} partner device${if (updated.size == 1) "" else "s"} on home Wi-Fi"
            )
        }
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        registrationListener?.let { listener ->
            runCatching { nsdManager?.unregisterService(listener) }
        }
        registrationListener = null
        discoveryListener?.let { listener ->
            runCatching { nsdManager?.stopServiceDiscovery(listener) }
        }
        discoveryListener = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val callbacks = synchronized(activeServiceCallbacks) {
                activeServiceCallbacks.toList().also { activeServiceCallbacks.clear() }
            }
            callbacks.forEach { cb ->
                (cb as? NsdManager.ServiceInfoCallback)?.let { typed ->
                    runCatching { nsdManager?.unregisterServiceInfoCallback(typed) }
                }
            }
        }
        releaseMulticastLock()
        synchronized(pairingLock) {
            _state.update {
                it.copy(
                    isHosting = false,
                    isDiscovering = false,
                    isTransferring = false,
                    isPairingInProgress = false,
                    pairingSession = null
                )
            }
        }
    }

    private fun acquireMulticastLock() {
        runCatching {
            if (multicastLock == null) {
                multicastLock = wifiManager?.createMulticastLock("oursafe_lan_mdns")?.apply {
                    setReferenceCounted(false)
                }
            }
            multicastLock?.takeIf { !it.isHeld }?.acquire()
        }
    }

    private fun releaseMulticastLock() {
        runCatching {
            multicastLock?.takeIf { it.isHeld }?.release()
        }
    }

    private fun isConnectedToWifi(): Boolean {
        val cm = connectivityManager ?: return false
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    private fun findLocalIpv4Address(): String? {
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            for (iface in interfaces.toList()) {
                if (!iface.isUp || iface.isLoopback) continue
                for (addr in iface.inetAddresses.toList()) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        return addr.hostAddress
                    }
                }
            }
            null
        }.getOrNull()
    }

    private fun isPrivateLanAddress(address: InetAddress): Boolean {
        return !address.isLoopbackAddress && (address.isSiteLocalAddress || address.isLinkLocalAddress)
    }

    private fun readBoundedLine(reader: BufferedReader, maxChars: Int): String? {
        val sb = StringBuilder()
        while (true) {
            val ch = reader.read()
            if (ch == -1) return if (sb.isEmpty()) null else sb.toString()
            if (ch == '\n'.code) break
            if (ch != '\r'.code) {
                if (sb.length >= maxChars) error("Rejected oversized network message")
                sb.append(ch.toChar())
            }
        }
        return sb.toString()
    }

    companion object {
        private const val SERVICE_TYPE = "_oursafe._tcp."
        private const val SOCKET_TIMEOUT_MS = 10_000
        private const val CONNECT_TIMEOUT_MS = 6_000
        private const val SYNC_TRANSFER_TIMEOUT_MS = 30_000
        private const val MAX_PAIRING_LINE_CHARS = 64 * 1024
        private const val MAX_LEGACY_LINE_CHARS = 12 * 1024 * 1024
        private const val TYPE_PAIR_HELLO = "PAIR_HELLO"
        private const val TYPE_PAIR_CHALLENGE = "PAIR_CHALLENGE"
        private const val TYPE_PAIR_AUTH = "PAIR_AUTH"
        private const val TYPE_PAIR_GRANTED = "PAIR_GRANTED"
        private const val TYPE_PAIR_REJECTED = "PAIR_REJECTED"
        private const val TYPE_PAIR_REQUIRED = "PAIR_REQUIRED"
    }
}
