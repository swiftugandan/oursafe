package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.model.SecretCategory
import com.example.data.model.greetingForTimeOfDay
import com.example.sync.AutoSyncPhase
import com.example.ui.VaultUiState
import com.example.ui.components.InitialsBadge
import com.example.ui.components.SyncStatusPill
import com.example.ui.components.categoryIcon

@Composable
fun HomeScreen(
    uiState: VaultUiState,
    onOpenMenu: () -> Unit,
    onCategoryClick: (SecretCategory) -> Unit,
    onAddSecretClick: () -> Unit,
    onSyncPillClick: () -> Unit,
    onForceSyncClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val profile = uiState.profile
    val counts = uiState.categoryCounts
    val bgColor = MaterialTheme.colorScheme.background
    val categoriesToDisplay = buildList {
        add(SecretCategory.HOME_WIFI)
        add(SecretCategory.TRAVEL)
        add(SecretCategory.RECOVERY_CODES)
        add(SecretCategory.HOME)
        add(SecretCategory.FILES)
        if ((counts[SecretCategory.LOGINS] ?: 0) > 0) {
            add(SecretCategory.LOGINS)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(bgColor)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
        ) {
            Box(modifier = Modifier.fillMaxWidth()) {
                // Golden-hour mountain cabin hero header
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(276.dp)
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.img_home_cabin_banner_1797415976661),
                        contentDescription = "Warm golden hour mountain cabin",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    // Gentle alabaster veil on the top so greeting & icons are always crisp
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        bgColor.copy(alpha = 0.90f),
                                        bgColor.copy(alpha = 0.60f),
                                        Color.Transparent
                                    )
                                )
                            )
                    )

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
                            .widthIn(max = 600.dp)
                            .align(Alignment.TopCenter)
                            .padding(horizontal = 20.dp, vertical = 10.dp)
                    ) {
                        // Top bar: menu button + couple initial badges
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(
                                onClick = onOpenMenu,
                                modifier = Modifier.testTag("home_menu_button")
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(bgColor.copy(alpha = 0.72f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Menu,
                                        contentDescription = stringResource(R.string.cd_menu),
                                        tint = MaterialTheme.colorScheme.onBackground
                                    )
                                }
                            }

                            Surface(
                                onClick = onOpenMenu,
                                shape = RoundedCornerShape(999.dp),
                                color = bgColor.copy(alpha = 0.72f),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
                                modifier = Modifier.testTag("home_partner_badges")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    InitialsBadge(initials = profile.ownerInitials, size = 34.dp)
                                    InitialsBadge(initials = profile.partnerInitials, size = 34.dp)
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        // Natural time-of-day greeting with clean vault status subtitle
                        Text(
                            text = greetingForTimeOfDay(),
                            style = MaterialTheme.typography.headlineLarge,
                            color = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = if (profile.isPaired) {
                                "Shared with ${profile.partnerName}"
                            } else {
                                "Private local vault"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.80f),
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                    }
                }

                // Curved warm-cream shared vault container overlapping the cabin horizon cleanly (no negative offset gap)
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 248.dp)
                        .widthIn(max = 600.dp)
                        .align(Alignment.TopCenter),
                    shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
                    color = bgColor
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 22.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(R.string.home_vault_heading),
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant
                            ) {
                                Text(
                                    text = if (uiState.secrets.size == 1) "1 item" else "${uiState.secrets.size} items",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(2.dp))

                        categoriesToDisplay.forEach { category ->
                            val count = counts[category] ?: 0
                            VaultCategoryCard(
                                category = category,
                                count = count,
                                onClick = { onCategoryClick(category) }
                            )
                        }

                        Spacer(modifier = Modifier.height(4.dp))

                        // Soft-linen "+ Add secret" pill button matching mockup
                        Surface(
                            onClick = onAddSecretClick,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(54.dp)
                                .testTag("home_add_secret_button"),
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxSize(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Add,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.home_add_secret),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onBackground
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(2.dp))

                        if (profile.isPaired) {
                            val extended = com.example.ui.theme.LocalOurSafeColors.current
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(20.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.65f))
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp))
                                            .clickable(onClick = onSyncPillClick)
                                            .padding(start = 14.dp, top = 12.dp, bottom = 12.dp, end = 8.dp)
                                            .testTag("home_sync_status_pill"),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = androidx.compose.material.icons.Icons.Rounded.CheckCircle,
                                            contentDescription = null,
                                            tint = if (uiState.autoSyncStatus.phase == AutoSyncPhase.KEY_MISMATCH) {
                                                MaterialTheme.colorScheme.error
                                            } else {
                                                extended.trustGreen
                                            },
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = if (profile.lastSyncedAt != null) {
                                                    com.example.data.model.formatSyncTimestamp(profile.lastSyncedAt)
                                                } else {
                                                    "Connected"
                                                },
                                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = when {
                                                    !profile.autoSyncOnWifi -> "${profile.defaultSyncTransport.displayName} · Tap for options"
                                                    uiState.autoSyncStatus.phase == AutoSyncPhase.SYNCING -> "Auto-syncing over home Wi-Fi…"
                                                    uiState.autoSyncStatus.phase == AutoSyncPhase.KEY_MISMATCH -> "Key mismatch · Tap to re-pair"
                                                    uiState.autoSyncStatus.phase == AutoSyncPhase.WAITING_FOR_WIFI -> "Auto-sync · Waiting for Wi-Fi"
                                                    uiState.autoSyncStatus.phase == AutoSyncPhase.UP_TO_DATE -> "Auto-sync · Up to date"
                                                    else -> "Auto-sync · Watching home Wi-Fi"
                                                },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (uiState.autoSyncStatus.phase == AutoSyncPhase.KEY_MISMATCH) {
                                                    MaterialTheme.colorScheme.error
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                },
                                                maxLines = 1,
                                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                            )
                                        }
                                    }

                                    Surface(
                                        onClick = onForceSyncClick,
                                        enabled = !uiState.homeNetworkState.isTransferring,
                                        shape = RoundedCornerShape(999.dp),
                                        color = MaterialTheme.colorScheme.surface,
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                        modifier = Modifier
                                            .padding(end = 10.dp)
                                            .minimumInteractiveComponentSize()
                                            .testTag("home_force_sync_button")
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            if (uiState.homeNetworkState.isTransferring) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(14.dp),
                                                    strokeWidth = 2.dp,
                                                    color = MaterialTheme.colorScheme.primary
                                                )
                                            } else {
                                                Icon(
                                                    imageVector = Icons.Rounded.Sync,
                                                    contentDescription = "Force sync now",
                                                    tint = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                            Text(
                                                text = if (uiState.homeNetworkState.isTransferring) "Syncing…" else "Force sync",
                                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                    }
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                SyncStatusPill(
                                    lastSyncedAt = profile.lastSyncedAt,
                                    transport = profile.defaultSyncTransport,
                                    isPaired = false,
                                    onClick = onSyncPillClick,
                                    modifier = Modifier.testTag("home_sync_status_pill")
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun VaultCategoryCard(
    category: SecretCategory,
    count: Int,
    onClick: () -> Unit
) {
    val hasItems = count > 0
    Surface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("home_category_${category.name.lowercase()}"),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 15.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        if (hasItems) MaterialTheme.colorScheme.primary.copy(alpha = 0.11f)
                        else MaterialTheme.colorScheme.surfaceVariant
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = categoryIcon(category),
                    contentDescription = category.displayName,
                    tint = if (hasItems) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp)
                )
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = category.displayName,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = when (count) {
                        0 -> "No items yet"
                        1 -> "1 item"
                        else -> "$count items"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}
