package com.example.sync

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Base64
import com.example.data.IncomingSyncedFile
import com.example.data.model.SecretCategory
import com.example.data.model.SecretItem
import com.example.data.model.VaultProfile
import com.example.security.VaultCryptoManager
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.json.JSONArray
import org.json.JSONObject

data class PairingInvitePayload(
    val deviceId: String,
    val ownerName: String,
    val ownerInitials: String,
    val deviceName: String,
    val syncKeyBase64: String,
    val trustedNetwork: String
)

data class DecodedSyncPayload(
    val senderDeviceId: String = "",
    val senderName: String,
    val senderInitials: String,
    val senderDeviceName: String,
    val timestamp: Long,
    val secrets: List<SecretItem>,
    val files: Map<String, IncomingSyncedFile> = emptyMap()
)

data class WifiPairingQrPayload(
    val hostAddress: String,
    val port: Int,
    val pairingPin: String,
    val ownerName: String,
    val deviceName: String,
    val trustedNetwork: String
)

sealed interface ParsedOurSafeCode {
    data class Pairing(val invite: PairingInvitePayload) : ParsedOurSafeCode
    data class WifiPairingQr(val payload: WifiPairingQrPayload) : ParsedOurSafeCode
    data class Sync(val payload: DecodedSyncPayload) : ParsedOurSafeCode
    data class Invalid(val reason: String) : ParsedOurSafeCode
}

class SyncPayloadCodec(private val cryptoManager: VaultCryptoManager) {

    fun encodeWifiPairingQr(
        hostAddress: String,
        port: Int,
        pairingPin: String,
        profile: VaultProfile,
        deviceName: String
    ): String {
        val obj = JSONObject().apply {
            put("v", 1)
            put("type", "WIFI_PAIR")
            put("host", hostAddress)
            put("port", port)
            put("pin", pairingPin)
            put("ownerName", profile.ownerName)
            put("deviceName", deviceName)
            put("net", profile.trustedHomeNetwork)
        }
        return "$PREFIX$obj"
    }

    fun encodePairingInvite(profile: VaultProfile, deviceName: String): String {
        val obj = JSONObject().apply {
            put("v", 1)
            put("type", "PAIR")
            put("deviceId", profile.localDeviceId)
            put("ownerName", profile.ownerName)
            put("ownerInitials", profile.ownerInitials)
            put("deviceName", deviceName)
            put("syncKey", profile.vaultSyncKeyBase64)
            put("net", profile.trustedHomeNetwork)
        }
        return "$PREFIX$obj"
    }

