package com.leji.scanpadof.data

import android.content.Context
import androidx.room3.Database
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.sqlite.driver.AndroidSQLiteDriver
import java.io.File

@Database(
    entities = [
        FolderEntity::class,
        DocumentEntity::class,
        DocumentFtsEntity::class,
        PageEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun documentDao(): DocumentDao

    companion object {
        fun create(context: Context): AppDatabase {
            val dbFile = File(context.applicationContext.filesDir, "scanpadof.db")
            return Room.databaseBuilder<AppDatabase>(
                context = context.applicationContext,
                name = dbFile.absolutePath,
            )
                .setDriver(AndroidSQLiteDriver())
                .build()
        }
    }
}
