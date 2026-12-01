package com.nuvio.app.features.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogOption
import com.nuvio.app.core.ui.DialogSurface
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.action_save
import nuvio.composeapp.generated.resources.native_library_manage_lists
import nuvio.composeapp.generated.resources.native_library_status_title
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun NativeLibraryStatusPickerDialog(
    title: String,
    initialStatus: NativeLibraryStatus,
    onDismiss: () -> Unit,
    onSave: (NativeLibraryStatus) -> Unit,
    onManageLists: () -> Unit,
) {
    var selectedStatus by remember(initialStatus) { mutableStateOf(initialStatus) }
    DialogSurface(
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.native_library_status_title),
        message = title,
    ) {
        NativeLibraryStatus.entries.forEach { status ->
            DialogOption(
                text = stringResource(status.tab().label),
                selected = status == selectedStatus,
                onClick = { selectedStatus = status },
                role = Role.RadioButton,
            )
        }
        DialogOption(
            text = stringResource(Res.string.native_library_manage_lists),
            selected = false,
            onClick = onManageLists,
            role = Role.Button,
        )
        DialogButtons {
            DialogButton(text = stringResource(Res.string.action_cancel), onClick = onDismiss)
            DialogButton(
                text = stringResource(Res.string.action_save),
                onClick = { onSave(selectedStatus) },
                style = DialogButtonStyle.Primary,
            )
        }
    }
}