    fun encodeEncryptedSyncEnvelope(
        profile: VaultProfile,
        deviceName: String,
        sharedSecrets: List<SecretItem>,
        fileBytesBySecretId: Map<String, ByteArray> = emptyMap()
    ): String {
        val secretsArray = JSONArray()
        sharedSecrets.filter { it.isShared }.forEach { item ->
            secretsArray.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("title", item.title)
                    put("category", item.category.name)
                    put("username", item.username)
                    put("secret", item.secretValue)
                    put("note", item.note)
                    put("createdAt", item.createdAt)
                    put("updatedAt", item.updatedAt)
                    put("hlc", item.hlcTimestamp)
                    put("dig", item.contentDigest)
                    put("del", item.isDeleted)
                    if (item.deletedAt != null) put("delAt", item.deletedAt)
                    val attachedBytes = if (!item.isDeleted) fileBytesBySecretId[item.id] else null
                    if (attachedBytes != null && !item.attachmentName.isNullOrBlank()) {
                        put("attName", item.attachmentName)
                        put("attMime", item.attachmentMimeType ?: "application/octet-stream")
                        put("attSha256", SyncDigestUtil.sha256Hex(attachedBytes))
                        put("attB64", Base64.encodeToString(attachedBytes, Base64.NO_WRAP))
                    }
                }
            )
        }
        val encrypted = cryptoManager.encryptWithSyncKey(
            plaintext = secretsArray.toString(),
            syncKeyBase64 = profile.vaultSyncKeyBase64
        )
        val envelope = JSONObject().apply {
            put("v", 1)
            put("type", "SYNC")
            put("senderDeviceId", profile.localDeviceId)
            put("senderName", profile.ownerName)
            put("senderInitials", profile.ownerInitials)
            put("senderDeviceName", deviceName)
            put("timestamp", System.currentTimeMillis())
            put("iv", encrypted.ivBase64)
            put("ct", encrypted.ciphertextBase64)
        }
        return "$PREFIX$envelope"
    }

    fun decodeOurSafeCode(raw: String, localSyncKeyBase64: String): ParsedOurSafeCode {
        if (raw.length > MAX_ENVELOPE_CHARS) {
            return ParsedOurSafeCode.Invalid("Sync packet exceeds maximum safety size.")
        }
        val trimmed = raw.trim()
        val jsonText = if (trimmed.startsWith(PREFIX)) {
            trimmed.removePrefix(PREFIX)
        } else {
            trimmed
        }
        return try {
            val obj = JSONObject(jsonText)
            when (obj.optString("type")) {
                "WIFI_PAIR" -> {
                    val host = obj.optString("host").trim()
                    val port = obj.optInt("port", -1)
                    val pin = obj.optString("pin").trim()
                    if (host.isBlank() || port !in 1024..65535 || pin.length != 6 || !pin.all { it.isDigit() }) {
                        return ParsedOurSafeCode.Invalid("Wi-Fi pairing QR code is incomplete or invalid.")
                    }
                    ParsedOurSafeCode.WifiPairingQr(
                        WifiPairingQrPayload(
                            hostAddress = host,
                            port = port,
                            pairingPin = pin,
                            ownerName = obj.optString("ownerName", "Partner"),
                            deviceName = obj.optString("deviceName", "Partner's Phone"),
                            trustedNetwork = obj.optString("net", "OurHome")
                        )
                    )
                }

                "PAIR" -> {
                    val key = obj.optString("syncKey").trim()
                    val decodedKey = runCatching { Base64.decode(key, Base64.NO_WRAP) }.getOrNull()
                    if (decodedKey == null || decodedKey.size != 32) {
                        return ParsedOurSafeCode.Invalid("Pairing code contains an invalid encryption key.")
                    }
                    ParsedOurSafeCode.Pairing(
                        PairingInvitePayload(
                            deviceId = obj.optString("deviceId", "partner"),
                            ownerName = obj.optString("ownerName", "Partner"),
                            ownerInitials = obj.optString("ownerInitials", "SM"),
                            deviceName = obj.optString("deviceName", "Partner's Phone"),
                            syncKeyBase64 = Base64.encodeToString(decodedKey, Base64.NO_WRAP),
                            trustedNetwork = obj.optString("net", "OurHome")
                        )
                    )
                }

                "SYNC" -> {
                    val iv = obj.optString("iv")
                    val ct = obj.optString("ct")
                    if (iv.isBlank() || ct.isBlank()) {
                        return ParsedOurSafeCode.Invalid("Sync packet is incomplete.")
                    }
                    val decrypted = cryptoManager.decryptWithSyncKey(
                        payload = VaultCryptoManager.EncryptedPayload(iv, ct),
                        syncKeyBase64 = localSyncKeyBase64
                    ) ?: return ParsedOurSafeCode.Invalid(
                        "Unable to decrypt sync packet. Make sure both phones are paired together."
                    )
                    val array = JSONArray(decrypted)
                    val filesMap = mutableMapOf<String, IncomingSyncedFile>()
                    val items = buildList {
                        for (i in 0 until array.length()) {
                            val row = array.getJSONObject(i)
                            val secretId = row.optString("id").trim()
                            if (secretId.isBlank()) continue
                            val isDeleted = row.optBoolean("del", false)
                            val attB64 = row.optString("attB64")
                            val attName = row.optString("attName")
                            val attMime = row.optString("attMime", "application/octet-stream")
                            val expectedSha = row.optString("attSha256")
                            if (!isDeleted && attB64.isNotBlank() && attName.isNotBlank()) {
                                runCatching { Base64.decode(attB64, Base64.NO_WRAP) }.getOrNull()?.let { bytes ->
                                    val digestOk = expectedSha.isBlank() ||
                                        SyncDigestUtil.sha256Hex(bytes).equals(expectedSha, ignoreCase = true)
                                    if (digestOk) {
                                        filesMap[secretId] = IncomingSyncedFile(
                                            secretId = secretId,
                                            displayName = attName,
                                            mimeType = attMime,
                                            plainBytes = bytes
                                        )
                                    }
                                }
                            }
                            add(
                                SecretItem(
                                    id = secretId,
                                    title = row.optString("title"),
                                    category = SecretCategory.fromName(row.optString("category")),
                                    username = row.optString("username"),
                                    secretValue = row.optString("secret"),
                                    note = row.optString("note"),
                                    isShared = true,
                                    createdAt = row.optLong("createdAt", System.currentTimeMillis()),
                                    updatedAt = row.optLong("updatedAt", System.currentTimeMillis()),
                                    lastSyncedAt = System.currentTimeMillis(),
                                    attachmentName = attName.takeIf { it.isNotBlank() },
                                    attachmentMimeType = attMime.takeIf { attName.isNotBlank() },
                                    attachmentSizeBytes = filesMap[secretId]?.plainBytes?.size?.toLong() ?: 0L,
                                    isDeleted = isDeleted,
                                    deletedAt = row.optLong("delAt", 0L).takeIf { it > 0L },
                                    hlcTimestamp = row.optString("hlc"),
                                    contentDigest = row.optString("dig")
                                )
                            )
                        }
                    }
                    ParsedOurSafeCode.Sync(
                        DecodedSyncPayload(
                            senderDeviceId = obj.optString("senderDeviceId"),
                            senderName = obj.optString("senderName", "Partner"),
                            senderInitials = obj.optString("senderInitials", "SM"),
                            senderDeviceName = obj.optString("senderDeviceName", "Partner's Phone"),
                            timestamp = obj.optLong("timestamp", System.currentTimeMillis()),
                            secrets = items,
                            files = filesMap
                        )
                    )
                }

                else -> ParsedOurSafeCode.Invalid("Not a recognized OurSafe pairing or sync code.")
            }
        } catch (_: Exception) {
            ParsedOurSafeCode.Invalid("Could not read OurSafe code format.")
        }
    }

    fun generateQrBitmap(content: String, sizePx: Int = 640): Bitmap? {
        if (content.isBlank()) return null
        return try {
            val hints = mapOf(
                EncodeHintType.MARGIN to 1,
                EncodeHintType.CHARACTER_SET to "UTF-8"
            )
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
            val pixels = IntArray(sizePx * sizePx)
            val darkColor = Color.rgb(26, 28, 27)
            val lightColor = Color.rgb(252, 251, 248)
            for (y in 0 until sizePx) {
                val offset = y * sizePx
                for (x in 0 until sizePx) {
                    pixels[offset + x] = if (matrix.get(x, y)) darkColor else lightColor
                }
            }
            Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888).apply {
                setPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx)
            }
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private const val PREFIX = "OURSAFE1:"
        private const val MAX_ENVELOPE_CHARS = 12 * 1024 * 1024
    }
}
