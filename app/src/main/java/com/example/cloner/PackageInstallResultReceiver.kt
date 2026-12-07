package com.example.cloner

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

sealed class PackageInstallEvent {
    data class UserConfirmationRequired(
        val clonePackageName: String,
        val confirmIntent: Intent
    ) : PackageInstallEvent()

    data class Succeeded(
        val clonePackageName: String,
        val isUninstall: Boolean
    ) : PackageInstallEvent()

    data class Failed(
        val clonePackageName: String,
        val isUninstall: Boolean,
        val statusCode: Int,
        val message: String
    ) : PackageInstallEvent()
}

object PackageInstallEventBus {
    private val _events = MutableSharedFlow<PackageInstallEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<PackageInstallEvent> = _events.asSharedFlow()

    fun emit(event: PackageInstallEvent) {
        _events.tryEmit(event)
    }
}

/**
 * Receives Android PackageInstaller session commit callbacks and relays user-action prompts,
 * install completions, and diagnostic failure reasons to the active UI.
 */
class PackageInstallResultReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val clonePkg = intent.getStringExtra(EXTRA_CLONE_PACKAGE)
            ?: intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME)
            ?: ""
        val isUninstall = intent.getBooleanExtra(EXTRA_IS_UNINSTALL, false)
        val statusMsg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""

        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirmIntent != null) {
                    confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    PackageInstallEventBus.emit(
                        PackageInstallEvent.UserConfirmationRequired(clonePkg, confirmIntent)
                    )
                }
            }

            PackageInstaller.STATUS_SUCCESS -> {
                PackageInstallEventBus.emit(
                    PackageInstallEvent.Succeeded(clonePkg, isUninstall)
                )
            }

            else -> {
                val friendly = mapFailureReason(status, statusMsg)
                PackageInstallEventBus.emit(
                    PackageInstallEvent.Failed(clonePkg, isUninstall, status, friendly)
                )
            }
        }
    }

    private fun mapFailureReason(status: Int, rawMessage: String): String {
        val base = when (status) {
            PackageInstaller.STATUS_FAILURE_ABORTED -> "Installation cancelled by user."
            PackageInstaller.STATUS_FAILURE_BLOCKED -> "Blocked by Android device policy or Play Protect."
            PackageInstaller.STATUS_FAILURE_CONFLICT -> "Conflict with an existing package, provider authority, or permission."
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "APK is incompatible with this device ABI or Android version."
            PackageInstaller.STATUS_FAILURE_INVALID -> "APK manifest or signature rejected by PackageManager."
            PackageInstaller.STATUS_FAILURE_STORAGE -> "Insufficient device storage to install clone."
            else -> "Installation failed (code $status)."
        }
        return if (rawMessage.isNotBlank()) "$base ($rawMessage)" else base
    }

    companion object {
        const val ACTION_INSTALL_RESULT = "com.example.cloner.ACTION_INSTALL_RESULT"
        const val EXTRA_CLONE_PACKAGE = "extra_clone_package"
        const val EXTRA_IS_UNINSTALL = "extra_is_uninstall"
    }
}
