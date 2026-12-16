package com.example.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import com.example.data.model.SecretCategory
import com.example.security.StoredFileMeta

/**
 * Sanitized pre-fill draft extracted from an external Android Intent
 * (Share sheet ACTION_SEND for text or files, text-selection ACTION_PROCESS_TEXT, or oursafe://add deep link).
 *
 * Security: External intents are treated as untrusted input—fields are length-bounded,
 * control characters stripped, and drafts are NEVER auto-saved without explicit user review.
 */
data class IncomingSecretDraft(
    val title: String = "",
    val category: SecretCategory = SecretCategory.LOGINS,
    val username: String = "",
    val secretValue: String = "",
    val note: String = "",
    val isShared: Boolean = true,
    val sourceLabel: String = "another app",
    val attachmentUri: Uri? = null,
    val stagedAttachment: StoredFileMeta? = null
)

object IncomingSecretIntentParser {

    const val ACTION_ADD_SECRET = "com.aistudio.oursafe.ACTION_ADD_SECRET"

    private const val MAX_TITLE = 120
    private const val MAX_USERNAME = 180
    private const val MAX_SECRET = 512
    private const val MAX_NOTE = 500

    fun parse(intent: Intent?): IncomingSecretDraft? {
        if (intent == null) return null

        return when (intent.action) {
            Intent.ACTION_SEND -> {
                val streamUri = extractStreamUri(intent)
                val rawText = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
                val rawSubject = intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT)?.toString().orEmpty()
                if (streamUri != null) {
                    val safeSubject = sanitizeSingleLine(rawSubject, MAX_TITLE)
                    IncomingSecretDraft(
                        title = safeSubject,
                        category = SecretCategory.FILES,
                        username = "",
                        secretValue = "",
                        note = sanitizeMultiline(rawText, MAX_NOTE),
                        isShared = true,
                        sourceLabel = "Share menu",
                        attachmentUri = streamUri
                    )
                } else {
                    if (intent.type?.startsWith("text/") != true) return null
                    if (rawText.isBlank() && rawSubject.isBlank()) return null
                    parseFreeformText(
                        rawText = rawText,
                        subject = rawSubject,
                        sourceLabel = "Share menu"
                    )
                }
            }

            Intent.ACTION_PROCESS_TEXT -> {
                val selected = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString().orEmpty()
                if (selected.isBlank()) return null
                parseFreeformText(
                    rawText = selected,
                    subject = "",
                    sourceLabel = "Selected text"
                )
            }

            ACTION_ADD_SECRET -> {
                val title = sanitizeSingleLine(intent.getStringExtra("title"), MAX_TITLE)
                val username = sanitizeSingleLine(
                    intent.getStringExtra("username") ?: intent.getStringExtra("network"),
                    MAX_USERNAME
                )
                val secret = sanitizeSecret(
                    intent.getStringExtra("secret") ?: intent.getStringExtra("password"),
                    MAX_SECRET
                )
                val note = sanitizeMultiline(intent.getStringExtra("note"), MAX_NOTE)
                val category = parseCategoryHint(intent.getStringExtra("category"))
                val shared = intent.getBooleanExtra("shared", true)
                if (title.isBlank() && username.isBlank() && secret.isBlank() && note.isBlank()) {
                    return null
                }
                IncomingSecretDraft(
                    title = title,
                    category = category,
                    username = username,
                    secretValue = secret,
                    note = note,
                    isShared = shared,
                    sourceLabel = "External app"
                )
            }

            Intent.ACTION_VIEW -> {
                val uri = intent.data ?: return null
                if (!uri.scheme.equals("oursafe", ignoreCase = true) ||
                    !uri.host.equals("add", ignoreCase = true)
                ) {
                    return null
                }
                val title = sanitizeSingleLine(uri.getQueryParameter("title"), MAX_TITLE)
                val username = sanitizeSingleLine(
                    uri.getQueryParameter("username") ?: uri.getQueryParameter("network"),
                    MAX_USERNAME
                )
                val secret = sanitizeSecret(
                    uri.getQueryParameter("secret") ?: uri.getQueryParameter("password"),
                    MAX_SECRET
                )
                val note = sanitizeMultiline(uri.getQueryParameter("note"), MAX_NOTE)
                val category = parseCategoryHint(uri.getQueryParameter("category"))
                val shared = uri.getQueryParameter("shared")?.lowercase() != "false"
                IncomingSecretDraft(
                    title = title,
                    category = category,
                    username = username,
                    secretValue = secret,
                    note = note,
                    isShared = shared,
                    sourceLabel = "OurSafe link"
                )
            }

            else -> null
        }
    }

    private fun parseFreeformText(
        rawText: String,
        subject: String,
        sourceLabel: String
    ): IncomingSecretDraft {
        val trimmed = rawText.trim()

        // 1. Standard Wi-Fi QR / config format: WIFI:T:WPA;S:MyNet;P:MyPass;;
        if (trimmed.startsWith("WIFI:", ignoreCase = true)) {
            val ssid = extractWifiField(trimmed, "S")
            val pass = extractWifiField(trimmed, "P")
            return IncomingSecretDraft(
                title = sanitizeSingleLine(
                    subject.ifBlank { if (ssid.isNotBlank()) "$ssid Wi-Fi" else "Home Wi-Fi" },
                    MAX_TITLE
                ),
                category = SecretCategory.HOME_WIFI,
                username = sanitizeSingleLine(ssid, MAX_USERNAME),
                secretValue = sanitizeSecret(pass, MAX_SECRET),
                note = "Imported Wi-Fi credentials",
                isShared = true,
                sourceLabel = sourceLabel
            )
        }

        // 2. Structured key: value lines (e.g. "Username: ...", "Password: ...")
        val lines = trimmed.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.size >= 2) {
            var parsedTitle = sanitizeSingleLine(subject, MAX_TITLE)
            var parsedUser = ""
            var parsedSecret = ""
            var parsedCategory: SecretCategory? = null
            val extraNotes = mutableListOf<String>()

            for (line in lines) {
                val sepIdx = line.indexOfAny(charArrayOf(':', '='))
                if (sepIdx in 1..24) {
                    val key = line.substring(0, sepIdx).trim().lowercase()
                    val value = line.substring(sepIdx + 1).trim()
                    when {
                        key in setOf("network", "ssid", "wifi", "wi-fi") -> {
                            parsedUser = sanitizeSingleLine(value, MAX_USERNAME)
                            parsedCategory = SecretCategory.HOME_WIFI
                            if (parsedTitle.isBlank()) {
                                parsedTitle = sanitizeSingleLine("$value Wi-Fi", MAX_TITLE)
                            }
                        }
                        key in setOf("title", "name", "site", "service", "app") -> {
                            if (parsedTitle.isBlank()) parsedTitle = sanitizeSingleLine(value, MAX_TITLE)
                        }
                        key in setOf("user", "username", "email", "login", "account", "id") -> {
                            parsedUser = sanitizeSingleLine(value, MAX_USERNAME)
                        }
                        key in setOf("pass", "password", "pin", "code", "secret", "key", "passcode") -> {
                            parsedSecret = sanitizeSecret(value, MAX_SECRET)
                        }
                        else -> extraNotes.add(line)
                    }
                } else {
                    extraNotes.add(line)
                }
            }

            if (parsedSecret.isNotBlank() || parsedUser.isNotBlank()) {
                return IncomingSecretDraft(
                    title = parsedTitle.ifBlank {
                        sanitizeSingleLine(extraNotes.firstOrNull().orEmpty(), MAX_TITLE)
                    },
                    category = parsedCategory ?: inferCategory(parsedTitle, trimmed),
                    username = parsedUser,
                    secretValue = parsedSecret.ifBlank {
                        sanitizeSecret(trimmed, MAX_SECRET)
                    },
                    note = sanitizeMultiline(extraNotes.joinToString("\n"), MAX_NOTE),
                    isShared = true,
                    sourceLabel = sourceLabel
                )
            }
        }

        // 3. Single shared value or short snippet
        val safeSubject = sanitizeSingleLine(subject, MAX_TITLE)
        val isLikelySecret = trimmed.length <= 128 && !trimmed.contains('\n')
        return IncomingSecretDraft(
            title = safeSubject,
            category = inferCategory(safeSubject, trimmed),
            username = "",
            secretValue = if (isLikelySecret) sanitizeSecret(trimmed, MAX_SECRET) else "",
            note = if (isLikelySecret) "" else sanitizeMultiline(trimmed, MAX_NOTE),
            isShared = true,
            sourceLabel = sourceLabel
        )
    }

    private fun extractWifiField(wifiString: String, field: String): String {
        val regex = Regex("""(?:^|[;:])$field:((?:\\.|[^;])*)""")
        val raw = regex.find(wifiString)?.groupValues?.getOrNull(1).orEmpty()
        return raw.replace("\\;", ";").replace("\\:", ":").replace("\\\\", "\\")
    }

    private fun inferCategory(title: String, body: String): SecretCategory {
        val combined = "$title $body".lowercase()
        return when {
            combined.contains("wifi") || combined.contains("wi-fi") || combined.contains("ssid") ->
                SecretCategory.HOME_WIFI
            combined.contains("flight") || combined.contains("booking") || combined.contains("passport") ||
                combined.contains("hotel") || combined.contains("pnr") ->
                SecretCategory.TRAVEL
            combined.contains("recovery") || combined.contains("backup code") || combined.contains("2fa") ->
                SecretCategory.RECOVERY_CODES
            combined.contains("door") || combined.contains("gate") || combined.contains("garage") ||
                combined.contains("alarm") || combined.contains("keypad") ->
                SecretCategory.HOME
            else -> SecretCategory.LOGINS
        }
    }

    private fun parseCategoryHint(hint: String?): SecretCategory {
        if (hint.isNullOrBlank()) return SecretCategory.LOGINS
        val normalized = hint.trim().uppercase().replace("-", "_").replace(" ", "_")
        return SecretCategory.entries.firstOrNull {
            it.name == normalized || it.displayName.equals(hint.trim(), ignoreCase = true)
        } ?: inferCategory(hint, "")
    }

    private fun sanitizeSingleLine(value: String?, maxLen: Int): String =
        value.orEmpty()
            .replace(Regex("[\\p{Cntrl}]+"), " ")
            .trim()
            .take(maxLen)

    private fun sanitizeSecret(value: String?, maxLen: Int): String =
        value.orEmpty()
            .replace("\u0000", "")
            .replace("\r", "")
            .trim()
            .take(maxLen)

    @Suppress("DEPRECATION")
    private fun extractStreamUri(intent: Intent): Uri? {
        val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
        return uri?.takeIf { it.scheme.equals("content", ignoreCase = true) }
    }

    private fun sanitizeMultiline(value: String?, maxLen: Int): String =
        value.orEmpty()
            .replace("\u0000", "")
            .replace("\r\n", "\n")
            .trim()
            .take(maxLen)
}
