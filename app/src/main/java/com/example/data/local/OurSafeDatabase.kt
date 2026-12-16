package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [SecretEntity::class],
    version = 3,
    exportSchema = false
)
abstract class OurSafeDatabase : RoomDatabase() {
    abstract fun secretDao(): SecretDao

    companion object {
        @Volatile
        private var INSTANCE: OurSafeDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE secrets ADD COLUMN attachmentFileId TEXT")
                db.execSQL("ALTER TABLE secrets ADD COLUMN attachmentNameCipher TEXT")
                db.execSQL("ALTER TABLE secrets ADD COLUMN attachmentMimeType TEXT")
                db.execSQL("ALTER TABLE secrets ADD COLUMN attachmentSizeBytes INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE secrets ADD COLUMN isDeleted INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE secrets ADD COLUMN deletedAt INTEGER")
                db.execSQL("ALTER TABLE secrets ADD COLUMN hlcTimestamp TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE secrets ADD COLUMN contentDigest TEXT NOT NULL DEFAULT ''")
            }
        }

        fun getInstance(context: Context): OurSafeDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    OurSafeDatabase::class.java,
                    "oursafe_vault.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
