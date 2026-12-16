package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Pin
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.sync.DiscoveredLanPeer
import com.example.sync.HomeNetworkState
import com.example.sync.QrCameraScanner
import com.example.ui.OurSafeViewModel
import com.example.ui.VaultUiState
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.LocalOurSafeColors
import kotlinx.coroutines.delay

private enum class WifiPairingRole {
    SHOW_CODE,
    JOIN_PARTNER
}

@Composable
fun WifiPairingSection(
    viewModel: OurSafeViewModel,
    uiState: VaultUiState,
    isPairingMode: Boolean,
    onPairedOrSynced: () -> Unit
) {
    val lan = uiState.homeNetworkState
    val extended = LocalOurSafeColors.current
    var showPairingFlow by remember(isPairingMode, uiState.profile.isPaired) {
        mutableStateOf(isPairingMode || !uiState.profile.isPaired)
    }
    var pairingRole by remember { mutableStateOf(WifiPairingRole.SHOW_CODE) }

    // Ensure the host pairing session is active whenever pairing flow is visible
    LaunchedEffect(showPairingFlow) {
        viewModel.startHomeWifiDiscovery(allowPairingHost = showPairingFlow)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Compact Wi-Fi status pill
        WifiConnectionBanner(
            lan = lan,
            trustedNetwork = uiState.profile.trustedHomeNetwork,
            onRetryWifi = { viewModel.startHomeWifiDiscovery(allowPairingHost = showPairingFlow) }
        )

        if (!showPairingFlow) {
            // Streamlined one-tap Home Wi-Fi sync for already-paired couples
            PairedWifiSyncContent(
                lan = lan,
                partnerName = uiState.profile.partnerName,
                onSyncPeer = { peer -> viewModel.syncWithHomeWifiPeer(peer, forceFullSync = false) },
                onForceSync = { viewModel.forceSyncNow() },
                onRescan = { viewModel.startHomeWifiDiscovery(allowPairingHost = false) },
                onStartPairFlow = { showPairingFlow = true }
            )
        } else {
            // Guided two-role Wi-Fi pairing: Show code (QR + PIN) vs Join partner (Scan QR or enter PIN)
            PairingRoleSegmentedToggle(
                selectedRole = pairingRole,
                onSelectRole = { pairingRole = it }
            )

            when (pairingRole) {
                WifiPairingRole.SHOW_CODE -> {
                    HostPairingCodeCard(
                        viewModel = viewModel,
                        uiState = uiState,
                        lan = lan,
                        onPairedDone = onPairedOrSynced
                    )
                }

                WifiPairingRole.JOIN_PARTNER -> {
                    JoinPartnerWifiContent(
                        viewModel = viewModel,
                        lan = lan,
                        onPairedSuccess = onPairedOrSynced
                    )
                }
            }

            if (uiState.profile.isPaired && lan.lastPairedPartnerName == null) {
                TextButton(
                    onClick = { showPairingFlow = false },
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .testTag("wifi_back_to_sync_button")
                ) {
                    Text("Back to quick Wi-Fi sync")
                }
            }
        }
    }
}

@Composable
private fun WifiConnectionBanner(
    lan: HomeNetworkState,
    trustedNetwork: String,
    onRetryWifi: () -> Unit
) {
    val extended = LocalOurSafeColors.current
    val isConnected = lan.isOnWifi
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = if (isConnected) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
        border = BorderStroke(
            1.dp,
            if (isConnected) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.error.copy(alpha = 0.4f)
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(
                        if (isConnected) extended.trustGreen.copy(alpha = 0.16f)
                        else MaterialTheme.colorScheme.error.copy(alpha = 0.14f)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isConnected) Icons.Rounded.Wifi else Icons.Rounded.WifiOff,
                    contentDescription = null,
                    tint = if (isConnected) extended.trustGreen else MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(18.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (isConnected) "Home Wi-Fi ready" else "Wi-Fi not connected",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = if (isConnected) {
                        val endpointPart = lan.localIpAddress?.let { ip ->
                            if (lan.pairingSession != null && lan.hostingPort > 0) " · $ip:${lan.hostingPort}" else " · $ip"
                        }.orEmpty()
                        "$trustedNetwork$endpointPart"
                    } else {
                        "Connect both phones to the same Wi-Fi network"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!isConnected) {
                TextButton(
                    onClick = onRetryWifi,
                    modifier = Modifier.testTag("wifi_retry_button")
                ) {
                    Text("Retry")
                }
            }
        }
    }
}

