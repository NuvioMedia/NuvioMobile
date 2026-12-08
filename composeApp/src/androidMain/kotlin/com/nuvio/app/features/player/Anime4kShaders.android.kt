/*
 * SPDX-License-Identifier: AGPL-3.0-or-later
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published
 * by the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package com.nuvio.app.features.player

import android.content.Context
import java.io.File

/**
 * Installs and resolves the mpvRx Anime4K shader chains for libmpv.
 * The GLSL shader files retain their upstream Anime4K copyright and MIT headers.
 */
internal class Anime4kShaderManager(context: Context) {
    private val assets = context.assets
    private val shaderDirectory = File(context.filesDir, ASSET_DIRECTORY)
    private val versionFile = File(shaderDirectory, ".nuvio-shader-version")

    fun shaderPaths(
        mode: AndroidAnime4kMode,
        quality: AndroidAnime4kQuality,
        darken: Boolean,
        thin: Boolean,
        deblur: Boolean,
    ): List<String> {
        if (mode == AndroidAnime4kMode.Off) return emptyList()
        installShaders()

        val suffix = when (quality) {
            AndroidAnime4kQuality.Fast -> "S"
            AndroidAnime4kQuality.Balanced -> "M"
            AndroidAnime4kQuality.High -> "L"
        }
        val restore = "Anime4K_Restore_CNN_$suffix.glsl"
        val softRestore = "Anime4K_Restore_CNN_Soft_$suffix.glsl"
        val upscale = "Anime4K_Upscale_CNN_x2_$suffix.glsl"
        val denoise = "Anime4K_Upscale_Denoise_CNN_x2_$suffix.glsl"
        val autoDownscale = "Anime4K_AutoDownscalePre_x2.glsl"
        val chain = mutableListOf("Anime4K_Clamp_Highlights.glsl")
        when (mode) {
            AndroidAnime4kMode.Off -> Unit
            AndroidAnime4kMode.A -> chain.addAll(listOf(restore, upscale, autoDownscale, upscale))
            AndroidAnime4kMode.B -> chain.addAll(listOf(softRestore, upscale, autoDownscale, upscale))
            AndroidAnime4kMode.C -> chain.addAll(listOf(denoise, autoDownscale, upscale))
            AndroidAnime4kMode.APlus -> chain.addAll(listOf(restore, upscale, autoDownscale, restore, upscale))
            AndroidAnime4kMode.BPlus -> chain.addAll(listOf(softRestore, upscale, autoDownscale, softRestore, upscale))
            AndroidAnime4kMode.CPlus -> chain.addAll(listOf(denoise, autoDownscale, restore, upscale))
            AndroidAnime4kMode.ArtCNN -> chain.add("Ani4Kv2_ArtCNN_C4F32_i2_CMP.glsl")
        }
        if (deblur) chain.add("Anime4K_Deblur_DoG.glsl")
        if (darken) {
            chain.add(
                if (quality == AndroidAnime4kQuality.Fast) {
                    "Anime4K_Darken_Fast.glsl"
                } else {
                    "Anime4K_Darken_HQ.glsl"
                },
            )
        }
        if (thin) {
            chain.add(
                if (quality == AndroidAnime4kQuality.Fast) {
                    "Anime4K_Thin_Fast.glsl"
                } else {
                    "Anime4K_Thin_HQ.glsl"
                },
            )
        }
        return chain.map { name ->
            File(shaderDirectory, name).takeIf { it.isFile }?.absolutePath
                ?: error("Anime4K shader is missing: $name")
        }
    }

    fun isBuiltInShader(path: String): Boolean {
        val fileName = path.replace('\\', '/').substringAfterLast('/')
        return fileName in REQUIRED_FILES
    }

