package com.nuvio.app.features.tracking

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.features.simkl.SimklRewatchConsentRepository
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.rewatch_prompt_confirm
import nuvio.composeapp.generated.resources.rewatch_prompt_dismiss
import nuvio.composeapp.generated.resources.rewatch_prompt_subtitle
import nuvio.composeapp.generated.resources.rewatch_prompt_title
import org.jetbrains.compose.resources.stringResource

@Composable
fun RewatchPromptHost() {
    val question by SimklRewatchConsentRepository.question.collectAsStateWithLifecycle()
    val active = question ?: return

    LaunchedEffect(active) {
        SimklRewatchConsentRepository.markQuestionShown()
    }

    DialogSurface(
        onDismissRequest = SimklRewatchConsentRepository::dismiss,
        title = stringResource(Res.string.rewatch_prompt_title),
        message = stringResource(Res.string.rewatch_prompt_subtitle),
    ) {
        DialogButtons {
            DialogButton(
                text = stringResource(Res.string.rewatch_prompt_dismiss),
                onClick = SimklRewatchConsentRepository::decline,
            )
            DialogButton(
                text = stringResource(Res.string.rewatch_prompt_confirm),
                onClick = SimklRewatchConsentRepository::grant,
                style = DialogButtonStyle.Primary,
            )
        }
    }
}