@Composable
private fun PairingRoleSegmentedToggle(
    selectedRole: WifiPairingRole,
    onSelectRole: (WifiPairingRole) -> Unit
) {
    val extended = LocalOurSafeColors.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            RolePillOption(
                title = "Show code",
                icon = Icons.Rounded.QrCode2,
                selected = selectedRole == WifiPairingRole.SHOW_CODE,
                selectedBg = extended.primaryPillBg,
                selectedFg = extended.primaryPillText,
                onClick = { onSelectRole(WifiPairingRole.SHOW_CODE) },
                modifier = Modifier
                    .weight(1f)
                    .testTag("wifi_role_show_code")
            )
            RolePillOption(
                title = "Join partner",
                icon = Icons.Rounded.QrCodeScanner,
                selected = selectedRole == WifiPairingRole.JOIN_PARTNER,
                selectedBg = extended.primaryPillBg,
                selectedFg = extended.primaryPillText,
                onClick = { onSelectRole(WifiPairingRole.JOIN_PARTNER) },
                modifier = Modifier
                    .weight(1f)
                    .testTag("wifi_role_join_partner")
            )
        }
    }
}

@Composable
private fun RolePillOption(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    selectedBg: Color,
    selectedFg: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) selectedBg else Color.Transparent)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) selectedFg else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(17.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) selectedFg else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
