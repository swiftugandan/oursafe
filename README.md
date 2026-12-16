# OurSafe

**OurSafe** is an offline-first, encrypted Android vault designed for two people to privately store and sync shared essentials—Wi-Fi passwords, logins, travel details, recovery codes, notes, and files—directly between their phones with no cloud servers or accounts.

## Features

- **Encrypted Vault & File Attachments:** Store credentials, notes, and encrypted files (PDFs, photos, documents, and keys up to 10 MB) with inline image/text preview, export, and Android Share-to-OurSafe import.
- **Shared & Personal Scopes:** Keep items synced with your partner or mark them as Personal to store strictly on your own device.
- **PIN & Optional Fingerprint Lock:** Protected by a default 6-digit vault PIN with progressive brute-force lockout, optional Android biometric/fingerprint unlock, and automatic locking when backgrounded.
- **Post-Quantum Home Wi-Fi Pairing:** Pair phones directly over your shared home Wi-Fi by scanning a pairing QR code or entering a short-lived 6-digit pairing PIN, protected by a **NIST FIPS 203 ML-KEM-1024** post-quantum key exchange combined with PBKDF2-HMAC-SHA256, HKDF-SHA256, and mutual transcript authentication.
- **Paired Device Management:** Inspect all paired devices, compare mutual safety fingerprints, refresh encryption keys, or revoke access on demand.
- **Pro-Grade Automatic & On-Demand Sync:**
  - Automatically syncs over Home Wi-Fi when both unlocked phones discover each other, after saving/editing/deleting shared items (debounced), on Wi-Fi reconnect, and via a lightweight drift check.
  - Uses bounded binary framing, two-phase Merkle-digest delta sync, Hybrid Logical Clocks (HLC) with soft-delete tombstones, SHA-256 attachment verification, convergence ACKs, and personal conflict copies for concurrent offline edits.
  - One-tap **Force sync** plus offline **Bluetooth** and **QR Code** sync fallbacks when away from home.

## Security & Privacy

- **Zero Cloud & Zero Accounts:** All data stays locally on your phones and transfers strictly over private LAN, Bluetooth, or QR codes.
- **Post-Quantum Hardened Cryptography:** Vault storage and cross-device sync use 256-bit symmetric cryptography (**AES-256-GCM**, **HMAC-SHA256**, **SHA-256**, **PBKDF2-HMAC-SHA256**) backed by the Android Keystore, and Wi-Fi PIN pairing is wrapped in an ephemeral **NIST FIPS 203 ML-KEM-1024** handshake to block offline PIN brute-forcing and harvest-now-decrypt-later attacks.
- **Backup Isolation:** Cloud backup and Android device-to-device transfer rules explicitly exclude all vault databases, preferences, and encrypted files.
- **Clipboard & Share Hygiene:** Copied secrets are flagged as sensitive on Android 13+, and incoming share intents only accept `content://` URIs.

## Requirements

- Android 7.0 (API 24) or higher
- JDK 21 and Android SDK (Compile/Target SDK 36) to build from source

## Building & Testing

```bash
# Run local JVM & Robolectric unit tests
./gradlew :app:testDebugUnitTest

# Build a debug APK
./gradlew :app:assembleDebug
```

## GitHub Releases (Automated APK Builds)

Publishing a GitHub Release automatically runs the unit test suite, builds the APK with a `.sha256` checksum, and attaches both assets to the release via `.github/workflows/release-apk.yml`.

To enable production release signing, configure the following repository secrets in **Settings → Secrets and variables → Actions**:

| Secret | Description |
| --- | --- |
| `KEYSTORE_BASE64` | Base64-encoded `.jks` / `.p12` upload keystore containing key alias `upload` |
| `STORE_PASSWORD` | Keystore password |
| `KEY_PASSWORD` | Password for the `upload` key alias |

If these secrets are not configured, the workflow falls back to building and attaching an installable debug-signed APK.

## License

This project is licensed under the [MIT License](LICENSE).
