package com.example.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.R
import com.example.data.model.SecretCategory
import com.example.data.model.SecretItem
import com.example.ui.components.OurSafeLogoMark
import com.example.ui.screens.AddEditSecretScreen
import com.example.ui.screens.BrowseScreen
import com.example.ui.screens.ConnectPhonesScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.LiveSyncSheet
import com.example.ui.screens.RecoveryOptionsSheet
import com.example.ui.screens.SecretDetailScreen
import com.example.ui.screens.SecurityScreen
import com.example.ui.screens.VaultLockScreen
import com.example.ui.screens.VaultPinMode
import com.example.ui.screens.VaultProfileSheet
import com.example.ui.screens.VerifyDevicesSheet
import com.example.ui.screens.WelcomeScreen
import com.example.ui.theme.LocalOurSafeColors
import kotlinx.coroutines.launch

object OurSafeRoutes {
    const val WELCOME = "welcome"
    const val CONNECT = "connect"
    const val HOME = "home"
    const val BROWSE = "browse"
    const val SECURITY = "security"
    const val SECRET_DETAIL = "secret_detail/{secretId}"
    const val ADD_SECRET = "add_secret?category={category}&editId={editId}"

    fun secretDetail(id: String) = "secret_detail/$id"
    fun addSecret(category: SecretCategory? = null, editId: String? = null): String {
        val cat = category?.name ?: SecretCategory.HOME_WIFI.name
        val edit = editId.orEmpty()
        return "add_secret?category=$cat&editId=$edit"
    }
}

private enum class TopDestination(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    HOME(OurSafeRoutes.HOME, R.string.nav_home, Icons.Rounded.Home, Icons.Outlined.Home),
    BROWSE(OurSafeRoutes.BROWSE, R.string.nav_browse, Icons.Rounded.Search, Icons.Outlined.Search),
    SECURITY(OurSafeRoutes.SECURITY, R.string.nav_security, Icons.Rounded.Shield, Icons.Outlined.Shield)
}

