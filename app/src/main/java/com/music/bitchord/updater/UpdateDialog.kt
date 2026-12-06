package com.music.bitchord.updater

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable
fun UpdateDialog(
    state: UpdateState,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var needsInstallPermissionHint by remember(state) { mutableStateOf(false) }

    when (state) {
        UpdateState.Idle -> Unit

        UpdateState.Checking -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Checking for updates") },
                text = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        modifier = Modifier.padding(top = 8.dp),
                    ) {
                        CircularProgressIndicator()
                        Text(
                            text = "Contacting GitHub Releases…",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = onDismiss) {
                        Text("Dismiss")
                    }
                },
            )
        }

        is UpdateState.UpToDate -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Up to date") },
                text = {
                    Text(
                        text = "UMtify ${state.currentVersion} (${AppUpdater.currentFlavorLabel()}) is the latest version.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                },
                confirmButton = {
                    TextButton(onClick = onDismiss) {
                        Text("Dismiss")
                    }
                },
            )
        }

        is UpdateState.Available -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = {
                    Text(
                        text = "Update available: ${state.release.versionName}",
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                text = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        Text(
                            text = state.release.apkName,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = state.release.releaseNotes,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            scope.launch {
                                AppUpdater.downloadUpdate(context, state.release)
                            }
                        },
                    ) {
                        Text("Update")
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) {
                        Text("Dismiss")
                    }
                },
            )
        }

        is UpdateState.Downloading -> {
            AlertDialog(
                onDismissRequest = {},
                title = { Text("Downloading ${state.release.versionName}") },
                text = {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        LinearProgressIndicator(
                            progress = { state.progressPercent / 100f },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        val downloadedMb = state.downloadedBytes / (1024f * 1024f)
                        val totalMb = state.totalBytes / (1024f * 1024f)
                        val sizeText = if (state.totalBytes > 0) {
                            String.format("%.1f / %.1f MB", downloadedMb, totalMb)
                        } else {
                            String.format("%.1f MB", downloadedMb)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "${state.progressPercent}%",
                                style = MaterialTheme.typography.labelMedium,
                            )
                            Text(
                                text = sizeText,
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                },
                confirmButton = {},
            )
        }

        is UpdateState.ReadyToInstall -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Ready to install") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "UMtify ${state.release.versionName} has been downloaded and verified.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        if (needsInstallPermissionHint) {
                            Text(
                                text = "Please allow \"Install unknown apps\" for UMtify in Settings, then tap Install again.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            val launched = AppUpdater.installApk(context, state.apkFile)
                            needsInstallPermissionHint = !launched
                        },
                    ) {
                        Text("Install")
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) {
                        Text("Dismiss")
                    }
                },
            )
        }

        is UpdateState.Error -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Update") },
                text = {
                    Text(
                        text = state.message,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                },
                confirmButton = {
                    if (state.release != null) {
                        TextButton(
                            onClick = {
                                scope.launch {
                                    AppUpdater.downloadUpdate(context, state.release)
                                }
                            },
                        ) {
                            Text("Retry")
                        }
                    } else {
                        TextButton(onClick = onDismiss) {
                            Text("Dismiss")
                        }
                    }
                },
                dismissButton = if (state.release != null) {
                    {
                        TextButton(onClick = onDismiss) {
                            Text("Dismiss")
                        }
                    }
                } else {
                    null
                },
            )
        }
    }
}
