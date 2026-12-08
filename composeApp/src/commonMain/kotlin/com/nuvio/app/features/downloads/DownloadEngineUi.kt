package com.nuvio.app.features.downloads

import androidx.compose.runtime.Composable
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.downloads_engine_1dm
import nuvio.composeapp.generated.resources.downloads_engine_abdm
import nuvio.composeapp.generated.resources.downloads_engine_adm
import nuvio.composeapp.generated.resources.downloads_engine_builtin
import nuvio.composeapp.generated.resources.downloads_engine_system
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun DownloadEngine.displayName(): String = stringResource(
    when (this) {
        DownloadEngine.BuiltIn -> Res.string.downloads_engine_builtin
        DownloadEngine.AbDownloadManager -> Res.string.downloads_engine_abdm
        DownloadEngine.OneDm -> Res.string.downloads_engine_1dm
        DownloadEngine.Adm -> Res.string.downloads_engine_adm
        DownloadEngine.SystemChooser -> Res.string.downloads_engine_system
    },
)
