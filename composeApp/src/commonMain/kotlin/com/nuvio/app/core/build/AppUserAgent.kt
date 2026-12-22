package com.nuvio.app.core.build

internal val appUserAgent: String
    get() = "NuvioMobile/${AppVersionConfig.VERSION_NAME.ifBlank { "dev" }}"
