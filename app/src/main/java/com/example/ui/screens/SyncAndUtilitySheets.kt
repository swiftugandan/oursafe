package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.model.SecretItem
import com.example.data.model.SyncTransport
import com.example.ui.OurSafeViewModel
import com.example.ui.VaultUiState
import com.example.ui.components.copySecretPrivately
import com.example.sync.QrCameraScanner
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.LocalOurSafeColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveSyncSheet(
    viewModel: OurSafeViewModel,
    uiState: VaultUiState,
    isPairingMode: Boolean,
    singleSecretToShare: SecretItem? = null,
    onDismiss: () -> Unit,
    onPairedOrSynced: () -> Unit
) {
    val context = LocalContext.current
    val extended = LocalOurSafeColors.current
    var selectedTransport by remember {
        mutableStateOf(
            if (singleSecretToShare != null) SyncTransport.QR_CODE
            else uiState.profile.defaultSyncTransport
        )
    }
    var showQrScanner by remember { mutableStateOf(false) }
    var manualCodeInput by remember { mutableStateOf("") }

    val btPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshBluetoothStatus()
        viewModel.startBluetoothListening()
    }

    // Automatically manage Bluetooth lifecycle when switching tabs; Home Wi-Fi is managed by WifiPairingSection
    LaunchedEffect(selectedTransport) {
        when (selectedTransport) {
            SyncTransport.HOME_WIFI -> {
                viewModel.stopBluetoothListening()
            }
            SyncTransport.BLUETOOTH -> {
                viewModel.stopHomeWifiDiscovery()
                viewModel.refreshBluetoothStatus()
                if (viewModel.bluetoothSyncManager.hasRequiredPermissions()) {
                    viewModel.startBluetoothListening()
                }
            }
            SyncTransport.QR_CODE -> {
                viewModel.stopHomeWifiDiscovery()
                viewModel.stopBluetoothListening()
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            viewModel.restorePassiveWifiIfPaired()
            viewModel.stopBluetoothListening()
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = when {
                    singleSecretToShare != null -> "Share \"${singleSecretToShare.title}\""
                    isPairingMode -> "Connect devices"
                    else -> "Sync shared vault"
                },
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface
            )

            // Transport selector defaulting to Shared Home Wi-Fi (LazyRow prevents wrapping on narrow phones)
            if (singleSecretToShare == null) {
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(SyncTransport.entries) { transport ->
                        val selected = selectedTransport == transport
                        FilterChip(
                            selected = selected,
                            onClick = {
                                selectedTransport = transport
                                showQrScanner = false
                                viewModel.setDefaultSyncTransport(transport)
                            },
                            label = {
                                Text(
                                    text = when (transport) {
                                        SyncTransport.HOME_WIFI -> "Home Wi-Fi"
                                        SyncTransport.BLUETOOTH -> "Bluetooth"
                                        SyncTransport.QR_CODE -> "QR Code"
                                    },
                                    maxLines = 1,
                                    softWrap = false
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = when (transport) {
                                        SyncTransport.HOME_WIFI -> Icons.Rounded.Wifi
                                        SyncTransport.BLUETOOTH -> Icons.Rounded.Bluetooth
                                        SyncTransport.QR_CODE -> Icons.Rounded.QrCode2
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            shape = RoundedCornerShape(999.dp),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = extended.primaryPillBg,
                                selectedLabelColor = extended.primaryPillText,
                                selectedLeadingIconColor = extended.primaryPillText
                            ),
                            modifier = Modifier.testTag("sync_tab_${transport.name.lowercase()}")
                        )
                    }
                }
            }

            when (selectedTransport) {
                SyncTransport.HOME_WIFI -> {
                    WifiPairingSection(
                        viewModel = viewModel,
                        uiState = uiState,
                        isPairingMode = isPairingMode,
                        onPairedOrSynced = onPairedOrSynced
                    )
                }

                SyncTransport.BLUETOOTH -> {
                    val bt = uiState.bluetoothState
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = bt.statusMessage,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            bt.lastError?.let { err ->
                                Text(
                                    text = err,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }

                    if (!bt.hasPermissions) {
                        Button(
                            onClick = {
                                val perms = viewModel.bluetoothSyncManager.requiredPermissions()
                                if (perms.isNotEmpty()) {
                                    viewModel.suppressNextAutoLock()
                                    btPermissionLauncher.launch(perms)
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(999.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = extended.primaryPillBg,
                                contentColor = extended.primaryPillText
                            )
                        ) {
                            Text("Allow nearby Bluetooth")
                        }
                    } else if (bt.bondedPeers.isNotEmpty()) {
                        bt.bondedPeers.forEach { peer ->
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(18.dp))
                                    .clickable { viewModel.syncWithBluetoothPeer(peer) },
                                shape = RoundedCornerShape(18.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                            ) {
                                Row(
                                    modifier = Modifier.padding(16.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Rounded.Bluetooth, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(peer.name, style = MaterialTheme.typography.titleMedium)
                                        Text(
                                            "Tap to sync encrypted vault",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Icon(Icons.Rounded.Sync, contentDescription = "Sync")
                                }
                            }
                        }
                    }
                }

                SyncTransport.QR_CODE -> {
                    val qrContent = remember(uiState.profile, uiState.secrets, isPairingMode, singleSecretToShare) {
                        if (isPairingMode && singleSecretToShare == null && !uiState.profile.isPaired) {
                            viewModel.buildPairingQrPayload()
                        } else {
                            viewModel.buildEncryptedSyncQrPayload(singleSecretToShare)
                        }
                    }
                    val qrBitmap = remember(qrContent) {
                        viewModel.syncCodec.generateQrBitmap(qrContent, 640)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = { showQrScanner = false },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp),
                            shape = RoundedCornerShape(999.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                        ) {
                            Icon(Icons.Rounded.QrCode2, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Show my QR", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                        }
                        Button(
                            onClick = { showQrScanner = true },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp),
                            shape = RoundedCornerShape(999.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = extended.primaryPillBg,
                                contentColor = extended.primaryPillText
                            )
                        ) {
                            Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Scan partner", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                        }
                    }

                    if (showQrScanner) {
                        QrCameraScanner(
                            onCodeScanned = { code ->
                                showQrScanner = false
                                viewModel.processScannedOrPastedCode(code, onPaired = onPairedOrSynced)
                            },
                            onBeforePermissionRequest = viewModel::suppressNextAutoLock
                        )
                    } else {
                        if (qrBitmap != null) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(24.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .padding(20.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                // High-contrast pure white quiet zone ensures instant scanning in both light and dark modes
                                Surface(
                                    shape = RoundedCornerShape(20.dp),
                                    color = Color.White,
                                    shadowElevation = 1.dp
                                ) {
                                    Image(
                                        bitmap = qrBitmap.asImageBitmap(),
                                        contentDescription = "Encrypted OurSafe QR code",
                                        modifier = Modifier
                                            .padding(14.dp)
                                            .size(204.dp)
                                    )
                                }
                            }
                            Text(
                                text = if (isPairingMode && !uiState.profile.isPaired) {
                                    "Have your partner scan this QR code to pair your vaults offline."
                                } else {
                                    "AES-256 encrypted payload — only your paired partner's phone can decrypt it."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(20.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                            ) {
                                Text(
                                    text = "Your shared vault is too large for a single QR code. Sync over Home Wi-Fi or Bluetooth, or copy the encrypted packet below.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(18.dp)
                                )
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                copySecretPrivately(context, "OurSafe Encrypted Packet", qrContent)
                                viewModel.showFeedbackMessage("Encrypted packet copied")
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("copy_encrypted_packet_button"),
                            shape = RoundedCornerShape(999.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                        ) {
                            Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Copy encrypted packet")
                        }
                    }

                    // Paste encrypted packet option for manual offline import
                    OutlinedTextField(
                        value = manualCodeInput,
                        onValueChange = { manualCodeInput = it },
                        label = { Text("Or paste partner's OurSafe packet") },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (manualCodeInput.isNotBlank()) {
                        Button(
                            onClick = {
                                viewModel.processScannedOrPastedCode(manualCodeInput, onPaired = onPairedOrSynced)
                                manualCodeInput = ""
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(999.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = extended.primaryPillBg,
                                contentColor = extended.primaryPillText
                            )
                        ) {
                            Text("Import encrypted packet")
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VerifyDevicesSheet(
    uiState: VaultUiState,
    onDismiss: () -> Unit
) {
    val profile = uiState.profile
    val extended = LocalOurSafeColors.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.VerifiedUser,
                contentDescription = null,
                tint = extended.trustGreen,
                modifier = Modifier.size(48.dp)
            )
            Text(
                text = "Verify devices",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "Compare this safety code with ${profile.partnerName}'s phone. If all six groups match, your connection is verified.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = profile.partnerFingerprint,
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    if (profile.pairedDevices.isNotEmpty()) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            profile.pairedDevices.forEach { device ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Rounded.CheckCircle,
                                        contentDescription = null,
                                        tint = extended.trustGreen,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "${device.deviceName} (${device.ownerName})",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Pair a partner phone to confirm mutual trust",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
            Button(
                onClick = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                shape = RoundedCornerShape(999.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = extended.primaryPillBg,
                    contentColor = extended.primaryPillText
                )
            ) {
                Text("Done")
            }
            Spacer(modifier = Modifier.height(10.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecoveryOptionsSheet(
    recoveryCode: String,
    onRestoreKey: (String) -> Boolean,
    onCopied: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val extended = LocalOurSafeColors.current
    var restoreInput by remember { mutableStateOf("") }
    var restoreError by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "Recovery key",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "Write down this 256-bit recovery key and store it somewhere safe. You can use it to reconnect a replacement phone without a cloud account.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Text(
                    text = recoveryCode,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Medium
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(16.dp)
                )
            }

            OutlinedButton(
                onClick = {
                    copySecretPrivately(context, "OurSafe Recovery Key", recoveryCode)
                    onCopied()
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(999.dp)
            ) {
                Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Copy recovery key")
            }

            OutlinedTextField(
                value = restoreInput,
                onValueChange = {
                    restoreInput = it
                    restoreError = null
                },
                label = { Text("Restore existing recovery key") },
                placeholder = { Text("Paste key from paper kit") },
                isError = restoreError != null,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            )
            restoreError?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            if (restoreInput.isNotBlank()) {
                Button(
                    onClick = {
                        if (onRestoreKey(restoreInput)) {
                            onDismiss()
                        } else {
                            restoreError = "Invalid recovery key format. Double-check every character."
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = extended.primaryPillBg,
                        contentColor = extended.primaryPillText
                    )
                ) {
                    Text("Restore vault key")
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VaultProfileSheet(
    uiState: VaultUiState,
    onSaveProfile: (
        ownerName: String,
        ownerInitials: String,
        partnerName: String,
        partnerInitials: String,
        trustedHomeNetwork: String
    ) -> Unit,
    onDismiss: () -> Unit
) {
    val profile = uiState.profile
    val extended = LocalOurSafeColors.current
    var ownerName by remember { mutableStateOf(profile.ownerName) }
    var ownerInitials by remember { mutableStateOf(profile.ownerInitials) }
    var partnerName by remember { mutableStateOf(profile.partnerName) }
    var partnerInitials by remember { mutableStateOf(profile.partnerInitials) }
    var homeNetwork by remember { mutableStateOf(profile.trustedHomeNetwork) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Vault profile",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "Customize display names, initials, and your home Wi-Fi label.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = ownerName,
                    onValueChange = { ownerName = it },
                    label = { Text("Your name") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.weight(1.7f)
                )
                OutlinedTextField(
                    value = ownerInitials,
                    onValueChange = { ownerInitials = it.take(2) },
                    label = { Text("Initials") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.weight(1f)
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = partnerName,
                    onValueChange = { partnerName = it },
                    label = { Text("Partner name") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.weight(1.7f)
                )
                OutlinedTextField(
                    value = partnerInitials,
                    onValueChange = { partnerInitials = it.take(2) },
                    label = { Text("Initials") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.weight(1f)
                )
            }

            OutlinedTextField(
                value = homeNetwork,
                onValueChange = { homeNetwork = it },
                label = { Text("Trusted home Wi-Fi name") },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(6.dp))

            Button(
                onClick = {
                    onSaveProfile(ownerName, ownerInitials, partnerName, partnerInitials, homeNetwork)
                    onDismiss()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag("save_profile_button"),
                shape = RoundedCornerShape(999.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = extended.primaryPillBg,
                    contentColor = extended.primaryPillText
                )
            ) {
                Text("Save profile")
            }
            Spacer(modifier = Modifier.height(10.dp))
        }
    }
}
