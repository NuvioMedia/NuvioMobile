package com.nuvio.app.features.plugins.runtime

import com.dokar.quickjs.QuickJs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.IO

@OptIn(ExperimentalCoroutinesApi::class)
internal val pluginDispatcher: CoroutineDispatcher =
    Dispatchers.IO.limitedParallelism(MAX_CONCURRENT_PLUGINS)

// quickjs-kt reports a 256 KB limit but only applies it when the property is set. Until then QuickJS
// uses its own 1 MB default, more than the 512 KB stack of an iOS worker thread, so deep recursion in
// a plugin overflowed the native stack instead of failing with a JavaScript error.
private const val PLUGIN_MAX_STACK_BYTES = 256L * 1024L

internal fun QuickJs.configurePluginRuntime() {
    maxStackSize = PLUGIN_MAX_STACK_BYTES
}
