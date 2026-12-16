package com.example.sync

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.util.UUID

data class BluetoothPeerInfo(
    val name: String,
    val address: String
)

data class BluetoothSyncState(
    val isSupported: Boolean = false,
    val isEnabled: Boolean = false,
    val hasPermissions: Boolean = false,
    val isListening: Boolean = false,
    val isTransferring: Boolean = false,
    val bondedPeers: List<BluetoothPeerInfo> = emptyList(),
    val statusMessage: String = "Offline Bluetooth fallback ready",
    val lastError: String? = null
)

/**
 * Offline Bluetooth Classic RFCOMM fallback for syncing when away from your shared home Wi-Fi.
 */
class BluetoothSyncManager(private val context: Context) {

    private val bluetoothAdapter: BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private val _state = MutableStateFlow(BluetoothSyncState())
    val state: StateFlow<BluetoothSyncState> = _state.asStateFlow()

    private var serverSocket: BluetoothServerSocket? = null
    private var listenJob: Job? = null

    fun requiredPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN
            )
        } else {
            emptyArray()
        }

    fun hasRequiredPermissions(): Boolean {
        return requiredPermissions().all { perm ->
            ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
        }
    }

    @SuppressLint("MissingPermission")
    fun refreshStatus() {
        val adapter = bluetoothAdapter
        val permitted = hasRequiredPermissions()
        if (adapter == null) {
            _state.update {
                it.copy(
                    isSupported = false,
                    isEnabled = false,
                    hasPermissions = permitted,
                    statusMessage = "Bluetooth radio unavailable on this device — use Home Wi-Fi or QR"
                )
            }
            return
        }
        val enabled = runCatching { adapter.isEnabled }.getOrDefault(false)
        val peers = if (permitted && enabled) {
            runCatching {
                adapter.bondedDevices.orEmpty().map { device ->
                    BluetoothPeerInfo(
                        name = device.name?.takeIf { n -> n.isNotBlank() } ?: "Bluetooth Device",
                        address = device.address
                    )
                }.sortedBy { it.name }
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }

        _state.update {
            it.copy(
                isSupported = true,
                isEnabled = enabled,
                hasPermissions = permitted,
                bondedPeers = peers,
                statusMessage = when {
                    !permitted -> "Allow Bluetooth access to sync away from home Wi-Fi"
                    !enabled -> "Turn on Bluetooth to discover nearby partner devices"
                    peers.isEmpty() -> "No paired Bluetooth phones yet · Ready to listen"
                    else -> "${peers.size} paired Bluetooth device${if (peers.size == 1) "" else "s"} available"
                }
            )
        }
    }

    @SuppressLint("MissingPermission")
    fun startListening(
        scope: CoroutineScope,
        outgoingEnvelopeProvider: suspend () -> String,
        onIncomingEnvelope: suspend (String) -> Unit
    ) {
        stop()
        refreshStatus()
        val adapter = bluetoothAdapter
        if (adapter == null || !hasRequiredPermissions() || !adapter.isEnabled) {
            return
        }

        listenJob = scope.launch(Dispatchers.IO) {
            try {
                val server = adapter.listenUsingRfcommWithServiceRecord(SERVICE_NAME, SERVICE_UUID)
                serverSocket = server
                _state.update {
                    it.copy(
                        isListening = true,
                        lastError = null,
                        statusMessage = "Listening nearby over Bluetooth…"
                    )
                }
                while (isActive) {
                    val socket = try {
                        server.accept()
                    } catch (_: Exception) {
                        break
                    }
                    try {
                        _state.update { it.copy(isTransferring = true, statusMessage = "Syncing over Bluetooth…") }
                        val reader = BufferedReader(InputStreamReader(socket.inputStream, Charsets.UTF_8))
                        val writer = PrintWriter(socket.outputStream, true)
                        val incoming = readBoundedLine(reader)
                        val outgoing = outgoingEnvelopeProvider()
                        writer.println(outgoing)
                        writer.flush()
                        if (!incoming.isNullOrBlank()) {
                            onIncomingEnvelope(incoming)
                        }
                        _state.update {
                            it.copy(
                                isTransferring = false,
                                statusMessage = "Synced privately over Bluetooth"
                            )
                        }
                    } finally {
                        runCatching { socket.close() }
                    }
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        isListening = false,
                        isTransferring = false,
                        lastError = "Bluetooth listener stopped: ${e.message ?: "unavailable"}"
                    )
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    suspend fun syncWithPeer(
        peer: BluetoothPeerInfo,
        outgoingEnvelope: String,
        onIncomingEnvelope: suspend (String) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val adapter = bluetoothAdapter ?: error("Bluetooth unavailable")
            require(hasRequiredPermissions()) { "Bluetooth permission required" }
            val device: BluetoothDevice = adapter.getRemoteDevice(peer.address)
            _state.update {
                it.copy(
                    isTransferring = true,
                    lastError = null,
                    statusMessage = "Connecting to ${peer.name} over Bluetooth…"
                )
            }
            device.createRfcommSocketToServiceRecord(SERVICE_UUID).use { socket ->
                socket.connect()
                val writer = PrintWriter(socket.outputStream, true)
                val reader = BufferedReader(InputStreamReader(socket.inputStream, Charsets.UTF_8))
                writer.println(outgoingEnvelope)
                writer.flush()
                val response = readBoundedLine(reader)
                if (!response.isNullOrBlank()) {
                    onIncomingEnvelope(response)
                }
            }
            _state.update {
                it.copy(
                    isTransferring = false,
                    statusMessage = "Synced with ${peer.name} over Bluetooth"
                )
            }
        }.onFailure { err ->
            _state.update {
                it.copy(
                    isTransferring = false,
                    lastError = "Could not connect to ${peer.name}. Make sure OurSafe is open on both phones."
                )
            }
        }
    }

    fun stop() {
        listenJob?.cancel()
        listenJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        _state.update { it.copy(isListening = false, isTransferring = false) }
    }

    private fun readBoundedLine(reader: BufferedReader): String? {
        val sb = StringBuilder()
        while (true) {
            val ch = reader.read()
            if (ch == -1) return if (sb.isEmpty()) null else sb.toString()
            if (ch == '\n'.code) break
            if (ch != '\r'.code) {
                if (sb.length >= MAX_BT_LINE_CHARS) error("Bluetooth sync packet exceeds safety limit")
                sb.append(ch.toChar())
            }
        }
        return sb.toString()
    }

    companion object {
        private const val SERVICE_NAME = "OurSafeVaultSync"
        private const val MAX_BT_LINE_CHARS = 12 * 1024 * 1024
        private val SERVICE_UUID: UUID = UUID.fromString("c7a91c20-5e8b-4a34-9d21-6f3b0c41e821")
    }
}