    private fun installShaders() {
        check(shaderDirectory.isDirectory || shaderDirectory.mkdirs()) {
            "Unable to create Anime4K shader directory: $shaderDirectory"
        }
        val installed = versionFile.takeIf { it.isFile }?.readText() == SHADER_VERSION &&
            REQUIRED_FILES.all { File(shaderDirectory, it).let { file -> file.isFile && file.length() > 0L } }
        if (installed) return

        REQUIRED_FILES.forEach { name ->
            val source = assets.open("$ASSET_DIRECTORY/$name").bufferedReader().use { it.readText() }
            val optimized = optimizeShaderContent(name, source)
            val destination = File(shaderDirectory, name)
            val temporary = File(shaderDirectory, "$name.tmp")
            temporary.writeText(optimized)
            check(!destination.exists() || destination.delete()) { "Unable to replace Anime4K shader: $name" }
            check(temporary.renameTo(destination)) { "Unable to install Anime4K shader: $name" }
        }
        versionFile.writeText(SHADER_VERSION)
    }

    private fun optimizeShaderContent(fileName: String, content: String): String {
        if (!fileName.endsWith(".glsl")) return content
        val lines = content.lines()
        val optimized = mutableListOf<String>()
        var inHeader = false
        var precisionInjected = false
        var currentPassNeedsHighp = false
        for (index in lines.indices) {
            val line = lines[index]
            val trimmed = line.trim()
            if (trimmed.startsWith("//!")) {
                if (!inHeader) {
                    inHeader = true
                    precisionInjected = false
                }
                optimized.add(line)
            } else {
                if (inHeader) {
                    inHeader = false
                    if (!precisionInjected && trimmed.isNotEmpty() && !trimmed.startsWith("//")) {
                        currentPassNeedsHighp = passNeedsHighpFloat(lines, index)
                        val precision = if (currentPassNeedsHighp) "highp" else "mediump"
                        optimized.add("precision $precision float;")
                        optimized.add("precision highp int;")
                        precisionInjected = true
                    }
                }
                optimized.add(
                    if (precisionInjected && !trimmed.startsWith("//!")) {
                        rewriteLineWithExplicitPrecision(line, if (currentPassNeedsHighp) "highp" else "mediump")
                    } else {
                        line
                    },
                )
            }
        }
        return optimizeCreluPasses(optimized.joinToString("\n"))
    }

