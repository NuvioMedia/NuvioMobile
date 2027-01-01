package com.nuvio.app.features.player

import android.content.Context
import android.util.AtomicFile
import androidx.work.*
import com.nuvio.app.features.downloads.DownloadsCodec
import com.nuvio.app.features.downloads.DownloadsStorage
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadsPlatformDownloader
import com.nuvio.app.features.profiles.ProfileRepository
import java.io.File
import java.net.URI
import java.security.MessageDigest
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal fun mediaKey(value: String): String = if (value.startsWith("file:")) runCatching {
    val f = File(URI(value))
    "${f.absolutePath}:${f.length()}:${f.lastModified()}"
}.getOrDefault(value) else value

private fun syncHash(value: String) = MessageDigest.getInstance("SHA-256")
    .digest(value.encodeToByteArray()).joinToString("") { "%02x".format(it) }

internal fun File.savedSmartDelay() = nameWithoutExtension.substringAfterLast("_").toIntOrNull()

internal class SmartFiles(val dir: File, video: String, track: String) {
    private val prefix = syncHash(mediaKey(video) + "\u0000" + mediaKey(track)) + "-"
    private val key = dir.absolutePath + "/" + prefix
    private val revision = synchronized(guard) { guard[key] ?: 0L }
    private fun entries() = dir.listFiles().orEmpty().filter {
        it.name.startsWith(prefix) && it.extension in setOf("srt", "vtt", "ass") && it.isFile
    }
    fun hasCopy() = entries().isNotEmpty()
    fun find(raw: String): File? {
        val name = prefix + syncHash(raw)
        return entries()
            .filter { it.nameWithoutExtension.substringBefore("_") == name && it.length() in 1..MaxLocalSubtitleBytes.toLong() }
            .maxWithOrNull(compareBy<File> { it.lastModified() }.thenBy { it.name })
    }
    private fun prior(files: List<File>) = files.firstOrNull()?.savedSmartDelay()
    fun undo(): Int? = synchronized(guard) {
        guard[key] = (guard[key] ?: 0L) + 1
        val files = entries()
        files.forEach { check(it.delete()) }
        prior(files)
    }
    fun save(raw: String, result: SyncOutput, previousDelay: Int = 0): File = synchronized(guard) {
        check((guard[key] ?: 0L) == revision)
        require(result.changed && result.extension in setOf("srt", "vtt", "ass"))
        val bytes = result.body.encodeToByteArray()
        require(bytes.size in 1..MaxLocalSubtitleBytes)
        check(dir.isDirectory || dir.mkdirs())
        val backup = prior(entries()) ?: previousDelay
        // MPV and subtitle caches use the file path as the attachment identity.
        val contentId = syncHash(result.body).take(24)
        val file = File(dir, prefix + syncHash(raw) + "_" + contentId + "_" + backup + "." + result.extension)
        val atomic = AtomicFile(file)
        val stream = atomic.startWrite()
        try { stream.write(bytes); atomic.finishWrite(stream) }
        catch (e: Throwable) { atomic.failWrite(stream); throw e }
        entries().filter { it != file }.forEach { it.delete() }
        dir.listFiles().orEmpty().filter { it != file && it.isFile && it.extension in setOf("srt","vtt","ass") }
            .sortedByDescending { it.lastModified() }.drop(11).forEach { it.delete() }
        file
    }
    private companion object { val guard = mutableMapOf<String, Long>() }
}

internal fun timingFiles(target: LocalSubtitleTarget, video: String, url: String) =
    SmartFiles(DeviceSubtitleStorage.requireStore().timingDirectory(target), video, url)

internal fun autoSmart(context: Context, profile: Int) =
    context.getSharedPreferences("smart-subtitles", Context.MODE_PRIVATE).getBoolean("auto-$profile", false)

internal fun scheduleSmart(context: Context, item: DownloadItem, automatic: Boolean, profile: Int = ProfileRepository.activeProfileId) {
    if (!item.isPlayable || (automatic && !autoSmart(context, profile))) return
    val manager = WorkManager.getInstance(context)
    val request = OneTimeWorkRequestBuilder<SmartSubtitleWorker>().setInputData(workDataOf(
        "profile" to profile, "file" to item.fileName, "item" to item.id, "automatic" to automatic
    )).setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build()).build()
    manager.enqueueUniqueWork("sync-$profile-" + syncHash(item.id), ExistingWorkPolicy.KEEP, request)
}

class SmartSubtitleWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        line.withLock {
            try {
                val app = applicationContext
                val profile = inputData.getInt("profile", -1)
                val file = inputData.getString("file") ?: return@withLock Result.failure()
                val store = DownloadsPlatformDownloader.scheduler(app).store
                val item = store.get(file)?.item ?: return@withLock Result.success()
                fun current() = ProfileRepository.activeProfileId == profile && item.isPlayable &&
                    item.id == inputData.getString("item") && store.get(file)?.item == item &&
                    (!inputData.getBoolean("automatic", false) || autoSmart(app, profile))
                if (!current()) return@withLock Result.success()
                DownloadsStorage.initialize(app)
                val owned = DownloadsCodec.decodeItems(DownloadsStorage.loadPayload(profile).orEmpty())
                    .any { it.id == item.id && it.fileName == item.fileName && it.videoId == item.videoId }
                if (!owned) return@withLock Result.success()
                DeviceSubtitleStorage.initialize(app)
                PlayerTrackPreferenceStorage.initialize(app)
                val device = DeviceSubtitleStorage.requireStore()
                val epoch = device.generation(profile)
                val target = LocalSubtitleTarget(profile, item.parentMetaId, item.videoId)
                val entry = prepareTvServedEntries(app, listOf(item)).single()
                val source = entry.sources.getOrNull(entry.tracks.selected) ?: return@withLock Result.success()
                val raw = readLocalSubtitleText(source.url, app, source.language) ?: return@withLock Result.success()
                val cache = timingFiles(target, entry.videoUri, source.url)
                if (cache.find(raw) != null || entry.tracks.delayMs != 0) return@withLock Result.success()
                val language = com.nuvio.app.features.details.MetaDetailsRepository.peek(item.parentMetaType, item.parentMetaId)?.language
                val output = SmartSync.run(app, SmartSource(entry.videoUri, original = language), SmartText(source.url), raw,
                    entry.sources.map { SmartText(it.url, language = it.language) }, SmartMode.AUTO)
                currentCoroutineContext().ensureActive()
                if (output?.changed == true) synchronized(device) {
                    if (current() && device.generation(profile) == epoch) cache.save(raw, output)
                }
                Result.success(workDataOf("verified" to (output != null)))
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { Result.failure() }
        }
    }
    private companion object { val line = Mutex() }
}
