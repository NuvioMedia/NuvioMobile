package com.nuvio.app.features.player

import android.content.Context
import android.content.SharedPreferences
import android.util.AtomicFile
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class PreparedPersonalSubtitle(
    val episode: Int,
    val name: String,
    val text: String,
    val extension: String,
    val language: String,
)

/** A single atomic season index points at verified, immutable, private subtitle copies.
 * The ordinary device-import retention policy never visits this directory.
 */
internal class PersonalSubtitleStore(filesDir: File) {
    private val files = DeviceSubtitleStore(filesDir, "personal-subtitles")
    private val indexes = File(filesDir, "personal-subtitle-index")
    private fun index(season: PersonalSubtitleSeason): AtomicFile {
        val work = MessageDigest.getInstance("SHA-256").digest(season.workId.encodeToByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return AtomicFile(File(File(File(indexes, season.profileId.toString()), work), season.season.toString() + ".json"))
    }

    @Synchronized fun generation(profileId: Int) = files.generation(profileId)

    /** Only check the small manifest's existence before deciding whether track restore must wait for disk I/O. */
    fun hasSeason(key: PersonalSubtitleKey): Boolean {
        val season = PersonalSubtitleSeason(key.profileId, key.workId, key.season, setOf(key.episode))
        val manifest = index(season).baseFile
        return manifest.isFile || File(manifest.path + ".bak").isFile
    }

    private fun readIndex(season: PersonalSubtitleSeason): JSONObject {
        val file = index(season)
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) return JSONObject()
        return file.openRead().use { input ->
            require(input.channel.size() <= 1024 * 1024) { "Season index too large" }
            JSONObject(input.readBytes().decodeToString())
        }
    }

    private fun record(json: JSONObject?, key: PersonalSubtitleKey): PersonalSubtitleRecord? {
        if (json == null) return null
        val url = json.optString("url")
        if (!files.validate(key.fileTarget, url)) return null
        return PersonalSubtitleRecord(url, json.optString("name"), json.optString("language"))
    }

    @Synchronized fun load(key: PersonalSubtitleKey): PersonalSubtitleRecord? = runCatching {
        val season = PersonalSubtitleSeason(key.profileId, key.workId, key.season, setOf(key.episode))
        record(readIndex(season).optJSONObject(key.episode.toString()), key)
    }.getOrNull()

    @Synchronized fun saveBatch(
        season: PersonalSubtitleSeason,
        entries: List<PreparedPersonalSubtitle>,
        generation: Long,
    ): Map<Int, PersonalSubtitleRecord> {
        require(season.workId.isNotBlank() && season.season >= 0)
        require(entries.isNotEmpty() && entries.size <= MaxSeasonSubtitleDocuments)
        require(entries.map { it.episode }.distinct().size == entries.size)
        require(entries.all { it.episode in season.episodes && it.episode >= 0 &&
            it.extension in LocalSubtitleExtensions && it.name.length in 1..512 })
        require(entries.sumOf { it.text.encodeToByteArray().size.toLong() } <= MaxSeasonSubtitleTotalBytes)
        check(generation == files.generation(season.profileId)) { "Subtitle import expired" }

        val existing = readIndex(season)
        val result = linkedMapOf<Int, PersonalSubtitleRecord>()
        for (entry in entries) {
            val key = season.key(entry.episode)
            val oldUrl = existing.optJSONObject(entry.episode.toString())?.optString("url")
            val url = files.save(key.fileTarget, entry.text, entry.extension, generation, oldUrl)
            check(files.validate(key.fileTarget, url))
            val record = PersonalSubtitleRecord(url, entry.name, entry.language)
            result[entry.episode] = record
            existing.put(entry.episode.toString(), JSONObject().put("url", url)
                .put("name", entry.name).put("language", entry.language))
        }
        writeIndex(season, existing)
        return result
    }

