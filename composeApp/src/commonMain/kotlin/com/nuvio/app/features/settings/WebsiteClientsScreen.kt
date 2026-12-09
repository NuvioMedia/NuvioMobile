package com.nuvio.app.features.settings

import androidx.compose.runtime.Composable

/**
 * Full website clients are hosted by the native platform browser component so that
 * each platform can preserve its own secure cookie store and navigation behavior.
 */
@Composable
internal expect fun WebsiteClientsScreen(onBack: () -> Unit)
