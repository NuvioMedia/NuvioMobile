package com.nuvio.app.features.downloads

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogOption
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.nuvio
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.action_ok
import nuvio.composeapp.generated.resources.downloads_engine_title
import nuvio.composeapp.generated.resources.downloads_engine_unavailable
import nuvio.composeapp.generated.resources.downloads_fallback_confirm
import nuvio.composeapp.generated.resources.downloads_fallback_title
import nuvio.composeapp.generated.resources.downloads_fallback_unavailable
import nuvio.composeapp.generated.resources.downloads_fallback_unsupported
import org.jetbrains.compose.resources.stringResource

internal enum class DownloadFallbackReason {
    ManagerUnavailable,
    UnsupportedStream,
}

/**
 * Shown when a hand-off to an external manager cannot proceed. Falling back to the
 * built-in downloader is only offered for links the built-in engine can fetch, so
 * playlist links get an explanation instead of a button that would fail.
 */
@Composable
internal fun DownloadFallbackDialog(
    engine: DownloadEngine,
    reason: DownloadFallbackReason,
    canFallbackToBuiltIn: Boolean,
    onConfirmBuiltIn: () -> Unit,
    onDismiss: () -> Unit,
) {
    DialogSurface(
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.downloads_fallback_title),
    ) {
        Text(
            text = stringResource(
                if (reason == DownloadFallbackReason.ManagerUnavailable) {
                    Res.string.downloads_fallback_unavailable
                } else {
                    Res.string.downloads_fallback_unsupported
                },
                engine.displayName(),
            ),
            modifier = Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.nuvio.colors.textMuted,
        )
        DialogButtons {
            DialogButton(
                text = stringResource(Res.string.action_cancel),
                onClick = onDismiss,
            )
            DialogButton(
                text = if (canFallbackToBuiltIn) {
                    stringResource(Res.string.downloads_fallback_confirm)
                } else {
                    stringResource(Res.string.action_ok)
                },
                onClick = {
                    if (canFallbackToBuiltIn) {
                        onConfirmBuiltIn()
                    } else {
                        onDismiss()
                    }
                },
                style = DialogButtonStyle.Primary,
            )
        }
    }
}

@Composable
internal fun DownloadEnginePickerDialog(
    selected: DownloadEngine,
    onSelect: (DownloadEngine) -> Unit,
    onDismiss: () -> Unit,
) {
    DialogSurface(
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.downloads_engine_title),
    ) {
        Column {
            DownloadEngine.selectable.forEach { engine ->
                val available = ExternalDownloadManagers.isAvailable(engine)
                DialogOption(
                    text = engine.displayName(),
                    description = if (available) {
                        null
                    } else {
                        stringResource(Res.string.downloads_engine_unavailable)
                    },
                    selected = engine == selected,
                    enabled = available,
                    onClick = { onSelect(engine) },
                )
            }
        }
        DialogButtons {
            DialogButton(
                text = stringResource(Res.string.action_cancel),
                onClick = onDismiss,
            )
        }
    }
}
