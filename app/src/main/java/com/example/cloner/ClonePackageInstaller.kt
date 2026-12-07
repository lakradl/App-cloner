package com.example.cloner

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream

/**
 * Handles real Android PackageInstaller multi-APK sessions (base + splits),
 * independent clone launching, OS app-storage settings deep-linking, APK sharing,
 * and clone uninstallation.
 */
class ClonePackageInstaller(private val context: Context) {

    fun canRequestPackageInstalls(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun buildInstallPermissionSettingsIntent(): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * Streams a single APK or a multi-split APK set into an Android PackageInstaller.Session
     * and commits it so the OS installs the clone into its own Linux UID & data sandbox.
     */
    suspend fun installCloneApkSet(
        clonePackageName: String,
        apkFiles: List<File>
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val validFiles = apkFiles.filter { it.exists() && it.length() > 0L }
            require(validFiles.isNotEmpty()) {
                "Cloned APK artifacts not found on disk. Rebuild the clone first."
            }

            val installer = context.packageManager.packageInstaller
            val totalBytes = validFiles.sumOf { it.length() }
            val params = PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL
            ).apply {
                setAppPackageName(clonePackageName)
                setSize(totalBytes)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                }
            }

            val sessionId = installer.createSession(params)
            val session = installer.openSession(sessionId)
            try {
                val buf = ByteArray(64 * 1024)
                for (apk in validFiles) {
                    session.openWrite(apk.name, 0L, apk.length()).use { out ->
                        FileInputStream(apk).use { input ->
                            while (true) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                            }
                        }
                        session.fsync(out)
                    }
                }

                val callbackIntent = Intent(context, PackageInstallResultReceiver::class.java).apply {
                    action = PackageInstallResultReceiver.ACTION_INSTALL_RESULT
                    putExtra(PackageInstallResultReceiver.EXTRA_CLONE_PACKAGE, clonePackageName)
                    putExtra(PackageInstallResultReceiver.EXTRA_IS_UNINSTALL, false)
                }

                val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                } else {
                    PendingIntent.FLAG_UPDATE_CURRENT
                }

                val pendingIntent = PendingIntent.getBroadcast(
                    context,
                    sessionId,
                    callbackIntent,
                    flags
                )
                session.commit(pendingIntent.intentSender)
                sessionId
            } catch (t: Throwable) {
                session.abandon()
                throw t
            } finally {
                session.close()
            }
        }
    }

    fun launchClone(clonePackageName: String): Boolean {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(clonePackageName)
            ?: return false
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launchIntent)
        return true
    }

    fun openCloneSystemSettings(clonePackageName: String) {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:$clonePackageName")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    fun uninstallClone(clonePackageName: String) {
        val intent = Intent(Intent.ACTION_DELETE, Uri.parse("package:$clonePackageName"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    fun buildShareApkIntent(apkFile: File, displayLabel: String): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        return Intent(Intent.ACTION_SEND).apply {
            type = "application/vnd.android.package-archive"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "$displayLabel Signed APK")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