private fun HostPairingCodeCard(
    viewModel: OurSafeViewModel,
    uiState: VaultUiState,
    lan: HomeNetworkState,
    onPairedDone: () -> Unit
) {
    val extended = LocalOurSafeColors.current
    val session = lan.pairingSession

    // Celebration card when partner completes pairing against this host!
    if (lan.lastPairedPartnerName != null) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            color = extended.trustGreen.copy(alpha = 0.12f),
            border = BorderStroke(1.dp, extended.trustGreen.copy(alpha = 0.35f))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = "Paired",
                    tint = extended.trustGreen,
                    modifier = Modifier.size(44.dp)
                )
                Text(
                    text = "Paired with ${lan.lastPairedPartnerName}",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = "Both phones now share a private encrypted connection over your home Wi-Fi.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(4.dp))
                Button(
                    onClick = onPairedDone,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("wifi_pairing_done_button"),
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = extended.primaryPillBg,
                        contentColor = extended.primaryPillText
                    )
                ) {
                    Text("Done")
                }
            }
        }
        return
    }

    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(session?.expiresAtMillis) {
        while (session != null) {
            nowMillis = System.currentTimeMillis()
            if (nowMillis >= session.expiresAtMillis) break
            delay(1_000L)
        }
    }

    val remainingSeconds = session?.let { ((it.expiresAtMillis - nowMillis) / 1000L).coerceAtLeast(0L) } ?: 0L
    val isExpired = session != null && remainingSeconds == 0L

    val wifiQrPayload = remember(lan.localIpAddress, lan.hostingPort, session?.pairingPin, uiState.profile) {
        viewModel.buildWifiPairingQrPayload()
    }
    val qrBitmap = remember(wifiQrPayload) {
        wifiQrPayload?.let { viewModel.syncCodec.generateQrBitmap(it, 640) }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "On your partner's phone, open Join partner and scan this QR code",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )

            // Crisp pure-white QR quiet zone for instant camera recognition
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = Color.White,
                shadowElevation = 1.dp
            ) {
                Box(
                    modifier = Modifier
                        .padding(14.dp)
                        .size(188.dp),
                    contentAlignment = Alignment.Center
                ) {
                    when {
                        !lan.isOnWifi -> {
                            Icon(
                                imageVector = Icons.Rounded.WifiOff,
                                contentDescription = "Wi-Fi unavailable",
                                tint = Color(0xFF8A8E8B),
                                modifier = Modifier.size(48.dp)
                            )
                        }
                        isExpired -> {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "Code expired",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = Color(0xFF1A1C1B)
                                )
                                Button(
                                    onClick = { viewModel.regenerateWifiPairingCode() },
                                    shape = RoundedCornerShape(999.dp)
                                ) {
                                    Text("New code")
                                }
                            }
                        }
                        qrBitmap != null -> {
                            Image(
                                bitmap = qrBitmap.asImageBitmap(),
                                contentDescription = "Home Wi-Fi pairing QR code",
                                modifier = Modifier.size(188.dp)
                            )
                        }
                        else -> {
                            CircularProgressIndicator(
                                modifier = Modifier.size(28.dp),
                                strokeWidth = 2.5.dp,
                                color = Color(0xFF1A1C1B)
                            )
                        }
                    }
                }
            }

            // Divider + 6-digit Pairing PIN
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                HorizontalDivider(modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.outline)
                Text(
                    text = "OR ENTER 6-DIGIT PIN",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                HorizontalDivider(modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.outline)
            }

            val pinDigits = (session?.pairingPin ?: "------").take(6)
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.testTag("wifi_host_pairing_pin")
            ) {
                pinDigits.forEachIndexed { idx, ch ->
                    if (idx == 3) {
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                    ) {
                        Box(
                            modifier = Modifier
                                .width(40.dp)
                                .height(48.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = ch.toString(),
                                style = MaterialTheme.typography.titleLarge.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontWeight = FontWeight.Bold
                                ),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }

            // Countdown + status + New code action
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    if (lan.isOnWifi && !isExpired) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    val mins = remainingSeconds / 60
                    val secs = remainingSeconds % 60
                    val statusText = when {
                        !lan.isOnWifi -> "Waiting for Wi-Fi"
                        lan.isPairingInProgress -> "Confirming with partner…"
                        isExpired -> "Pairing code expired"
                        else -> "Waiting · %d:%02d".format(mins, secs)
                    }
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                TextButton(
                    onClick = { viewModel.regenerateWifiPairingCode() },
                    enabled = lan.isOnWifi,
                    modifier = Modifier.testTag("wifi_regenerate_pin_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("New code")
                }
            }

            lan.lastError?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun JoinPartnerWifiContent(
    viewModel: OurSafeViewModel,
    lan: HomeNetworkState,
    onPairedSuccess: () -> Unit
) {
    val extended = LocalOurSafeColors.current
    var showScanner by remember { mutableStateOf(false) }
    var selectedPeer by remember { mutableStateOf<DiscoveredLanPeer?>(null) }
    var pinInput by remember { mutableStateOf("") }
    var pinError by remember { mutableStateOf<String?>(null) }
    var showManualAddress by remember { mutableStateOf(false) }
    var manualHostPort by remember { mutableStateOf("") }

    // Auto-select the first discovered partner phone so typing the PIN takes zero extra taps
    LaunchedEffect(lan.discoveredPeers) {
        val current = selectedPeer
        if (current == null || lan.discoveredPeers.none { it.serviceName == current.serviceName }) {
            selectedPeer = lan.discoveredPeers.firstOrNull()
        }
    }

    fun submitPinPairing(host: String, port: Int, pin: String) {
        if (pin.length != 6 || lan.isPairingInProgress) return
        pinError = null
        viewModel.pairWithHomeWifiUsingPin(
            hostAddress = host,
            port = port,
            pairingPin = pin
        ) { result ->
            result.onSuccess {
                pinInput = ""
                onPairedSuccess()
            }.onFailure { err ->
                pinError = err.message ?: "Could not finish pairing. Check the PIN and try again."
                pinInput = ""
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Primary fast path: Scan partner's Wi-Fi Pairing QR
        Button(
            onClick = { showScanner = !showScanner },
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .testTag("wifi_scan_qr_button"),
            shape = RoundedCornerShape(999.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = extended.primaryPillBg,
                contentColor = extended.primaryPillText
            )
        ) {
            Icon(
                imageVector = Icons.Rounded.QrCodeScanner,
                contentDescription = null,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = if (showScanner) "Close QR scanner" else "Scan partner's Wi-Fi QR",
                style = MaterialTheme.typography.labelLarge
            )
        }

        AnimatedVisibility(
            visible = showScanner,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            QrCameraScanner(
                onCodeScanned = { rawCode ->
                    showScanner = false
                    pinError = null
                    viewModel.processScannedOrPastedCode(rawCode, onPaired = onPairedSuccess)
                },
                onBeforePermissionRequest = viewModel::suppressNextAutoLock
            )
        }

        // Divider between QR scan and PIN finish
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            HorizontalDivider(modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.outline)
            Text(
                text = "OR FINISH WITH 6-DIGIT PIN",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            HorizontalDivider(modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.outline)
        }

        // Discovered phones on Home Wi-Fi
        if (lan.discoveredPeers.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                lan.discoveredPeers.forEach { peer ->
                    val isSelected = selectedPeer?.serviceName == peer.serviceName
                    Surface(
                        onClick = {
                            selectedPeer = peer
                            pinError = null
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("wifi_peer_${peer.serviceName}"),
                        shape = RoundedCornerShape(18.dp),
                        color = if (isSelected) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface,
                        border = BorderStroke(
                            width = if (isSelected) 1.5.dp else 1.dp,
                            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                        )
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Wifi,
                                contentDescription = null,
                                tint = extended.trustGreen
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(peer.displayName, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = "Ready on home Wi-Fi · Tap to enter PIN",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = "Selected",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Inline 6-digit PIN entry card for the selected partner device
            val activePeer = selectedPeer
            if (activePeer != null) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.Pin,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Enter 6-digit PIN from ${activePeer.displayName}",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }

                        SixDigitPinBoxesInput(
                            value = pinInput,
                            onValueChange = { next ->
                                pinError = null
                                pinInput = next
                                if (next.length == 6) {
                                    submitPinPairing(activePeer.hostAddress, activePeer.port, next)
                                }
                            },
                            enabled = !lan.isPairingInProgress
                        )

                        pinError?.let { err ->
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                textAlign = TextAlign.Center
                            )
                        }

                        Button(
                            onClick = { submitPinPairing(activePeer.hostAddress, activePeer.port, pinInput) },
                            enabled = pinInput.length == 6 && !lan.isPairingInProgress,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("wifi_finish_pin_pairing_button"),
                            shape = RoundedCornerShape(999.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = extended.primaryPillBg,
                                contentColor = extended.primaryPillText
                            )
                        ) {
                            if (lan.isPairingInProgress) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = extended.primaryPillText
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Confirming PIN…")
                            } else {
                                Icon(Icons.Rounded.Link, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Finish pairing")
                            }
                        }
                    }
                }
            }
        } else {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (lan.isDiscovering) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                        }
                        Text(
                            text = "Looking for your partner's phone on home Wi-Fi…",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Text(
                        text = "Ask your partner to open Show code on the same Wi-Fi, or scan their QR code above to connect immediately.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedButton(
                        onClick = { viewModel.startHomeWifiDiscovery(allowPairingHost = true) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Search Wi-Fi again")
                    }
                }
            }
        }

        // Optional manual IP:Port + PIN fallback if a router blocks mDNS multicast
        TextButton(
            onClick = { showManualAddress = !showManualAddress },
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .testTag("wifi_manual_address_toggle")
        ) {
            Text("Can't see partner's phone? Enter Wi-Fi address")
            Spacer(modifier = Modifier.width(4.dp))
            Icon(
                imageVector = if (showManualAddress) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
        }

        AnimatedVisibility(
            visible = showManualAddress,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = manualHostPort,
                        onValueChange = {
                            manualHostPort = it
                            pinError = null
                        },
                        label = { Text("Partner Wi-Fi address (IP:port)") },
                        placeholder = { Text("192.168.1.42:49152") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    SixDigitPinBoxesInput(
                        value = pinInput,
                        onValueChange = {
                            pinError = null
                            pinInput = it
                        },
                        enabled = !lan.isPairingInProgress
                    )
                    pinError?.let { err ->
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    Button(
                        onClick = {
                            val parts = manualHostPort.trim().split(":")
                            val host = parts.getOrNull(0).orEmpty().trim()
                            val port = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: -1
                            if (host.isBlank() || port !in 1024..65535) {
                                pinError = "Enter your partner's local IP and port (for example 192.168.1.24:49152)."
                            } else {
                                submitPinPairing(host, port, pinInput)
                            }
                        },
                        enabled = manualHostPort.isNotBlank() && pinInput.length == 6 && !lan.isPairingInProgress,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = extended.primaryPillBg,
                            contentColor = extended.primaryPillText
                        )
                    ) {
                        Text("Pair with address & PIN")
                    }
                }
            }
        }
    }
}

@Composable
private fun SixDigitPinBoxesInput(
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean
) {
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center
    ) {
        BasicTextField(
            value = value,
            onValueChange = { raw ->
                val digits = raw.filter { it.isDigit() }.take(6)
                onValueChange(digits)
            },
            enabled = enabled,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            cursorBrush = SolidColor(Color.Transparent),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("wifi_pin_input_field"),
            decorationBox = { innerTextField ->
                Box(contentAlignment = Alignment.Center) {
                    // Keep BasicTextField interactive while rendering crisp digit tiles
                    Box(modifier = Modifier.alpha(0f)) {
                        innerTextField()
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        repeat(6) { idx ->
                            if (idx == 3) {
                                Spacer(modifier = Modifier.width(6.dp))
                            }
                            val char = value.getOrNull(idx)?.toString().orEmpty()
                            val isCurrent = idx == value.length && enabled
                            Box(
                                modifier = Modifier
                                    .width(42.dp)
                                    .height(50.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.surface)
                                    .border(
                                        width = if (isCurrent) 2.dp else 1.dp,
                                        color = when {
                                            isCurrent -> MaterialTheme.colorScheme.primary
                                            char.isNotEmpty() -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                                            else -> MaterialTheme.colorScheme.outline
                                        },
                                        shape = RoundedCornerShape(12.dp)
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = char,
                                    style = MaterialTheme.typography.titleLarge.copy(
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontWeight = FontWeight.Bold
                                    ),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }
        )
    }
}

@Composable
private fun PairedWifiSyncContent(
    lan: HomeNetworkState,
    partnerName: String,
    onSyncPeer: (DiscoveredLanPeer) -> Unit,
    onForceSync: () -> Unit,
    onRescan: () -> Unit,
    onStartPairFlow: () -> Unit
) {
    val extended = LocalOurSafeColors.current
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (lan.discoveredPeers.isNotEmpty()) {
            Text(
                text = "Tap to sync on home Wi-Fi",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            lan.discoveredPeers.forEach { peer ->
                Surface(
                    onClick = { onSyncPeer(peer) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Wifi,
                            contentDescription = null,
                            tint = extended.trustGreen
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(peer.displayName, style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = "Connected on your local Wi-Fi · Fast delta sync",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (lan.isTransferring) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(Icons.Rounded.Sync, contentDescription = "Sync now")
                        }
                    }
                }
            }
        } else {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (lan.isDiscovering) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                    }
                    Text(
                        text = "Open OurSafe on $partnerName's phone on the same Wi-Fi, and it will appear here automatically.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        lan.lastError?.let { err ->
            Text(
                text = err,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }

        Button(
            onClick = onForceSync,
            enabled = !lan.isTransferring,
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .testTag("wifi_force_full_sync_button"),
            shape = RoundedCornerShape(999.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = extended.primaryPillBg,
                contentColor = extended.primaryPillText
            )
        ) {
            if (lan.isTransferring) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = extended.primaryPillText
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Syncing…",
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            } else {
                Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Force sync now",
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = onRescan,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
                contentPadding = PaddingValues(horizontal = 12.dp),
                shape = RoundedCornerShape(999.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Scan Wi-Fi", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
            }
            OutlinedButton(
                onClick = onStartPairFlow,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("wifi_pair_new_device_button"),
                contentPadding = PaddingValues(horizontal = 12.dp),
                shape = RoundedCornerShape(999.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Icon(Icons.Rounded.QrCode2, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Pair device", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
