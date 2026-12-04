package com.nuvio.app.features.autosync

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * Streams played as Blu-ray clips (BDAV), for AutoSync, which then skips waiting for embedded
 * lines: a clip has no subtitle index, so the lines playback reads ahead never make the
 * near-complete reference that wait is for, and the audio fallback starts at once.
 */
internal object BdavAutoSyncSources {
    private const val MAX_SOURCES = 8
    private val lock = SynchronizedObject()
    private val sources = LinkedHashSet<String>()

    fun add(url: String) = synchronized(lock) {
        sources.remove(url)
        sources.add(url)
        while (sources.size > MAX_SOURCES) sources.remove(sources.first())
    }

    fun contains(url: String): Boolean = synchronized(lock) { url in sources }
}
