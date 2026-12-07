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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddCircle
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.cloner.AppCompatibilityAnalyzer
import com.example.cloner.InstalledAppInfo
import com.example.data.BatchCloneOptions
import com.example.ui.components.AppIconWithBadge
import com.example.ui.theme.CloneBadgeColors
import com.example.ui.theme.MonoLabelStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CloneStudioSheet(
    app: InstalledAppInfo,
    existingCloneCount: Int,
    availableStorageBytes: Long,
    onDismiss: () -> Unit,
    onStartClone: (BatchCloneOptions) -> Unit
) {
    BackHandler(onBack = onDismiss)

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var cloneCountText by remember(app.packageName) { mutableStateOf("1") }
    val cloneCount = cloneCountText.toIntOrNull()?.coerceAtLeast(1) ?: 1

    var labelPrefix by remember(app.packageName) { mutableStateOf(app.appName) }
    var accountNotePrefix by remember(app.packageName) { mutableStateOf("") }
    var selectedColor by remember(app.packageName) {
        mutableLongStateOf(CloneBadgeColors[existingCloneCount % CloneBadgeColors.size].second)
    }
    var stripSharedUserId by remember { mutableStateOf(true) }
    var disambiguateProviders by remember { mutableStateOf(true) }
    var disambiguatePermissions by remember { mutableStateOf(true) }

    val estimatedBytes = app.totalApkSizeBytes * cloneCount.toLong()
    val hasEnoughSpace = availableStorageBytes == 0L ||
        availableStorageBytes >= estimatedBytes + (app.totalApkSizeBytes * 13 / 10) + (10L * 1024 * 1024)

    val quickCounts = listOf(1, 2, 3, 5, 10)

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
                .testTag("clone_studio_sheet")
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AppIconWithBadge(
                    packageName = app.packageName,
                    size = 52.dp,
                    badgeNumber = existingCloneCount + 1,
                    badgeColorHex = selectedColor
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Clone Studio",
                        style = MaterialTheme.typography.titleLarge
                    )
                    Text(
                        text = "${app.appName} • v${app.versionName}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = app.packageName,
                        style = MonoLabelStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("close_studio_button")
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.cd_close))
                }
            }

            Spacer(Modifier.height(14.dp))

            // Compatibility notes card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Info,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        CompatibilityBadge(level = app.compatibility)
                    }
                    Spacer(Modifier.height(6.dp))
                    app.compatibilityNotes.forEach { note ->
                        Text(
                            text = "• $note",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 2.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            // Unlimited Clone Count Picker
            Text(
                text = "Number of Independent Clones (No Limit)",
                style = MaterialTheme.typography.titleSmall
            )
            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                quickCounts.forEach { preset ->
                    FilterChip(
                        selected = cloneCount == preset,
                        onClick = { cloneCountText = preset.toString() },
                        label = { Text("${preset}x") },
                        modifier = Modifier.testTag("clone_preset_$preset")
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                ) {
                    IconButton(
                        onClick = {
                            val next = (cloneCount - 1).coerceAtLeast(1)
                            cloneCountText = next.toString()
                        },
                        modifier = Modifier.testTag("clone_count_minus")
                    ) {
                        Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Decrease clone count")
                    }
                }

                OutlinedTextField(
                    value = cloneCountText,
                    onValueChange = { raw ->
                        val digits = raw.filter { it.isDigit() }.take(3)
                        cloneCountText = digits
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("clone_count_input"),
                    label = { Text("Custom count (1, 10, 25...)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    shape = RoundedCornerShape(12.dp)
                )

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                ) {
                    IconButton(
                        onClick = { cloneCountText = (cloneCount + 1).toString() },
                        modifier = Modifier.testTag("clone_count_plus")
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = "Increase clone count")
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // Naming & Account Tag
            OutlinedTextField(
                value = labelPrefix,
                onValueChange = { labelPrefix = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("clone_label_input"),
                label = { Text("Clone App Name Prefix") },
                supportingText = {
                    Text("Installed as \"${labelPrefix.ifBlank { app.appName }} #${existingCloneCount + 1}\"")
                },
                singleLine = true,
                shape = RoundedCornerShape(12.dp)
            )

            Spacer(Modifier.height(8.dp))

            OutlinedTextField(
                value = accountNotePrefix,
                onValueChange = { accountNotePrefix = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("clone_account_note_input"),
                label = { Text("Account / Session Memo (Optional)") },
                placeholder = { Text("e.g. Work Account, Alt Profile, QA Sandbox") },
                singleLine = true,
                shape = RoundedCornerShape(12.dp)
            )

            Spacer(Modifier.height(14.dp))

            // Badge Accent Color
            Text(
                text = "Sandbox Badge Color",
                style = MaterialTheme.typography.titleSmall
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                CloneBadgeColors.forEach { (name, hex) ->
                    val isSelected = selectedColor == hex
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(Color(hex))
                            .border(
                                width = if (isSelected) 3.dp else 1.dp,
                                color = if (isSelected) MaterialTheme.colorScheme.onSurface else Color.Transparent,
                                shape = CircleShape
                            )
                            .clickable { selectedColor = hex }
                            .testTag("badge_color_${name.lowercase()}"),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = "$name selected",
                                tint = Color(0xFF04121A),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(12.dp))

            // Manifest Isolation Toggles
            Text(
                text = "Android Manifest Isolation",
                style = MaterialTheme.typography.titleSmall
            )
            Spacer(Modifier.height(6.dp))

            IsolationToggleRow(
                title = "Disambiguate ContentProviders",
                subtitle = "Appends unique suffix to android:authorities so clones never collide",
                checked = disambiguateProviders,
                onCheckedChange = { disambiguateProviders = it },
                tag = "toggle_providers"
            )
            IsolationToggleRow(
                title = "Isolate Custom Permissions",
                subtitle = "Rewrites app-declared permissions to avoid duplicate permission errors",
                checked = disambiguatePermissions,
                onCheckedChange = { disambiguatePermissions = it },
                tag = "toggle_permissions"
            )
            IsolationToggleRow(
                title = "Strip sharedUserId",
                subtitle = "Removes shared UID locks so independent sandbox UID is assigned by OS",
                checked = stripSharedUserId,
                onCheckedChange = { stripSharedUserId = it },
                tag = "toggle_shared_uid"
            )

            Spacer(Modifier.height(12.dp))

            // Storage Pre-flight summary
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = if (hasEnoughSpace) {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                } else {
                    MaterialTheme.colorScheme.errorContainer
                }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "Estimated Clone Output",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = AppCompatibilityAnalyzer.formatBytes(estimatedBytes),
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = "Device Free Space",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = if (availableStorageBytes > 0L) {
                                AppCompatibilityAnalyzer.formatBytes(availableStorageBytes)
                            } else {
                                "Checking..."
                            },
                            style = MaterialTheme.typography.titleMedium,
                            color = if (hasEnoughSpace) {
                                MaterialTheme.colorScheme.secondary
                            } else {
                                MaterialTheme.colorScheme.error
                            }
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            Button(
                onClick = {
                    onStartClone(
                        BatchCloneOptions(
                            sourceApp = app,
                            count = cloneCount,
                            labelPrefix = labelPrefix,
                            accountNotePrefix = accountNotePrefix,
                            badgeColorHex = selectedColor,
                            stripSharedUserId = stripSharedUserId,
                            disambiguateProviders = disambiguateProviders,
                            disambiguatePermissions = disambiguatePermissions
                        )
                    )
                },
                enabled = hasEnoughSpace,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag("start_clone_build_button"),
                shape = RoundedCornerShape(14.dp)
            ) {
                Icon(Icons.Rounded.AddCircle, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (cloneCount == 1) {
                        "Build Independent Clone"
                    } else {
                        "Build $cloneCount Independent Clones"
                    }
                )
            }
        }
    }
}

@Composable
private fun IsolationToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    tag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(tag)
        )
    }
}
