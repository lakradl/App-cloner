package com.example.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "clone_instances",
    indices = [Index(value = ["sourcePackageName"])]
)
data class CloneInstanceEntity(
    @PrimaryKey
    val clonePackageName: String,
    val sourcePackageName: String,
    val sourceAppName: String,
    val sourceVersionName: String,
    val cloneIndex: Int,
    val displayLabel: String,
    val accountNote: String = "",
    val badgeColorHex: Long,
    val apkDirectoryPath: String,
    val apkCount: Int,
    val apkTotalBytes: Long,
    val signingFingerprint: String,
    val isInstalledOnDevice: Boolean = false,
    val createdAtMillis: Long = System.currentTimeMillis(),
    val lastLaunchedAtMillis: Long = 0L,
    val launchCount: Int = 0
)
