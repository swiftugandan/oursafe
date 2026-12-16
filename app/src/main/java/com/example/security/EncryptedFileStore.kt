package com.example.security

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

data class StoredFileMeta(
    val fileId: String,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long
)

/**
 * Manages AES-256-GCM encrypted secret files inside app-private storage (`filesDir/vault_files/`).
 *
 * Security invariants:
 * - Physical filenames on disk are strictly random UUIDs (`<uuid>.enc`), never user-supplied names.
 * - Canonical path containment is verified on every read/write/delete.
 * - Strict 10 MB size cap prevents memory exhaustion from untrusted URIs.
 * - Temporary preview copies written for external viewers are isolated in `cacheDir/shared_preview/`
 *   and purged automatically.
 */
class EncryptedFileStore(
    private val context: Context,
    private val cryptoManager: VaultCryptoManager
) {
    private val vaultDir: File
        get() = File(context.filesDir, VAULT_DIR_NAME).apply { mkdirs() }

    private val previewCacheDir: File
        get() = File(context.cacheDir, PREVIEW_CACHE_DIR).apply { mkdirs() }

    suspend fun importFromUri(uri: Uri): Result<StoredFileMeta> = withContext(Dispatchers.IO) {
        runCatching {
            require(uri.scheme.equals("content", ignoreCase = true)) {
                "Only content provider files can be imported into the vault."
            }
            val resolver = context.contentResolver
            val mimeType = resolver.getType(uri)?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
            val rawName = queryDisplayName(uri) ?: "Secret file"
            val cleanName = sanitizeDisplayName(rawName)

            val plainBytes = resolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_FILE_BYTES) {
                        error("File exceeds the 10 MB vault limit.")
                    }
                    out.write(buf, 0, read)
                }
                out.toByteArray()
            } ?: error("Unable to read selected file.")

            saveEncryptedBytes(
                plainBytes = plainBytes,
                displayName = cleanName,
                mimeType = mimeType
            )
        }
    }

    suspend fun saveEncryptedBytes(
        plainBytes: ByteArray,
        displayName: String,
        mimeType: String
    ): StoredFileMeta = withContext(Dispatchers.IO) {
        require(plainBytes.size.toLong() <= MAX_FILE_BYTES) { "File exceeds the 10 MB vault limit." }
        val fileId = UUID.randomUUID().toString()
        val encrypted = cryptoManager.encryptBytesLocal(plainBytes)
        val target = resolveConfinedVaultFile(fileId)
        target.writeBytes(encrypted)
        StoredFileMeta(
            fileId = fileId,
            displayName = sanitizeDisplayName(displayName),
            mimeType = mimeType.ifBlank { "application/octet-stream" },
            sizeBytes = plainBytes.size.toLong()
        )
    }

    suspend fun readDecryptedBytes(fileId: String): ByteArray? = withContext(Dispatchers.IO) {
        if (fileId.isBlank()) return@withContext null
        runCatching {
            val file = resolveConfinedVaultFile(fileId)
            if (!file.exists()) return@withContext null
            cryptoManager.decryptBytesLocal(file.readBytes())
        }.getOrNull()
    }

    suspend fun exportToUri(fileId: String, destinationUri: Uri): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val plainBytes = readDecryptedBytes(fileId) ?: error("Encrypted file could not be decrypted.")
            context.contentResolver.openOutputStream(destinationUri)?.use { output ->
                output.write(plainBytes)
                output.flush()
            } ?: error("Could not open destination for export.")
        }
    }

    /**
     * Writes a temporary decrypted copy into `cacheDir/shared_preview/` and returns a scoped
     * FileProvider content URI for opening in an external viewer app (e.g., PDF viewer).
     */
    suspend fun createTemporaryOpenUri(fileId: String, displayName: String): Result<Uri> =
        withContext(Dispatchers.IO) {
            runCatching {
                clearTemporaryPreviews()
                val plainBytes = readDecryptedBytes(fileId) ?: error("Encrypted file could not be decrypted.")
                val safeExt = sanitizeExtension(displayName)
                val tempName = "preview_${UUID.randomUUID().toString().take(8)}$safeExt"
                val baseDir = previewCacheDir.canonicalFile
                val tempFile = File(baseDir, tempName).canonicalFile
                require(tempFile.path.startsWith(baseDir.path + File.separator)) { "Invalid preview path" }
                tempFile.writeBytes(plainBytes)
                FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    tempFile
                )
            }
        }

    suspend fun deleteEncryptedFile(fileId: String?) = withContext(Dispatchers.IO) {
        if (fileId.isNullOrBlank()) return@withContext
        runCatching {
            val file = resolveConfinedVaultFile(fileId)
            if (file.exists()) {
                file.delete()
            }
        }
    }

    fun clearTemporaryPreviews() {
        runCatching {
            previewCacheDir.listFiles()?.forEach { it.delete() }
        }
    }

    private fun resolveConfinedVaultFile(fileId: String): File {
        val safeId = fileId.filter { it.isLetterOrDigit() || it == '-' }
        require(safeId.isNotBlank()) { "Invalid file identifier" }
        val base = vaultDir.canonicalFile
        val target = File(base, "$safeId.enc").canonicalFile
        require(target.path.startsWith(base.path + File.separator)) { "Path traversal blocked" }
        return target
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) cursor.getString(idx) else null
                    } else null
                }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun sanitizeDisplayName(name: String): String {
        return name
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]+"), "_")
            .trim()
            .take(120)
            .ifBlank { "Secret file" }
    }

    private fun sanitizeExtension(displayName: String): String {
        val ext = displayName.substringAfterLast('.', "")
            .filter { it.isLetterOrDigit() }
            .lowercase()
            .take(8)
        return if (ext.isNotEmpty()) ".$ext" else ""
    }

    companion object {
        private const val VAULT_DIR_NAME = "vault_files"
        private const val PREVIEW_CACHE_DIR = "shared_preview"
        const val MAX_FILE_BYTES: Long = 10L * 1024L * 1024L
        const val MAX_SYNC_FILE_BYTES: Long = 4L * 1024L * 1024L
    }
}
