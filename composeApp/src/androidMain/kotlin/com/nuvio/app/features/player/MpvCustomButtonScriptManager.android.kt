/*
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

package com.nuvio.app.features.player

import android.content.Context
import java.io.File
import java.security.MessageDigest

internal class MpvCustomButtonScriptManager(context: Context) {
    private val scriptsDirectory = File(context.filesDir, "scripts/nuvio-custom-buttons")
    private val targets = listOf(
        ScriptTarget(MpvCustomButtonLanguage.Lua, "custombuttons.lua", "lua"),
        ScriptTarget(MpvCustomButtonLanguage.JavaScript, "custombuttons.js", "js"),
    )

    fun apply(
        serializedButtons: String,
        getProperty: (String) -> String?,
        setProperty: (String, String) -> Unit,
        loadScript: (String) -> Unit,
    ) {
        val buttons = MpvCustomButtonCodec.decode(serializedButtons)
            .take(MAX_BUTTONS)
            .filter { it.enabled && it.title.isNotBlank() }

        targets.forEach { target ->
            val languageButtons = buttons.filter { it.language == target.language }
            val loadedFlag = loadedFlag(target)
            val versionProperty = versionProperty(target)
            if (languageButtons.isEmpty()) {
                setProperty(loadedFlag, "0")
                setProperty(versionProperty, "")
                deleteStaleScripts(target, keep = null)
                return@forEach
            }

            val version = MpvCustomButtonCodec.encode(languageButtons).sha256()
            val content = buildScript(target, languageButtons, version)
            if (getProperty(loadedFlag) == "1" && getProperty(versionProperty) == version) {
                return@forEach
            }

            check(scriptsDirectory.isDirectory || scriptsDirectory.mkdirs()) {
                "Unable to create custom-button script directory: $scriptsDirectory"
            }
            val extension = target.fileName.substringAfterLast('.')
            val scriptFile = File(scriptsDirectory, "custombuttons_${version.take(16)}.$extension")
            if (!scriptFile.isFile || scriptFile.readText() != content) {
                val temporaryFile = File(scriptsDirectory, "${target.fileName}.tmp")
                temporaryFile.writeText(content)
                check(temporaryFile.renameTo(scriptFile)) {
                    "Unable to install custom-button script: ${target.fileName}"
                }
            }
            setProperty(loadedFlag, "0")
            loadScript(scriptFile.absolutePath)
            deleteStaleScripts(target, keep = scriptFile)
        }
    }

    private fun deleteStaleScripts(target: ScriptTarget, keep: File?) {
        if (!scriptsDirectory.exists()) return
        val extension = target.fileName.substringAfterLast('.')
        checkNotNull(scriptsDirectory.listFiles()) {
            "Unable to list custom-button scripts in $scriptsDirectory"
        }.filter { it.name.startsWith("custombuttons_") && it.name.endsWith(".$extension") && it != keep }
            .forEach { oldScript ->
                check(oldScript.delete()) { "Unable to remove stale custom-button script: ${oldScript.name}" }
            }
    }

    private fun buildScript(
        target: ScriptTarget,
        buttons: List<MpvCustomButton>,
        version: String,
    ): String =
        buildString {
            val loadedFlag = loadedFlag(target)
            val versionProperty = versionProperty(target)
            if (target.language == MpvCustomButtonLanguage.Lua) {
                appendLine("local loaded_flag = '${loadedFlag.toScriptLiteral()}'")
                appendLine("local version_property = '${versionProperty.toScriptLiteral()}'")
                appendLine("local instance_version = '$version'")
                appendLine("if mp.get_property_native(version_property) == instance_version then")
                appendLine("    mp.set_property_native(loaded_flag, '1')")
                appendLine("    return")
                appendLine("end")
                appendLine("mp.set_property_native(version_property, instance_version)")
                appendLine("mp.set_property_native(loaded_flag, '1')")
                appendLine("local function is_active_instance()")
                appendLine("    return mp.get_property_native(version_property) == instance_version")
                appendLine("end")
            } else {
                appendLine("var loadedFlag = '${loadedFlag.toScriptLiteral()}';")
                appendLine("var versionProperty = '${versionProperty.toScriptLiteral()}';")
                appendLine("var instanceVersion = '$version';")
                appendLine("var isNewInstance = mp.get_property_native(versionProperty) !== instanceVersion;")
                appendLine("if (isNewInstance) {")
                appendLine("    mp.set_property_native(versionProperty, instanceVersion);")
                appendLine("    mp.set_property_native(loadedFlag, '1');")
                appendLine("} else {")
                appendLine("    mp.set_property_native(loadedFlag, '1');")
                appendLine("}")
                appendLine("var isActiveInstance = function() {")
                appendLine("    return mp.get_property_native(versionProperty) === instanceVersion;")
                appendLine("};")
                appendLine("if (isNewInstance) {")
            }
            buttons.forEach { button ->
                val id = button.mpvIdentifier()
                button.startupScript.takeIf(String::isNotBlank)?.let { startupScript ->
                    if (target.language == MpvCustomButtonLanguage.Lua) {
                        appendLine("if is_active_instance() then")
                        startupScript.lineSequence().forEach { appendLine("    $it") }
                        appendLine("end")
                    } else {
                        startupScript.lineSequence().forEach { appendLine("    $it") }
                    }
                }
                appendHandler(target, id, button.script, longPress = false)
                appendHandler(target, id, button.longPressScript, longPress = true)
            }
            if (target.language == MpvCustomButtonLanguage.JavaScript) appendLine("}")
        }

    private fun StringBuilder.appendHandler(
        target: ScriptTarget,
        id: String,
        script: String,
        longPress: Boolean,
    ) {
        if (script.isBlank()) return
        val function = if (longPress) "long_$id" else id
        val message = if (longPress) "nuvio_custom_button_long_$id" else "nuvio_custom_button_$id"
        if (target.language == MpvCustomButtonLanguage.Lua) {
            appendLine("local function $function()")
            appendLine("    if not is_active_instance() then return end")
            script.lineSequence().forEach { appendLine("    $it") }
            appendLine("end")
            appendLine("mp.register_script_message('$message', $function)")
        } else {
            appendLine("var $function = function() {")
            appendLine("    if (!isActiveInstance()) return;")
            script.lineSequence().forEach { appendLine("    $it") }
            appendLine("};")
            appendLine("mp.register_script_message('$message', $function);")
        }
    }

    private fun loadedFlag(target: ScriptTarget): String = "user-data/nuvio/custom_buttons/${target.key}_loaded"

    private fun versionProperty(target: ScriptTarget): String = "user-data/nuvio/custom_buttons/${target.key}_version"

    private fun String.toScriptLiteral(): String = replace("\\", "\\\\").replace("'", "\\'")

    private fun String.sha256(): String =
        MessageDigest.getInstance("SHA-256")
            .digest(toByteArray())
            .joinToString("") { byte -> "%02x".format(byte) }

    private data class ScriptTarget(
        val language: MpvCustomButtonLanguage,
        val fileName: String,
        val key: String,
    )

    private companion object {
        const val MAX_BUTTONS = 8
    }
}
