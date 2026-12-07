package com.example.ui

import android.app.Application
import android.content.Intent
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.cloner.AppCompatibilityAnalyzer
import com.example.cloner.CloneBuildProgress
import com.example.cloner.InstalledAppInfo
import com.example.cloner.PackageInstallEvent
import com.example.cloner.PackageInstallEventBus
import com.example.cloner.StorageDiagnostics
import com.example.data.BatchCloneOptions
import com.example.data.CloneInstanceEntity
import com.example.data.CloneRepository
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class AppDestination(val route: String) {
    VAULT("clone_vault"),
    APPS("installed_apps"),
    ENGINE("cloning_engine")
}

enum class VaultFilter(val label: String) {
    ALL("All Clones"),
    INSTALLED("Installed"),
    PENDING("Ready to Install")
}

enum class AppsFilter(val label: String) {
    USER("User Apps"),
    ALL("All Apps"),
    SPLIT("Split APKs"),
    SYSTEM("System")
}

data class EngineInfoUi(
    val signingFingerprint: String = "Generating...",
    val signingSubject: String = "",
    val canRequestPackageInstalls: Boolean = false,
    val supportedAbis: String = Build.SUPPORTED_ABIS.joinToString(", "),
    val androidVersion: String = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
    val storage: StorageDiagnostics = StorageDiagnostics(0L, 0L, 0L)
)

data class ClonerUiState(
    val activeDestination: AppDestination = AppDestination.VAULT,
    val darkTheme: Boolean = true,
    val clones: List<CloneInstanceEntity> = emptyList(),
    val vaultFilter: VaultFilter = VaultFilter.ALL,
    val installedApps: List<InstalledAppInfo> = emptyList(),
    val isLoadingApps: Boolean = true,
    val appsSearchQuery: String = "",
    val appsFilter: AppsFilter = AppsFilter.USER,
    val studioTargetApp: InstalledAppInfo? = null,
    val managedClone: CloneInstanceEntity? = null,
    val activeBuildProgress: CloneBuildProgress? = null,
    val engineInfo: EngineInfoUi = EngineInfoUi()
) {
    val filteredClones: List<CloneInstanceEntity>
        get() = when (vaultFilter) {
            VaultFilter.ALL -> clones
            VaultFilter.INSTALLED -> clones.filter { it.isInstalledOnDevice }
            VaultFilter.PENDING -> clones.filter { !it.isInstalledOnDevice }
        }

    val filteredApps: List<InstalledAppInfo>
        get() {
            val base = when (appsFilter) {
                AppsFilter.USER -> installedApps.filter { !it.isSystemApp && !it.isCloneCreatedByUs }
                AppsFilter.ALL -> installedApps.filter { !it.isCloneCreatedByUs }
                AppsFilter.SPLIT -> installedApps.filter { it.splitApkPaths.isNotEmpty() && !it.isCloneCreatedByUs }
                AppsFilter.SYSTEM -> installedApps.filter { it.isSystemApp }
            }
            val q = appsSearchQuery.trim().lowercase()
            if (q.isEmpty()) return base
            return base.filter {
                it.appName.lowercase().contains(q) || it.packageName.lowercase().contains(q)
            }
        }

    val cloneCountBySourcePackage: Map<String, Int>
        get() = clones.groupingBy { it.sourcePackageName }.eachCount()
}

sealed class ClonerUiEffect {
    data class ShowMessage(val message: String, val isError: Boolean = false) : ClonerUiEffect()
    data class LaunchIntent(val intent: Intent) : ClonerUiEffect()
    data object RequestInstallPermission : ClonerUiEffect()
}

