package com.example.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Backspace
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.security.BiometricAuthHelper
import com.example.security.BiometricAvailability
import com.example.ui.components.BotanicalCornerAccent
import com.example.ui.components.OurSafeLogoMark
import com.example.ui.theme.LocalOurSafeColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

enum class VaultPinMode {
    UNLOCK,
    CREATE_PIN,
    CHANGE_PIN
}

private const val PIN_LENGTH = 6

@Composable
fun VaultLockScreen(
    mode: VaultPinMode,
    isBiometricEnabled: Boolean,
    lockoutUntilMillis: Long,
    onVerifyPin: suspend (String) -> Boolean,
    onSaveNewPin: (pin: String, enableBiometric: Boolean?) -> Unit,
    onBiometricUnlocked: () -> Unit,
    onCancel: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val extended = LocalOurSafeColors.current
    val biometricAvailability = remember(context) { BiometricAuthHelper.checkAvailability(context) }

    // Internal step tracking:
    // UNLOCK -> 0
    // CREATE_PIN -> 0 (enter new), 1 (confirm new), 2 (optional fingerprint opt-in)
    // CHANGE_PIN -> 0 (verify current), 1 (enter new), 2 (confirm new)
    var step by remember(mode) { mutableIntStateOf(0) }
    var currentInput by remember(mode) { mutableStateOf("") }
    var firstNewPin by remember(mode) { mutableStateOf("") }
    var errorMessage by remember(mode) { mutableStateOf<String?>(null) }
    var isProcessing by remember { mutableStateOf(false) }
    var optInFingerprint by remember { mutableStateOf(false) }
    var remainingLockoutSeconds by remember { mutableLongStateOf(0L) }

    val shakeOffset = remember { Animatable(0f) }

    // Live countdown ticker when PIN cooldown lockout is active
    LaunchedEffect(lockoutUntilMillis) {
        while (true) {
            val remainingMs = lockoutUntilMillis - System.currentTimeMillis()
            if (remainingMs <= 0L) {
                remainingLockoutSeconds = 0L
                break
            }
            remainingLockoutSeconds = (remainingMs + 999L) / 1000L
            delay(500L)
        }
    }

    val isLockedOut = (mode == VaultPinMode.UNLOCK || (mode == VaultPinMode.CHANGE_PIN && step == 0)) &&
        remainingLockoutSeconds > 0L

    fun triggerShake(message: String) {
        errorMessage = message
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        scope.launch {
            val amplitudes = listOf(-18f, 18f, -12f, 12f, -6f, 0f)
            amplitudes.forEach { target ->
                shakeOffset.animateTo(target, animationSpec = tween(durationMillis = 42))
            }
        }
    }

    fun launchFingerprintPrompt(forOptIn: Boolean = false) {
        BiometricAuthHelper.authenticate(
            context = context,
            title = if (forOptIn) "Enable fingerprint unlock" else "Unlock OurSafe",
            subtitle = if (forOptIn) {
                "Verify your fingerprint to allow quick unlock alongside your PIN"
            } else {
                "Use your fingerprint or switch to your 6-digit PIN"
            },
            negativeButtonText = if (forOptIn) "Cancel" else "Use PIN",
            onSuccess = {
                if (forOptIn) {
                    optInFingerprint = true
                    errorMessage = null
                } else {
                    onBiometricUnlocked()
                }
            },
            onError = { err ->
                if (!err.isNullOrBlank()) {
                    errorMessage = err
                }
            }
        )
    }

    fun handleCompletePin(enteredPin: String) {
        if (isProcessing) return
        when (mode) {
            VaultPinMode.UNLOCK -> {
                isProcessing = true
                scope.launch {
                    val ok = onVerifyPin(enteredPin)
                    isProcessing = false
                    if (!ok) {
                        currentInput = ""
                        triggerShake("Incorrect PIN. Please try again.")
                    }
                }
            }

            VaultPinMode.CREATE_PIN -> {
                if (step == 0) {
                    firstNewPin = enteredPin
                    currentInput = ""
                    errorMessage = null
                    step = 1
                } else if (step == 1) {
                    if (enteredPin == firstNewPin) {
                        errorMessage = null
                        if (biometricAvailability == BiometricAvailability.AVAILABLE) {
                            step = 2
                        } else {
                            onSaveNewPin(enteredPin, false)
                        }
                    } else {
                        currentInput = ""
                        triggerShake("PINs didn't match. Try confirming again.")
                    }
                }
            }

            VaultPinMode.CHANGE_PIN -> {
                when (step) {
                    0 -> {
                        isProcessing = true
                        scope.launch {
                            val ok = onVerifyPin(enteredPin)
                            isProcessing = false
                            if (ok) {
                                currentInput = ""
                                errorMessage = null
                                step = 1
                            } else {
                                currentInput = ""
                                triggerShake("Current PIN is incorrect.")
                            }
                        }
                    }
                    1 -> {
                        firstNewPin = enteredPin
                        currentInput = ""
                        errorMessage = null
                        step = 2
                    }
                    2 -> {
                        if (enteredPin == firstNewPin) {
                            onSaveNewPin(enteredPin, null)
                        } else {
                            currentInput = ""
                            triggerShake("New PINs didn't match. Please re-enter.")
                        }
                    }
                }
            }
        }
    }

    fun onDigitPressed(digit: Char) {
        if (isLockedOut || isProcessing || currentInput.length >= PIN_LENGTH) return
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        errorMessage = null
        val updated = currentInput + digit
        currentInput = updated
        if (updated.length == PIN_LENGTH) {
            handleCompletePin(updated)
        }
    }

    fun onBackspacePressed() {
        if (isProcessing || currentInput.isEmpty()) return
        currentInput = currentInput.dropLast(1)
        errorMessage = null
    }

    val titleText = when (mode) {
        VaultPinMode.UNLOCK -> "Unlock OurSafe"
        VaultPinMode.CREATE_PIN -> when (step) {
            0 -> "Create a vault PIN"
            1 -> "Confirm your PIN"
            else -> "PIN ready"
        }
        VaultPinMode.CHANGE_PIN -> when (step) {
            0 -> "Enter current PIN"
            1 -> "Choose a new PIN"
            else -> "Confirm new PIN"
        }
    }

    val subtitleText = when (mode) {
        VaultPinMode.UNLOCK -> "Enter your 6-digit PIN to open your private vault."
        VaultPinMode.CREATE_PIN -> when (step) {
            0 -> "Your vault locks automatically with a 6-digit PIN whenever you leave the app."
            1 -> "Enter the same 6 digits once more to confirm."
            else -> "Your vault defaults to PIN. You can also turn on fingerprint unlock."
        }
        VaultPinMode.CHANGE_PIN -> when (step) {
            0 -> "Verify your current 6-digit PIN before setting a new one."
            1 -> "Enter a new 6-digit PIN for this device."
            else -> "Re-enter your new 6-digit PIN to confirm."
        }
    }

    val showFingerprintUnlockKey = mode == VaultPinMode.UNLOCK &&
        isBiometricEnabled &&
        biometricAvailability == BiometricAvailability.AVAILABLE

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        val minHeight = maxHeight

        BotanicalCornerAccent(
            modifier = Modifier
                .size(134.dp)
                .align(Alignment.TopEnd)
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .align(Alignment.TopCenter)
                .verticalScroll(rememberScrollState())
                .heightIn(min = minHeight)
                .padding(vertical = 12.dp),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Optional top cancel/back row for Change PIN mode
            if (onCancel != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onCancel,
                        modifier = Modifier.testTag("pin_cancel_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                            tint = MaterialTheme.colorScheme.onBackground
                        )
                    }
                }
            } else {
                Spacer(modifier = Modifier.height(16.dp))
            }

            // Header section
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (mode == VaultPinMode.CREATE_PIN && step == 2) {
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .clip(CircleShape)
                            .background(extended.trustGreen.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = extended.trustGreen,
                            modifier = Modifier.size(34.dp)
                        )
                    }
                } else {
                    OurSafeLogoMark(
                        modifier = Modifier.size(width = 64.dp, height = 36.dp),
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                Spacer(modifier = Modifier.height(18.dp))

                AnimatedContent(
                    targetState = titleText to subtitleText,
                    transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
                    label = "pin_header_transition"
                ) { (heading, body) ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = heading,
                            style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onBackground,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = body,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }

                if (!(mode == VaultPinMode.CREATE_PIN && step == 2)) {
                    Spacer(modifier = Modifier.height(26.dp))

                    // 6 animated PIN dots
                    Row(
                        modifier = Modifier
                            .offset { IntOffset(shakeOffset.value.roundToInt(), 0) }
                            .testTag("pin_dots_row"),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        repeat(PIN_LENGTH) { idx ->
                            val filled = idx < currentInput.length
                            val dotSize: Dp by animateDpAsState(
                                targetValue = if (filled) 15.dp else 13.dp,
                                animationSpec = tween(120),
                                label = "pin_dot_size"
                            )
                            val dotColor by animateColorAsState(
                                targetValue = when {
                                    errorMessage != null -> MaterialTheme.colorScheme.error
                                    filled -> MaterialTheme.colorScheme.primary
                                    else -> MaterialTheme.colorScheme.outline
                                },
                                animationSpec = tween(140),
                                label = "pin_dot_color"
                            )
                            Box(
                                modifier = Modifier
                                    .size(18.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(dotSize)
                                        .clip(CircleShape)
                                        .background(dotColor)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    // Feedback / lockout message slot (fixed height to avoid keypad jump)
                    Box(
                        modifier = Modifier.height(36.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        when {
                            isLockedOut -> Text(
                                text = "Too many attempts. Try again in ${remainingLockoutSeconds}s.",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.error,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.testTag("pin_lockout_message")
                            )
                            errorMessage != null -> Text(
                                text = errorMessage.orEmpty(),
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.error,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.testTag("pin_error_message")
                            )
                            (mode == VaultPinMode.CREATE_PIN && step == 1) ||
                                (mode == VaultPinMode.CHANGE_PIN && step == 2) -> {
                                TextButton(
                                    onClick = {
                                        firstNewPin = ""
                                        currentInput = ""
                                        errorMessage = null
                                        step = if (mode == VaultPinMode.CREATE_PIN) 0 else 1
                                    }
                                ) {
                                    Text("Start over", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }
            }

            // Bottom section: either Fingerprint opt-in card (step 2 of CREATE_PIN) or numeric keypad
            if (mode == VaultPinMode.CREATE_PIN && step == 2) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(22.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp, vertical = 16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.11f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Fingerprint,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(26.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Fingerprint unlock",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Optional · PIN remains your default",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = optInFingerprint,
                                onCheckedChange = { checked ->
                                    if (checked) {
                                        launchFingerprintPrompt(forOptIn = true)
                                    } else {
                                        optInFingerprint = false
                                    }
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = extended.primaryPillText,
                                    checkedTrackColor = extended.primaryPillBg
                                ),
                                modifier = Modifier.testTag("pin_setup_fingerprint_switch")
                            )
                        }
                    }

                    errorMessage?.let { err ->
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    Button(
                        onClick = { onSaveNewPin(firstNewPin, optInFingerprint) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(56.dp)
                            .testTag("pin_setup_finish_button"),
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = extended.primaryPillBg,
                            contentColor = extended.primaryPillText
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Protect & open vault",
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 28.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    val rows = listOf(
                        listOf('1', '2', '3'),
                        listOf('4', '5', '6'),
                        listOf('7', '8', '9')
                    )
                    rows.forEach { digits ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(22.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            digits.forEach { d ->
                                PinDigitKey(
                                    digit = d,
                                    enabled = !isLockedOut && !isProcessing,
                                    onClick = { onDigitPressed(d) }
                                )
                            }
                        }
                    }

                    // Bottom keypad row: optional Fingerprint key | 0 | Backspace
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(22.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (showFingerprintUnlockKey) {
                            Surface(
                                onClick = { launchFingerprintPrompt(forOptIn = false) },
                                modifier = Modifier
                                    .size(72.dp)
                                    .testTag("pin_fingerprint_key"),
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.30f))
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Rounded.Fingerprint,
                                        contentDescription = "Unlock with fingerprint",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(30.dp)
                                    )
                                }
                            }
                        } else {
                            Spacer(modifier = Modifier.size(72.dp))
                        }

                        PinDigitKey(
                            digit = '0',
                            enabled = !isLockedOut && !isProcessing,
                            onClick = { onDigitPressed('0') }
                        )

                        Surface(
                            onClick = ::onBackspacePressed,
                            enabled = currentInput.isNotEmpty() && !isProcessing,
                            modifier = Modifier
                                .size(72.dp)
                                .testTag("pin_backspace_key"),
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.background
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.Backspace,
                                    contentDescription = "Delete digit",
                                    tint = if (currentInput.isNotEmpty()) {
                                        MaterialTheme.colorScheme.onBackground
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                                    },
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                        }
                    }

                    if (showFingerprintUnlockKey) {
                        Spacer(modifier = Modifier.height(2.dp))
                        OutlinedButton(
                            onClick = { launchFingerprintPrompt(forOptIn = false) },
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("pin_use_fingerprint_button"),
                            shape = RoundedCornerShape(999.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Fingerprint,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Use fingerprint instead",
                                color = MaterialTheme.colorScheme.onBackground,
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    } else {
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun PinDigitKey(
    digit: Char,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .size(72.dp)
            .testTag("pin_key_$digit"),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = digit.toString(),
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontWeight = FontWeight.Medium,
                    fontSize = 26.sp
                ),
                color = if (enabled) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                }
            )
        }
    }
}
