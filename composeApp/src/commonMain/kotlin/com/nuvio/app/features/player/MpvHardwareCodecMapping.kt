/*
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

package com.nuvio.app.features.player

internal object MpvHardwareCodecMapping {
    private val codecIdsByMimeType = linkedMapOf(
        "video/avc" to "h264",
        "video/hevc" to "hevc",
        "video/av01" to "av1",
        "video/x-vnd.on2.vp9" to "vp9",
        "video/x-vnd.on2.vp8" to "vp8",
        "video/mpeg2" to "mpeg2video",
        "video/mp4v-es" to "mpeg4",
        "video/wvc1" to "vc1",
        "video/3gpp" to "h263",
    )

    fun codecIdsFor(hardwareMimeTypes: Set<String>): List<String> {
        val normalizedMimeTypes = hardwareMimeTypes.mapTo(mutableSetOf()) { it.lowercase() }
        return codecIdsByMimeType.mapNotNull { (mimeType, codecId) ->
            codecId.takeIf { mimeType in normalizedMimeTypes }
        }
    }
}
