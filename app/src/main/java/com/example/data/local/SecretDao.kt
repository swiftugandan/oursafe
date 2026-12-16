package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SecretDao {

    @Query("SELECT * FROM secrets WHERE isDeleted = 0 ORDER BY updatedAt DESC")
    fun observeAllSecrets(): Flow<List<SecretEntity>>

    @Query("SELECT * FROM secrets WHERE id = :id AND isDeleted = 0 LIMIT 1")
    fun observeSecretById(id: String): Flow<SecretEntity?>

    @Query("SELECT * FROM secrets WHERE id = :id LIMIT 1")
    suspend fun getSecretById(id: String): SecretEntity?

    @Query("SELECT * FROM secrets WHERE isShared = 1 ORDER BY updatedAt DESC")
    suspend fun getSharedSecretsSnapshot(): List<SecretEntity>

    @Query("SELECT * FROM secrets WHERE isShared = 1 AND id IN (:ids)")
    suspend fun getSharedSecretsByIds(ids: List<String>): List<SecretEntity>

    @Query("SELECT COUNT(*) FROM secrets WHERE isDeleted = 0")
    suspend fun countSecrets(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSecret(secret: SecretEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(secrets: List<SecretEntity>)

    @Query("DELETE FROM secrets WHERE id = :id")
    suspend fun deleteSecretById(id: String)

    @Query("UPDATE secrets SET lastSyncedAt = :timestamp WHERE isShared = 1")
    suspend fun markSharedSecretsSynced(timestamp: Long)

    @Query("DELETE FROM secrets WHERE isDeleted = 1 AND deletedAt IS NOT NULL AND deletedAt < :cutoffMillis AND lastSyncedAt IS NOT NULL")
    suspend fun pruneSyncedTombstonesBefore(cutoffMillis: Long)
}