    private fun rewriteLineWithExplicitPrecision(line: String, precision: String): String {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("//") || trimmed.startsWith("#")) return line
        if (trimmed.startsWith("mediump ") || trimmed.startsWith("highp ") || trimmed.startsWith("lowp ")) return line
        val leading = line.length - line.trimStart().length
        val indent = line.take(leading)
        val floatTypes = listOf("mat4", "mat3", "mat2", "vec4", "vec3", "vec2", "float")
        for (type in floatTypes) {
            if (trimmed.startsWith("$type ") || trimmed.startsWith("$type(")) {
                val afterType = trimmed.removePrefix(type).trimStart()
                val isFunctionDefinition =
                    afterType.contains("(") &&
                        !afterType.substringBefore("(").contains("=") &&
                        afterType.first() != '('
                if (isFunctionDefinition) return line
                return "$indent$precision $trimmed"
            }
        }
        return line
    }

    private fun optimizeCreluPasses(content: String): String =
        content.split("(?=//!DESC|//!HOOK)".toRegex()).joinToString("") { pass ->
            optimizeSingleCreluPass(pass)
        }

    private fun optimizeSingleCreluPass(pass: String): String {
        val go0Regex =
            """#define\s+go_0\([^\)]+\)\s+\(max\(\(?\s*([A-Za-z0-9_]+)_texOff\(vec2\([^\)]+\)\)\)?\s*,\s*0\.0\)\)""".toRegex()
        val go1Regex =
            """#define\s+go_1\([^\)]+\)\s+\(max\(\-\(?\s*([A-Za-z0-9_]+)_texOff\(vec2\([^\)]+\)\)\)?\s*,\s*0\.0\)\)""".toRegex()
        val match0 = go0Regex.find(pass) ?: return pass
        val match1 = go1Regex.find(pass) ?: return pass
        val texName = match0.groupValues[1]
        if (texName != match1.groupValues[1]) return pass

        var optimized = pass
            .replace(match0.value, "// optimized go_0 macro")
            .replace(match1.value, "// optimized go_1 macro")
        val hookStart = """vec4\s+hook\(\s*\)\s*\{""".toRegex()
        val hook = """
            vec4 hook() {
                vec4 t_m1_m1 = ${texName}_texOff(vec2(-1.0, -1.0));
                vec4 t_m1_0  = ${texName}_texOff(vec2(-1.0, 0.0));
                vec4 t_m1_1  = ${texName}_texOff(vec2(-1.0, 1.0));
                vec4 t_0_m1  = ${texName}_texOff(vec2(0.0, -1.0));
                vec4 t_0_0   = ${texName}_texOff(vec2(0.0, 0.0));
                vec4 t_0_1   = ${texName}_texOff(vec2(0.0, 1.0));
                vec4 t_1_m1  = ${texName}_texOff(vec2(1.0, -1.0));
                vec4 t_1_0  = ${texName}_texOff(vec2(1.0, 0.0));
                vec4 t_1_1  = ${texName}_texOff(vec2(1.0, 1.0));
        """.trimIndent()
        optimized = optimized.replaceFirst(hookStart, hook)
        val go0Call = """go_0\(\s*(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)\s*\)""".toRegex()
        val go1Call = """go_1\(\s*(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)\s*\)""".toRegex()
        optimized = go0Call.replace(optimized) { result ->
            "max(t_${mapCoord(result.groupValues[1])}_${mapCoord(result.groupValues[2])}, 0.0)"
        }
        optimized = go1Call.replace(optimized) { result ->
            "max(-t_${mapCoord(result.groupValues[1])}_${mapCoord(result.groupValues[2])}, 0.0)"
        }
        return if (optimized.contains("_unknown")) pass else optimized
    }

    private fun passNeedsHighpFloat(lines: List<String>, bodyStart: Int): Boolean {
        var index = bodyStart
        while (index < lines.size && !lines[index].trim().startsWith("//!")) {
            if (FP32_MARKERS.any { marker -> lines[index].contains(marker) }) return true
            index++
        }
        return false
    }

    private fun mapCoord(value: String): String = when (value.trim()) {
        "-1.0", "-1" -> "m1"
        "0.0", "0" -> "0"
        "1.0", "1" -> "1"
        else -> "unknown"
    }

    private companion object {
        const val ASSET_DIRECTORY = "shaders/anime4k"
        const val SHADER_VERSION = "mpvrx-51faa1a-anime4k-v1"
        val FP32_MARKERS = listOf(
            "floatBitsToUint",
            "uintBitsToFloat",
            "floatBitsToInt",
            "intBitsToFloat",
            "bitfieldExtract",
            "bitfieldInsert",
            "FsrEasu",
            "FsrRcas",
            "APrxLoRcpF1",
            "APrxLoRsqF1",
            "APrxMedRcpF1",
        )
        val REQUIRED_FILES = listOf(
            "Anime4K_Clamp_Highlights.glsl",
            "Anime4K_AutoDownscalePre_x2.glsl",
            "Anime4K_Restore_CNN_S.glsl",
            "Anime4K_Restore_CNN_M.glsl",
            "Anime4K_Restore_CNN_L.glsl",
            "Anime4K_Restore_CNN_Soft_S.glsl",
            "Anime4K_Restore_CNN_Soft_M.glsl",
            "Anime4K_Restore_CNN_Soft_L.glsl",
            "Anime4K_Upscale_CNN_x2_S.glsl",
            "Anime4K_Upscale_CNN_x2_M.glsl",
            "Anime4K_Upscale_CNN_x2_L.glsl",
            "Anime4K_Upscale_Denoise_CNN_x2_S.glsl",
            "Anime4K_Upscale_Denoise_CNN_x2_M.glsl",
            "Anime4K_Upscale_Denoise_CNN_x2_L.glsl",
            "Anime4K_Darken_Fast.glsl",
            "Anime4K_Darken_HQ.glsl",
            "Anime4K_Darken_VeryFast.glsl",
            "Anime4K_Thin_Fast.glsl",
            "Anime4K_Thin_HQ.glsl",
            "Anime4K_Thin_VeryFast.glsl",
            "Anime4K_Deblur_DoG.glsl",
            "Anime4K_Deblur_Original.glsl",
            "Ani4Kv2_ArtCNN_C4F32_i2_CMP.glsl",
        )
    }
}
