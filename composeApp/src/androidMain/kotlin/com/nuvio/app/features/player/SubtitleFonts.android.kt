package com.nuvio.app.features.player

import android.graphics.Typeface
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap

internal actual object SubtitleFontStorage {
    private val ioLock = Any()
    private val fontCache = ConcurrentHashMap<String, FontFamily>()
    private val typefaceCache = ConcurrentHashMap<String, Typeface>()

    actual fun defaultFamily(): FontFamily = FontFamily.SansSerif

    private fun file(name: String): File {
        require(name == "fonts.json" || name.matches(Regex("custom-[a-f0-9-]{36}")))
        val context = requireNotNull(PlayerSettingsStorage.applicationContext())
        return File(context.filesDir, "subtitle-fonts").resolve(name)
    }

    actual fun read(name: String): ByteArray? = synchronized(ioLock) {
        file(name).takeIf {
            it.isFile && it.length() <= MaxSubtitleFontBytes
        }?.readBytes()
    }

    actual fun write(name: String, bytes: ByteArray) {
        synchronized(ioLock) {
            val target = file(name)
            target.parentFile?.mkdirs()
            val temporary = File(target.path + ".tmp")
            try {
                temporary.writeBytes(bytes)
                if (!temporary.renameTo(target)) {
                    target.delete()
                    check(temporary.renameTo(target))
                }
            } finally {
                if (temporary.exists()) temporary.delete()
            }
            fontCache.remove(name)
            typefaceCache.remove("$name|false")
            typefaceCache.remove("$name|true")
        }
    }

    actual fun remove(name: String) {
        synchronized(ioLock) {
            file(name).delete()
            fontCache.remove(name)
            typefaceCache.remove("$name|false")
            typefaceCache.remove("$name|true")
        }
    }

    actual fun fontFamily(id: String): FontFamily? {
        fontCache[id]?.let { return it }
        val loaded = when (id) {
            "noto_arabic" -> runCatching {
                val context = requireNotNull(PlayerSettingsStorage.applicationContext())
                FontFamily(Typeface.createFromAsset(context.assets, "fonts/NotoSansArabic.ttf"))
            }.getOrNull()
            "cairo" -> runCatching {
                val context = requireNotNull(PlayerSettingsStorage.applicationContext())
                FontFamily(Typeface.createFromAsset(context.assets, "fonts/Cairo.ttf"))
            }.getOrNull()
            "sans" -> FontFamily.SansSerif
            "serif" -> FontFamily.Serif
            "mono" -> FontFamily.Monospace
            "default", "" -> defaultFamily()
            else -> runCatching {
                file(id).takeIf { it.isFile }?.let {
                    FontFamily(Typeface.createFromFile(it))
                }
            }.getOrNull()
        }
        if (loaded != null) fontCache[id] = loaded
        return loaded
    }

    internal fun typeface(id: String, bold: Boolean): Typeface {
        val cacheKey = "$id|$bold"
        typefaceCache[cacheKey]?.let { return it }
        val base: Typeface? = when (id) {
            "noto_arabic" -> runCatching {
                val context = requireNotNull(PlayerSettingsStorage.applicationContext())
                Typeface.createFromAsset(context.assets, "fonts/NotoSansArabic.ttf")
            }.getOrNull()
            "cairo" -> runCatching {
                val context = requireNotNull(PlayerSettingsStorage.applicationContext())
                Typeface.createFromAsset(context.assets, "fonts/Cairo.ttf")
            }.getOrNull()
            "sans" -> Typeface.SANS_SERIF
            "serif" -> Typeface.SERIF
            "mono" -> Typeface.MONOSPACE
            "default", "" -> null
            else -> runCatching {
                file(id).takeIf { it.isFile }?.let { Typeface.createFromFile(it) }
            }.getOrNull()
        }
        val resolved = if (base == null) {
            if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        } else if (bold) {
            if (android.os.Build.VERSION.SDK_INT >= 28) Typeface.create(base, 700, false)
            else Typeface.create(base, Typeface.BOLD)
        } else {
            base
        }
        typefaceCache[cacheKey] = resolved
        return resolved
    }
}

@Composable
internal actual fun rememberSubtitleFontImporter(onResult: (Result<SubtitleFont>) -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latestResult = rememberUpdatedState(onResult)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val resolver = context.contentResolver
                    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                        if (it.moveToFirst()) it.getString(0) else null
                    } ?: error("Missing font name")
                    val bytes = requireNotNull(resolver.openInputStream(uri)).use { input ->
                        val output = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            require(output.size() + count <= MaxSubtitleFontBytes)
                            output.write(buffer, 0, count)
                        }
                        output.toByteArray()
                    }
                    SubtitleFonts.import(name, bytes)
                }
            }
            latestResult.value(result)
        }
    }
    return { launcher.launch(arrayOf("*/*")) }
}
