package com.nuvio.app.core.ui

import androidx.compose.foundation.border
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Keep Material's scroll and action layout, with the same surface as DialogSurface. */
@Composable
internal fun NuvioMediaDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
) {
    val tokens = MaterialTheme.nuvio
    val colors = tokens.colors
    val scheme = MaterialTheme.colorScheme.copy(
        secondaryContainer = colors.focusBackground,
        onSecondaryContainer = colors.textPrimary,
        onSurfaceVariant = colors.textSecondary,
        outline = colors.borderStrong,
        outlineVariant = colors.borderDefault,
    )
    MaterialTheme(colorScheme = scheme) {
        AlertDialog(
            onDismissRequest = onDismissRequest,
            modifier = Modifier.border(tokens.borders.thin, SurfaceEdge, tokens.shapes.dialog),
            shape = tokens.shapes.dialog,
            containerColor = colors.surfaceDialog,
            tonalElevation = 0.dp,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textPrimary,
            title = { androidx.compose.material3.ProvideTextStyle(MaterialTheme.typography.titleLarge, title) },
            text = text,
            confirmButton = confirmButton,
            dismissButton = dismissButton,
        )
    }
}
