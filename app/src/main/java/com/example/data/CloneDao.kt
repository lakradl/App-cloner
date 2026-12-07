package com.example.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface CloneDao {

    @Query("SELECT * FROM clone_instances ORDER BY createdAtMillis DESC")
    fun observeAllClones(): Flow<List<CloneInstanceEntity>>

    @Query("SELECT * FROM clone_instances")
    suspend fun getAllClonesOnce(): List<CloneInstanceEntity>

    @Query("SELECT * FROM clone_instances WHERE clonePackageName = :clonePackageName LIMIT 1")
    suspend fun getByPackage(clonePackageName: String): CloneInstanceEntity?

    @Query("SELECT MAX(cloneIndex) FROM clone_instances WHERE sourcePackageName = :sourcePackageName")
    suspend fun getMaxCloneIndexForSource(sourcePackageName: String): Int?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(instance: CloneInstanceEntity)

    @Query("UPDATE clone_instances SET isInstalledOnDevice = :installed WHERE clonePackageName = :clonePackageName")
    suspend fun updateInstalledState(clonePackageName: String, installed: Boolean)

    @Query("UPDATE clone_instances SET displayLabel = :displayLabel, accountNote = :accountNote, badgeColorHex = :badgeColorHex WHERE clonePackageName = :clonePackageName")
    suspend fun updateProfileMetadata(
        clonePackageName: String,
        displayLabel: String,
        accountNote: String,
        badgeColorHex: Long
    )

    @Query("UPDATE clone_instances SET launchCount = launchCount + 1, lastLaunchedAtMillis = :timestamp WHERE clonePackageName = :clonePackageName")
    suspend fun recordLaunch(clonePackageName: String, timestamp: Long)

    @Query("DELETE FROM clone_instances WHERE clonePackageName = :clonePackageName")
    suspend fun deleteByPackage(clonePackageName: String)
}
