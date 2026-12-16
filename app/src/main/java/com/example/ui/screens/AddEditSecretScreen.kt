package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.model.SecretCategory
import com.example.data.model.SecretItem
import com.example.data.model.formatFileSize
import com.example.security.StoredFileMeta
import com.example.ui.IncomingSecretDraft
import com.example.ui.components.BotanicalCornerAccent
import com.example.ui.components.categoryIcon
import com.example.ui.theme.LocalOurSafeColors

@Composable
fun AddEditSecretScreen(
    existingSecret: SecretItem?,
    initialCategory: SecretCategory,
    incomingDraft: IncomingSecretDraft? = null,
    onGenerateStrongSecret: () -> String,
    onStageAttachment: (Uri, (Result<StoredFileMeta>) -> Unit) -> Unit,
    onDiscardStagedAttachment: (String) -> Unit,
    onBeforeExternalPicker: () -> Unit = {},
    onBack: () -> Unit,
    onSave: (
        title: String,
        category: SecretCategory,
        username: String,
        secretValue: String,
        note: String,
        isShared: Boolean,
        newAttachment: StoredFileMeta?,
        clearExistingAttachment: Boolean
    ) -> Unit
) {
    var title by remember { mutableStateOf(existingSecret?.title ?: incomingDraft?.title.orEmpty()) }
    var category by remember { mutableStateOf(existingSecret?.category ?: incomingDraft?.category ?: initialCategory) }
    var username by remember { mutableStateOf(existingSecret?.username ?: incomingDraft?.username.orEmpty()) }
    var secretValue by remember { mutableStateOf(existingSecret?.secretValue ?: incomingDraft?.secretValue.orEmpty()) }
    var note by remember { mutableStateOf(existingSecret?.note ?: incomingDraft?.note.orEmpty()) }
    var isShared by remember { mutableStateOf(existingSecret?.isShared ?: incomingDraft?.isShared ?: true) }
    var showPassword by remember { mutableStateOf(false) }
    var showValidationError by remember { mutableStateOf(false) }

    var stagedAttachment by remember { mutableStateOf(incomingDraft?.stagedAttachment) }
    var removeExistingAttachment by remember { mutableStateOf(false) }
    var isImportingFile by remember { mutableStateOf(false) }
    var fileImportError by remember { mutableStateOf<String?>(null) }

    BackHandler(enabled = stagedAttachment != null) {
        stagedAttachment?.let { meta ->
            if (meta.fileId != incomingDraft?.stagedAttachment?.fileId) {
                onDiscardStagedAttachment(meta.fileId)
            }
        }
        onBack()
    }

    LaunchedEffect(existingSecret?.id, incomingDraft) {
        if (existingSecret != null) {
            title = existingSecret.title
            category = existingSecret.category
            username = existingSecret.username
            secretValue = existingSecret.secretValue
            note = existingSecret.note
            isShared = existingSecret.isShared
        } else if (incomingDraft != null) {
            title = incomingDraft.title
            category = incomingDraft.category
            username = incomingDraft.username
            secretValue = incomingDraft.secretValue
            note = incomingDraft.note
            isShared = incomingDraft.isShared
            if (incomingDraft.stagedAttachment != null) {
                stagedAttachment = incomingDraft.stagedAttachment
            }
            showValidationError = false
        }
    }

    // Zero-permission Android Storage Access Framework document picker
    val documentPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            isImportingFile = true
            fileImportError = null
            val previousStaged = stagedAttachment
            onStageAttachment(uri) { result ->
                isImportingFile = false
                result.onSuccess { meta ->
                    if (previousStaged != null && previousStaged.fileId != meta.fileId) {
                        onDiscardStagedAttachment(previousStaged.fileId)
                    }
                    stagedAttachment = meta
                    removeExistingAttachment = false
                    showValidationError = false
                    if (title.isBlank()) {
                        title = meta.displayName.substringBeforeLast('.').ifBlank { meta.displayName }
                    }
                    if (secretValue.isBlank() && existingSecret == null) {
                        category = SecretCategory.FILES
                    }
                }.onFailure { err ->
                    fileImportError = err.message ?: "Unable to attach selected file."
                }
            }
        }
    }

    val displayedFileName = stagedAttachment?.displayName
        ?: if (!removeExistingAttachment) existingSecret?.attachmentName else null
    val displayedFileSize = stagedAttachment?.sizeBytes
        ?: if (!removeExistingAttachment) existingSecret?.attachmentSizeBytes ?: 0L else 0L
    val hasAttachedFile = !displayedFileName.isNullOrBlank()

    val extended = LocalOurSafeColors.current
    val isEditing = existingSecret != null
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = MaterialTheme.colorScheme.surface,
        unfocusedContainerColor = MaterialTheme.colorScheme.surface,
        focusedBorderColor = MaterialTheme.colorScheme.primary,
        unfocusedBorderColor = MaterialTheme.colorScheme.outline
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        BotanicalCornerAccent(
            modifier = Modifier
                .size(138.dp)
                .align(Alignment.TopEnd)
                .statusBarsPadding()
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .widthIn(max = 600.dp)
                .align(Alignment.TopCenter)
                .verticalScroll(rememberScrollState())
                .padding(vertical = 10.dp)
        ) {
            // Optically aligned top bar so back arrow sits flush with 24.dp body margin
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
            ) {
                IconButton(
                    onClick = {
                        stagedAttachment?.let { meta ->
                            if (meta.fileId != incomingDraft?.stagedAttachment?.fileId) {
                                onDiscardStagedAttachment(meta.fileId)
                            }
                        }
                        onBack()
                    },
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .testTag("add_secret_back_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(R.string.cd_back),
                        tint = MaterialTheme.colorScheme.onBackground
                    )
                }

                Text(
                    text = if (isEditing) {
                        stringResource(R.string.edit_secret_top_title)
                    } else {
                        stringResource(R.string.add_secret_top_title)
                    },
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.align(Alignment.Center)
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
            ) {
            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = if (isEditing) "Edit secret" else stringResource(R.string.add_secret_headline),
                style = MaterialTheme.typography.headlineLarge,
                color = MaterialTheme.colorScheme.onBackground
            )

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = stringResource(R.string.add_secret_subtitle),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (incomingDraft != null && !isEditing) {
                Spacer(modifier = Modifier.height(14.dp))
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("imported_draft_banner"),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Info,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = stringResource(R.string.imported_draft_banner, incomingDraft.sourceLabel),
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(20.dp))

            // Shared | Personal segmented control
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(4.dp)
                ) {
                    SegmentPillOption(
                        label = stringResource(R.string.segment_shared),
                        selected = isShared,
                        onClick = { isShared = true },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("segment_shared_button")
                    )
                    SegmentPillOption(
                        label = stringResource(R.string.segment_personal),
                        selected = !isShared,
                        onClick = { isShared = false },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("segment_personal_button")
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Folder category picker
            Text(
                text = "Folder",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(6.dp))
            LazyRow(
                contentPadding = PaddingValues(end = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(SecretCategory.entries) { item ->
                    val selected = category == item
                    FilterChip(
                        selected = selected,
                        onClick = { category = item },
                        leadingIcon = {
                            Icon(
                                imageVector = categoryIcon(item),
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        label = { Text(item.displayName) },
                        shape = RoundedCornerShape(999.dp),
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = extended.primaryPillBg,
                            selectedLabelColor = extended.primaryPillText,
                            selectedLeadingIconColor = extended.primaryPillText
                        ),
                        modifier = Modifier.testTag("form_cat_${item.name.lowercase()}")
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Title
            Text(
                text = stringResource(R.string.field_title_label),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(6.dp))
            OutlinedTextField(
                value = title,
                onValueChange = {
                    title = it
                    showValidationError = false
                },
                placeholder = {
                    Text(
                        if (category == SecretCategory.FILES) "Passport scan"
                        else stringResource(R.string.field_title_placeholder)
                    )
                },
                singleLine = true,
                isError = showValidationError && title.isBlank(),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Words,
                    imeAction = ImeAction.Next
                ),
                shape = RoundedCornerShape(16.dp),
                colors = fieldColors,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("secret_title_input")
            )

            Spacer(modifier = Modifier.height(14.dp))

            // Encrypted file attachment section (zero-permission SAF picker)
            Text(
                text = "Encrypted file (optional, up to 10 MB)",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(6.dp))
            if (isImportingFile) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = "Encrypting file into vault…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            } else if (hasAttachedFile) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("attached_file_card"),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Description,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = displayedFileName.orEmpty(),
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "AES-256 encrypted · ${formatFileSize(displayedFileSize)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(
                            onClick = {
                                onBeforeExternalPicker()
                                documentPickerLauncher.launch(arrayOf("*/*"))
                            },
                            modifier = Modifier.testTag("replace_file_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AttachFile,
                                contentDescription = "Replace attached file",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(
                            onClick = {
                                stagedAttachment?.let { onDiscardStagedAttachment(it.fileId) }
                                stagedAttachment = null
                                removeExistingAttachment = true
                            },
                            modifier = Modifier.testTag("remove_file_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = "Remove attached file",
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            } else {
                OutlinedButton(
                    onClick = {
                        onBeforeExternalPicker()
                        documentPickerLauncher.launch(arrayOf("*/*"))
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("attach_file_button"),
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        contentColor = MaterialTheme.colorScheme.onSurface
                    )
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AttachFile,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Attach a file (PDF, photo, doc, key)",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            fileImportError?.let { err ->
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Username / Network name (optional)
            Text(
                text = when (category) {
                    SecretCategory.HOME_WIFI -> stringResource(R.string.field_network_label)
                    SecretCategory.FILES -> "Description (optional)"
                    else -> stringResource(R.string.field_username_label)
                },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(6.dp))
            OutlinedTextField(
                value = username,
                onValueChange = { username = it },
                placeholder = {
                    Text(
                        when (category) {
                            SecretCategory.HOME_WIFI -> "OurHome"
                            SecretCategory.FILES -> "Issued 2025, expires 2035"
                            else -> stringResource(R.string.field_username_placeholder)
                        }
                    )
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                shape = RoundedCornerShape(16.dp),
                colors = fieldColors,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("secret_username_input")
            )

            Spacer(modifier = Modifier.height(14.dp))

            // Password / Secret value (optional if a file is attached!)
            Text(
                text = if (hasAttachedFile) "Password or code (optional)" else stringResource(R.string.field_password_label),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(6.dp))
            OutlinedTextField(
                value = secretValue,
                onValueChange = {
                    secretValue = it
                    showValidationError = false
                },
                placeholder = {
                    Text(
                        if (hasAttachedFile) "Optional PIN or document password"
                        else "Enter password or code"
                    )
                },
                singleLine = true,
                isError = showValidationError && secretValue.isBlank() && !hasAttachedFile,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                visualTransformation = if (showPassword) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                trailingIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = {
                                secretValue = onGenerateStrongSecret()
                                showPassword = true
                                showValidationError = false
                            },
                            modifier = Modifier.testTag("generate_password_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.AutoAwesome,
                                contentDescription = "Generate strong password",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                        IconButton(
                            onClick = { showPassword = !showPassword },
                            modifier = Modifier.testTag("form_toggle_password_button")
                        ) {
                            Icon(
                                imageVector = if (showPassword) {
                                    Icons.Outlined.VisibilityOff
                                } else {
                                    Icons.Outlined.Visibility
                                },
                                contentDescription = stringResource(R.string.cd_toggle_password),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                shape = RoundedCornerShape(16.dp),
                colors = fieldColors,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("secret_password_input")
            )

            Spacer(modifier = Modifier.height(14.dp))

            // Optional note
            Text(
                text = stringResource(R.string.field_note_label),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(6.dp))
            OutlinedTextField(
                value = note,
                onValueChange = { note = it },
                placeholder = { Text(stringResource(R.string.field_note_placeholder)) },
                maxLines = 2,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Done
                ),
                shape = RoundedCornerShape(16.dp),
                colors = fieldColors,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("secret_note_input")
            )

            if (showValidationError) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Please enter a title and either a password or an attached file.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Share with partner toggle
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.Group,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = stringResource(R.string.toggle_share_with_partner),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                }

                Switch(
                    checked = isShared,
                    onCheckedChange = { isShared = it },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = extended.primaryPillText,
                        checkedTrackColor = extended.primaryPillBg
                    ),
                    modifier = Modifier.testTag("share_with_partner_switch")
                )
            }

            Spacer(modifier = Modifier.height(20.dp))

            Button(
                onClick = {
                    if (title.isBlank() || (secretValue.isBlank() && !hasAttachedFile)) {
                        showValidationError = true
                    } else {
                        onSave(
                            title,
                            category,
                            username,
                            secretValue,
                            note,
                            isShared,
                            stagedAttachment,
                            removeExistingAttachment
                        )
                    }
                },
                enabled = !isImportingFile,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .testTag("save_secret_button"),
                shape = RoundedCornerShape(999.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = extended.primaryPillBg,
                    contentColor = extended.primaryPillText
                )
            ) {
                Text(
                    text = if (isEditing) {
                        stringResource(R.string.cta_update_secret)
                    } else {
                        stringResource(R.string.cta_save_secret)
                    },
                    style = MaterialTheme.typography.labelLarge
                )
            }

            Spacer(modifier = Modifier.height(20.dp))
            }
        }
    }
}

@Composable
private fun SegmentPillOption(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val extended = LocalOurSafeColors.current
    val bg by animateColorAsState(
        targetValue = if (selected) extended.primaryPillBg else Color.Transparent,
        label = "segment_bg"
    )
    val fg by animateColorAsState(
        targetValue = if (selected) extended.primaryPillText else MaterialTheme.colorScheme.onSurfaceVariant,
        label = "segment_fg"
    )
    Box(
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = fg
        )
    }
}
