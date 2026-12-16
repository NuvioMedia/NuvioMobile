package com.nuvio.app.features.plugins

internal const val DEV_SIDELOAD_ID_PREFIX = "dev:"
internal const val DEV_SIDELOAD_REPOSITORY_URL = "dev://local"

internal fun PluginScraper.isDevSideload(): Boolean =
    id.startsWith(DEV_SIDELOAD_ID_PREFIX) && repositoryUrl == DEV_SIDELOAD_REPOSITORY_URL