class ClonerViewModel(
    application: Application,
    private val repository: CloneRepository = CloneRepository(application)
) : AndroidViewModel(application) {

    constructor(application: Application) : this(application, CloneRepository(application))

    private val _uiState = MutableStateFlow(ClonerUiState())
    val uiState: StateFlow<ClonerUiState> = _uiState.asStateFlow()

    private val _effects = MutableSharedFlow<ClonerUiEffect>(extraBufferCapacity = 16)
    val effects: SharedFlow<ClonerUiEffect> = _effects.asSharedFlow()

    init {
        observeClones()
        observeInstallEvents()
        refreshAll()
    }

    private fun observeClones() {
        viewModelScope.launch {
            repository.clonesFlow.collect { list ->
                _uiState.update { state ->
                    val updatedManaged = state.managedClone?.let { current ->
                        list.find { it.clonePackageName == current.clonePackageName }
                    }
                    state.copy(clones = list, managedClone = updatedManaged)
                }
            }
        }
    }

    private fun observeInstallEvents() {
        viewModelScope.launch {
            PackageInstallEventBus.events.collect { event ->
                when (event) {
                    is PackageInstallEvent.UserConfirmationRequired -> {
                        _effects.emit(ClonerUiEffect.LaunchIntent(event.confirmIntent))
                    }
                    is PackageInstallEvent.Succeeded -> {
                        repository.markInstalled(event.clonePackageName, !event.isUninstall)
                        refreshEngineDiagnostics()
                        val msg = if (event.isUninstall) {
                            "Uninstalled ${event.clonePackageName}"
                        } else {
                            "Clone installed and isolated: ${event.clonePackageName}"
                        }
                        _effects.emit(ClonerUiEffect.ShowMessage(msg))
                    }
                    is PackageInstallEvent.Failed -> {
                        _effects.emit(ClonerUiEffect.ShowMessage(event.message, isError = true))
                    }
                }
            }
        }
    }

    fun refreshAll() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingApps = true) }
            repository.syncInstallStatesWithOs()
            val apps = repository.loadInstalledApps()
            _uiState.update { it.copy(installedApps = apps, isLoadingApps = false) }
            refreshEngineDiagnostics()
        }
    }

    fun onResumeSync() {
        viewModelScope.launch {
            repository.syncInstallStatesWithOs()
            refreshEngineDiagnostics()
        }
    }

    fun refreshEngineDiagnostics() {
        viewModelScope.launch {
            val creds = repository.getSigningCredentials()
            val storage = repository.getStorageDiagnostics()
            val canInstall = repository.installer.canRequestPackageInstalls()
            _uiState.update { state ->
                state.copy(
                    engineInfo = state.engineInfo.copy(
                        signingFingerprint = creds.sha256Fingerprint,
                        signingSubject = creds.subjectDn,
                        canRequestPackageInstalls = canInstall,
                        storage = storage
                    )
                )
            }
        }
    }

    fun selectDestination(destination: AppDestination) {
        _uiState.update { it.copy(activeDestination = destination) }
    }

    fun toggleTheme() {
        _uiState.update { it.copy(darkTheme = !it.darkTheme) }
    }

    fun setVaultFilter(filter: VaultFilter) {
        _uiState.update { it.copy(vaultFilter = filter) }
    }

    fun setAppsFilter(filter: AppsFilter) {
        _uiState.update { it.copy(appsFilter = filter) }
    }

    fun setAppsSearchQuery(query: String) {
        _uiState.update { it.copy(appsSearchQuery = query) }
    }

    fun openCloneStudio(app: InstalledAppInfo) {
        _uiState.update { it.copy(studioTargetApp = app) }
    }

    fun closeCloneStudio() {
        _uiState.update { it.copy(studioTargetApp = null) }
    }

    fun openManageClone(clone: CloneInstanceEntity) {
        _uiState.update { it.copy(managedClone = clone) }
    }

    fun closeManageClone() {
        _uiState.update { it.copy(managedClone = null) }
    }

    fun startBatchClone(options: BatchCloneOptions) {
        if (_uiState.value.activeBuildProgress != null) return
        _uiState.update {
            it.copy(
                studioTargetApp = null,
                activeBuildProgress = CloneBuildProgress(
                    currentInstanceIndex = 1,
                    totalInstances = options.count.coerceAtLeast(1),
                    currentLabel = options.labelPrefix.ifBlank { options.sourceApp.appName },
                    stage = "Preparing isolated APK workspace...",
                    fraction = 0.02f
                )
            )
        }

        viewModelScope.launch {
            val result = repository.createBatchClones(options) { progress ->
                _uiState.update { it.copy(activeBuildProgress = progress) }
            }
            _uiState.update { it.copy(activeBuildProgress = null) }
            refreshEngineDiagnostics()

            result.onSuccess { created ->
                _uiState.update { it.copy(activeDestination = AppDestination.VAULT) }
                if (created.size == 1) {
                    _effects.emit(
                        ClonerUiEffect.ShowMessage("Built ${created.first().displayLabel}. Tap Install to deploy its sandbox.")
                    )
                    // Trigger immediate install if permission is already granted
                    if (repository.installer.canRequestPackageInstalls()) {
                        installClone(created.first())
                    }
                } else {
                    _effects.emit(
                        ClonerUiEffect.ShowMessage("Built ${created.size} independent clones in your Vault. Tap Install on each to deploy.")
                    )
                }
            }.onFailure { err ->
                _effects.emit(
                    ClonerUiEffect.ShowMessage(
                        err.message ?: "Cloning failed due to APK or storage error.",
                        isError = true
                    )
                )
            }
        }
    }

    fun installClone(clone: CloneInstanceEntity) {
        viewModelScope.launch {
            if (!repository.installer.canRequestPackageInstalls()) {
                _effects.emit(ClonerUiEffect.RequestInstallPermission)
                return@launch
            }
            val result = repository.installClone(clone)
            result.onFailure { err ->
                _effects.emit(
                    ClonerUiEffect.ShowMessage(
                        err.message ?: "Unable to start Android PackageInstaller session.",
                        isError = true
                    )
                )
            }
        }
    }

    fun launchClone(clone: CloneInstanceEntity) {
        viewModelScope.launch {
            val ok = repository.launchClone(clone)
            if (!ok) {
                repository.markInstalled(clone.clonePackageName, false)
                _effects.emit(
                    ClonerUiEffect.ShowMessage(
                        "Clone is not installed yet. Tap Install first.",
                        isError = true
                    )
                )
            }
        }
    }

    fun openCloneSettings(clone: CloneInstanceEntity) {
        repository.installer.openCloneSystemSettings(clone.clonePackageName)
    }

    fun exportCloneApk(clone: CloneInstanceEntity) {
        viewModelScope.launch {
            val intent = repository.getExportApkIntent(clone)
            if (intent != null) {
                _effects.emit(ClonerUiEffect.LaunchIntent(Intent.createChooser(intent, "Export Signed Clone APK")))
            } else {
                _effects.emit(
                    ClonerUiEffect.ShowMessage("Signed APK file was purged from staging cache.", isError = true)
                )
            }
        }
    }

    fun updateCloneMetadata(
        clonePackageName: String,
        displayLabel: String,
        accountNote: String,
        badgeColorHex: Long
    ) {
        viewModelScope.launch {
            repository.updateCloneProfile(
                clonePackageName = clonePackageName,
                displayLabel = displayLabel.trim().ifBlank { clonePackageName },
                accountNote = accountNote.trim(),
                badgeColorHex = badgeColorHex
            )
            _effects.emit(ClonerUiEffect.ShowMessage("Updated clone profile metadata."))
        }
    }

    fun uninstallClone(clone: CloneInstanceEntity) {
        repository.installer.uninstallClone(clone.clonePackageName)
    }

    fun deleteCloneRecord(clone: CloneInstanceEntity) {
        viewModelScope.launch {
            repository.deleteCloneRecordAndArtifacts(clone.clonePackageName)
            _uiState.update { it.copy(managedClone = null) }
            refreshEngineDiagnostics()
            _effects.emit(ClonerUiEffect.ShowMessage("Removed ${clone.displayLabel} from Vault."))
        }
    }

    fun openInstallPermissionSettings() {
        viewModelScope.launch {
            _effects.emit(
                ClonerUiEffect.LaunchIntent(repository.installer.buildInstallPermissionSettingsIntent())
            )
        }
    }

    fun rotateSigningKey() {
        viewModelScope.launch {
            repository.rotateSigningKey()
            refreshEngineDiagnostics()
            _effects.emit(ClonerUiEffect.ShowMessage("Generated a fresh RSA-2048 X.509 signing certificate."))
        }
    }

    fun purgeStagingApks() {
        viewModelScope.launch {
            val freed = repository.purgeStagingArtifacts()
            refreshEngineDiagnostics()
            _effects.emit(
                ClonerUiEffect.ShowMessage(
                    "Cleared ${AppCompatibilityAnalyzer.formatBytes(freed)} of staged APK files."
                )
            )
        }
    }

    fun cloneAnotherInstanceOf(clone: CloneInstanceEntity) {
        val match = _uiState.value.installedApps.find { it.packageName == clone.sourcePackageName }
        if (match != null) {
            _uiState.update { it.copy(managedClone = null, studioTargetApp = match) }
        } else {
            viewModelScope.launch {
                _effects.emit(
                    ClonerUiEffect.ShowMessage(
                        "Source app ${clone.sourcePackageName} is no longer installed.",
                        isError = true
                    )
                )
            }
        }
    }
}