    private fun writeIndex(season: PersonalSubtitleSeason, existing: JSONObject) {
        val manifest = index(season)
        val bytes = existing.toString().encodeToByteArray()
        require(bytes.size <= 1024 * 1024) { "Season index too large" }
        val parent = requireNotNull(manifest.baseFile.parentFile)
        check(parent.isDirectory || parent.mkdirs())
        val out = manifest.startWrite()
        var committed = false
        try {
            out.write(bytes)
            manifest.finishWrite(out)
            committed = true
        } finally {
            if (!committed) manifest.failWrite(out)
        }
    }

    @Synchronized fun seasonRecords(season: PersonalSubtitleSeason): Map<Int, PersonalSubtitleRecord> {
        val index = readIndex(season)
        return index.keys().asSequence().mapNotNull { id ->
            val episode = id.toIntOrNull() ?: return@mapNotNull null
            val row = index.optJSONObject(id) ?: return@mapNotNull null
            val url = row.optString("url")
            if (url.startsWith("file:", ignoreCase = true)) {
                val path = runCatching { java.net.URI(url).path }.getOrNull()
                if (path.isNullOrBlank() || !File(path).isFile) return@mapNotNull null
            }
            episode to PersonalSubtitleRecord(url, row.optString("name"), row.optString("language"))
        }.toMap().toSortedMap()
    }

    @Synchronized fun deleteEpisode(season: PersonalSubtitleSeason, episode: Int, url: String, generation: Long) {
        check(generation == files.generation(season.profileId))
        val existing = readIndex(season)
        check(existing.getJSONObject(episode.toString()).getString("url") == url)
        existing.remove(episode.toString())
        if (existing.length() == 0) index(season).delete() else writeIndex(season, existing)
        files.removeTarget(season.key(episode).fileTarget)
    }

    @Synchronized fun deleteSeason(season: PersonalSubtitleSeason, generation: Long): Int {
        check(generation == files.generation(season.profileId)) { "Subtitle import expired" }
        val existing = readIndex(season)
        val episodes = existing.keys().asSequence().mapNotNull { it.toIntOrNull() }.toSet()
        val manifest = index(season)
        manifest.delete()
        check(!manifest.baseFile.exists() && !File(manifest.baseFile.path + ".bak").exists())
        for (episode in episodes + season.episodes) files.removeTarget(season.key(episode).fileTarget)
        return episodes.size
    }

    @Synchronized fun removeProfile(profileId: Int) {
        files.removeProfile(profileId)
        File(indexes, profileId.toString()).deleteRecursively()
    }
}

internal actual object PersonalSubtitleStorage {
    @Volatile private var store: PersonalSubtitleStore? = null
    private var preferences: SharedPreferences? = null

    @Synchronized fun initialize(context: Context) {
        if (store == null) store = PersonalSubtitleStore(context.filesDir)
        // Bind to the active application context on initialization, as track preferences do.
        preferences = context.getSharedPreferences("nuvio_personal_subtitle_choices", Context.MODE_PRIVATE)
    }

    actual val supported: Boolean get() = true
    actual fun hasSeason(key: PersonalSubtitleKey): Boolean = store?.hasSeason(key) == true
    fun requireStore(): PersonalSubtitleStore = checkNotNull(store)

    actual suspend fun load(key: PersonalSubtitleKey): PersonalSubtitleRecord? =
        withContext(Dispatchers.IO) { store?.load(key) }

    actual fun isSuppressed(key: PersonalSubtitleKey): Boolean =
        preferences?.getBoolean(key.storageKey, false) ?: false

    actual fun setSuppressed(key: PersonalSubtitleKey, value: Boolean) {
        preferences?.edit()?.apply {
            if (value) putBoolean(key.storageKey, true) else remove(key.storageKey)
        }?.apply()
    }

    @Synchronized fun removeProfile(profileId: Int) {
        preferences?.let { prefs ->
            prefs.edit().apply {
                prefs.all.keys.filter { it.startsWith("$profileId|") }.forEach { remove(it) }
            }.apply()
        }
        store?.removeProfile(profileId)
    }
}
