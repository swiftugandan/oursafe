package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.model.PairedDevice
import com.example.data.model.SyncTransport
import com.example.data.model.VaultProfile
import com.example.security.VaultCryptoManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private val Context.vaultDataStore: DataStore<Preferences> by preferencesDataStore(name = "oursafe_prefs")

class VaultPreferencesRepository(
    private val context: Context,
    private val cryptoManager: VaultCryptoManager
) {
    private object Keys {
        val HAS_ONBOARDED = booleanPreferencesKey("has_completed_onboarding")
        val OWNER_NAME = stringPreferencesKey("owner_name")
        val OWNER_INITIALS = stringPreferencesKey("owner_initials")
        val PARTNER_NAME = stringPreferencesKey("partner_name")
        val PARTNER_INITIALS = stringPreferencesKey("partner_initials")
        val IS_PAIRED = booleanPreferencesKey("is_paired")
        val PARTNER_DEVICE_NAME = stringPreferencesKey("partner_device_name")
        val PAIRED_DEVICES_CIPHER = stringPreferencesKey("paired_devices_cipher")
        val DEFAULT_SYNC_TRANSPORT = stringPreferencesKey("default_sync_transport")
        val TRUSTED_HOME_NETWORK = stringPreferencesKey("trusted_home_network")
        val LAST_SYNCED_AT = longPreferencesKey("last_synced_at")
        val VAULT_SYNC_KEY_CIPHER = stringPreferencesKey("vault_sync_key_cipher")
        val LOCAL_DEVICE_ID = stringPreferencesKey("local_device_id")
        val PIN_VERIFIER_CIPHER = stringPreferencesKey("vault_pin_verifier_cipher")
        val BIOMETRIC_ENABLED = booleanPreferencesKey("vault_biometric_enabled")
        val FAILED_PIN_ATTEMPTS = intPreferencesKey("vault_failed_pin_attempts")
        val PIN_LOCKOUT_UNTIL = longPreferencesKey("vault_pin_lockout_until")
        val AUTO_SYNC_ON_WIFI = booleanPreferencesKey("auto_sync_on_wifi")
    }

    val profileFlow: Flow<VaultProfile> = context.vaultDataStore.data.map { prefs ->
        val encryptedKey = prefs[Keys.VAULT_SYNC_KEY_CIPHER].orEmpty()
        val syncKey = if (encryptedKey.isNotEmpty()) cryptoManager.decryptLocal(encryptedKey) else ""
        val hasPin = !prefs[Keys.PIN_VERIFIER_CIPHER].isNullOrBlank()
        val legacyPaired = prefs[Keys.IS_PAIRED] ?: false
        val partnerName = prefs[Keys.PARTNER_NAME] ?: "Sarah"
        val partnerInitials = prefs[Keys.PARTNER_INITIALS] ?: "SM"
        val partnerDeviceName = prefs[Keys.PARTNER_DEVICE_NAME].orEmpty()
        val lastSyncedAt = prefs[Keys.LAST_SYNCED_AT]
        val defaultTransport = SyncTransport.fromName(prefs[Keys.DEFAULT_SYNC_TRANSPORT])

        val storedDevices = decodePairedDevices(prefs[Keys.PAIRED_DEVICES_CIPHER].orEmpty())
        // Seamlessly hydrate a PairedDevice entry for vaults paired prior to multi-device tracking
        val pairedDevices = if (storedDevices.isEmpty() && legacyPaired && partnerDeviceName.isNotBlank()) {
            listOf(
                PairedDevice(
                    deviceId = buildFallbackDeviceId(partnerName, partnerDeviceName),
                    deviceName = partnerDeviceName,
                    ownerName = partnerName,
                    ownerInitials = partnerInitials,
                    transport = defaultTransport,
                    pairedAtMillis = lastSyncedAt ?: System.currentTimeMillis(),
                    lastSyncedAtMillis = lastSyncedAt
                )
            )
        } else {
            storedDevices
        }

        VaultProfile(
            hasCompletedOnboarding = prefs[Keys.HAS_ONBOARDED] ?: false,
            ownerName = prefs[Keys.OWNER_NAME] ?: "You",
            ownerInitials = prefs[Keys.OWNER_INITIALS] ?: "JD",
            partnerName = partnerName,
            partnerInitials = partnerInitials,
            isPaired = pairedDevices.isNotEmpty() || legacyPaired,
            partnerDeviceName = partnerDeviceName.ifBlank { pairedDevices.firstOrNull()?.deviceName.orEmpty() },
            partnerFingerprint = cryptoManager.computeSafetyFingerprint(syncKey),
            pairedDevices = pairedDevices,
            defaultSyncTransport = defaultTransport,
            trustedHomeNetwork = prefs[Keys.TRUSTED_HOME_NETWORK] ?: "OurHome",
            lastSyncedAt = lastSyncedAt,
            vaultSyncKeyBase64 = syncKey,
            localDeviceId = prefs[Keys.LOCAL_DEVICE_ID].orEmpty(),
            hasPinLock = hasPin,
            isBiometricEnabled = hasPin && (prefs[Keys.BIOMETRIC_ENABLED] ?: false),
            failedPinAttempts = prefs[Keys.FAILED_PIN_ATTEMPTS] ?: 0,
            pinLockoutUntilMillis = prefs[Keys.PIN_LOCKOUT_UNTIL] ?: 0L,
            autoSyncOnWifi = prefs[Keys.AUTO_SYNC_ON_WIFI] ?: true
        )
    }

    suspend fun ensureInitialized(): VaultProfile {
        val current = profileFlow.first()
        if (current.vaultSyncKeyBase64.isBlank() || current.localDeviceId.isBlank()) {
            val newKey = current.vaultSyncKeyBase64.ifBlank { cryptoManager.generateNewSyncKeyBase64() }
            val newDeviceId = current.localDeviceId.ifBlank { cryptoManager.generateLocalDeviceId() }
            context.vaultDataStore.edit { prefs ->
                prefs[Keys.VAULT_SYNC_KEY_CIPHER] = cryptoManager.encryptLocal(newKey)
                prefs[Keys.LOCAL_DEVICE_ID] = newDeviceId
                if (prefs[Keys.DEFAULT_SYNC_TRANSPORT] == null) {
                    prefs[Keys.DEFAULT_SYNC_TRANSPORT] = SyncTransport.HOME_WIFI.name
                }
            }
        }
        return profileFlow.first()
    }

    suspend fun completeOnboarding(
        isPaired: Boolean,
        partnerName: String = "Sarah",
        partnerInitials: String = "SM",
        partnerDeviceName: String = "Sarah's Phone",
        trustedNetwork: String = "OurHome",
        syncTimestamp: Long? = null
    ) {
        ensureInitialized()
        context.vaultDataStore.edit { prefs ->
            prefs[Keys.HAS_ONBOARDED] = true
            prefs[Keys.IS_PAIRED] = isPaired
            prefs[Keys.PARTNER_NAME] = partnerName
            prefs[Keys.PARTNER_INITIALS] = partnerInitials
            prefs[Keys.PARTNER_DEVICE_NAME] = partnerDeviceName
            prefs[Keys.TRUSTED_HOME_NETWORK] = trustedNetwork
            if (syncTimestamp != null) {
                prefs[Keys.LAST_SYNCED_AT] = syncTimestamp
            }
            if (isPaired && partnerDeviceName.isNotBlank()) {
                val now = syncTimestamp ?: System.currentTimeMillis()
                val seeded = listOf(
                    PairedDevice(
                        deviceId = buildFallbackDeviceId(partnerName, partnerDeviceName),
                        deviceName = partnerDeviceName,
                        ownerName = partnerName,
                        ownerInitials = sanitizeInitials(partnerInitials, "SM"),
                        transport = SyncTransport.HOME_WIFI,
                        pairedAtMillis = now,
                        lastSyncedAtMillis = syncTimestamp
                    )
                )
                prefs[Keys.PAIRED_DEVICES_CIPHER] = encodePairedDevices(seeded)
            } else {
                prefs[Keys.PAIRED_DEVICES_CIPHER] = ""
            }
        }
    }

    suspend fun updateNames(
        ownerName: String,
        ownerInitials: String,
        partnerName: String,
        partnerInitials: String,
        trustedHomeNetwork: String
    ) {
        context.vaultDataStore.edit { prefs ->
            prefs[Keys.OWNER_NAME] = ownerName.trim().ifBlank { "You" }
            prefs[Keys.OWNER_INITIALS] = sanitizeInitials(ownerInitials, "JD")
            prefs[Keys.PARTNER_NAME] = partnerName.trim().ifBlank { "Sarah" }
            prefs[Keys.PARTNER_INITIALS] = sanitizeInitials(partnerInitials, "SM")
            prefs[Keys.TRUSTED_HOME_NETWORK] = trustedHomeNetwork.trim().ifBlank { "OurHome" }
        }
    }

    suspend fun updateDefaultSyncTransport(transport: SyncTransport) {
        context.vaultDataStore.edit { prefs ->
            prefs[Keys.DEFAULT_SYNC_TRANSPORT] = transport.name
        }
    }

    suspend fun setAutoSyncOnWifi(enabled: Boolean) {
        context.vaultDataStore.edit { prefs ->
            prefs[Keys.AUTO_SYNC_ON_WIFI] = enabled
        }
    }

    suspend fun recordPairAndSync(
        partnerDeviceId: String? = null,
        partnerName: String?,
        partnerInitials: String?,
        partnerDeviceName: String?,
        transport: SyncTransport? = null,
        sharedSyncKeyBase64: String? = null,
        trustedNetwork: String? = null,
        syncTimestamp: Long = System.currentTimeMillis()
    ) {
        ensureInitialized()
        context.vaultDataStore.edit { prefs ->
            val resolvedPartnerName = partnerName?.trim()?.takeIf { it.isNotBlank() }
                ?: prefs[Keys.PARTNER_NAME]
                ?: "Partner"
            val resolvedInitials = partnerInitials?.let { sanitizeInitials(it, "SM") }
                ?: prefs[Keys.PARTNER_INITIALS]
                ?: "SM"
            val resolvedDeviceName = partnerDeviceName?.trim()?.takeIf { it.isNotBlank() }
                ?: prefs[Keys.PARTNER_DEVICE_NAME]?.takeIf { it.isNotBlank() }
                ?: "$resolvedPartnerName's Phone"
            val resolvedTransport = transport
                ?: SyncTransport.fromName(prefs[Keys.DEFAULT_SYNC_TRANSPORT])

            prefs[Keys.HAS_ONBOARDED] = true
            prefs[Keys.IS_PAIRED] = true
            prefs[Keys.PARTNER_NAME] = resolvedPartnerName
            prefs[Keys.PARTNER_INITIALS] = resolvedInitials
            prefs[Keys.PARTNER_DEVICE_NAME] = resolvedDeviceName
            if (!trustedNetwork.isNullOrBlank()) {
                prefs[Keys.TRUSTED_HOME_NETWORK] = trustedNetwork.trim()
            }
            if (!sharedSyncKeyBase64.isNullOrBlank()) {
                prefs[Keys.VAULT_SYNC_KEY_CIPHER] = cryptoManager.encryptLocal(sharedSyncKeyBase64)
            }
            prefs[Keys.LAST_SYNCED_AT] = syncTimestamp

            val existingList = decodePairedDevices(prefs[Keys.PAIRED_DEVICES_CIPHER].orEmpty()).toMutableList()
            val cleanDeviceId = partnerDeviceId?.trim()?.takeIf { it.isNotBlank() }
                ?: buildFallbackDeviceId(resolvedPartnerName, resolvedDeviceName)

            val matchIndex = existingList.indexOfFirst { existing ->
                existing.deviceId == cleanDeviceId ||
                    (existing.deviceName.equals(resolvedDeviceName, ignoreCase = true) &&
                        existing.ownerName.equals(resolvedPartnerName, ignoreCase = true))
            }

            if (matchIndex >= 0) {
                val previous = existingList[matchIndex]
                existingList[matchIndex] = previous.copy(
                    deviceId = cleanDeviceId,
                    deviceName = resolvedDeviceName,
                    ownerName = resolvedPartnerName,
                    ownerInitials = resolvedInitials,
                    transport = resolvedTransport,
                    lastSyncedAtMillis = syncTimestamp
                )
            } else {
                existingList.add(
                    0,
                    PairedDevice(
                        deviceId = cleanDeviceId,
                        deviceName = resolvedDeviceName,
                        ownerName = resolvedPartnerName,
                        ownerInitials = resolvedInitials,
                        transport = resolvedTransport,
                        pairedAtMillis = syncTimestamp,
                        lastSyncedAtMillis = syncTimestamp
                    )
                )
            }
            prefs[Keys.PAIRED_DEVICES_CIPHER] = encodePairedDevices(existingList)
        }
    }

    /**
     * Revokes a single paired device and rotates the shared 256-bit vault sync key
     * so the revoked phone can no longer decrypt future sync envelopes.
     */
    suspend fun revokePairedDevice(deviceId: String): PairedDevice? {
        val rotatedKey = cryptoManager.generateNewSyncKeyBase64()
        var removed: PairedDevice? = null
        context.vaultDataStore.edit { prefs ->
            val currentList = decodePairedDevices(prefs[Keys.PAIRED_DEVICES_CIPHER].orEmpty())
            val effectiveList = if (currentList.isEmpty() && (prefs[Keys.IS_PAIRED] == true)) {
                val name = prefs[Keys.PARTNER_NAME] ?: "Partner"
                val devName = prefs[Keys.PARTNER_DEVICE_NAME].orEmpty().ifBlank { "Partner's Phone" }
                listOf(
                    PairedDevice(
                        deviceId = buildFallbackDeviceId(name, devName),
                        deviceName = devName,
                        ownerName = name,
                        ownerInitials = prefs[Keys.PARTNER_INITIALS] ?: "SM",
                        transport = SyncTransport.fromName(prefs[Keys.DEFAULT_SYNC_TRANSPORT]),
                        pairedAtMillis = prefs[Keys.LAST_SYNCED_AT] ?: System.currentTimeMillis(),
                        lastSyncedAtMillis = prefs[Keys.LAST_SYNCED_AT]
                    )
                )
            } else {
                currentList
            }

            removed = effectiveList.firstOrNull { it.deviceId == deviceId }
            val remaining = effectiveList.filterNot { it.deviceId == deviceId }

            prefs[Keys.PAIRED_DEVICES_CIPHER] = encodePairedDevices(remaining)
            prefs[Keys.IS_PAIRED] = remaining.isNotEmpty()
            prefs[Keys.PARTNER_DEVICE_NAME] = remaining.firstOrNull()?.deviceName.orEmpty()
            prefs[Keys.VAULT_SYNC_KEY_CIPHER] = cryptoManager.encryptLocal(rotatedKey)
        }
        return removed
    }

    /**
     * Rotates the shared 256-bit sync key before refreshing pairing with an existing device.
     */
    suspend fun rotateSyncKeyForRefresh() {
        val rotatedKey = cryptoManager.generateNewSyncKeyBase64()
        context.vaultDataStore.edit { prefs ->
            prefs[Keys.VAULT_SYNC_KEY_CIPHER] = cryptoManager.encryptLocal(rotatedKey)
        }
    }

    suspend fun revokePartnerAccess() {
        val rotatedKey = cryptoManager.generateNewSyncKeyBase64()
        context.vaultDataStore.edit { prefs ->
            prefs[Keys.IS_PAIRED] = false
            prefs[Keys.PARTNER_DEVICE_NAME] = ""
            prefs[Keys.PAIRED_DEVICES_CIPHER] = ""
            prefs[Keys.VAULT_SYNC_KEY_CIPHER] = cryptoManager.encryptLocal(rotatedKey)
        }
    }

    suspend fun restoreSyncKey(syncKeyBase64: String) {
        context.vaultDataStore.edit { prefs ->
            prefs[Keys.VAULT_SYNC_KEY_CIPHER] = cryptoManager.encryptLocal(syncKeyBase64)
        }
    }

    suspend fun saveVaultPin(pin: String, enableBiometric: Boolean? = null) {
        require(pin.length == 6 && pin.all { it.isDigit() }) { "Vault PIN must be 6 digits" }
        val encryptedVerifier = withContext(Dispatchers.Default) {
            cryptoManager.createEncryptedPinVerifier(pin)
        }
        context.vaultDataStore.edit { prefs ->
            prefs[Keys.PIN_VERIFIER_CIPHER] = encryptedVerifier
            prefs[Keys.FAILED_PIN_ATTEMPTS] = 0
            prefs[Keys.PIN_LOCKOUT_UNTIL] = 0L
            if (enableBiometric != null) {
                prefs[Keys.BIOMETRIC_ENABLED] = enableBiometric
            }
        }
    }

    suspend fun verifyVaultPin(candidatePin: String): Boolean {
        val prefs = context.vaultDataStore.data.first()
        val now = System.currentTimeMillis()
        val lockoutUntil = prefs[Keys.PIN_LOCKOUT_UNTIL] ?: 0L
        if (lockoutUntil > now) return false

        val storedRecord = prefs[Keys.PIN_VERIFIER_CIPHER].orEmpty()
        val matches = withContext(Dispatchers.Default) {
            cryptoManager.verifyEncryptedPin(candidatePin, storedRecord)
        }
        if (matches) {
            context.vaultDataStore.edit { editPrefs ->
                editPrefs[Keys.FAILED_PIN_ATTEMPTS] = 0
                editPrefs[Keys.PIN_LOCKOUT_UNTIL] = 0L
            }
        } else {
            val nextFailures = (prefs[Keys.FAILED_PIN_ATTEMPTS] ?: 0) + 1
            val cooldownMs = when {
                nextFailures >= 10 -> 120_000L
                nextFailures >= 8 -> 60_000L
                nextFailures >= 5 -> 30_000L
                else -> 0L
            }
            context.vaultDataStore.edit { editPrefs ->
                editPrefs[Keys.FAILED_PIN_ATTEMPTS] = nextFailures
                editPrefs[Keys.PIN_LOCKOUT_UNTIL] = if (cooldownMs > 0L) now + cooldownMs else 0L
            }
        }
        return matches
    }

    suspend fun setBiometricEnabled(enabled: Boolean) {
        context.vaultDataStore.edit { prefs ->
            prefs[Keys.BIOMETRIC_ENABLED] = enabled
        }
    }

    suspend fun resetPinLockoutState() {
        context.vaultDataStore.edit { prefs ->
            prefs[Keys.FAILED_PIN_ATTEMPTS] = 0
            prefs[Keys.PIN_LOCKOUT_UNTIL] = 0L
        }
    }

    private fun encodePairedDevices(devices: List<PairedDevice>): String {
        if (devices.isEmpty()) return ""
        val array = JSONArray()
        devices.forEach { d ->
            array.put(
                JSONObject().apply {
                    put("id", d.deviceId)
                    put("deviceName", d.deviceName)
                    put("ownerName", d.ownerName)
                    put("ownerInitials", d.ownerInitials)
                    put("transport", d.transport.name)
                    put("pairedAt", d.pairedAtMillis)
                    put("lastSyncedAt", d.lastSyncedAtMillis ?: 0L)
                }
            )
        }
        return cryptoManager.encryptLocal(array.toString())
    }

    private fun decodePairedDevices(encrypted: String): List<PairedDevice> {
        if (encrypted.isBlank()) return emptyList()
        val plain = cryptoManager.decryptLocal(encrypted)
        if (plain.isBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(plain)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    val id = obj.optString("id").trim()
                    val deviceName = obj.optString("deviceName").trim()
                    if (id.isNotBlank() && deviceName.isNotBlank()) {
                        val lastSynced = obj.optLong("lastSyncedAt", 0L).takeIf { it > 0L }
                        add(
                            PairedDevice(
                                deviceId = id,
                                deviceName = deviceName,
                                ownerName = obj.optString("ownerName", "Partner").ifBlank { "Partner" },
                                ownerInitials = sanitizeInitials(obj.optString("ownerInitials", "SM"), "SM"),
                                transport = SyncTransport.fromName(obj.optString("transport")),
                                pairedAtMillis = obj.optLong("pairedAt", System.currentTimeMillis()),
                                lastSyncedAtMillis = lastSynced
                            )
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun buildFallbackDeviceId(ownerName: String, deviceName: String): String {
        val raw = "${ownerName.trim().lowercase()}_${deviceName.trim().lowercase()}"
            .filter { it.isLetterOrDigit() || it == '_' }
            .take(28)
        return "dev_${raw.ifBlank { "partner" }}"
    }

    private fun sanitizeInitials(input: String, fallback: String): String {
        val letters = input.trim().uppercase().filter { it.isLetterOrDigit() }.take(2)
        return letters.ifBlank { fallback }
    }
}
