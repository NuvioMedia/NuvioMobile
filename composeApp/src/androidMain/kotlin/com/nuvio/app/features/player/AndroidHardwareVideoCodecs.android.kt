/*
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

package com.nuvio.app.features.player

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import android.util.Log

internal object AndroidHardwareVideoCodecs {
    private const val TAG = "AndroidHardwareCodecs"

    val codecIds: List<String> by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        try {
            val hardwareMimeTypes = MediaCodecList(MediaCodecList.ALL_CODECS)
                .codecInfos
                .asSequence()
                .filterNot { it.isEncoder }
                .filter(::isHardwareDecoder)
                .flatMap { it.supportedTypes.asSequence() }
                .map { it.lowercase() }
                .toSet()
            MpvHardwareCodecMapping.codecIdsFor(hardwareMimeTypes)
        } catch (error: Exception) {
            Log.w(TAG, "Unable to inspect Android hardware video decoders", error)
            emptyList()
        }
    }

    private fun isHardwareDecoder(info: MediaCodecInfo): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            info.isHardwareAccelerated
        } else {
            !isSoftwareDecoder(info.name)
        }

    private fun isSoftwareDecoder(name: String): Boolean {
        val normalized = name.lowercase()
        return normalized.startsWith("omx.google.") ||
            normalized.startsWith("c2.android.") ||
            normalized.startsWith("omx.ffmpeg.") ||
            normalized.contains(".sw.") ||
            normalized.contains("software")
    }
}
