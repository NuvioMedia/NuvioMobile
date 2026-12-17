package com.nuvio.app.features.player

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import java.io.File
import java.net.URI
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Persistent, content-addressed, private copies of explicitly imported subtitles. */
internal class DeviceSubtitleStore(filesDir: File, rootName: String = "local-subtitles") {
    private val root = File(filesDir, rootName)

    private fun profileDirectory(profileId: Int) = File(root, profileId.toString())
    private fun workDirectory(target: LocalSubtitleTarget) =
        File(profileDirectory(target.profileId), digest(target.parentMetaId.encodeToByteArray()))
    private fun videoDirectory(target: LocalSubtitleTarget) =
        File(workDirectory(target), digest(target.videoId.encodeToByteArray()))

    // A document picker can outlive the profile that launched it, even if the id is reused.
    private val profileGenerations = mutableMapOf<Int, Long>()

    @Synchronized
    fun generation(profileId: Int): Long = profileGenerations[profileId] ?: 0L

    @Synchronized
    fun save(target: LocalSubtitleTarget, text: String, extension: String, generation: Long = generation(target.profileId), retainedUrl: String? = null): String {
        check(generation == generation(target.profileId)) { "Subtitle import expired" }
        require(target.parentMetaId.isNotBlank() && target.videoId.isNotBlank())
        require(extension in LocalSubtitleExtensions)
        val bytes = text.encodeToByteArray()
        require(bytes.isNotEmpty() && bytes.size <= MaxLocalSubtitleBytes * 3)
        val directory = videoDirectory(target)
        check(directory.isDirectory || directory.mkdirs())
        val file = File(directory, "${digest(bytes)}.$extension")
        val atomic = AtomicFile(file)
        val output = atomic.startWrite()
        try {
            output.write(bytes)
            atomic.finishWrite(output)
        } catch (error: Throwable) {
            atomic.failWrite(output)
            throw error
        }
        // Restrict cleanup to this private video directory. Keep the previously selected copy
        // until the UI has committed its replacement. Other videos and SAF files are untouched.
        val previous = retainedUrl?.let { runCatching { File(URI(it)).canonicalFile }.getOrNull() }
        directory.listFiles().orEmpty().filter {
            it.isFile && it != file && it != previous && it.extension in LocalSubtitleExtensions &&
                it.nameWithoutExtension.matches(Regex("[0-9a-f]{64}"))
        }.sortedByDescending(File::lastModified).drop(6).forEach { it.delete() }
        return Uri.fromFile(file).toString()
    }

    // Compare only the recorded directory. A missing file can still belong to this video.
    fun ownsUrl(target: LocalSubtitleTarget, url: String): Boolean = runCatching {
        File(URI(url)).parentFile == videoDirectory(target)
    }.getOrDefault(false)

    @Synchronized
    fun validate(target: LocalSubtitleTarget, url: String): Boolean = runCatching {
        val uri = URI(url)
        if (uri.scheme != "file") return@runCatching false
        val file = File(uri).canonicalFile
        if (file.parentFile != videoDirectory(target).canonicalFile ||
            file.extension !in LocalSubtitleExtensions || !file.isFile ||
            file.length() !in 1L..(MaxLocalSubtitleBytes * 3L)
        ) return@runCatching false
        val expected = file.nameWithoutExtension
        expected == digest(file.readBytes())
    }.getOrDefault(false)

    /** Only called with a complete retained-work snapshot; all downloads and the current work are kept. */
    @Synchronized
    fun prune(profileId: Int, retainedWorks: Set<String>, generation: Long = generation(profileId)) {
        if (generation != generation(profileId)) return
        val keep = retainedWorks.mapTo(mutableSetOf()) { digest(it.encodeToByteArray()) }
        profileDirectory(profileId).listFiles().orEmpty().filter {
            it.isDirectory && it.name.matches(Regex("[0-9a-f]{64}")) && it.name !in keep
        }.forEach { it.deleteRecursively() }
    }

    @Synchronized
    fun removeProfile(profileId: Int) {
        profileGenerations[profileId] = generation(profileId) + 1
        profileDirectory(profileId).deleteRecursively()
    }

    /** Only removes a hashed, app-owned episode directory, never a user's original document. */
    @Synchronized
    fun removeTarget(target: LocalSubtitleTarget): Boolean =
        videoDirectory(target).deleteRecursively()

    private fun digest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

internal actual object DeviceSubtitleStorage {
    @Volatile private var store: DeviceSubtitleStore? = null

    @Synchronized
    fun initialize(context: Context) {
        if (store == null) store = DeviceSubtitleStore(context.filesDir)
        PersonalSubtitleStorage.initialize(context)
    }

    fun requireStore(): DeviceSubtitleStore = checkNotNull(store)

    actual fun ownsUrl(target: LocalSubtitleTarget, url: String): Boolean = store?.ownsUrl(target, url) == true

    actual suspend fun validate(target: LocalSubtitleTarget, url: String): Boolean =
        withContext(Dispatchers.IO) { store?.validate(target, url) == true }

    actual fun removeProfile(profileId: Int) {
        store?.removeProfile(profileId)
        PersonalSubtitleStorage.removeProfile(profileId)
    }
}
