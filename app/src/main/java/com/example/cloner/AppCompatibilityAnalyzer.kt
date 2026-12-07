package com.example.cloner

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.StatFs
import java.io.File

enum class CompatibilityLevel(val label: String) {
    FULL("Full Clone Ready"),
    SPLIT_READY("Split-APK Ready"),
    PARTIAL_NOTICE("GMS / Signature Notice"),
    SYSTEM_WARNING("System App Caution")
}

data class InstalledAppInfo(
    val packageName: String,
    val appName: String,
    val versionName: String,
    val versionCode: Long,
    val sourceApkPath: String,
    val splitApkPaths: List<String>,
    val totalApkSizeBytes: Long,
    val isSystemApp: Boolean,
    val targetSdkVersion: Int,
    val compatibility: CompatibilityLevel,
    val compatibilityNotes: List<String>,
    val isCloneCreatedByUs: Boolean = false
)

data class StorageDiagnostics(
    val availableBytes: Long,
    val totalBytes: Long,
    val stagingBytes: Long
)

/**
 * Discovers launchable installed applications via Android 11+ scoped <queries> intent
 * resolution (without QUERY_ALL_PACKAGES) and evaluates real Android cloning compatibility,
 * split-APK structure, and hardware storage readiness.
 */
class AppCompatibilityAnalyzer(private val context: Context) {

    fun loadLaunchableApps(knownClonePackages: Set<String> = emptySet()): List<InstalledAppInfo> {
        val pm = context.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }

        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(
                launcherIntent,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(launcherIntent, PackageManager.MATCH_ALL)
        }

        val seenPackages = HashSet<String>()
        val result = mutableListOf<InstalledAppInfo>()

        for (ri in resolved) {
            val pkg = ri.activityInfo?.packageName ?: continue
            if (pkg == context.packageName) continue
            if (!seenPackages.add(pkg)) continue

            val appInfo = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0L))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getApplicationInfo(pkg, 0)
                }
            }.getOrNull() ?: continue

            val pkgInfo = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(
                        pkg,
                        PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong())
                    )
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS)
                }
            }.getOrNull() ?: continue

            val sourcePath = appInfo.publicSourceDir ?: appInfo.sourceDir ?: continue
            val sourceFile = File(sourcePath)
            if (!sourceFile.exists() || !sourceFile.canRead()) continue

            val splits = appInfo.splitPublicSourceDirs?.filter { path ->
                val f = File(path)
                f.exists() && f.canRead()
            } ?: emptyList()

            val totalSize = sourceFile.length() + splits.sumOf { File(it).length() }
            val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val label = pm.getApplicationLabel(appInfo)?.toString()?.takeIf { it.isNotBlank() } ?: pkg
            val versionName = pkgInfo.versionName ?: "1.0"
            val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pkgInfo.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                pkgInfo.versionCode.toLong()
            }

            val (level, notes) = analyzeCompatibility(pkgInfo, appInfo, splits, isSystem)

            result.add(
                InstalledAppInfo(
                    packageName = pkg,
                    appName = label,
                    versionName = versionName,
                    versionCode = versionCode,
                    sourceApkPath = sourcePath,
                    splitApkPaths = splits,
                    totalApkSizeBytes = totalSize,
                    isSystemApp = isSystem,
                    targetSdkVersion = appInfo.targetSdkVersion,
                    compatibility = level,
                    compatibilityNotes = notes,
                    isCloneCreatedByUs = pkg in knownClonePackages
                )
            )
        }

        return result.sortedWith(
            compareBy<InstalledAppInfo> { it.isSystemApp }
                .thenBy { it.appName.lowercase() }
        )
    }

    fun getStorageDiagnostics(): StorageDiagnostics {
        val dir = context.filesDir
        val stat = StatFs(dir.absolutePath)
        val clonesDir = File(dir, "clones")
        val stagingBytes = calculateDirectorySize(clonesDir)
        return StorageDiagnostics(
            availableBytes = stat.availableBytes,
            totalBytes = stat.totalBytes,
            stagingBytes = stagingBytes
        )
    }

    fun hasEnoughStorageForClone(apkSizeBytes: Long, cloneCount: Int): Boolean {
        val diag = getStorageDiagnostics()
        // Need space for all built clones plus 1.3x atomic temp buffer for active build
        val required = (apkSizeBytes * cloneCount) + (apkSizeBytes * 13 / 10) + (10L * 1024 * 1024)
        return diag.availableBytes >= required
    }

    fun isPackageInstalled(packageName: String): Boolean {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    packageName,
                    PackageManager.PackageInfoFlags.of(0L)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(packageName, 0)
            }
            true
        }.getOrDefault(false)
    }

    private fun analyzeCompatibility(
        pkgInfo: PackageInfo,
        appInfo: ApplicationInfo,
        splits: List<String>,
        isSystem: Boolean
    ): Pair<CompatibilityLevel, List<String>> {
        val notes = mutableListOf<String>()
        val perms = pkgInfo.requestedPermissions?.toSet() ?: emptySet()

        val hasSharedUser = !pkgInfo.sharedUserId.isNullOrBlank()
        val hasGmsOrIntegrity = perms.any {
            it.contains("com.google.android.c2dm") ||
                it.contains("com.google.android.gms") ||
                it.contains("com.android.vending.CHECK_LICENSE")
        } || appInfo.packageName.startsWith("com.google.android.")

        if (splits.isNotEmpty()) {
            notes.add("Multi-APK bundle (${splits.size + 1} files) — all splits rewritten & co-signed together.")
        } else {
            notes.add("Single standalone APK — fastest repackaging & full independent install.")
        }

        if (hasSharedUser) {
            notes.add("Declares sharedUserId (${pkgInfo.sharedUserId}) — PrismClone strips this automatically for independent install.")
        }

        if (isSystem) {
            notes.add("System pre-installed app — clones work if it does not require platform-only signature permissions.")
        }

        if (hasGmsOrIntegrity) {
            notes.add("Uses Google/GMS services — clone installs independently, but apps enforcing strict Play Integrity or certificate pinning may restrict sign-in.")
        }

        val level = when {
            isSystem && hasSharedUser -> CompatibilityLevel.SYSTEM_WARNING
            hasGmsOrIntegrity -> CompatibilityLevel.PARTIAL_NOTICE
            splits.isNotEmpty() -> CompatibilityLevel.SPLIT_READY
            else -> CompatibilityLevel.FULL
        }

        return level to notes
    }

    companion object {
        fun calculateDirectorySize(dir: File): Long {
            if (!dir.exists()) return 0L
            if (dir.isFile) return dir.length()
            var total = 0L
            dir.listFiles()?.forEach { child ->
                total += calculateDirectorySize(child)
            }
            return total
        }

        fun formatBytes(bytes: Long): String {
            if (bytes < 1024L) return "$bytes B"
            val kb = bytes / 1024.0
            if (kb < 1024.0) return String.format("%.1f KB", kb)
            val mb = kb / 1024.0
            if (mb < 1024.0) return String.format("%.1f MB", mb)
            val gb = mb / 1024.0
            return String.format("%.2f GB", gb)
        }
    }
}
