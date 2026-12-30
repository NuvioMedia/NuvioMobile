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
    fun timingDirectory(target: LocalSubtitleTarget) = File(videoDirectory(target), "timing")

    // A document picker can outlive the profile that launched it, even if the id is reused.
    private val profileGenerations = mutableMapOf<Int, Long>()

    @Synchronized
    fun generation(profileId: Int): Long = profileGenerations[profileId] ?: 0L

    @Synchronized
    fun save(target: LocalSubtitleTarget, text: String, extension: String, generation: Long = generation(target.profileId), retainedUrl: String? = null, displayName: String? = null): String {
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
        val url = Uri.fromFile(file).toString()
        if (displayName != null) labelCopy(target, PickedLocalSubtitle(url, displayName), generation)
        return url
    }

    @Synchronized fun labelCopy(target: LocalSubtitleTarget, copy: PickedLocalSubtitle, epoch: Long) {
        if (generation(target.profileId) != epoch || !ownsUrl(target, copy.url) || copy.fileName.isBlank()) return
        val directory = videoDirectory(target)
        val file = File(URI(copy.url))
        if (!file.isFile || file.extension !in LocalSubtitleExtensions) return
        runCatching {
            val labels = readLabels(directory)
            if (labels.optString(file.name) != copy.fileName) {
                labels.keys().asSequence().toList().filterNot { File(directory, it).isFile }.forEach { labels.remove(it) }
                labels.put(file.name, copy.fileName.take(512))
                File(directory, "labels.json").writeText(labels.toString())
            }
        }
    }

    private fun catalog(profile: Int) = AtomicFile(File(profileDirectory(profile), "library.json"))

    @Synchronized fun recordedVideos(profile: Int): List<LibraryVideo> = runCatching {
        val entries = org.json.JSONArray(catalog(profile).readFully().decodeToString())
        List(entries.length()) { i ->
            val row = entries.getJSONObject(i)
            LibraryVideo(LocalSubtitleTarget(profile, row.getString("work"), row.getString("video")),
                row.getString("title"), row.optInt("season", -1).takeIf { it >= 0 },
                row.optInt("episode", -1).takeIf { it >= 0 })
        }
    }.getOrDefault(emptyList())

    @Synchronized fun recordVideo(video: LibraryVideo, epoch: Long) {
        val profile = video.target.profileId
        if (generation(profile) != epoch) return
        val entries = recordedVideos(profile)
        if (video in entries) return
        // Navigation hints only. Never store provider URLs, headers or the original document URI.
        runCatching {
            val rows = org.json.JSONArray()
            (listOf(video) + entries).distinctBy { it.target }.take(2000).forEach {
                rows.put(org.json.JSONObject().put("work", it.target.parentMetaId).put("video", it.target.videoId)
                    .put("title", it.name.take(256)).put("season", it.season).put("episode", it.episode))
            }
            val index = catalog(profile)
            val out = index.startWrite()
            try {
                out.write(rows.toString().encodeToByteArray())
                index.finishWrite(out)
            } catch (error: Exception) {
                index.failWrite(out)
                throw error
            }
        }
    }

    private fun readLabels(dir: File) = runCatching {
        org.json.JSONObject(File(dir, "labels.json").readText())
    }.getOrElse { org.json.JSONObject() }

    @Synchronized fun copies(target: LocalSubtitleTarget): List<PickedLocalSubtitle> {
        val dir = videoDirectory(target)
        val labels = readLabels(dir)
        return dir.listFiles().orEmpty().filter {
            it.isFile && it.extension in LocalSubtitleExtensions && it.nameWithoutExtension.matches(Regex("[0-9a-f]{64}"))
        }.sortedByDescending(File::lastModified).map {
            PickedLocalSubtitle(Uri.fromFile(it).toString(), labels.optString(it.name, "${it.name.take(8)}.${it.extension}"))
        }
    }

    @Synchronized fun deleteCopy(target: LocalSubtitleTarget, url: String, generation: Long) {
        check(generation == generation(target.profileId))
        val copy = copies(target).single { it.url == url }
        val file = File(URI(copy.url))
        check(file.canonicalFile.parentFile == videoDirectory(target).canonicalFile && file.delete())
        val dir = videoDirectory(target)
        val labels = readLabels(dir)
        labels.remove(file.name)
        if (labels.length() == 0) File(dir, "labels.json").delete()
        else File(dir, "labels.json").writeText(labels.toString())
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

    @Synchronized fun editorTerms(target: LocalSubtitleTarget): String {
        val file = File(workDirectory(target), "editor-terms.txt")
        return if (file.isFile) file.readText().take(1500) else ""
    }

    @Synchronized fun saveEditorTerms(target: LocalSubtitleTarget, epoch: Long, terms: String) {
        check(epoch == generation(target.profileId))
        val file = File(workDirectory(target), "editor-terms.txt")
        if (terms.isBlank()) file.delete() else {
            file.parentFile?.mkdirs()
            file.writeText(terms.take(1500))
        }
    }

    @Synchronized fun markEditor(target: LocalSubtitleTarget, epoch: Long, clock: String?) {
        check(epoch == generation(target.profileId))
        val file = File(videoDirectory(target), "editor.clock")
        if (clock == null) file.delete() else {
            file.parentFile?.mkdirs()
            file.writeText(clock)
        }
    }

    @Synchronized fun matchesEditor(target: LocalSubtitleTarget, clock: String): Boolean {
        val file = File(videoDirectory(target), "editor.clock")
        return file.isFile && System.currentTimeMillis() - file.lastModified() in 0L..604800000L &&
            file.readText() == clock
    }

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

    actual suspend fun resolvePreferredSubtitle(target: LocalSubtitleTarget): PickedLocalSubtitle? =
        withContext(Dispatchers.IO) {
            val current = store ?: return@withContext null
            val savedUrl = target.devicePreference()?.addonSubtitleUrl
            if (savedUrl != null && current.validate(target, savedUrl)) {
                return@withContext current.copies(target).firstOrNull { it.url == savedUrl }
                    ?: PickedLocalSubtitle(savedUrl, "Nuvio.ar.srt")
            }
            current.copies(target).firstOrNull()
        }

    actual fun removeProfile(profileId: Int) {
        store?.removeProfile(profileId)
        PersonalSubtitleStorage.removeProfile(profileId)
    }
}
