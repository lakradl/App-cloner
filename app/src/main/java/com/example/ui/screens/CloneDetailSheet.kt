package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddCircle
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Done
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.cloner.AppCompatibilityAnalyzer
import com.example.data.CloneInstanceEntity
import com.example.ui.components.AppIconWithBadge
import com.example.ui.theme.CloneBadgeColors
import com.example.ui.theme.MonoBodyStyle
import com.example.ui.theme.MonoLabelStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CloneDetailSheet(
    clone: CloneInstanceEntity,
    onDismiss: () -> Unit,
    onLaunch: () -> Unit,
    onInstall: () -> Unit,
    onOpenSettings: () -> Unit,
    onExportApk: () -> Unit,
    onCloneAnother: () -> Unit,
    onSaveMetadata: (displayLabel: String, accountNote: String, badgeColorHex: Long) -> Unit,
    onUninstallFromOs: () -> Unit,
    onDeleteRecord: () -> Unit
) {
    BackHandler(onBack = onDismiss)

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var displayLabel by remember(clone.clonePackageName) { mutableStateOf(clone.displayLabel) }
    var accountNote by remember(clone.clonePackageName) { mutableStateOf(clone.accountNote) }
    var selectedColor by remember(clone.clonePackageName) { mutableLongStateOf(clone.badgeColorHex) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .padding(bottom = 24.dp)
                .testTag("clone_detail_sheet")
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AppIconWithBadge(
                    packageName = if (clone.isInstalledOnDevice) clone.clonePackageName else clone.sourcePackageName,
                    size = 54.dp,
                    badgeNumber = clone.cloneIndex,
                    badgeColorHex = selectedColor
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = clone.displayLabel, style = MaterialTheme.typography.titleLarge)
                    Text(
                        text = clone.clonePackageName,
                        style = MonoLabelStyle,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Source: ${clone.sourceAppName} (v${clone.sourceVersionName})",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("close_detail_button")
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.cd_close))
                }
            }

            Spacer(Modifier.height(16.dp))

            // Primary Launch / Install CTA
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (clone.isInstalledOnDevice) {
                    Button(
                        onClick = onLaunch,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("detail_launch_button"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.action_launch))
                    }
                } else {
                    Button(
                        onClick = onInstall,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("detail_install_button"),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.secondary,
                            contentColor = MaterialTheme.colorScheme.onSecondary
                        )
                    ) {
                        Icon(Icons.Rounded.AddCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Install Clone APK")
                    }
                }

                FilledTonalButton(
                    onClick = onCloneAnother,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("detail_clone_again_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Clone +1")
                }
            }

            Spacer(Modifier.height(10.dp))

            // Secondary actions: OS Storage/Data Settings + Export Signed APK
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onOpenSettings,
                    enabled = clone.isInstalledOnDevice,
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp)
                        .testTag("detail_app_settings_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Rounded.Settings, contentDescription = null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.action_app_settings))
                }

                OutlinedButton(
                    onClick = onExportApk,
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp)
                        .testTag("detail_export_apk_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.action_export_apk))
                }
            }

            Spacer(Modifier.height(16.dp))

            // Sandbox Technical Info
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "INDEPENDENT SANDBOX METADATA",
                        style = MonoLabelStyle,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Data Path: /data/user/0/${clone.clonePackageName}/",
                        style = MonoBodyStyle,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "APK Bundle: ${clone.apkCount} file(s) • ${AppCompatibilityAnalyzer.formatBytes(clone.apkTotalBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "Cert SHA-256: ${clone.signingFingerprint.take(35)}...",
                        style = MonoLabelStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            // Editable profile tags
            Text(text = "Vault Profile & Account Memo", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(8.dp))

            OutlinedTextField(
                value = displayLabel,
                onValueChange = { displayLabel = it },
                label = { Text("Vault Display Label") },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("detail_label_input")
            )

            Spacer(Modifier.height(8.dp))

            OutlinedTextField(
                value = accountNote,
                onValueChange = { accountNote = it },
                label = { Text("Account / Session Memo") },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("detail_note_input")
            )

            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CloneBadgeColors.forEach { (name, hex) ->
                    val isSelected = selectedColor == hex
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(Color(hex))
                            .border(
                                width = if (isSelected) 2.5.dp else 0.dp,
                                color = if (isSelected) MaterialTheme.colorScheme.onSurface else Color.Transparent,
                                shape = CircleShape
                            )
                            .clickable { selectedColor = hex }
                            .testTag("detail_color_${name.lowercase()}"),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = "$name selected",
                                tint = Color(0xFF04121A),
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                FilledTonalButton(
                    onClick = { onSaveMetadata(displayLabel, accountNote, selectedColor) },
                    modifier = Modifier.testTag("detail_save_metadata_button")
                ) {
                    Icon(Icons.Rounded.Done, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Save")
                }
            }

            Spacer(Modifier.height(16.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(12.dp))

            // Destructive controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (clone.isInstalledOnDevice) {
                    OutlinedButton(
                        onClick = onUninstallFromOs,
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp)
                            .testTag("detail_uninstall_button"),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error
                        ),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f))
                    ) {
                        Icon(Icons.Outlined.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.action_uninstall))
                    }
                }

                OutlinedButton(
                    onClick = onDeleteRecord,
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp)
                        .testTag("detail_delete_record_button"),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    ),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f))
                ) {
                    Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Delete Staging")
                }
            }
        }
    }
}
