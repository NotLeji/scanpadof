package com.leji.scanpadof.data

import android.content.Context
import androidx.room3.Database
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.sqlite.execSQL
import java.io.File

@Database(
    entities = [
        FolderEntity::class,
        DocumentEntity::class,
        DocumentFtsEntity::class,
        PageEntity::class,
    ],
    version = 2,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun documentDao(): DocumentDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE pages ADD COLUMN raw_image_path TEXT NOT NULL DEFAULT ''")
                connection.execSQL("ALTER TABLE pages ADD COLUMN crop_quad_json TEXT NOT NULL DEFAULT ''")
                connection.execSQL("ALTER TABLE pages ADD COLUMN filter_mode TEXT NOT NULL DEFAULT 'MAGIC_COLOR'")
                connection.execSQL("ALTER TABLE pages ADD COLUMN rotation_degrees INTEGER NOT NULL DEFAULT 0")
            }
        }

        fun create(context: Context): AppDatabase {
            val dbFile = File(context.applicationContext.filesDir, "scanpadof.db")
            return Room.databaseBuilder<AppDatabase>(
                context = context.applicationContext,
                name = dbFile.absolutePath,
            )
                .setDriver(AndroidSQLiteDriver())
                .addMigrations(MIGRATION_1_2)
                .build()
        }
    }
}
