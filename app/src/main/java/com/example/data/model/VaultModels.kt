package com.example.data.model

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

enum class SecretCategory(
    val displayName: String,
    val usernameLabel: String,
    val defaultSubtitle: String
) {
    HOME_WIFI(
        displayName = "Home Wi-Fi",
        usernameLabel = "Network name",
        defaultSubtitle = "Home network credentials"
    ),
    TRAVEL(
        displayName = "Travel",
        usernameLabel = "Booking or ID",
        defaultSubtitle = "Bookings and travel details"
    ),
    RECOVERY_CODES(
        displayName = "Recovery codes",
        usernameLabel = "Account",
        defaultSubtitle = "Offline backup and recovery codes"
    ),
    HOME(
        displayName = "Home",
        usernameLabel = "Location or service",
        defaultSubtitle = "Home access codes and essentials"
    ),
    LOGINS(
        displayName = "Logins",
        usernameLabel = "Username",
        defaultSubtitle = "Shared accounts and logins"
    ),
    FILES(
        displayName = "Files",
        usernameLabel = "Description",
        defaultSubtitle = "Encrypted documents and files"
    );

    companion object {
        fun fromName(name: String): SecretCategory =
            entries.firstOrNull { it.name == name } ?: HOME
    }
}

enum class SyncTransport(
    val displayName: String,
    val shortDescription: String
) {
    HOME_WIFI(
        displayName = "Home Wi-Fi",
        shortDescription = "Default · Local sync when both phones are on the same Wi-Fi"
    ),
    BLUETOOTH(
        displayName = "Bluetooth",
        shortDescription = "Direct offline sync when away from home"
    ),
    QR_CODE(
        displayName = "QR Code",
        shortDescription = "Scan a QR code directly between phones"
    );

    companion object {
        fun fromName(name: String?): SyncTransport =
            entries.firstOrNull { it.name == name } ?: HOME_WIFI
    }
}

data class SecretItem(
    val id: String,
    val title: String,
    val category: SecretCategory,
    val username: String,
    val secretValue: String,
    val note: String,
    val isShared: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
    val lastSyncedAt: Long?,
    val attachmentFileId: String? = null,
    val attachmentName: String? = null,
    val attachmentMimeType: String? = null,
    val attachmentSizeBytes: Long = 0L,
    val isDeleted: Boolean = false,
    val deletedAt: Long? = null,
    val hlcTimestamp: String = "",
    val contentDigest: String = ""
) {
    val hasAttachment: Boolean
        get() = !isDeleted && !attachmentFileId.isNullOrBlank() && !attachmentName.isNullOrBlank()
}

fun formatFileSize(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    return when {
        mb >= 1.0 -> String.format(Locale.getDefault(), "%.1f MB", mb)
        kb >= 1.0 -> String.format(Locale.getDefault(), "%.0f KB", kb)
        else -> "$bytes B"
    }
}

data class PairedDevice(
    val deviceId: String,
    val deviceName: String,
    val ownerName: String,
    val ownerInitials: String,
    val transport: SyncTransport = SyncTransport.HOME_WIFI,
    val pairedAtMillis: Long,
    val lastSyncedAtMillis: Long? = null
)

data class VaultProfile(
    val hasCompletedOnboarding: Boolean = false,
    val ownerName: String = "You",
    val ownerInitials: String = "JD",
    val partnerName: String = "Sarah",
    val partnerInitials: String = "SM",
    val isPaired: Boolean = false,
    val partnerDeviceName: String = "",
    val partnerFingerprint: String = "",
    val pairedDevices: List<PairedDevice> = emptyList(),
    val defaultSyncTransport: SyncTransport = SyncTransport.HOME_WIFI,
    val trustedHomeNetwork: String = "OurHome",
    val lastSyncedAt: Long? = null,
    val vaultSyncKeyBase64: String = "",
    val localDeviceId: String = "",
    val hasPinLock: Boolean = false,
    val isBiometricEnabled: Boolean = false,
    val failedPinAttempts: Int = 0,
    val pinLockoutUntilMillis: Long = 0L,
    val autoSyncOnWifi: Boolean = true
)

fun formatSyncTimestamp(timestampMillis: Long?): String {
    if (timestampMillis == null || timestampMillis <= 0L) return "Not synced yet"
    val now = Calendar.getInstance()
    val target = Calendar.getInstance().apply { timeInMillis = timestampMillis }
    val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    val timeText = timeFormat.format(Date(timestampMillis))
    return when {
        now.get(Calendar.YEAR) == target.get(Calendar.YEAR) &&
            now.get(Calendar.DAY_OF_YEAR) == target.get(Calendar.DAY_OF_YEAR) ->
            "Today at $timeText"
        now.get(Calendar.YEAR) == target.get(Calendar.YEAR) &&
            now.get(Calendar.DAY_OF_YEAR) - target.get(Calendar.DAY_OF_YEAR) == 1 ->
            "Yesterday at $timeText"
        else -> {
            val dateFormat = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault())
            dateFormat.format(Date(timestampMillis))
        }
    }
}

fun greetingForTimeOfDay(): String {
    val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    return when (hour) {
        in 5..11 -> "Good morning"
        in 12..16 -> "Good afternoon"
        else -> "Good evening"
    }
}
