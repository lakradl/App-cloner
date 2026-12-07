package com.example.data

import android.content.Context
import android.content.Intent
import com.example.cloner.ApkCloningEngine
import com.example.cloner.AppCompatibilityAnalyzer
import com.example.cloner.CloneBuildProgress
import com.example.cloner.CloneBuildRequest
import com.example.cloner.ClonePackageInstaller
import com.example.cloner.InstalledAppInfo
import com.example.cloner.SigningCredentials
import com.example.cloner.StorageDiagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File

data class BatchCloneOptions(
    val sourceApp: InstalledAppInfo,
    val count: Int,
    val labelPrefix: String,
    val accountNotePrefix: String,
    val badgeColorHex: Long,
    val stripSharedUserId: Boolean = true,
    val disambiguateProviders: Boolean = true,
    val disambiguatePermissions: Boolean = true
)

class CloneRepository(
    context: Context,
    private val cloneDao: CloneDao = PrismCloneDatabase.getInstance(context).cloneDao(),
    val analyzer: AppCompatibilityAnalyzer = AppCompatibilityAnalyzer(context),
    val engine: ApkCloningEngine = ApkCloningEngine(context),
    val installer: ClonePackageInstaller = ClonePackageInstaller(context)
) {

    val clonesFlow: Flow<List<CloneInstanceEntity>> = cloneDao.observeAllClones()

    suspend fun loadInstalledApps(): List<InstalledAppInfo> = withContext(Dispatchers.IO) {
        val knownClones = cloneDao.getAllClonesOnce().map { it.clonePackageName }.toSet()
        analyzer.loadLaunchableApps(knownClonePackages = knownClones)
    }

    suspend fun syncInstallStatesWithOs() = withContext(Dispatchers.IO) {
        val all = cloneDao.getAllClonesOnce()
        for (clone in all) {
            val installedNow = analyzer.isPackageInstalled(clone.clonePackageName)
            if (installedNow != clone.isInstalledOnDevice) {
                cloneDao.updateInstalledState(clone.clonePackageName, installedNow)
            }
        }
    }

    suspend fun createBatchClones(
        options: BatchCloneOptions,
        onProgress: (CloneBuildProgress) -> Unit
    ): Result<List<CloneInstanceEntity>> = withContext(Dispatchers.IO) {
        runCatching {
            val requestedCount = options.count.coerceAtLeast(1)
            require(
                analyzer.hasEnoughStorageForClone(
                    options.sourceApp.totalApkSizeBytes,
                    requestedCount
                )
            ) {
                "Not enough free device storage for $requestedCount clone(s). Free up space or reduce batch size."
            }

            val existing = cloneDao.getAllClonesOnce().map { it.clonePackageName }.toMutableSet()
            var nextStartIdx = (cloneDao.getMaxCloneIndexForSource(options.sourceApp.packageName) ?: 0) + 1
            val created = mutableListOf<CloneInstanceEntity>()

            for (step in 1..requestedCount) {
                val (allocatedIndex, clonePkg) = engine.allocateNextCloneIdentity(
                    sourcePackageName = options.sourceApp.packageName,
                    existingPackages = existing,
                    startIndex = nextStartIdx
                )
                existing.add(clonePkg)
                nextStartIdx = allocatedIndex + 1

                val suffix = ApkCloningEngine.formatCloneSuffix(allocatedIndex)
                val baseLabel = options.labelPrefix.trim().ifBlank { options.sourceApp.appName }
                val displayLabel = "$baseLabel #$allocatedIndex"
                val accountNote = if (options.accountNotePrefix.isNotBlank()) {
                    if (requestedCount > 1) "${options.accountNotePrefix.trim()} $step" else options.accountNotePrefix.trim()
                } else {
                    "Isolated Sandbox #$allocatedIndex"
                }

                val request = CloneBuildRequest(
                    sourcePackageName = options.sourceApp.packageName,
                    sourceAppName = options.sourceApp.appName,
                    sourceVersionName = options.sourceApp.versionName,
                    sourceApkPath = options.sourceApp.sourceApkPath,
                    splitApkPaths = options.sourceApp.splitApkPaths,
                    cloneIndex = allocatedIndex,
                    clonePackageName = clonePkg,
                    cloneSuffix = suffix,
                    displayLabel = displayLabel,
                    badgeColorHex = options.badgeColorHex,
                    stripSharedUserId = options.stripSharedUserId,
                    disambiguateProviders = options.disambiguateProviders,
                    disambiguatePermissions = options.disambiguatePermissions
                )

                val result = engine.buildClone(request) { stage, frac ->
                    onProgress(
                        CloneBuildProgress(
                            currentInstanceIndex = step,
                            totalInstances = requestedCount,
                            currentLabel = displayLabel,
                            stage = stage,
                            fraction = ((step - 1) + frac) / requestedCount.toFloat()
                        )
                    )
                }

                val entity = CloneInstanceEntity(
                    clonePackageName = result.clonePackageName,
                    sourcePackageName = options.sourceApp.packageName,
                    sourceAppName = options.sourceApp.appName,
                    sourceVersionName = options.sourceApp.versionName,
                    cloneIndex = allocatedIndex,
                    displayLabel = displayLabel,
                    accountNote = accountNote,
                    badgeColorHex = options.badgeColorHex,
                    apkDirectoryPath = result.outputDirectory.absolutePath,
                    apkCount = result.signedApkFiles.size,
                    apkTotalBytes = result.totalOutputSizeBytes,
                    signingFingerprint = result.signingFingerprint,
                    isInstalledOnDevice = false
                )
                cloneDao.upsert(entity)
                created.add(entity)
            }

            created
        }
    }

    suspend fun installClone(clone: CloneInstanceEntity): Result<Int> {
        val dir = File(clone.apkDirectoryPath)
        val apks = dir.listFiles { f -> f.isFile && f.name.endsWith(".apk") }
            ?.sortedBy { if (it.name == "base.apk") 0 else 1 }
            ?: emptyList()
        return installer.installCloneApkSet(clone.clonePackageName, apks)
    }

    suspend fun launchClone(clone: CloneInstanceEntity): Boolean {
        val launched = installer.launchClone(clone.clonePackageName)
        if (launched) {
            cloneDao.recordLaunch(clone.clonePackageName, System.currentTimeMillis())
        }
        return launched
    }

    suspend fun updateCloneProfile(
        clonePackageName: String,
        displayLabel: String,
        accountNote: String,
        badgeColorHex: Long
    ) {
        cloneDao.updateProfileMetadata(clonePackageName, displayLabel, accountNote, badgeColorHex)
    }

    suspend fun markInstalled(clonePackageName: String, installed: Boolean) {
        cloneDao.updateInstalledState(clonePackageName, installed)
    }

    suspend fun deleteCloneRecordAndArtifacts(clonePackageName: String) = withContext(Dispatchers.IO) {
        engine.deleteCloneArtifacts(clonePackageName)
        cloneDao.deleteByPackage(clonePackageName)
    }

    fun getExportApkIntent(clone: CloneInstanceEntity): Intent? {
        val baseApk = File(clone.apkDirectoryPath, "base.apk")
        if (!baseApk.exists()) return null
        return installer.buildShareApkIntent(baseApk, clone.displayLabel)
    }

    suspend fun getSigningCredentials(): SigningCredentials = withContext(Dispatchers.IO) {
        engine.signingKeyManager.getOrCreateCredentials()
    }

    suspend fun rotateSigningKey(): SigningCredentials = withContext(Dispatchers.IO) {
        engine.signingKeyManager.rotateCredentials()
    }

    suspend fun getStorageDiagnostics(): StorageDiagnostics = withContext(Dispatchers.IO) {
        analyzer.getStorageDiagnostics()
    }

    suspend fun purgeStagingArtifacts(): Long = withContext(Dispatchers.IO) {
        engine.purgeAllStagingApks()
    }
}
