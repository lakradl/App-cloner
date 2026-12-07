package com.example.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [CloneInstanceEntity::class],
    version = 1,
    exportSchema = false
)
abstract class PrismCloneDatabase : RoomDatabase() {
    abstract fun cloneDao(): CloneDao

    companion object {
        @Volatile
        private var INSTANCE: PrismCloneDatabase? = null

        fun getInstance(context: Context): PrismCloneDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    PrismCloneDatabase::class.java,
                    "prism_clone.db"
                ).build().also { INSTANCE = it }
            }
        }
    }
}
