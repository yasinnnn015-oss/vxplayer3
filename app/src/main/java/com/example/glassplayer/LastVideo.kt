package com.example.glassplayer

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Size
import org.json.JSONArray
import org.json.JSONObject
import kotlin.concurrent.thread

const val ACTION_PLAY_QUEUE = "com.example.glassplayer.PLAY_QUEUE"
const val EXTRA_INDEX = "index"

private const val CHANNEL = "last_video"
private const val NOTIFICATION_ID = 1

private fun thumbnail(ctx: Context, uri: Uri): Bitmap? {
    if (uri.scheme != "content" && uri.scheme != "file") return null
    if (Build.VERSION.SDK_INT >= 29 && uri.scheme == "content") {
        runCatching { ctx.contentResolver.loadThumbnail(uri, Size(640, 360), null) }.getOrNull()?.let { return it }
    }
    val r = MediaMetadataRetriever()
    return try {
        r.setDataSource(ctx, uri)
        r.frameAtTime?.let { Bitmap.createScaledBitmap(it, 640, (640f * it.height / it.width).toInt(), true) }
    } catch (e: Exception) {
        null
    } finally {
        r.release()
    }
}

/** The playlist is kept so the notification buttons can start any item of it later. */
private fun saveQueue(ctx: Context, items: List<PlayItem>) {
    val arr = JSONArray()
    items.forEach { arr.put(JSONObject().put("u", it.uri.toString()).put("n", it.name)) }
    ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putString("last_queue", arr.toString()).apply()
}

fun loadSavedQueue(ctx: Context): List<PlayItem>? = runCatching {
    val raw = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("last_queue", null) ?: return null
    val arr = JSONArray(raw)
    List(arr.length()) { PlayItem(Uri.parse(arr.getJSONObject(it).getString("u")), arr.getJSONObject(it).getString("n")) }
}.getOrNull()?.takeIf { it.isNotEmpty() }

/** Kept while the notification is shown: the system draws the player card from this session. */
private var session: MediaSession? = null
private var generation = 0
private val lock = Any()

fun cancelLastVideoNotification(context: Context) {
    synchronized(lock) {
        generation++
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIFICATION_ID)
        session?.release()
        session = null
    }
}

private fun playIntent(ctx: Context, target: Int) = Intent(ctx, MainActivity::class.java)
    .setAction(ACTION_PLAY_QUEUE)
    .putExtra(EXTRA_INDEX, target)
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)

private fun playbackState(positionMs: Long, index: Int, count: Int): PlaybackState {
    var actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
        PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SEEK_TO
    if (index > 0) actions = actions or PlaybackState.ACTION_SKIP_TO_PREVIOUS
    if (index < count - 1) actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT
    return PlaybackState.Builder()
        .setActions(actions)
        .setState(PlaybackState.STATE_PAUSED, positionMs, 0f)
        .build()
}

/**
 * The system's media player card for the last video: artwork, title, seek bar and
 * previous / play / next. The buttons open the app and play, because the app does not
 * play in the background.
 */
fun showLastVideoNotification(context: Context, items: List<PlayItem>, index: Int, positionMs: Long, durationMs: Long) {
    val ctx = context.applicationContext
    val item = items.getOrNull(index) ?: return
    if (Build.VERSION.SDK_INT >= 33 &&
        ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) return
    saveQueue(ctx, items)
    val wanted = synchronized(lock) { ++generation }

    thread {
        val manager = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Last video", NotificationManager.IMPORTANCE_LOW)
        )
        val title = cleanTitle(item.name)
        val art = thumbnail(ctx, item.uri)

        fun open(code: Int, target: Int) = PendingIntent.getActivity(
            ctx, code, playIntent(ctx, target),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        fun action(icon: Int, label: String, pi: PendingIntent) =
            Notification.Action.Builder(Icon.createWithResource(ctx, icon), label, pi).build()

        synchronized(lock) {
            // the app was opened again while the picture was loading
            if (wanted != generation) return@thread

            val media = session ?: MediaSession(ctx, CHANNEL).also { session = it }
            val metadata = MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "VX Player")
            if (durationMs > 0) metadata.putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs)
            art?.let { metadata.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) }
            media.setMetadata(metadata.build())
            media.setPlaybackState(playbackState(positionMs, index, items.size))
            media.setSessionActivity(open(0, index))
            // Android 13+ sends the card's buttons here instead of using the notification actions
            media.setCallback(object : MediaSession.Callback() {
                private fun play(target: Int) {
                    runCatching { ctx.startActivity(playIntent(ctx, target)) }
                }
                override fun onPlay() = play(index)
                override fun onSkipToPrevious() = play(index - 1)
                override fun onSkipToNext() = play(index + 1)
                override fun onSeekTo(pos: Long) {
                    ctx.getSharedPreferences("resume", Context.MODE_PRIVATE)
                        .edit().putLong(item.uri.toString(), pos).apply()
                    media.setPlaybackState(playbackState(pos, index, items.size))
                }
            }, Handler(Looper.getMainLooper()))
            media.isActive = true

            val builder = Notification.Builder(ctx, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(title)
                .setContentText("VX Player")
                .setContentIntent(open(0, index))
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(true)

            val compact = mutableListOf<Int>()
            var n = 0
            if (index > 0) {
                builder.addAction(action(android.R.drawable.ic_media_previous, "Previous", open(1, index - 1))); compact += n++
            }
            builder.addAction(action(android.R.drawable.ic_media_play, "Play", open(2, index))); compact += n++
            if (index < items.size - 1) {
                builder.addAction(action(android.R.drawable.ic_media_next, "Next", open(3, index + 1))); compact += n++
            }
            builder.setStyle(
                Notification.MediaStyle()
                    .setMediaSession(media.sessionToken)
                    .setShowActionsInCompactView(*compact.toIntArray())
            )

            art?.let { builder.setLargeIcon(it) }
            manager.notify(NOTIFICATION_ID, builder.build())
        }
    }
}
