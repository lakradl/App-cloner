package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.cloner.AppCompatibilityAnalyzer
import com.example.ui.ClonerUiState
import com.example.ui.theme.MonoBodyStyle
import com.example.ui.theme.MonoLabelStyle

@Composable
fun EngineDiagnosticsScreen(
    uiState: ClonerUiState,
    onOpenInstallPermissionSettings: () -> Unit,
    onRotateSigningKey: () -> Unit,
    onPurgeStagingApks: () -> Unit,
    modifier: Modifier = Modifier
) {
    val engine = uiState.engineInfo
    var showRotateConfirm by remember { mutableStateOf(false) }

    if (showRotateConfirm) {
        AlertDialog(
            onDismissRequest = { showRotateConfirm = false },
            title = { Text("Rotate RSA-2048 Signing Key?") },
            text = {
                Text(
                    "Generating a new X.509 certificate only affects newly built clones. Already-installed clones will continue running undisturbed in their own Android sandboxes."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showRotateConfirm = false
                        onRotateSigningKey()
                    },
                    modifier = Modifier.testTag("confirm_rotate_key_button")
                ) {
                    Text("Rotate Key")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRotateConfirm = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("engine_diagnostics_list"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Install Permission Readiness Card
        item(key = "install_permission_card") {
            val granted = engine.canRequestPackageInstalls
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(
                    1.dp,
                    if (granted) MaterialTheme.colorScheme.secondary.copy(alpha = 0.5f)
                    else MaterialTheme.colorScheme.tertiary.copy(alpha = 0.7f)
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = if (granted) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
                            contentDescription = null,
                            tint = if (granted) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Android PackageInstaller Authorization",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = if (granted) {
                                    "Ready — PrismClone can deploy signed clone APKs directly via PackageInstaller."
                                } else {
                                    "Action needed — enable 'Install unknown apps' so PrismClone can install built clones."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    if (!granted) {
                        Spacer(Modifier.height(12.dp))
                        Button(
                            onClick = onOpenInstallPermissionSettings,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("grant_install_permission_button"),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("Enable Package Installation")
                        }
                    }
                }
            }
        }

        // 2. RSA-2048 X.509 Signing Key Card
        item(key = "signing_key_card") {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Local APK Signature Scheme v2 Key",
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Algorithm: RSA-2048 • SHA256withRSA • JAR v1 + APK Sig Block v2",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(
                                text = "CERT SHA-256 FINGERPRINT",
                                style = MonoLabelStyle,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = engine.signingFingerprint,
                                style = MonoBodyStyle,
                                modifier = Modifier.testTag("signing_fingerprint_text")
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(
                        onClick = { showRotateConfirm = true },
                        modifier = Modifier.testTag("rotate_signing_key_button"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Rotate Signing Certificate")
                    }
                }
            }
        }

        // 3. Hardware & Storage Telemetry Card
        item(key = "storage_hardware_card") {
            val usedFraction = if (engine.storage.totalBytes > 0L) {
                ((engine.storage.totalBytes - engine.storage.availableBytes).toFloat() /
                    engine.storage.totalBytes.toFloat()).coerceIn(0f, 1f)
            } else {
                0f
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.Info,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Device Hardware & Staging Storage",
                            style = MaterialTheme.typography.titleMedium
                        )
                    }

                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.Build,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "${engine.androidVersion} • ABIs: ${engine.supportedAbis}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Spacer(Modifier.height(12.dp))
                    LinearProgressIndicator(
                        progress = { usedFraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Free: ${AppCompatibilityAnalyzer.formatBytes(engine.storage.availableBytes)}",
                            style = MaterialTheme.typography.labelMedium
                        )
                        Text(
                            text = "Staged APKs: ${AppCompatibilityAnalyzer.formatBytes(engine.storage.stagingBytes)}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    Spacer(Modifier.height(12.dp))
                    FilledTonalButton(
                        onClick = onPurgeStagingApks,
                        enabled = engine.storage.stagingBytes > 0L,
                        modifier = Modifier.testTag("purge_staging_cache_button"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Clear Staged APK Cache")
                    }
                }
            }
        }

        // 4. Real Android Security & Sandbox Architecture Notes
        item(key = "security_architecture_card") {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "True Isolation & Android Security Boundaries",
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                    Text(
                        text = "• True OS Sandboxing: Every clone receives a unique package ID (e.g. .c001, .c002, .c010+), its own Linux UID, SELinux context, private /data/user/0/ directory, SharedPreferences, databases, and login cookies.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "• Zero Dynamic Code Loading: PrismClone never injects or executes external .dex/.so files inside its own process; all clones run as standard signed Android packages.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "• Hardware & Integrity Limits: Apps relying on strict Google Play Integrity attestation, hardware-backed certificate pinning, or platform-only system permissions may reject re-signed clones — PrismClone flags these proactively before cloning.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        item { Spacer(Modifier.height(72.dp)) }
    }
}
