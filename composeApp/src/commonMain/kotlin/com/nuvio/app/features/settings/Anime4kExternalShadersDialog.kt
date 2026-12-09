package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.features.player.AndroidAnime4kExternalShader
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_done
import nuvio.composeapp.generated.resources.settings_playback_anime4k_external_shader_add
import nuvio.composeapp.generated.resources.settings_playback_anime4k_external_shader_description
import nuvio.composeapp.generated.resources.settings_playback_anime4k_external_shader_none
import nuvio.composeapp.generated.resources.settings_playback_anime4k_external_shader_remove
import nuvio.composeapp.generated.resources.settings_playback_anime4k_external_shaders
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun Anime4kExternalShadersDialog(
    shaders: List<AndroidAnime4kExternalShader>,
    error: String?,
    onAdd: () -> Unit,
    onRemove: (AndroidAnime4kExternalShader) -> Unit,
    onDismiss: () -> Unit,
) {
    DialogSurface(
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.settings_playback_anime4k_external_shaders),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(Res.string.settings_playback_anime4k_external_shader_description))
            if (shaders.isEmpty()) {
                Text(stringResource(Res.string.settings_playback_anime4k_external_shader_none))
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(shaders, key = AndroidAnime4kExternalShader::id) { shader ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = shader.name,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            TextButton(onClick = { onRemove(shader) }) {
                                Text(stringResource(Res.string.settings_playback_anime4k_external_shader_remove))
                            }
                        }
                    }
                }
            }
            if (error != null) {
                Text(
                    text = error,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        DialogButtons {
            DialogButton(
                text = stringResource(Res.string.settings_playback_anime4k_external_shader_add),
                onClick = onAdd,
            )
            DialogButton(
                text = stringResource(Res.string.action_done),
                onClick = onDismiss,
            )
        }
    }
}
