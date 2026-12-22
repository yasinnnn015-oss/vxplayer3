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

private fun fmtTime(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%02d:%02d".format(m, sec)
}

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

fun cancelLastVideoNotification(context: Context) {
    (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIFICATION_ID)
}

/**
 * Media-style "last video" notification: thumbnail, title, watched time with a progress bar,
 * and previous / play / next buttons. The buttons open the app and play, because the app
 * does not play in the background.
 */
fun showLastVideoNotification(context: Context, items: List<PlayItem>, index: Int, positionMs: Long, durationMs: Long) {
    val ctx = context.applicationContext
    val item = items.getOrNull(index) ?: return
    if (Build.VERSION.SDK_INT >= 33 &&
        ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) return
    saveQueue(ctx, items)

    thread {
        val manager = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Last video", NotificationManager.IMPORTANCE_LOW)
        )

        fun open(code: Int, target: Int) = PendingIntent.getActivity(
            ctx, code,
            Intent(ctx, MainActivity::class.java)
                .setAction(ACTION_PLAY_QUEUE)
                .putExtra(EXTRA_INDEX, target)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        fun action(icon: Int, label: String, pi: PendingIntent) =
            Notification.Action.Builder(Icon.createWithResource(ctx, icon), label, pi).build()

        val builder = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(cleanTitle(item.name))
            .setContentIntent(open(0, index))
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)

        val known = durationMs > 0
        builder.setContentText(if (known) "${fmtTime(positionMs)} / ${fmtTime(durationMs)}" else fmtTime(positionMs))
        if (known) builder.setProgress(1000, (positionMs * 1000 / durationMs).toInt().coerceIn(0, 1000), false)

        val compact = mutableListOf<Int>()
        var n = 0
        if (index > 0) {
            builder.addAction(action(android.R.drawable.ic_media_previous, "Previous", open(1, index - 1))); compact += n++
        }
        builder.addAction(action(android.R.drawable.ic_media_play, "Play", open(2, index))); compact += n++
        if (index < items.size - 1) {
            builder.addAction(action(android.R.drawable.ic_media_next, "Next", open(3, index + 1))); compact += n++
        }
        builder.setStyle(Notification.MediaStyle().setShowActionsInCompactView(*compact.toIntArray()))

        thumbnail(ctx, item.uri)?.let { builder.setLargeIcon(it) }
        manager.notify(NOTIFICATION_ID, builder.build())
    }
}
