package com.nuvio.app.features.settings

import platform.Foundation.NSUserDefaults

internal actual object DnsOverHttpsSettingsStorage {
    private const val enabledKey = "cloudflare_doh_enabled"

    actual fun loadEnabled(): Boolean? {
        val defaults = NSUserDefaults.standardUserDefaults
        return if (defaults.objectForKey(enabledKey) != null) defaults.boolForKey(enabledKey) else null
    }

    actual fun saveEnabled(enabled: Boolean) {
        NSUserDefaults.standardUserDefaults.setBool(enabled, forKey = enabledKey)
    }
}
