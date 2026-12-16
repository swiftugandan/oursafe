package com.example

import android.content.Context
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.example.security.PostQuantumPairingCrypto
import com.example.security.VaultCryptoManager
import com.example.sync.HomeNetworkSyncManager
import com.example.sync.WifiHostIdentity
import com.example.sync.WifiPairingSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.io.PrintWriter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PostQuantumPairingTest {

    @Test
    fun `ml-kem-1024 encapsulation and decapsulation produce matching 256-bit secrets`() {
        val pq = PostQuantumPairingCrypto()
        val keyPair = pq.generateEphemeralKeyPair()
        val encap = pq.encapsulate(keyPair.encapsulationKeyBase64)
        val decapped = pq.decapsulate(keyPair.privateKey, encap.ciphertextBase64)

        assertEquals(PostQuantumPairingCrypto.ML_KEM_SHARED_SECRET_BYTES, encap.sharedSecret.size)
        assertArrayEquals(encap.sharedSecret, decapped)

        // Malformed encapsulation key size is rejected
        val badKeyResult = runCatching { pq.encapsulate(Base64.encodeToString(ByteArray(32), Base64.NO_WRAP)) }
        assertTrue(badKeyResult.isFailure)

        // Malformed ciphertext size is rejected
        val badCtResult = runCatching { pq.decapsulate(keyPair.privateKey, Base64.encodeToString(ByteArray(64), Base64.NO_WRAP)) }
        assertTrue(badCtResult.isFailure)
    }

    @Test
    fun `end-to-end post-quantum wifi pairing succeeds and defends against passive eavesdropping`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val crypto = VaultCryptoManager()
        val hostManager = HomeNetworkSyncManager(context, crypto)
        val joinerManager = HomeNetworkSyncManager(context, crypto)

        val expectedInvite = """OURSAFE1:{"type":"PAIR","deviceId":"HOST1","ownerName":"Alex","ownerInitials":"AL","deviceName":"Pixel","syncKey":"${crypto.generateNewSyncKeyBase64()}"}"""
        val pairingPin = "482917"
        val session = WifiPairingSession(
            pairingPin = pairingPin,
            saltBase64 = crypto.generateRandomBytesBase64(16),
            expiresAtMillis = System.currentTimeMillis() + 60_000L,
            remainingAttempts = 5
        )
        val hostIdentity = WifiHostIdentity(
            deviceId = "HOST1",
            ownerName = "Alex",
            ownerInitials = "AL",
            deviceName = "Alex Pixel"
        )

        val joinerToHostOut = PipedOutputStream()
        val joinerToHostIn = PipedInputStream(joinerToHostOut, 65_536)
        val hostToJoinerOut = PipedOutputStream()
        val hostToJoinerIn = PipedInputStream(hostToJoinerOut, 65_536)

        val recordedWireMessages = mutableListOf<JSONObject>()
        var hostSawJoinerName: String? = null

        val hostJob = async(Dispatchers.IO) {
            val reader = BufferedReader(InputStreamReader(joinerToHostIn, Charsets.UTF_8))
            val writer = PrintWriter(hostToJoinerOut, true)
            val helloLine = reader.readLine()
            val helloJson = JSONObject(helloLine)
            recordedWireMessages.add(helloJson)

            hostManager.executeHostPqPairingForTest(
                hello = helloJson,
                reader = reader,
                writer = writer,
                hostIdentity = hostIdentity,
                session = session,
                pairingInviteProvider = { expectedInvite },
                onHostPairedWithJoiner = { _, name, _, _ -> hostSawJoinerName = name }
            )
        }

        val joinerJob = async(Dispatchers.IO) {
            val reader = BufferedReader(InputStreamReader(hostToJoinerIn, Charsets.UTF_8))
            val writer = PrintWriter(joinerToHostOut, true)
            joinerManager.executeJoinerPqPairing(
                reader = reader,
                writer = writer,
                cleanPin = pairingPin,
                localDeviceId = "JOIN1",
                localOwnerName = "Sarah",
                localOwnerInitials = "SM",
                localDeviceName = "Sarah Phone"
            )
        }

        val receivedInvite = joinerJob.await()
        hostJob.await()

        assertEquals(expectedInvite, receivedInvite)
        assertEquals("Sarah", hostSawJoinerName)
        assertEquals(PostQuantumPairingCrypto.KEM_ALGORITHM_ID, recordedWireMessages.first().optString("kem"))

        // Verify passive eavesdropper cannot derive valid session keys without the ML-KEM-1024 secret
        val pq = PostQuantumPairingCrypto()
        val kp = pq.generateEphemeralKeyPair()
        val realEncap = pq.encapsulate(kp.encapsulationKeyBase64)
        val pinKey = crypto.deriveEphemeralPairingKey(pairingPin, session.saltBase64)
        val transcript = pq.computeTranscriptHash(
            hostDeviceId = "HOST1",
            hostNonce = "hostNonce123456",
            clientNonce = "clientNonce12345",
            saltBase64 = session.saltBase64,
            kemEkBase64 = kp.encapsulationKeyBase64,
            kemCtBase64 = realEncap.ciphertextBase64
        )
        val realKeys = pq.derivePairingSessionKeys(realEncap.sharedSecret, pinKey, transcript)
        val realClientProof = pq.computeMacBase64(realKeys.clientMacKey, transcript)
        val realCiphertext = crypto.encryptWithSyncKey(expectedInvite, realKeys.aeadKeyBase64, realKeys.transcriptHashHex)

        // Attacker knows the exact 6-digit PIN and full transcript, but not the ML-KEM-1024 secret
        val wrongKemSecret = ByteArray(32) { 0x5A }
        val attackerKeys = pq.derivePairingSessionKeys(wrongKemSecret, pinKey, transcript)
        val attackerProof = pq.computeMacBase64(attackerKeys.clientMacKey, transcript)
        assertFalse(crypto.constantTimeEqualsBase64(realClientProof, attackerProof))
        assertNull(crypto.decryptWithSyncKey(realCiphertext, attackerKeys.aeadKeyBase64, attackerKeys.transcriptHashHex))
        realKeys.wipe()
        attackerKeys.wipe()
    }

    @Test
    fun `wrong pairing pin fails and decrements attempts without releasing invite`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val crypto = VaultCryptoManager()
        val hostManager = HomeNetworkSyncManager(context, crypto)
        val joinerManager = HomeNetworkSyncManager(context, crypto)

        val session = WifiPairingSession(
            pairingPin = "123456",
            saltBase64 = crypto.generateRandomBytesBase64(16),
            expiresAtMillis = System.currentTimeMillis() + 60_000L,
            remainingAttempts = 5
        )
        val hostIdentity = WifiHostIdentity("HOST1", "Alex", "AL", "Pixel")

        val joinerToHostOut = PipedOutputStream()
        val joinerToHostIn = PipedInputStream(joinerToHostOut, 65_536)
        val hostToJoinerOut = PipedOutputStream()
        val hostToJoinerIn = PipedInputStream(hostToJoinerOut, 65_536)

        var inviteAccessed = false
        val hostJob = async(Dispatchers.IO) {
            val reader = BufferedReader(InputStreamReader(joinerToHostIn, Charsets.UTF_8))
            val writer = PrintWriter(hostToJoinerOut, true)
            val helloJson = JSONObject(reader.readLine())
            hostManager.executeHostPqPairingForTest(
                hello = helloJson,
                reader = reader,
                writer = writer,
                hostIdentity = hostIdentity,
                session = session,
                pairingInviteProvider = {
                    inviteAccessed = true
                    "SECRET_INVITE"
                },
                onHostPairedWithJoiner = { _, _, _, _ -> }
            )
        }

        val joinerResult = async(Dispatchers.IO) {
            runCatching {
                joinerManager.executeJoinerPqPairing(
                    reader = BufferedReader(InputStreamReader(hostToJoinerIn, Charsets.UTF_8)),
                    writer = PrintWriter(joinerToHostOut, true),
                    cleanPin = "999999",
                    localDeviceId = "JOIN1",
                    localOwnerName = "Sarah",
                    localOwnerInitials = "SM",
                    localDeviceName = "Sarah Phone"
                )
            }
        }.await()
        hostJob.await()

        assertTrue(joinerResult.isFailure)
        assertFalse(inviteAccessed)
        assertEquals(4, hostManager.state.value.pairingSession?.remainingAttempts)
    }

    @Test
    fun `host rejects legacy v1 downgrade attempt without ml-kem-1024`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val crypto = VaultCryptoManager()
        val hostManager = HomeNetworkSyncManager(context, crypto)

        val session = WifiPairingSession(
            pairingPin = "654321",
            saltBase64 = crypto.generateRandomBytesBase64(16),
            expiresAtMillis = System.currentTimeMillis() + 60_000L,
            remainingAttempts = 5
        )
        val hostIdentity = WifiHostIdentity("HOST1", "Alex", "AL", "Pixel")

        val joinerToHostOut = PipedOutputStream()
        val joinerToHostIn = PipedInputStream(joinerToHostOut, 8_192)
        val hostToJoinerOut = PipedOutputStream()
        val hostToJoinerIn = PipedInputStream(hostToJoinerOut, 8_192)

        val legacyHello = JSONObject().apply {
            put("v", 1)
            put("type", "PAIR_HELLO")
            put("clientNonce", crypto.generateRandomBytesBase64(16))
            put("deviceId", "OLD_CLIENT")
        }

        val hostJob = async(Dispatchers.IO) {
            hostManager.executeHostPqPairingForTest(
                hello = legacyHello,
                reader = BufferedReader(InputStreamReader(joinerToHostIn, Charsets.UTF_8)),
                writer = PrintWriter(hostToJoinerOut, true),
                hostIdentity = hostIdentity,
                session = session,
                pairingInviteProvider = { "SHOULD_NOT_SEND" },
                onHostPairedWithJoiner = { _, _, _, _ -> }
            )
        }

        val replyLine = BufferedReader(InputStreamReader(hostToJoinerIn, Charsets.UTF_8)).readLine()
        hostJob.await()
        val replyJson = JSONObject(replyLine)
        assertEquals("PAIR_REJECTED", replyJson.optString("type"))
        assertTrue(replyJson.optString("reason").contains("ML-KEM-1024"))
    }
}
