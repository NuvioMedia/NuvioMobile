package com.nuvio.app.features.plugins

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.build.AppVersionConfig
import com.nuvio.app.core.ui.NuvioIconActionButton
import com.nuvio.app.core.ui.NuvioPrimaryButton
import com.nuvio.app.core.ui.NuvioSectionLabel
import com.nuvio.app.core.ui.NuvioSurfaceCard
import com.nuvio.app.features.plugins.cloudstream.DevSideloadManager
import com.nuvio.app.features.plugins.cloudstream.DevSideloadPreview
import kotlinx.coroutines.launch

@Composable
internal fun DevSideloadSettingsSection(
    devScrapers: List<PluginScraper>,
    onToggleScraper: (scraperId: String, enabled: Boolean) -> Unit,
) {
    if (!AppVersionConfig.DEV_SIDELOAD_ENABLED) return

    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var pendingPreview by remember { mutableStateOf<DevSideloadPreview?>(null) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var isInstalling by remember { mutableStateOf(false) }

    val pickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        coroutineScope.launch {
            statusMessage = null
            DevSideloadManager.inspectUri(context, uri)
                .onSuccess { preview ->
                    pendingPreview = preview
                }
                .onFailure { error ->
                    statusMessage = error.message ?: "تعذر قراءة الملف"
                }
        }
    }

    NuvioSectionLabel("إضافات تطوير")
    NuvioSurfaceCard {
        NuvioPrimaryButton(
            text = "استيراد إضافة CS3 محلية",
            enabled = !isInstalling,
            onClick = { pickerLauncher.launch(arrayOf("*/*")) },
        )

        statusMessage?.let { msg ->
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = msg,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (devScrapers.isNotEmpty()) {
            Spacer(modifier = Modifier.height(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                devScrapers.forEach { scraper ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = scraper.name,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "${scraper.id} • v${scraper.version} • ${scraper.filename}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Switch(
                            checked = scraper.enabled,
                            onCheckedChange = { checked -> onToggleScraper(scraper.id, checked) },
                        )
                        NuvioIconActionButton(
                            icon = Icons.Rounded.Delete,
                            contentDescription = "حذف إضافة التطوير",
                            tint = MaterialTheme.colorScheme.error,
                            onClick = {
                                coroutineScope.launch {
                                    DevSideloadManager.deleteDevPlugin(scraper.id)
                                    statusMessage = "تم حذف ${scraper.id}"
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    pendingPreview?.let { preview ->
        AlertDialog(
            onDismissRequest = { if (!isInstalling) pendingPreview = null },
            title = { Text("تأكيد استيراد إضافة CS3") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "اسم الملف: ${preview.fileName}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = "الحجم: ${formatDevSideloadSize(preview.sizeBytes)} (${preview.sizeBytes} بايت)",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = "المعرّف: dev:${preview.internalName}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = "SHA-256:",
                        style = MaterialTheme.typography.labelMedium,
                    )
                    SelectionContainer {
                        Text(
                            text = preview.sha256,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !isInstalling,
                    onClick = {
                        isInstalling = true
                        coroutineScope.launch {
                            DevSideloadManager.installConfirmed(preview)
                                .onSuccess { installed ->
                                    statusMessage = "تم استيراد ${installed.id} (مطفأة افتراضيًا)"
                                    pendingPreview = null
                                }
                                .onFailure { error ->
                                    statusMessage = error.message ?: "فشل الاستيراد"
                                    pendingPreview = null
                                }
                            isInstalling = false
                        }
                    },
                ) {
                    Text("تأكيد الاستيراد")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isInstalling,
                    onClick = { pendingPreview = null },
                ) {
                    Text("إلغاء")
                }
            },
        )
    }
}

private fun formatDevSideloadSize(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> String.format("%.2f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024 -> String.format("%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}
