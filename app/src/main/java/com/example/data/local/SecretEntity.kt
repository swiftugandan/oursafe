package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "secrets")
data class SecretEntity(
    @PrimaryKey val id: String,
    val title: String,
    val category: String,
    val usernameCipher: String,
    val secretValueCipher: String,
    val noteCipher: String,
    val isShared: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
    val lastSyncedAt: Long?,
    val attachmentFileId: String? = null,
    val attachmentNameCipher: String? = null,
    val attachmentMimeType: String? = null,
    val attachmentSizeBytes: Long = 0L,
    val isDeleted: Boolean = false,
    val deletedAt: Long? = null,
    val hlcTimestamp: String = "",
    val contentDigest: String = ""
)
