package com.example.glassplayer

import androidx.compose.ui.graphics.StrokeJoin
import android.view.View
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.text.TextRenderer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.media3.common.text.CueGroup
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.cos
import kotlin.math.sin
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Typeface
import android.media.AudioManager
import android.net.Uri
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import android.view.HapticFeedbackConstants
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale
import kotlin.math.roundToInt

private data class Hud(
    val icon: ImageVector,
    val text: String,
    val align: Alignment,
    val id: Long = System.nanoTime(),
    val ms: Long = 700
)

private data class Opt(val label: String, val selected: Boolean, val onClick: () -> Unit)

private enum class MenuType(val title: String) {
    Speed("Playback speed"),
    Audio("Audio"),
    SubStyle("Subtitle style"),
    Queue("Playlist")
}

private fun fmt(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%02d:%02d".format(m, sec)
}

private fun Format.nice(i: Int): String {
    label?.let { return it }
    val l = language
    return if (l != null && l != "und")
        Locale.forLanguageTag(l).getDisplayLanguage(Locale.ENGLISH).replaceFirstChar { it.uppercase() }
    else "Track ${i + 1}"
}

private fun ExoPlayer.pick(type: Int, group: Tracks.Group, i: Int) {
    trackSelectionParameters = trackSelectionParameters.buildUpon()
        .setTrackTypeDisabled(type, false)
        .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i))
        .build()
}

// ---------------------------------------------------------------- subtitle file helpers

/** File picker that does not count as "leaving the app", so the player does not jump into PiP. */
private class OpenSubtitle : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>) =
        super.createIntent(context, input).addFlags(android.content.Intent.FLAG_ACTIVITY_NO_USER_ACTION)
}

/** Reads the chosen subtitle, fixes its encoding (Farsi files are often Windows-1256) and
 *  stores a UTF-8 copy in the app files so it is still there next time. */
private fun prepareSubtitle(ctx: Context, src: Uri): SavedSub? {
    var name = "subtitle.srt"
    runCatching {
        ctx.contentResolver.query(src, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.let { name = it }
        }
    }
    val bytes = ctx.contentResolver.openInputStream(src)?.use { it.readBytes() } ?: return null
    val text = decodeSmart(bytes)
    val ext = name.substringAfterLast('.', "srt").lowercase()
    val mime = when (ext) {
        "vtt" -> MimeTypes.TEXT_VTT
        "ass", "ssa" -> MimeTypes.TEXT_SSA
        "ttml", "dfxp", "xml" -> MimeTypes.APPLICATION_TTML
        else -> MimeTypes.APPLICATION_SUBRIP
    }
    val safeExt = if (ext in setOf("srt", "vtt", "ass", "ssa", "ttml", "dfxp", "xml")) ext else "srt"
    val f = File(SubtitleStore.dir(ctx), "sub_${System.currentTimeMillis()}.$safeExt")
    f.writeText(text, Charsets.UTF_8)
    return SavedSub(f, name, mime)
}

private fun decodeSmart(b: ByteArray): String {
    if (b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte())
        return String(b, 3, b.size - 3, Charsets.UTF_8)
    if (b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte())
        return String(b, 2, b.size - 2, Charsets.UTF_16LE)
    if (b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte())
        return String(b, 2, b.size - 2, Charsets.UTF_16BE)
    return try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(b)).toString()
    } catch (e: Exception) {
        String(b, Charset.forName("windows-1256"))
    }
}

/** After a double-tap seek, a single tap seeks again if it comes within this many ms of the last seek. */
private const val SEEK_CHAIN_MS = 900L

// ---------------------------------------------------------------- big play button

@Composable
private fun PlayButton(icon: ImageVector, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val src = remember { MutableInteractionSource() }
    Glass(
        modifier.size(72.dp)
            .pressScale(src, 0.88f)
            .clickable(interactionSource = src, indication = null, onClick = onClick),
        CircleShape
    ) {
        AnimatedContent(
            targetState = icon,
            transitionSpec = {
                (fadeIn(enterSpec(220, 40)) + scaleIn(enterSpec(320), initialScale = 0.55f)) togetherWith
                    (fadeOut(exitSpec(110)) + scaleOut(exitSpec(140), targetScale = 0.55f))
            },
            contentAlignment = Alignment.Center,
            modifier = Modifier.align(Alignment.Center),
            label = "playIcon"
        ) { ic -> Icon(ic, null, tint = Color.White, modifier = Modifier.size(40.dp)) }
    }
}

// ---------------------------------------------------------------- extra subtitle

/** Reads text track number [track] of the playlist item [item] and reports its current line. */
@OptIn(UnstableApi::class)
@Composable
private fun ExtraSubtitle(player: ExoPlayer, item: Int, track: Int, onCue: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    DisposableEffect(player, item, track) {
        val textOnly = RenderersFactory { handler, _, _, textOutput, _ ->
            arrayOf(TextRenderer(textOutput, handler.looper))
        }
        val source = DefaultMediaSourceFactory(context).setDataSourceFactory(
            androidx.media3.datasource.DefaultDataSource.Factory(
                context, DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true)
            )
        )
        val p = ExoPlayer.Builder(context, textOnly).setMediaSourceFactory(source).build()
        p.addListener(object : Player.Listener {
            var chosen = false
            override fun onCues(cueGroup: CueGroup) {
                onCue(cueGroup.cues.mapNotNull { it.text?.toString() }.joinToString("\n"))
            }
            override fun onTracksChanged(tracks: Tracks) {
                if (chosen) return
                val (g, i) = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT && it.isSupported }
                    .flatMap { g -> (0 until g.length).map { g to it } }
                    .getOrNull(track) ?: return
                chosen = true
                p.pick(C.TRACK_TYPE_TEXT, g, i)
            }
        })
        p.setMediaItem(player.getMediaItemAt(item), player.currentPosition)
        p.prepare()
        val follow = scope.launch {
            while (true) {
                if (p.playbackParameters.speed != player.playbackParameters.speed)
                    p.setPlaybackSpeed(player.playbackParameters.speed)
                p.playWhenReady = player.isPlaying
                if (p.playbackState == Player.STATE_READY &&
                    kotlin.math.abs(p.currentPosition - player.currentPosition) > 300
                ) p.seekTo(player.currentPosition)
                delay(200)
            }
        }
        onDispose {
            follow.cancel()
            p.release()
            onCue("")
        }
    }
}

