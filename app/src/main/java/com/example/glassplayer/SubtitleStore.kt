package com.example.glassplayer

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A subtitle file the user loaded for a video. */
class SavedSub(val file: File, val name: String, val mime: String) {
    /** Also used as the track id, so a track can be traced back to its file. */
    val key: String get() = "ext_${file.name}"

    fun toConfig(selected: Boolean): MediaItem.SubtitleConfiguration =
        MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(file))
            .setId(key)
            .setMimeType(mime)
            .setLabel(name)
            .setSelectionFlags(if (selected) C.SELECTION_FLAG_DEFAULT else 0)
            .build()
}

/** Track id without the source number that ExoPlayer puts in front of it when subtitles are added. */
fun Format.trackKey(): String? = id?.replaceFirst(Regex("^\\d+:"), "")

/** Remembers the loaded subtitle files of every video, also after the app is closed. */
object SubtitleStore {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("subtitles", Context.MODE_PRIVATE)

    /** Permanent folder: the system may empty the cache folder at any time. */
    fun dir(ctx: Context): File = File(ctx.filesDir, "subtitles").apply { mkdirs() }

    fun list(ctx: Context, video: String): List<SavedSub> = runCatching {
        val arr = JSONArray(prefs(ctx).getString(video, "[]"))
        List(arr.length()) {
            val o = arr.getJSONObject(it)
            SavedSub(File(o.getString("path")), o.getString("name"), o.getString("mime"))
        }.filter { it.file.exists() }
    }.getOrDefault(emptyList())

    private fun save(ctx: Context, video: String, subs: List<SavedSub>) {
        val arr = JSONArray()
        subs.forEach { arr.put(JSONObject().put("path", it.file.absolutePath).put("name", it.name).put("mime", it.mime)) }
        prefs(ctx).edit().putString(video, arr.toString()).apply()
    }

    /** Adds [sub] as the newest one. Loading the same file again replaces the old copy. */
    fun add(ctx: Context, video: String, sub: SavedSub) {
        val (same, others) = list(ctx, video).partition {
            it.name == sub.name && it.file.readBytes().contentEquals(sub.file.readBytes())
        }
        same.forEach { it.file.delete() }
        save(ctx, video, others + sub)
    }

    fun remove(ctx: Context, video: String, key: String) {
        val (gone, kept) = list(ctx, video).partition { it.key == key }
        gone.forEach { it.file.delete() }
        save(ctx, video, kept)
    }

    /** [item] with all saved subtitles of its video; the newest one is selected. */
    fun attach(ctx: Context, item: MediaItem): MediaItem {
        val subs = list(ctx, item.mediaId)
        return item.buildUpon()
            .setSubtitleConfigurations(subs.mapIndexed { i, s -> s.toConfig(i == subs.lastIndex) })
            .build()
    }
}
