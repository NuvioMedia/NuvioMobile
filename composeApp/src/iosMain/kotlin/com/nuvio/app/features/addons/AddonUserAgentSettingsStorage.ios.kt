package com.nuvio.app.features.addons

import platform.Foundation.NSUserDefaults

internal actual object AddonUserAgentSettingsStorage {
    private const val suffixKey = "addon_user_agent_suffix"

    actual fun loadSuffix(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(suffixKey)

    actual fun saveSuffix(suffix: String) {
        NSUserDefaults.standardUserDefaults.setObject(suffix, forKey = suffixKey)
    }
}