/** Subtitle track button: solid accent colour when it is on. Holding it deletes a loaded file. */
@kotlin.OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TrackChip(label: String, selected: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val bg by animateColorAsState(if (selected) Purple else Color.White.copy(0.10f), glideSpec(240), label = "trackBg")
    val src = remember { MutableInteractionSource() }
    val haptic = LocalHapticFeedback.current
    Box(
        Modifier.height(40.dp)
            .pressScale(src, 0.92f)
            .clip(RoundedCornerShape(50))
            .background(bg)
            .border(1.dp, Color.White.copy(0.18f), RoundedCornerShape(50))
            .combinedClickable(
                interactionSource = src, indication = null, onClick = onClick,
                onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); onLongClick() }
            )
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

// ---------------------------------------------------------------- screen

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
    items: List<PlayItem>,
    startIndex: Int,
    inPip: Boolean,
    onBack: () -> Unit,
    onEnterPip: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as ComponentActivity
    val window = activity.window
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("resume", Context.MODE_PRIVATE) }
    val settings = remember { context.getSharedPreferences("settings", Context.MODE_PRIVATE) }
    val am = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val firstIndex = remember { startIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0)) }

    val player = remember {
        // Smaller start-up buffers (playback begins after 0.5 s of data instead of 2.5 s),
        // hardware-decoder fallback, and keyframe seeking so the +/-10 s buttons react at once.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, 50_000, 250, 1_500)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(8_000)
            .setReadTimeoutMs(8_000)
        ExoPlayer.Builder(
            context,
            DefaultRenderersFactory(context)
                .setEnableDecoderFallback(true)
                // codec work runs on its own threads, so the first frame shows sooner
                .forceEnableMediaCodecAsynchronousQueueing()
        )
            .setMediaSourceFactory(DefaultMediaSourceFactory(context).setDataSourceFactory(
                androidx.media3.datasource.DefaultDataSource.Factory(context, http)
            ))
            .setLoadControl(loadControl)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
            .also { p ->
                p.setSeekParameters(SeekParameters.CLOSEST_SYNC)
                val first = startIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0))
                val saved = context.getSharedPreferences("resume", Context.MODE_PRIVATE)
                    .getLong(items[first].uri.toString(), 0L)
                p.setMediaItems(
                    items.map {
                        SubtitleStore.attach(context, MediaItem.Builder().setUri(it.uri).setMediaId(it.uri.toString()).build())
                    },
                    first, if (saved > 0) saved else C.TIME_UNSET
                )
                p.playWhenReady = true
                p.prepare()
            }
    }

    // ---- state ----
    var isPlaying by remember { mutableStateOf(false) }
    var ended by remember { mutableStateOf(false) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var bufferedPos by remember { mutableLongStateOf(0L) }
    var speed by remember { mutableFloatStateOf(1f) }
    var tracks by remember { mutableStateOf(player.currentTracks) }
    var currentIndex by remember { mutableIntStateOf(firstIndex) }
    var hasNext by remember { mutableStateOf(items.size > 1) }
    var hasPrev by remember { mutableStateOf(firstIndex > 0) }
    var controlsVisible by remember { mutableStateOf(true) }
    var locked by remember { mutableStateOf(false) }
    var scrub by remember { mutableStateOf<Float?>(null) }
    var hud by remember { mutableStateOf<Hud?>(null) }
    var lastHud by remember { mutableStateOf<Hud?>(null) }
    var menu by remember { mutableStateOf<MenuType?>(null) }
    var lastMenu by remember { mutableStateOf<MenuType?>(null) }
    var resizeIndex by remember { mutableIntStateOf(0) }
    var pendingSub by remember { mutableStateOf<String?>(null) }
    var subsEnabled by remember { mutableStateOf(true) }
    var lastSub by remember { mutableStateOf<Pair<Tracks.Group, Int>?>(null) }
    val resizeModes = listOf(
        AspectRatioFrameLayout.RESIZE_MODE_FIT,
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
        AspectRatioFrameLayout.RESIZE_MODE_FILL
    )
    var dragMode by remember { mutableIntStateOf(0) }
    var brightness by remember {
        mutableFloatStateOf(window.attributes.screenBrightness.let { if (it < 0f) 0.5f else it })
    }
    var volume by remember {
        mutableFloatStateOf(
            am.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        )
    }
    val title = items.getOrNull(currentIndex)?.name?.let { cleanTitle(it) } ?: "Video"
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    // subtitle look (saved between sessions)
    val subFonts = remember {
        listOf("Thin", "ExtraLight", "Light", "Regular", "Medium", "SemiBold", "Bold", "ExtraBold", "Black")
    }
    var subFontName by remember { mutableStateOf(settings.getString("sub_font", "Medium") ?: "Medium") }
    val subFont = remember(subFontName) {
        runCatching { Typeface.createFromAsset(context.assets, "fonts/Vazirmatn-$subFontName.ttf") }
            .getOrDefault(Typeface.DEFAULT)
    }
    var subSize by remember { mutableFloatStateOf(settings.getFloat("sub_size", 0.0533f)) }
    var subBorder by remember { mutableFloatStateOf(settings.getFloat("sub_border", 3f)) }
    var subBottom by remember { mutableFloatStateOf(settings.getFloat("sub_bottom", 0.08f)) }
    var subCx by remember { mutableFloatStateOf(settings.getFloat("sub_cx", 0.5f)) }
    var editingSub by remember { mutableStateOf(false) }
    var lastCue by remember { mutableStateOf("") }
    var subColor by remember { mutableIntStateOf(settings.getInt("sub_rgb", Color.White.toArgb())) }
    var cueText by remember { mutableStateOf("") }
    // saved a moment after the last change, so dragging / pinching does not write on every frame
    LaunchedEffect(subSize, subBottom, subCx, subColor, subFontName, subBorder) {
        delay(300)
        settings.edit().putFloat("sub_border", subBorder).putFloat("sub_size", subSize).putFloat("sub_bottom", subBottom)
            .putFloat("sub_cx", subCx).putInt("sub_rgb", subColor).putString("sub_font", subFontName).apply()
    }

    if (hud != null) lastHud = hud
    if (menu != null) lastMenu = menu

    // ---- helpers ----
    fun togglePlay() {
        when {
            player.playbackState == Player.STATE_ENDED -> { player.seekTo(0); player.play() }
            player.isPlaying -> player.pause()
            else -> player.play()
        }
    }

    /** Tap on the subtitle button: subtitles on / off (the track that was on is restored). */
    fun toggleSubs() {
        val groups = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT && it.isSupported }
        if (groups.isEmpty()) {
            hud = Hud(Icons.Rounded.ClosedCaptionOff, "No subtitles · hold to load a file", Alignment.TopCenter, ms = 1800)
            return
        }
        if (subsEnabled) {
            lastSub = groups.firstNotNullOfOrNull { g ->
                (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g to it }
            } ?: lastSub
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
            hud = Hud(Icons.Rounded.ClosedCaptionOff, "Subtitles off", Alignment.TopCenter)
        } else {
            val (g, i) = lastSub?.takeIf { (old, _) -> groups.any { it.mediaTrackGroup == old.mediaTrackGroup } }
                ?.let { (old, idx) -> groups.first { it.mediaTrackGroup == old.mediaTrackGroup } to idx }
                ?: (groups.first() to 0)
            player.pick(C.TRACK_TYPE_TEXT, g, i)
            hud = Hud(Icons.Rounded.ClosedCaption, "Subtitles on", Alignment.TopCenter)
        }
    }

    fun seekBy(ms: Long) {
        val max = if (player.duration > 0) player.duration else Long.MAX_VALUE
        player.seekTo((player.currentPosition + ms).coerceIn(0L, max))
    }

    fun saveProgress() {
        val item = player.currentMediaItem ?: return
        if (player.playbackState == Player.STATE_ENDED) return
        val pos = player.currentPosition
        val e = prefs.edit().putLong(item.mediaId, pos)
        if (pos > 5000) e.putBoolean("done_${item.mediaId}", false)
        e.apply()
    }

    val goBack = {
        saveProgress()
        player.pause()
        // rotate to portrait right away, so the library never shows up sideways for a moment
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        onBack()
    }

    fun notifyLast() {
        val dur = player.duration.takeIf { it > 0 } ?: 0L
        showLastVideoNotification(context, items, player.currentMediaItemIndex, player.currentPosition, dur)
    }

    // remembered so the home list can mark it
    LaunchedEffect(currentIndex) {
        items.getOrNull(currentIndex)?.let { settings.edit().putString("last_video", it.uri.toString()).apply() }
    }

    // ---- extra subtitles ----
    // ExoPlayer shows only one text track at a time, so every extra one gets a small text-only
    // player that follows the main one. Values are the tracks' places in the Track list.
    var extraSubs by remember { mutableStateOf(emptySet<Int>()) }
    val extraCues = remember { mutableStateMapOf<Int, String>() }
    // raised after a delete, so the extra subtitle players are rebuilt with the new track list
    var subsVersion by remember { mutableIntStateOf(0) }
    LaunchedEffect(currentIndex) {
        extraSubs = emptySet()
        // show the subtitle that was loaded for this video earlier
        pendingSub = if (!subsEnabled) null
            else items.getOrNull(currentIndex)?.let { SubtitleStore.list(context, it.uri.toString()).lastOrNull()?.key }
    }
    extraSubs.forEach { n ->
        key(currentIndex, n, subsVersion) { ExtraSubtitle(player, currentIndex, n) { extraCues[n] = it } }
    }

    // ---- subtitle from file ----
    var resumeAfterPick by remember { mutableStateOf(false) }
    val subPicker = rememberLauncherForActivityResult(OpenSubtitle()) { u ->
        if (u == null) player.playWhenReady = resumeAfterPick
        if (u != null) {
            scope.launch {
                val sub = withContext(Dispatchers.IO) { runCatching { prepareSubtitle(context, u) }.getOrNull() }
                val item = player.currentMediaItem
                if (sub == null || item == null) {
                    player.playWhenReady = resumeAfterPick
                    hud = Hud(Icons.Rounded.ClosedCaption, "Couldn't read subtitle", Alignment.TopCenter)
                } else {
                    val pos = player.currentPosition
                    val idx = player.currentMediaItemIndex
                    SubtitleStore.add(context, item.mediaId, sub)
                    val newItem = SubtitleStore.attach(context, item)
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
                    // only the new file is shown; earlier ones stay in the list, unselected
                    extraSubs = emptySet()
                    extraCues.clear()
                    cueText = ""
                    pendingSub = sub.key
                    // replaceMediaItem() keeps the old source when the video uri is unchanged, so the
                    // new subtitle never appeared. Setting the playlist again rebuilds the source.
                    val playlist = List(player.mediaItemCount) { if (it == idx) newItem else player.getMediaItemAt(it) }
                    player.setMediaItems(playlist, idx, pos)
                    player.prepare()
                    player.playWhenReady = resumeAfterPick
                    hud = Hud(Icons.Rounded.ClosedCaption, "Subtitle loaded", Alignment.TopCenter)
                }
            }
        }
    }
    // once the new text track appears, select it explicitly
    LaunchedEffect(tracks) {
        val wanted = pendingSub ?: return@LaunchedEffect
        val g = tracks.groups.lastOrNull { grp ->
            grp.type == C.TRACK_TYPE_TEXT && (0 until grp.length).any { grp.getTrackFormat(it).trackKey() == wanted }
        } ?: return@LaunchedEffect
        val i = (0 until g.length).first { g.getTrackFormat(it).trackKey() == wanted }
        player.pick(C.TRACK_TYPE_TEXT, g, i)
        pendingSub = null
    }

    /** Deletes the loaded subtitle at place [n] of the track list; [main] is the track the player shows. */
    fun deleteSub(n: Int, main: Int) {
        val item = player.currentMediaItem ?: return
        val all = tracks.groups
            .filter { it.type == C.TRACK_TYPE_TEXT && it.isSupported }
            .flatMap { g -> (0 until g.length).map { g.getTrackFormat(it).trackKey() } }
        val key = all.getOrNull(n)
        if (key == null || SubtitleStore.list(context, item.mediaId).none { it.key == key }) {
            Toast.makeText(context, "Built-in subtitles can't be deleted", Toast.LENGTH_SHORT).show()
            return
        }
        // keep showing what was on: if the deleted one was the main track, an extra one takes its place
        val newMain = if (n == main) extraSubs.filter { it != n }.minOrNull() ?: -1 else main
        SubtitleStore.remove(context, item.mediaId, key)
        extraSubs = extraSubs.filter { it != n && it != newMain }.map { if (it > n) it - 1 else it }.toSet()
        extraCues.clear()
        cueText = ""
        lastCue = ""
        subsVersion++
        pendingSub = all.getOrNull(newMain)
        val idx = player.currentMediaItemIndex
        val pos = player.currentPosition
        val playlist = List(player.mediaItemCount) {
            if (it == idx) SubtitleStore.attach(context, item) else player.getMediaItemAt(it)
        }
        player.setMediaItems(playlist, idx, pos)
        player.prepare()
        Toast.makeText(context, "Subtitle deleted", Toast.LENGTH_SHORT).show()
    }

    // ---- player lifecycle ----
    DisposableEffect(player) {
        val l = object : Player.Listener {
            override fun onIsPlayingChanged(p: Boolean) { isPlaying = p }

            override fun onCues(cueGroup: CueGroup) {
                cueText = cueGroup.cues.mapNotNull { it.text?.toString() }.joinToString("\n")
                if (cueText.isNotEmpty()) lastCue = cueText
            }
            override fun onPlaybackStateChanged(state: Int) {
                ended = state == Player.STATE_ENDED
                if (ended) {
                    controlsVisible = true
                    player.currentMediaItem?.let {
                        prefs.edit().putLong(it.mediaId, 0L).putBoolean("done_${it.mediaId}", true).apply()
                    }
                }
            }

            override fun onPlaybackParametersChanged(p: PlaybackParameters) { speed = p.speed }
            override fun onTracksChanged(t: Tracks) { tracks = t }
            override fun onTrackSelectionParametersChanged(p: TrackSelectionParameters) {
                subsEnabled = !p.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
            }

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                hasNext = player.hasNextMediaItem()
                hasPrev = player.hasPreviousMediaItem()
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int
            ) {
                val old = oldPosition.mediaItem ?: return
                if (oldPosition.mediaItemIndex == newPosition.mediaItemIndex) return
                if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
                    prefs.edit().putLong(old.mediaId, 0L).putBoolean("done_${old.mediaId}", true).apply()
                } else {
                    val e = prefs.edit().putLong(old.mediaId, oldPosition.positionMs)
                    if (oldPosition.positionMs > 5000) e.putBoolean("done_${old.mediaId}", false)
                    e.apply()
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                currentIndex = player.currentMediaItemIndex
                hasNext = player.hasNextMediaItem()
                hasPrev = player.hasPreviousMediaItem()
                if (mediaItem != null &&
                    (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                        reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
                ) {
                    val saved = prefs.getLong(mediaItem.mediaId, 0L)
                    if (saved > 0) player.seekTo(saved)
                }
            }
        }
        player.addListener(l)
        onDispose {
            saveProgress()
            notifyLast()
            player.removeListener(l)
            player.release()
        }
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val o = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_START) cancelLastVideoNotification(context)
            if (e == Lifecycle.Event.ON_STOP) { player.pause(); notifyLast() }
        }
        lifecycle.addObserver(o)
        onDispose { lifecycle.removeObserver(o) }
    }

    // immersive mode + restore on exit
    DisposableEffect(Unit) {
        val c = WindowCompat.getInsetsController(window, window.decorView)
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        c.hide(WindowInsetsCompat.Type.systemBars())
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        onDispose {
            c.show(WindowInsetsCompat.Type.systemBars())
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            window.attributes = window.attributes.apply {
                screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            }
        }
    }

    BackHandler { if (editingSub) editingSub = false else if (menu != null) menu = null else goBack() }

    // position ticker
    LaunchedEffect(player) {
        var n = 0
        while (true) {
            // the seek bar is only on screen while the controls are shown; no need to wake the UI otherwise
            if (controlsVisible) {
                position = player.currentPosition
                duration = player.duration.coerceAtLeast(0L)
                bufferedPos = player.bufferedPosition
            }
            if (++n % 25 == 0 && player.isPlaying) saveProgress()
            delay(if (controlsVisible) 200 else 500)
        }
    }

    // refresh the seek bar the moment the controls appear, without waiting for the ticker's next tick
    LaunchedEffect(player, controlsVisible) {
        if (controlsVisible) {
            position = player.currentPosition
            duration = player.duration.coerceAtLeast(0L)
            bufferedPos = player.bufferedPosition
        }
    }

    // auto-hide controls
    LaunchedEffect(controlsVisible, isPlaying, menu, scrub, hud, editingSub) {
        if (controlsVisible && isPlaying && menu == null && scrub == null && !editingSub) {
            delay(3500)
            controlsVisible = false
        }
    }
    LaunchedEffect(hud) { hud?.let { delay(it.ms); hud = null } }

    // ================= UI =================
    Box(Modifier.fillMaxSize().background(Color.Black)) {

            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).also { v ->
                        v.useController = false
                        v.player = player
                        v.setShutterBackgroundColor(Color.Black.toArgb())
                    }
                },
                update = {
                    it.resizeMode = resizeModes[resizeIndex]
                    it.keepScreenOn = isPlaying
                    // text subtitles are drawn below; image subtitles (PGS etc.) stay with the player view
                    it.subtitleView?.apply {
                        // the player's own text is fully transparent (no text, no background, no edge)
                        // so it can never flash before ours appears; image subtitles are still drawn
                        visibility = View.VISIBLE
                        setApplyEmbeddedStyles(false)
                        setStyle(
                            CaptionStyleCompat(
                                android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT,
                                android.graphics.Color.TRANSPARENT, CaptionStyleCompat.EDGE_TYPE_NONE,
                                android.graphics.Color.TRANSPARENT, null
                            )
                        )
                        setBottomPaddingFraction(subBottom.coerceIn(0f, 0.5f))
                    }
                },
                modifier = Modifier.fillMaxSize()
            )

            // ---- gesture layer ----
            if (!inPip) {
                val baseVc = LocalViewConfiguration.current
                val quickTapVc = remember(baseVc) {
                    object : ViewConfiguration by baseVc {
                        override val doubleTapTimeoutMillis: Long get() = 200L
                    }
                }
                // after a double-tap seek, single taps keep seeking for a very short time (SEEK_CHAIN_MS)
                val chain = remember { longArrayOf(0L) }
                val seekSum = remember { longArrayOf(0L) }
                CompositionLocalProvider(LocalViewConfiguration provides quickTapVc) {
                Box(
                    Modifier.fillMaxSize()
                        .pointerInput(locked) {
                            // adds up repeated taps on the same side while the bubble is still on screen: 10, 20, 30 …
                            fun skip(forward: Boolean) {
                                val icon = if (forward) Icons.Rounded.Forward10 else Icons.Rounded.Replay10
                                seekSum[0] = if (hud?.icon == icon) seekSum[0] + 10 else 10L
                                seekBy(if (forward) 10_000 else -10_000)
                                hud = Hud(
                                    icon, "${if (forward) "+" else "-"}${seekSum[0]}s",
                                    if (forward) Alignment.CenterEnd else Alignment.CenterStart
                                )
                            }
                            fun sideSeek(x: Float): Boolean = when {
                                x < size.width * 0.35f -> { skip(false); true }
                                x > size.width * 0.65f -> { skip(true); true }
                                else -> false
                            }
                            // While a seek chain is running, the seek fires the instant the finger touches down.
                            // (onTap alone has to wait for the double-tap timeout, which made fast tapping laggy.)
                            var handledOnPress = false
                            detectTapGestures(
                                onPress = { o ->
                                    handledOnPress = false
                                    val chained = !locked && android.os.SystemClock.uptimeMillis() - chain[0] < SEEK_CHAIN_MS
                                    if (chained && sideSeek(o.x)) {
                                        handledOnPress = true
                                        chain[0] = android.os.SystemClock.uptimeMillis() // keep the chain alive
                                    }
                                },
                                onTap = { o ->
                                    if (handledOnPress) return@detectTapGestures
                                    val chained = !locked && android.os.SystemClock.uptimeMillis() - chain[0] < SEEK_CHAIN_MS
                                    if (chained && sideSeek(o.x)) {
                                        chain[0] = android.os.SystemClock.uptimeMillis() // keep the chain alive
                                    } else if (editingSub) editingSub = false else controlsVisible = !controlsVisible
                                },
                                onDoubleTap = { o ->
                                    if (locked || handledOnPress) return@detectTapGestures
                                    if (sideSeek(o.x)) chain[0] = android.os.SystemClock.uptimeMillis()
                                    else togglePlay()
                                }
                            )
                        }
                        .pointerInput(locked) {
                            if (!locked) detectVerticalDragGestures(
                                onDragStart = { o ->
                                    // Keep the central 30% free only from brightness/volume gestures.
                                    // Normal taps and the playback controls remain fully interactive.
                                    dragMode = when {
                                        o.x in (size.width * 0.35f)..(size.width * 0.65f) -> 0
                                        o.x < size.width * 0.5f -> 1
                                        else -> 2
                                    }
                                },
                                onVerticalDrag = { _, dy ->
                                    if (dragMode == 0) return@detectVerticalDragGestures
                                    val d = -dy / size.height * 1.3f
                                    if (dragMode == 1) {
                                        brightness = (brightness + d).coerceIn(0.02f, 1f)
                                        window.attributes = window.attributes.apply { screenBrightness = brightness }
                                        hud = Hud(Icons.Rounded.BrightnessMedium, "${(brightness * 100).roundToInt()}%", Alignment.TopCenter)
                                    } else {
                                        volume = (volume + d).coerceIn(0f, 1f)
                                        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                                        am.setStreamVolume(AudioManager.STREAM_MUSIC, (volume * max).roundToInt(), 0)
                                        hud = Hud(
                                            if (volume == 0f) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,
                                            "${(volume * 100).roundToInt()}%", Alignment.TopCenter
                                        )
                                    }
                                }
                            )
                        }
                )
                }
            }

            // ---- subtitles: coloured text with a black border, no background ----
            // Tap the subtitle once to edit it: drag with one finger to move it anywhere on the
            // screen, pinch with two fingers to resize it. Tap it again (or tap elsewhere) to finish.
            val bothCues = (listOf(cueText) + if (subsEnabled) extraSubs.sorted().map { extraCues[it].orEmpty() } else emptyList())
                .filter { it.isNotEmpty() }.joinToString("\n")
            val subShown = if (bothCues.isNotEmpty()) bothCues
                else if (editingSub) lastCue.ifEmpty { "نمونه زیرنویس" } else ""
            val frameA by animateFloatAsState(if (editingSub) 1f else 0f, glideSpec(260), label = "subFrame")
            // appears and disappears at once, without any fade
            if (subShown.isNotEmpty() && !inPip) { BoxWithConstraints(Modifier.fillMaxSize()) {
                val wPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
                val hPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
                val sizePx = hPx * subSize
                val marginPx = with(LocalDensity.current) { 16.dp.roundToPx() }
                // while dragging, the subtitle sticks to the middle of the screen within this distance
                val snapPx = with(LocalDensity.current) { 14.dp.toPx() }
                val view = LocalView.current
                Layout(
                    content = {
                        Box(
                            Modifier
                                .background(Color.Black.copy(0.25f * frameA), RoundedCornerShape(12.dp))
                                .border(1.5.dp, Purple.copy(alpha = frameA), RoundedCornerShape(12.dp))
                                // the touch area includes the padding, so a small subtitle is still easy to hit
                                .then(
                                    if (locked) Modifier else Modifier.pointerInput(wPx, hPx) {
                                        awaitEachGesture {
                                            val down = awaitFirstDown(requireUnconsumed = false)
                                            down.consume()
                                            val slop = viewConfiguration.touchSlop
                                            var moved = false
                                            var multi = false
                                            // rawX/rawB follow the finger; subCx/subBottom may be held at the middle
                                            var rawX = subCx
                                            var rawB = subBottom
                                            var snappedX = kotlin.math.abs(subCx - 0.5f) * wPx < 1f
                                            var snappedY = kotlin.math.abs(subBottom - (1f - size.height / hPx) / 2f) * hPx < 1f
                                            do {
                                                val event = awaitPointerEvent()
                                                if (event.changes.count { it.pressed } > 1) multi = true
                                                val first = event.changes.firstOrNull()
                                                if (first != null && (first.position - down.position).getDistance() > slop) moved = true
                                                if (editingSub) {
                                                    if (moved || multi) {
                                                        val pan = event.calculatePan()
                                                        val zoom = event.calculateZoom()
                                                        // highest position: the subtitle touches the top of the screen
                                                        val maxB = (1f - size.height / hPx).coerceAtLeast(0f)
                                                        val midB = maxB / 2f
                                                        rawX = ((if (multi) subCx else rawX) + pan.x / wPx).coerceIn(0f, 1f)
                                                        rawB = ((if (multi) subBottom else rawB) - pan.y / hPx).coerceIn(0f, maxB)
                                                        val snapX = !multi && kotlin.math.abs(rawX - 0.5f) * wPx <= snapPx
                                                        val snapY = !multi && kotlin.math.abs(rawB - midB) * hPx <= snapPx
                                                        if ((snapX && !snappedX) || (snapY && !snappedY)) {
                                                            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                                        }
                                                        snappedX = snapX
                                                        snappedY = snapY
                                                        subCx = if (snapX) 0.5f else rawX
                                                        subBottom = if (snapY) midB else rawB
                                                        if (zoom != 1f) subSize = (subSize * zoom).coerceIn(0.025f, 0.2f)
                                                    }
                                                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                                                }
                                            } while (event.changes.any { it.pressed })
                                            if (!moved && !multi) {
                                                editingSub = !editingSub
                                                if (editingSub) controlsVisible = false
                                                if (editingSub) hud = Hud(
                                                    Icons.Rounded.OpenWith,
                                                    "Drag to move · Pinch to resize", Alignment.TopCenter, ms = 2200
                                                )
                                            }
                                        }
                                    }
                                )
                                .padding(8.dp)
                        ) {
                            AndroidView(
                                factory = { OutlinedSubtitleView(it) },
                                update = { it.set(subShown, sizePx, subFont, subColor, subBorder) }
                            )
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                ) { measurables, c ->
                    val box = measurables[0].measure(
                        Constraints(maxWidth = (c.maxWidth - marginPx * 2).coerceAtLeast(1), maxHeight = c.maxHeight)
                    )
                    layout(c.maxWidth, c.maxHeight) {
                        val x = (subCx * c.maxWidth - box.width / 2f).roundToInt()
                            .coerceIn(0, (c.maxWidth - box.width).coerceAtLeast(0))
                        val y = (c.maxHeight - subBottom * c.maxHeight - box.height).roundToInt()
                            .coerceIn(0, (c.maxHeight - box.height).coerceAtLeast(0))
                        box.place(IntOffset(x, y))
                    }
                }
            } }

        // controls behind a popup get blurred (Android 12+); the video stays sharp
        val menuBlur by animateDpAsState(if (menu != null && !inPip) 22.dp else 0.dp, glideSpec(300), label = "menuBlur")
        Box(Modifier.fillMaxSize().then(if (menuBlur > 0.dp) Modifier.blur(menuBlur) else Modifier)) {
            // ---- HUD bubble ----
            AnimatedVisibility(
                visible = hud != null && !inPip,
                enter = popEnter(0.88f),
                exit = popExit(0.94f),
                modifier = Modifier.align(lastHud?.align ?: Alignment.Center).padding(horizontal = 48.dp, vertical = 56.dp)
            ) {
                Box(Modifier) {
                lastHud?.let { h ->
                    Glass(shape = RoundedCornerShape(50)) {
                        Row(
                            Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(h.icon, null, tint = Color.White)
                            Text(h.text, color = Color.White, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }}

            val showControls = controlsVisible && !locked && !inPip

            // ---- top bar ----
            AnimatedVisibility(
                visible = showControls,
                enter = barEnter(true),
                exit = barExit(true),
                modifier = Modifier.align(Alignment.TopCenter)
            ) { Box(Modifier.fillMaxWidth()) {
                Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(0.65f), Color.Transparent)))) {
                    Row(
                        Modifier.displayCutoutPadding().statusBarsPadding().padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        GlassButton(Icons.AutoMirrored.Rounded.ArrowBack, goBack)
                        Glass(Modifier.weight(1f).height(46.dp), RoundedCornerShape(50)) {
                            Text(
                                title, color = Color.White, fontWeight = FontWeight.SemiBold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.align(AbsoluteAlignment.CenterLeft).padding(horizontal = 18.dp)
                            )
                        }
                        GlassButton(Icons.Rounded.PictureInPictureAlt, onEnterPip)
                        GlassButton(Icons.Rounded.ScreenRotation, {
                            activity.requestedOrientation =
                                if (isLandscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                                else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        })
                        GlassButton(Icons.Rounded.Lock, { locked = true; controlsVisible = true })
                    }
                }
            }}

            // ---- center transport (previous / -10 / play / +10 / next) ----
            AnimatedVisibility(
                visible = showControls,
                enter = fadeIn(enterSpec(260, 60)) + scaleIn(enterSpec(380), initialScale = 0.82f),
                exit = fadeOut(exitSpec(140)) + scaleOut(exitSpec(180), targetScale = 0.9f),
                modifier = Modifier.align(Alignment.Center)
            ) { Box(Modifier) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (isLandscape) 20.dp else 10.dp)
                ) {
                    GlassButton(Icons.Rounded.Replay10, { seekBy(-10_000) }, size = 46.dp, iconSize = 26.dp)
                    GlassButton(
                        Icons.Rounded.SkipPrevious,
                        {
                            player.seekToPrevious()
                            if (hasPrev) hud = Hud(Icons.Rounded.SkipPrevious, "Previous", Alignment.TopCenter)
                        },
                        modifier = Modifier.alpha(if (hasPrev) 1f else 0.4f), size = 52.dp, iconSize = 30.dp
                    )
                    PlayButton(
                        when {
                            ended -> Icons.Rounded.Replay
                            isPlaying -> Icons.Rounded.Pause
                            else -> Icons.Rounded.PlayArrow
                        },
                        { togglePlay() }
                    )
                    GlassButton(
                        Icons.Rounded.SkipNext,
                        {
                            if (hasNext) {
                                player.seekToNext()
                                hud = Hud(Icons.Rounded.SkipNext, "Next", Alignment.TopCenter)
                            }
                        },
                        modifier = Modifier.alpha(if (hasNext) 1f else 0.4f), size = 52.dp, iconSize = 30.dp
                    )
                    GlassButton(Icons.Rounded.Forward10, { seekBy(10_000) }, size = 46.dp, iconSize = 26.dp)
                }
            }}

            // ---- bottom panel ----
            AnimatedVisibility(
                visible = showControls,
                enter = barEnter(false),
                exit = barExit(false),
                modifier = Modifier.align(Alignment.BottomCenter)
            ) { Box(Modifier.fillMaxWidth()) {
                Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(0.7f))))) {
                    Box(
                        Modifier.displayCutoutPadding().navigationBarsPadding()
                            .padding(start = 16.dp, end = 16.dp, bottom = 4.dp).fillMaxWidth()
                    ) {
                        Column(Modifier.padding(horizontal = 20.dp)) {
                            val dur = duration.coerceAtLeast(1L)
                            val shownPos = scrub?.let { (it * dur).toLong() } ?: position
                            val progress = scrub ?: (position.toFloat() / dur)

                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Box {
                                    GlassSeekBar(
                                        bubbleText = fmt(shownPos),
                                        progress = progress,
                                        buffered = bufferedPos.toFloat() / dur,
                                        onScrub = { scrub = it },
                                        onScrubEnd = {
                                            val f = scrub
                                            val d = player.duration
                                            if (f != null && d > 0) {
                                                val t = (f * d).toLong()
                                                position = t
                                                player.seekTo(t)
                                            }
                                            scrub = null
                                        }
                                    )
                                    // hidden while scrubbing, the bubble takes their place
                                    Row(
                                        Modifier.fillMaxWidth().padding(top = 22.dp).alpha(if (scrub == null) 1f else 0f),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(fmt(shownPos), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                        Text(fmt(duration), color = Color.White.copy(0.7f), fontSize = 13.sp)
                                    }
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp, AbsoluteAlignment.Right)
                            ) {
                                GlassChip({ menu = MenuType.Speed }, icon = Icons.Rounded.Speed)
                                GlassChip(
                                    { toggleSubs() },
                                    icon = if (subsEnabled) Icons.Rounded.ClosedCaption else Icons.Rounded.ClosedCaptionOff,
                                    onLongClick = { menu = MenuType.SubStyle }
                                )
                                GlassChip({ menu = MenuType.Audio }, icon = Icons.Rounded.Audiotrack)
                                GlassChip({ menu = MenuType.Queue }, icon = Icons.Rounded.VideoLibrary)
                                GlassChip({ resizeIndex = (resizeIndex + 1) % resizeModes.size }, icon = Icons.Rounded.AspectRatio)
                            }
                        }
                    }
                }
            }}

            // ---- unlock button ----
            AnimatedVisibility(
                visible = locked && controlsVisible && !inPip,
                enter = fadeIn(enterSpec(240)) + slideInHorizontally(enterSpec(380)) { -it } + scaleIn(enterSpec(380), initialScale = 0.8f),
                exit = fadeOut(exitSpec(150)) + slideOutHorizontally(exitSpec(220)) { -it } + scaleOut(exitSpec(200), targetScale = 0.85f),
                modifier = Modifier.align(Alignment.CenterStart).displayCutoutPadding().padding(start = 24.dp)
            ) {
                Box(Modifier) {
                GlassButton(Icons.Rounded.LockOpen, { locked = false }, size = 56.dp, tint = Purple)
            }}
        }

        // The central 30% is intentionally NOT covered by an overlay.
        // Its playback buttons and ordinary taps remain interactive; only the
        // brightness/volume vertical-drag handler ignores gestures in that strip.

        // ---- menu overlay ----
        Scrim(menu != null && !inPip, { menu = null }, 0.5f)
        // popups are left-aligned even when the phone language is Persian / RTL
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            PopIn(menu != null && !inPip) {
                val optsFor: (MenuType?) -> List<Opt> = { type -> when (type) {
                    MenuType.Speed -> listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f).map { s ->
                        Opt(if (s == 1f) "Normal" else "${s}x", speed == s) { player.setPlaybackSpeed(s); menu = null }
                    }
                    MenuType.Audio -> tracks.groups
                        .filter { it.type == C.TRACK_TYPE_AUDIO && it.isSupported }
                        .flatMap { g ->
                            (0 until g.length).map { i ->
                                Opt(g.getTrackFormat(i).nice(i), g.isTrackSelected(i)) {
                                    player.pick(C.TRACK_TYPE_AUDIO, g, i); menu = null
                                }
                            }
                        }
                    MenuType.SubStyle, MenuType.Queue, null -> emptyList()
                } }

                PopupPanel(
                    Modifier.widthIn(max = 340.dp).fillMaxWidth(0.85f)
                        .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.78f).dp)
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
                    RoundedCornerShape(28.dp)
                ) {
                    AnimatedContent(
                        targetState = lastMenu,
                        transitionSpec = {
                            (fadeIn(enterSpec(260, 90)) + slideInVertically(enterSpec(340)) { it / 14 }) togetherWith
                                fadeOut(exitSpec(120)) using SizeTransform(clip = true) { _, _ -> glideSpec(340) }
                        },
                        label = "menuContent"
                    ) { target ->
                    val opts = optsFor(target)
                    Column(Modifier.padding(14.dp)) {
                        Text(target?.title ?: "", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(6.dp))

                        when (target) {
                            MenuType.SubStyle -> {
                                Column(
                                    Modifier.verticalScroll(rememberScrollState()),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    // subtitles inside the video and files loaded from the phone
                                    val textTracks = tracks.groups
                                        .filter { it.type == C.TRACK_TYPE_TEXT && it.isSupported }
                                        .flatMap { g -> (0 until g.length).map { i -> Triple(g, i, g.getTrackFormat(i).nice(i)) } }
                                    if (textTracks.isNotEmpty()) {
                                        Text("Track (pick any, hold to delete)", color = Color.White.copy(0.7f), fontSize = 13.sp)
                                        Row(
                                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 6.dp),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            val main = if (!subsEnabled) -1
                                                else textTracks.indexOfFirst { (g, i, _) -> g.isTrackSelected(i) }
                                            textTracks.forEachIndexed { n, (g, i, name) ->
                                                val on = n == main || (main >= 0 && n in extraSubs)
                                                TrackChip(
                                                    onClick = {
                                                        val next = extraSubs.minOrNull()
                                                        when {
                                                            main < 0 -> { extraSubs = emptySet(); player.pick(C.TRACK_TYPE_TEXT, g, i) }
                                                            n in extraSubs -> extraSubs = extraSubs - n
                                                            n != main -> extraSubs = extraSubs + n
                                                            next != null -> {
                                                                // main one switched off: another takes its place
                                                                val (ng, ni, _) = textTracks[next]
                                                                extraSubs = extraSubs - next
                                                                player.pick(C.TRACK_TYPE_TEXT, ng, ni)
                                                            }
                                                            else -> player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                                                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
                                                        }
                                                    },
                                                    onLongClick = { deleteSub(n, main) },
                                                    selected = on,
                                                    label = name
                                                )
                                            }
                                        }
                                    }
                                    Box(Modifier.fillMaxWidth().height(56.dp), contentAlignment = Alignment.Center) {
                                        val density = LocalDensity.current.density
                                        AndroidView(
                                            factory = { OutlinedSubtitleView(it) },
                                            update = { it.set("نمونه زیرنویس", subSize * 300f * density, subFont, subColor, subBorder) },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                    Spacer(Modifier.height(6.dp))
                                    Text("Font", color = Color.White.copy(0.7f), fontSize = 13.sp)
                                    Row(
                                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 6.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        subFonts.forEach { name ->
                                            val chipBg by animateColorAsState(
                                                if (name == subFontName) Purple.copy(0.7f) else Color.Transparent,
                                                glideSpec(260), label = "fontChip"
                                            )
                                            GlassChip(
                                                { subFontName = name },
                                                modifier = Modifier.background(chipBg, RoundedCornerShape(50)),
                                                icon = if (name == subFontName) Icons.Rounded.Check else null,
                                                label = name
                                            )
                                        }
                                    }
                                    Text("Size", color = Color.White.copy(0.7f), fontSize = 13.sp)
                                    Slider(
                                        value = subSize, onValueChange = { subSize = it }, valueRange = 0.03f..0.12f,
                                        colors = SliderDefaults.colors(
                                            thumbColor = Color.White, activeTrackColor = Purple,
                                            inactiveTrackColor = Color.White.copy(0.2f)
                                        )
                                    )
                                    Text("Height from bottom", color = Color.White.copy(0.7f), fontSize = 13.sp)
                                    Slider(
                                        value = subBottom.coerceIn(0f, 0.95f), onValueChange = { subBottom = it }, valueRange = 0f..0.95f,
                                        colors = SliderDefaults.colors(
                                            thumbColor = Color.White, activeTrackColor = Purple,
                                            inactiveTrackColor = Color.White.copy(0.2f)
                                        )
                                    )
                                    Text("Border (px)", color = Color.White.copy(0.7f), fontSize = 13.sp)
                                    Slider(
                                        value = subBorder, onValueChange = { subBorder = it }, valueRange = 0f..10f,
                                        colors = SliderDefaults.colors(
                                            thumbColor = Color.White, activeTrackColor = Purple,
                                            inactiveTrackColor = Color.White.copy(0.2f)
                                        )
                                    )
                                    Text("Color", color = Color.White.copy(0.7f), fontSize = 13.sp)
                                    Row(
                                        Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceEvenly
                                    ) {
                                        // the most saturated version of each colour
                                        listOf(0xFFFFEA05, 0xFFFF0000, 0xFF0000FF, 0xFF00FF00, 0xFFFFFFFF).forEach { c ->
                                            val argb = c.toInt()
                                            val sel = subColor == argb
                                            val bw by animateDpAsState(if (sel) 3.dp else 1.dp, pressSpec(), label = "swBorder")
                                            val sc by animateFloatAsState(if (sel) 1.16f else 1f, pressSpec(), label = "swScale")
                                            val bc by animateColorAsState(if (sel) Purple else Color.White.copy(0.4f), glideSpec(240), label = "swColor")
                                            Box(
                                                Modifier.size(38.dp)
                                                    .graphicsLayer { scaleX = sc; scaleY = sc }
                                                    .clip(CircleShape)
                                                    .background(Color(argb))
                                                    .border(bw.coerceAtLeast(0.dp), bc, CircleShape)
                                                    .clickable { subColor = argb }
                                            )
                                        }
                                    }
                                    GlassChip(
                                        { menu = null; resumeAfterPick = player.playWhenReady; subPicker.launch(arrayOf("*/*")) },
                                        Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 16.dp), icon = Icons.Rounded.FolderOpen, label = "Load subtitle from file…"
                                    )
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        GlassChip({ subSize = 0.0533f; subBottom = 0.08f; subCx = 0.5f; subBorder = 3f; subColor = Color.White.toArgb(); subFontName = "Medium" }, label = "Reset")
                                        GlassChip({ menu = null }, label = "Done")
                                    }
                                }
                            }
                            MenuType.Queue -> {
                                val ls = rememberLazyListState((currentIndex - 1).coerceAtLeast(0))
                                LazyColumn(state = ls, modifier = Modifier.heightIn(max = 320.dp)) {
                                    itemsIndexed(items) { i, it ->
                                        GlassOptionRow(
                                            "${i + 1}. ${cleanTitle(it.name)}", i == currentIndex,
                                            {
                                                if (i != currentIndex) player.seekToDefaultPosition(i)
                                                menu = null
                                            }
                                        )
                                    }
                                }
                            }
                            else -> {
                                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                                    if (opts.isEmpty()) {
                                        Text(
                                            "Nothing else available", color = Color.White.copy(0.6f),
                                            modifier = Modifier.padding(vertical = 12.dp)
                                        )
                                    }
                                    opts.forEach { o -> GlassOptionRow(o.label, o.selected, o.onClick) }
                                }
                            }
                        }
                    }
                    }
                }
            }
        }
        }
    }
}
