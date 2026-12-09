package com.nuvio.app.features.player

import android.view.Display

internal fun Display?.highestSupportedMode(): Display.Mode? =
    this?.supportedModes?.maxByOrNull { it.refreshRate }