@Composable
fun OurSafeApp(
    viewModel: OurSafeViewModel = viewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val isVaultUnlocked by viewModel.isVaultUnlocked.collectAsStateWithLifecycle()
    val pendingIncomingDraft by viewModel.pendingIncomingDraft.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    val extended = LocalOurSafeColors.current
    var showChangePinScreen by remember { mutableStateOf(false) }

    LaunchedEffect(uiState.syncFeedbackMessage) {
        val message = uiState.syncFeedbackMessage
        if (!message.isNullOrBlank()) {
            snackbarHostState.showSnackbar(message)
            viewModel.clearSyncFeedback()
        }
    }

    if (!uiState.isInitialized) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
            contentAlignment = Alignment.Center
        ) {
            OurSafeLogoMark(
                modifier = Modifier.size(width = 72.dp, height = 40.dp),
                color = MaterialTheme.colorScheme.primary
            )
        }
        return
    }

    val needsInitialPinSetup = (uiState.profile.hasCompletedOnboarding || pendingIncomingDraft != null) &&
        !uiState.profile.hasPinLock
    val needsPinUnlock = uiState.profile.hasPinLock && !isVaultUnlocked

    if (needsInitialPinSetup) {
        VaultLockScreen(
            mode = VaultPinMode.CREATE_PIN,
            isBiometricEnabled = false,
            lockoutUntilMillis = 0L,
            onVerifyPin = { false },
            onSaveNewPin = { pin, enableBiometric ->
                viewModel.saveNewVaultPin(
                    pin = pin,
                    enableBiometric = enableBiometric,
                    isChanging = false
                )
            },
            onBiometricUnlocked = {}
        )
        return
    }

    if (needsPinUnlock) {
        VaultLockScreen(
            mode = VaultPinMode.UNLOCK,
            isBiometricEnabled = uiState.profile.isBiometricEnabled,
            lockoutUntilMillis = uiState.profile.pinLockoutUntilMillis,
            onVerifyPin = viewModel::verifyPinAndUnlock,
            onSaveNewPin = { _, _ -> },
            onBiometricUnlocked = viewModel::unlockViaBiometric
        )
        return
    }

    val navController = rememberNavController()
    val startDestination = remember(uiState.isInitialized) {
        if (uiState.profile.hasCompletedOnboarding || pendingIncomingDraft != null) {
            OurSafeRoutes.HOME
        } else {
            OurSafeRoutes.WELCOME
        }
    }
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    LaunchedEffect(uiState.isInitialized, isVaultUnlocked, pendingIncomingDraft) {
        val draft = pendingIncomingDraft
        if (uiState.isInitialized && isVaultUnlocked && draft != null && currentRoute != OurSafeRoutes.ADD_SECRET) {
            navController.navigate(OurSafeRoutes.addSecret(category = draft.category)) {
                launchSingleTop = true
            }
        }
    }

    // Keep passive local Wi-Fi listener ready while the vault is unlocked & paired
    LaunchedEffect(uiState.isInitialized, isVaultUnlocked, uiState.profile.isPaired) {
        if (uiState.isInitialized && isVaultUnlocked && uiState.profile.isPaired) {
            viewModel.ensurePassiveWifiListener()
        }
    }
    val showTopLevelNav = currentRoute in setOf(
        OurSafeRoutes.HOME,
        OurSafeRoutes.BROWSE,
        OurSafeRoutes.SECURITY
    )

    var showSyncSheet by remember { mutableStateOf(false) }
    var syncSheetPairingMode by remember { mutableStateOf(false) }
    var singleSecretQr by remember { mutableStateOf<SecretItem?>(null) }
    var showVerifySheet by remember { mutableStateOf(false) }
    var showRecoverySheet by remember { mutableStateOf(false) }
    var showProfileSheet by remember { mutableStateOf(false) }

    fun navigateTopLevel(route: String) {
        navController.navigate(route) {
            popUpTo(OurSafeRoutes.HOME) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavigationRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = {
                SnackbarHost(hostState = snackbarHostState) { data ->
                    Snackbar(
                        snackbarData = data,
                        shape = RoundedCornerShape(16.dp),
                        containerColor = extended.primaryPillBg,
                        contentColor = extended.primaryPillText,
                        actionColor = MaterialTheme.colorScheme.secondary
                    )
                }
            },
            bottomBar = {
                if (showTopLevelNav && !useNavigationRail) {
                    Column {
                        HorizontalDivider(
                            thickness = 1.dp,
                            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)
                        )
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surface,
                            tonalElevation = 0.dp
                        ) {
                            TopDestination.entries.forEach { dest ->
                                val selected = currentRoute == dest.route
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = {
                                        if (dest == TopDestination.BROWSE) {
                                            viewModel.setCategoryFilter(null)
                                        }
                                        navigateTopLevel(dest.route)
                                    },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                            contentDescription = stringResource(dest.labelRes)
                                        )
                                    },
                                    label = {
                                        Text(
                                            text = stringResource(dest.labelRes),
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = MaterialTheme.colorScheme.onBackground,
                                        selectedTextColor = MaterialTheme.colorScheme.onBackground,
                                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        indicatorColor = MaterialTheme.colorScheme.surfaceVariant
                                    ),
                                    modifier = Modifier.testTag("nav_${dest.name.lowercase()}")
                                )
                            }
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (showTopLevelNav && useNavigationRail) {
                    NavigationRail(
                        modifier = Modifier.fillMaxHeight(),
                        containerColor = MaterialTheme.colorScheme.surface
                    ) {
                        TopDestination.entries.forEach { dest ->
                            val selected = currentRoute == dest.route
                            NavigationRailItem(
                                selected = selected,
                                onClick = {
                                    if (dest == TopDestination.BROWSE) {
                                        viewModel.setCategoryFilter(null)
                                    }
                                    navigateTopLevel(dest.route)
                                },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = stringResource(dest.labelRes)
                                    )
                                },
                                label = { Text(stringResource(dest.labelRes)) },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.onBackground,
                                    selectedTextColor = MaterialTheme.colorScheme.onBackground,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    indicatorColor = MaterialTheme.colorScheme.surfaceVariant
                                ),
                                modifier = Modifier.testTag("rail_${dest.name.lowercase()}")
                            )
                        }
                    }
                    VerticalDivider(
                        thickness = 1.dp,
                        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)
                    )
                }

                NavHost(
                    navController = navController,
                    startDestination = startDestination,
                    enterTransition = {
                        fadeIn(animationSpec = tween(220)) +
                            slideInHorizontally(animationSpec = tween(220)) { it / 18 }
                    },
                    exitTransition = {
                        fadeOut(animationSpec = tween(180))
                    },
                    popEnterTransition = {
                        fadeIn(animationSpec = tween(200)) +
                            slideInHorizontally(animationSpec = tween(200)) { -it / 18 }
                    },
                    popExitTransition = {
                        fadeOut(animationSpec = tween(180)) +
                            slideOutHorizontally(animationSpec = tween(180)) { it / 16 }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    composable(OurSafeRoutes.WELCOME) {
                        WelcomeScreen(
                            onGetStarted = { navController.navigate(OurSafeRoutes.CONNECT) }
                        )
                    }

                    composable(OurSafeRoutes.CONNECT) {
                        ConnectPhonesScreen(
                            onBack = { navController.popBackStack() },
                            onOpenLiveConnect = {
                                singleSecretQr = null
                                syncSheetPairingMode = true
                                showSyncSheet = true
                            },
                            onLoadStarterVault = {
                                viewModel.loadStarterVault {
                                    navController.navigate(OurSafeRoutes.HOME) {
                                        popUpTo(OurSafeRoutes.WELCOME) { inclusive = true }
                                    }
                                }
                            },
                            onStartEmptyVault = {
                                viewModel.startEmptyVault {
                                    navController.navigate(OurSafeRoutes.HOME) {
                                        popUpTo(OurSafeRoutes.WELCOME) { inclusive = true }
                                    }
                                }
                            }
                        )
                    }

                    composable(OurSafeRoutes.HOME) {
                        HomeScreen(
                            uiState = uiState,
                            onOpenMenu = { showProfileSheet = true },
                            onCategoryClick = { category ->
                                val itemsInCategory = uiState.secrets.filter { it.category == category }
                                if (itemsInCategory.size == 1) {
                                    navController.navigate(OurSafeRoutes.secretDetail(itemsInCategory.first().id))
                                } else {
                                    viewModel.setCategoryFilter(category)
                                    viewModel.setSearchQuery("")
                                    navigateTopLevel(OurSafeRoutes.BROWSE)
                                }
                            },
                            onAddSecretClick = {
                                navController.navigate(OurSafeRoutes.addSecret())
                            },
                            onSyncPillClick = {
                                singleSecretQr = null
                                syncSheetPairingMode = !uiState.profile.isPaired
                                showSyncSheet = true
                            },
                            onForceSyncClick = {
                                viewModel.forceSyncNow(
                                    onNeedsManualSheet = {
                                        singleSecretQr = null
                                        syncSheetPairingMode = !uiState.profile.isPaired
                                        showSyncSheet = true
                                    }
                                )
                            }
                        )
                    }

                    composable(OurSafeRoutes.BROWSE) {
                        BrowseScreen(
                            uiState = uiState,
                            onQueryChange = viewModel::setSearchQuery,
                            onScopeChange = viewModel::setScopeFilter,
                            onCategoryChange = viewModel::setCategoryFilter,
                            onSecretClick = { id ->
                                navController.navigate(OurSafeRoutes.secretDetail(id))
                            },
                            onAddSecretClick = { cat ->
                                navController.navigate(OurSafeRoutes.addSecret(category = cat))
                            }
                        )
                    }

                    composable(OurSafeRoutes.SECURITY) {
                        SecurityScreen(
                            uiState = uiState,
                            currentDeviceName = viewModel.deviceDisplayName,
                            onOpenSyncSheet = {
                                singleSecretQr = null
                                syncSheetPairingMode = !uiState.profile.isPaired
                                showSyncSheet = true
                            },
                            onForceSyncNow = {
                                viewModel.forceSyncNow(
                                    onNeedsManualSheet = {
                                        singleSecretQr = null
                                        syncSheetPairingMode = !uiState.profile.isPaired
                                        showSyncSheet = true
                                    }
                                )
                            },
                            onPairNewDevice = {
                                singleSecretQr = null
                                syncSheetPairingMode = true
                                showSyncSheet = true
                            },
                            onRefreshDevicesStatus = viewModel::refreshNearbyDevicesStatus,
                            onSyncPairedDevice = { device ->
                                viewModel.syncPairedDeviceNow(device) {
                                    singleSecretQr = null
                                    syncSheetPairingMode = false
                                    showSyncSheet = true
                                }
                            },
                            onRenewPairedDeviceKey = { device ->
                                viewModel.renewPairedDeviceKey(device) {
                                    singleSecretQr = null
                                    syncSheetPairingMode = true
                                    showSyncSheet = true
                                }
                            },
                            onRevokePairedDevice = viewModel::revokePairedDevice,
                            onOpenVerifyDevices = { showVerifySheet = true },
                            onRevokeAccess = viewModel::revokePartnerAccess,
                            onOpenRecoveryOptions = { showRecoverySheet = true },
                            onChangePin = { showChangePinScreen = true },
                            onToggleBiometric = viewModel::setBiometricUnlockEnabled,
                            onToggleAutoSyncOnWifi = viewModel::setAutoSyncOnWifi,
                            onLockNow = viewModel::lockVaultNow,
                            onShowMessage = viewModel::showFeedbackMessage
                        )
                    }

                    composable(
                        route = OurSafeRoutes.SECRET_DETAIL,
                        arguments = listOf(navArgument("secretId") { type = NavType.StringType })
                    ) { entry ->
                        val secretId = entry.arguments?.getString("secretId").orEmpty()
                        val secret by viewModel.observeSecret(secretId)
                            .collectAsStateWithLifecycle(initialValue = uiState.secrets.find { it.id == secretId })
                        SecretDetailScreen(
                            secret = secret,
                            profile = uiState.profile,
                            onReadDecryptedBytes = viewModel::readDecryptedAttachmentBytes,
                            onExportAttachment = viewModel::exportAttachmentToUri,
                            onPrepareOpenAttachment = viewModel::prepareOpenAttachmentUri,
                            onBeforeExternalAction = viewModel::suppressNextAutoLock,
                            onBack = { navController.popBackStack() },
                            onEdit = { id ->
                                navController.navigate(
                                    OurSafeRoutes.addSecret(
                                        category = secret?.category,
                                        editId = id
                                    )
                                )
                            },
                            onShareQr = { item ->
                                singleSecretQr = item
                                syncSheetPairingMode = false
                                showSyncSheet = true
                            },
                            onDelete = { id ->
                                viewModel.deleteSecret(id) {
                                    navController.popBackStack()
                                    coroutineScope.launch {
                                        snackbarHostState.showSnackbar("Secret deleted")
                                    }
                                }
                            },
                            onSyncPillClick = {
                                singleSecretQr = null
                                syncSheetPairingMode = !uiState.profile.isPaired
                                showSyncSheet = true
                            },
                            onShowMessage = { msg ->
                                coroutineScope.launch { snackbarHostState.showSnackbar(msg) }
                            }
                        )
                    }

                    composable(
                        route = OurSafeRoutes.ADD_SECRET,
                        arguments = listOf(
                            navArgument("category") {
                                type = NavType.StringType
                                defaultValue = SecretCategory.HOME_WIFI.name
                            },
                            navArgument("editId") {
                                type = NavType.StringType
                                defaultValue = ""
                            }
                        )
                    ) { entry ->
                        val catName = entry.arguments?.getString("category").orEmpty()
                        val editId = entry.arguments?.getString("editId").orEmpty().ifBlank { null }
                        val existing = editId?.let { id -> uiState.secrets.find { it.id == id } }
                        BackHandler(enabled = editId == null && pendingIncomingDraft != null) {
                            viewModel.clearIncomingSecretDraft(discardStagedFile = true)
                            navController.popBackStack()
                        }
                        AddEditSecretScreen(
                            existingSecret = existing,
                            initialCategory = SecretCategory.fromName(catName),
                            incomingDraft = if (editId == null) pendingIncomingDraft else null,
                            onGenerateStrongSecret = { viewModel.cryptoManager.generateStrongPassword() },
                            onStageAttachment = viewModel::stageAttachmentFromUri,
                            onDiscardStagedAttachment = viewModel::discardStagedFile,
                            onBeforeExternalPicker = viewModel::suppressNextAutoLock,
                            onBack = {
                                viewModel.clearIncomingSecretDraft(discardStagedFile = true)
                                navController.popBackStack()
                            },
                            onSave = { title, category, username, secretValue, note, isShared, newAttachment, clearExistingAttachment ->
                                viewModel.clearIncomingSecretDraft(discardStagedFile = false)
                                viewModel.saveSecret(
                                    existingId = editId,
                                    title = title,
                                    category = category,
                                    username = username,
                                    secretValue = secretValue,
                                    note = note,
                                    isShared = isShared,
                                    attachment = newAttachment,
                                    clearExistingAttachment = clearExistingAttachment
                                ) { savedId ->
                                    navController.popBackStack()
                                    if (editId == null) {
                                        navController.navigate(OurSafeRoutes.secretDetail(savedId))
                                    }
                                    coroutineScope.launch {
                                        snackbarHostState.showSnackbar(
                                            if (editId == null) "Secret saved"
                                            else "Changes saved"
                                        )
                                    }
                                }
                            }
                        )
                    }
                }
            }
        }

        if (showChangePinScreen) {
            BackHandler { showChangePinScreen = false }
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background
            ) {
                VaultLockScreen(
                    mode = VaultPinMode.CHANGE_PIN,
                    isBiometricEnabled = uiState.profile.isBiometricEnabled,
                    lockoutUntilMillis = uiState.profile.pinLockoutUntilMillis,
                    onVerifyPin = viewModel::verifyCurrentPin,
                    onSaveNewPin = { newPin, _ ->
                        viewModel.saveNewVaultPin(
                            pin = newPin,
                            enableBiometric = null,
                            isChanging = true,
                            onComplete = { showChangePinScreen = false }
                        )
                    },
                    onBiometricUnlocked = {},
                    onCancel = { showChangePinScreen = false }
                )
            }
        }
    }

    if (showSyncSheet) {
        LiveSyncSheet(
            viewModel = viewModel,
            uiState = uiState,
            isPairingMode = syncSheetPairingMode,
            singleSecretToShare = singleSecretQr,
            onDismiss = {
                showSyncSheet = false
                singleSecretQr = null
            },
            onPairedOrSynced = {
                showSyncSheet = false
                singleSecretQr = null
                if (currentRoute == OurSafeRoutes.CONNECT) {
                    navController.navigate(OurSafeRoutes.HOME) {
                        popUpTo(OurSafeRoutes.WELCOME) { inclusive = true }
                    }
                }
            }
        )
    }

    if (showVerifySheet) {
        VerifyDevicesSheet(
            uiState = uiState,
            onDismiss = { showVerifySheet = false }
        )
    }

    if (showRecoverySheet) {
        RecoveryOptionsSheet(
            recoveryCode = viewModel.getRecoveryCode(),
            onRestoreKey = viewModel::restoreFromRecoveryCode,
            onCopied = {
                coroutineScope.launch {
                    snackbarHostState.showSnackbar("Recovery key copied")
                }
            },
            onDismiss = { showRecoverySheet = false }
        )
    }

    if (showProfileSheet) {
        VaultProfileSheet(
            uiState = uiState,
            onSaveProfile = viewModel::updateProfileNames,
            onDismiss = { showProfileSheet = false }
        )
    }
}
