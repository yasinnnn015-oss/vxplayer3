package com.example.glassplayer

import android.Manifest
import android.app.Activity
import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ---------------------------------------------------------------- home colours
private val HomeBg = PanelBg                             // home + link page background

// ---------------------------------------------------------------- models

data class PlayItem(val uri: Uri, val name: String)

data class DeviceVideo(
    val id: Long,
    val uri: Uri,
    val name: String,
    val durationMs: Long,
    val size: Long
)

private val VIDEO_EXT = setOf("mp4", "mkv", "avi", "mov", "webm", "3gp", "ts", "flv", "wmv", "m4v", "mpg", "mpeg")

/** "Movie.S01E02.mkv" -> "Movie.S01E02" */
fun cleanTitle(name: String): String {
    val ext = name.substringAfterLast('.', "")
    return if (ext.lowercase() in VIDEO_EXT) name.dropLast(ext.length + 1) else name
}

private sealed interface Dlg {
    data class Menu(val v: DeviceVideo) : Dlg
    data class Rename(val v: DeviceVideo) : Dlg
    data class Delete(val v: DeviceVideo) : Dlg
    data class DeleteMany(val items: List<DeviceVideo>) : Dlg
}

// ---------------------------------------------------------------- sorting

enum class SortMode(val label: String) {
    NameAsc("Name  A → Z"),
    NameDesc("Name  Z → A"),
    TimeAsc("Date  old → new"),
    TimeDesc("Date  new → old")
}

private fun sortVideos(list: List<DeviceVideo>, mode: SortMode): List<DeviceVideo> {
    val byName = compareBy<DeviceVideo, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
    // the media list arrives newest first
    return when (mode) {
        SortMode.TimeDesc -> list
        SortMode.TimeAsc -> list.reversed()
        SortMode.NameAsc -> list.sortedWith(byName)
        SortMode.NameDesc -> list.sortedWith(byName).reversed()
    }
}

// ---------------------------------------------------------------- media store

// keeps the last list so coming back from the player restores the scroll position
private object VideoCache {
    var videos: List<DeviceVideo>? = null
}

private object Thumbs {
    val cache = LruCache<Long, Bitmap>(100)
    val gate = kotlinx.coroutines.sync.Semaphore(4)

    /** The system's own thumbnail (the one the gallery and other players show); it is cached by Android, so it is instant. */
    @Suppress("DEPRECATION")
    fun systemThumb(ctx: Context, v: DeviceVideo): Bitmap? {
        if (Build.VERSION.SDK_INT >= 29) {
            runCatching { ctx.contentResolver.loadThumbnail(v.uri, Size(320, 180), null) }.getOrNull()?.let { return it }
        } else {
            runCatching {
                MediaStore.Video.Thumbnails.getThumbnail(
                    ctx.contentResolver, v.id, MediaStore.Video.Thumbnails.MINI_KIND, null
                )
            }.getOrNull()?.let { return it }
        }
        // fallback: the first frame
        val r = android.media.MediaMetadataRetriever()
        return try {
            r.setDataSource(ctx, v.uri)
            r.frameAtTime
        } catch (e: Exception) {
            null
        } finally {
            runCatching { r.release() }
        }
    }
}

private fun requiredPermissions(): Array<String> = when {
    Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_VIDEO)
    Build.VERSION.SDK_INT >= 29 -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)
}

private fun hasPerms(ctx: Context) = requiredPermissions().all {
    ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED
}

private fun loadVideos(ctx: Context): List<DeviceVideo> {
    val out = mutableListOf<DeviceVideo>()
    val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
    val proj = arrayOf(
        MediaStore.Video.Media._ID,
        MediaStore.Video.Media.DISPLAY_NAME,
        MediaStore.Video.Media.DURATION,
        MediaStore.Video.Media.SIZE
    )
    ctx.contentResolver.query(collection, proj, null, null, "${MediaStore.Video.Media.DATE_ADDED} DESC")?.use { c ->
        val idC = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
        val nameC = c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
        val durC = c.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
        val sizeC = c.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
        while (c.moveToNext()) {
            val id = c.getLong(idC)
            out += DeviceVideo(
                id, ContentUris.withAppendedId(collection, id),
                c.getString(nameC) ?: "Video", c.getLong(durC), c.getLong(sizeC)
            )
        }
    }
    return out
}

private fun applyRename(ctx: Context, v: DeviceVideo, newName: String): Boolean {
    val cv = ContentValues().apply { put(MediaStore.Video.Media.DISPLAY_NAME, newName) }
    return ctx.contentResolver.update(v.uri, cv, null, null) > 0
}

private fun fmtTime(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%02d:%02d".format(m, sec)
}

private fun fmtSize(bytes: Long): String {
    val mb = bytes / 1048576f
    return if (mb >= 1024) "%.1f GB".format(mb / 1024f) else "%.0f MB".format(mb)
}

// ---------------------------------------------------------------- home (2 pages + bottom bar)

@Composable
fun HomeScreen(videoList: LazyListState, onPlay: (List<PlayItem>, Int) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { ctx.getSharedPreferences("resume", Context.MODE_PRIVATE) }
    val settings = remember { ctx.getSharedPreferences("settings", Context.MODE_PRIVATE) }
    val clipboard = LocalClipboardManager.current
    val pager = rememberPagerState(initialPage = 0, pageCount = { 2 })

    var granted by remember { mutableStateOf(hasPerms(ctx)) }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        granted = r.values.all { it }
    }
    var videos by remember { mutableStateOf(VideoCache.videos) }
    var sortMode by remember {
        // saved by name so the choice survives closing the app
        mutableStateOf(runCatching { SortMode.valueOf(settings.getString("sort_by", "") ?: "") }.getOrDefault(SortMode.TimeDesc))
    }
    var showSearch by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var appliedQuery by remember { mutableStateOf("") }
    LaunchedEffect(query) {
        delay(120)
        appliedQuery = query
    }
    var showSort by remember { mutableStateOf(false) }
    var url by remember { mutableStateOf("") }
    var recents by remember {
        mutableStateOf((settings.getString("recent_links", "") ?: "").split("\n").filter { it.isNotBlank() })
    }
    var dlg by remember { mutableStateOf<Dlg?>(null) }
    var lastDlg by remember { mutableStateOf<Dlg?>(null) }
    var renameText by remember { mutableStateOf("") }
    var pendingDelete by remember { mutableStateOf<DeviceVideo?>(null) }
    var pendingRename by remember { mutableStateOf<Pair<DeviceVideo, String>?>(null) }
    // multi-select
    var selectionMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var pendingDeleteMany by remember { mutableStateOf<List<DeviceVideo>?>(null) }   // waiting for the system confirmation (API 30+)
    var queueRest by remember { mutableStateOf<List<DeviceVideo>>(emptyList()) }      // API 29: videos still waiting their turn
    var resumeQueue: () -> Unit = {}
    if (dlg != null) lastDlg = dlg

    suspend fun load() {
        val fresh = withContext(Dispatchers.IO) { runCatching { loadVideos(ctx) }.getOrNull() }
        // keep the old list if the query fails
        videos = fresh ?: videos ?: emptyList()
        VideoCache.videos = videos
    }

    fun reload() {
        scope.launch { load() }
    }

    fun forget(v: DeviceVideo) {
        prefs.edit().remove(v.uri.toString()).remove("done_${v.uri}").apply()
    }

    fun toast(msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()

    val senderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            pendingDelete?.let { v ->
                if (Build.VERSION.SDK_INT == 29) runCatching { ctx.contentResolver.delete(v.uri, null, null) }
                forget(v)
            }
            pendingRename?.let { p ->
                if (Build.VERSION.SDK_INT >= 29) runCatching { applyRename(ctx, p.first, p.second) }
            }
            pendingDeleteMany?.let { list ->
                list.forEach { forget(it) }
                selectionMode = false
                selectedIds = emptySet()
            }
            reload()
        }
        pendingDelete = null
        pendingRename = null
        pendingDeleteMany = null
        // API 29 deletes one by one: carry on with the rest of the queue after each confirmation
        if (res.resultCode == Activity.RESULT_OK && queueRest.isNotEmpty()) resumeQueue()
        else if (queueRest.isNotEmpty()) {
            queueRest = emptyList()
            reload()
        }
    }

    fun doDelete(v: DeviceVideo) {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                pendingDelete = v
                val pi = MediaStore.createDeleteRequest(ctx.contentResolver, listOf(v.uri))
                senderLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
            } else {
                ctx.contentResolver.delete(v.uri, null, null)
                forget(v)
                reload()
            }
        } catch (e: SecurityException) {
            if (Build.VERSION.SDK_INT >= 29 && e is RecoverableSecurityException) {
                pendingDelete = v
                senderLauncher.launch(IntentSenderRequest.Builder(e.userAction.actionIntent.intentSender).build())
            } else toast("Couldn't delete this video")
        } catch (e: Exception) {
            toast("Couldn't delete this video")
        }
    }

    fun exitSelection() {
        selectionMode = false
        selectedIds = emptySet()
    }

    // API 29 and below: delete one by one. On API 29 the system may ask permission per video.
    fun deleteOneByOne(list: List<DeviceVideo>) {
        var rest = list
        var failed = 0
        while (rest.isNotEmpty()) {
            val v = rest.first()
            rest = rest.drop(1)
            try {
                ctx.contentResolver.delete(v.uri, null, null)
                forget(v)
            } catch (e: SecurityException) {
                if (Build.VERSION.SDK_INT == 29 && e is RecoverableSecurityException) {
                    queueRest = rest
                    pendingDelete = v
                    senderLauncher.launch(IntentSenderRequest.Builder(e.userAction.actionIntent.intentSender).build())
                    return
                }
                failed++
            } catch (e: Exception) {
                failed++
            }
        }
        queueRest = emptyList()
        if (failed > 0) toast("Couldn't delete $failed video${if (failed > 1) "s" else ""}")
        exitSelection()
        reload()
    }

    fun doDeleteMany(list: List<DeviceVideo>) {
        if (list.isEmpty()) return
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                pendingDeleteMany = list
                val pi = MediaStore.createDeleteRequest(ctx.contentResolver, list.map { it.uri })
                senderLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
            } catch (e: Exception) {
                pendingDeleteMany = null
                toast("Couldn't delete these videos")
            }
        } else {
            deleteOneByOne(list)
        }
    }
    resumeQueue = {
        val rest = queueRest
        queueRest = emptyList()
        deleteOneByOne(rest)
    }

    fun doRename(v: DeviceVideo, base: String) {
        val clean = base.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_")
        if (clean.isEmpty()) return
        val ext = v.name.substringAfterLast('.', "")
        val newName = if (ext.isNotEmpty()) "$clean.$ext" else clean
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                pendingRename = v to newName
                val pi = MediaStore.createWriteRequest(ctx.contentResolver, listOf(v.uri))
                senderLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
            } else {
                applyRename(ctx, v, newName)
                reload()
            }
        } catch (e: SecurityException) {
            if (Build.VERSION.SDK_INT >= 29 && e is RecoverableSecurityException) {
                pendingRename = v to newName
                senderLauncher.launch(IntentSenderRequest.Builder(e.userAction.actionIntent.intentSender).build())
            } else toast("Couldn't rename this video")
        } catch (e: Exception) {
            toast("Couldn't rename this video")
        }
    }

    fun playLink(raw: String) {
        val u = raw.trim()
        if (u.isEmpty()) return
        val uri = Uri.parse(if (u.contains("://")) u else "https://$u")
        recents = (listOf(u) + recents.filter { it != u }).take(6)
        settings.edit().putString("recent_links", recents.joinToString("\n")).apply()
        val name = uri.lastPathSegment?.takeIf { it.isNotBlank() } ?: uri.host ?: u
        onPlay(listOf(PlayItem(uri, Uri.decode(name))), 0)
    }

    // the list updates by itself whenever the media store changes (video added, removed or renamed)
    val changes = remember { Channel<Unit>(Channel.CONFLATED) }
    DisposableEffect(granted) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                changes.trySend(Unit)
            }
        }
        if (granted) ctx.contentResolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, observer)
        onDispose { ctx.contentResolver.unregisterContentObserver(observer) }
    }
    LaunchedEffect(granted) {
        if (!granted) return@LaunchedEffect
        load()
        for (change in changes) {
            delay(500)   // several notifications usually arrive together
            load()
        }
    }
    // also catches anything added while the app was in the background
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { if (granted) reload() }
    val sortedAll = remember(videos, sortMode) { videos?.let { sortVideos(it, sortMode) } }
    val sorted = remember(sortedAll, appliedQuery) {
        val q = appliedQuery.trim()
        if (q.isEmpty()) sortedAll else sortedAll?.filter { it.name.contains(q, ignoreCase = true) }
    }
    BackHandler(enabled = selectionMode && dlg == null) { exitSelection() }
    BackHandler(enabled = dlg != null) { dlg = null }
    BackHandler(enabled = showSort) { showSort = false }

    Box(Modifier.fillMaxSize().background(HomeBg)) {
        val blurR by animateDpAsState(if (dlg != null || showSort) 22.dp else 0.dp, glideSpec(300), label = "homeBlur")
        Box(Modifier.fillMaxSize().then(if (blurR > 0.dp) Modifier.blur(blurR) else Modifier)) {
            HorizontalPager(state = pager, modifier = Modifier.fillMaxSize()) { page ->
                Box(Modifier.fillMaxSize().graphicsLayer {
                    val off = kotlin.math.abs((pager.currentPage - page) + pager.currentPageOffsetFraction).coerceIn(0f, 1f)
                    alpha = 1f - 0.7f * off
                    val sc = 1f - 0.05f * off
                    scaleX = sc; scaleY = sc
                }) {
                if (page == 0) {
                    LibraryPage(
                        listState = videoList, list = sorted, query = query, showSearch = showSearch,
                        onToggleSearch = { showSearch = !showSearch; if (!showSearch) query = "" },
                        onQuery = { query = it },
                        granted = granted, sortMode = sortMode, showSort = showSort, prefs = prefs,
                        onToggleSort = { showSort = !showSort },
                        onSort = { m ->
                            sortMode = m
                            settings.edit().putString("sort_by", m.name).apply()
                        },
                        onAllow = { permLauncher.launch(requiredPermissions()) },
                        onPlayAt = { i ->
                            val l = sorted ?: emptyList()
                            onPlay(l.map { PlayItem(it.uri, it.name) }, i)
                        },
                        onMore = { v -> dlg = Dlg.Menu(v) },
                        selectionMode = selectionMode,
                        selectedIds = selectedIds,
                        onExitSelect = { exitSelection() },
                        onToggleSelect = { v ->
                            selectedIds = if (v.id in selectedIds) selectedIds - v.id else selectedIds + v.id
                        },
                        onLongSelect = { v ->
                            selectionMode = true
                            selectedIds = selectedIds + v.id
                        },
                        onSelectAll = {
                            val shown = (sorted ?: emptyList()).map { it.id }
                            selectedIds =
                                if (shown.isNotEmpty() && shown.all { it in selectedIds }) selectedIds - shown.toSet()
                                else selectedIds + shown
                        },
                        onDeleteSelected = {
                            val items = (videos ?: emptyList()).filter { it.id in selectedIds }
                            if (items.isNotEmpty()) dlg = Dlg.DeleteMany(items)
                        }
                    )
                } else {
                    LinkPage(
                        url = url, onUrlChange = { url = it }, recents = recents,
                        onPaste = { clipboard.getText()?.text?.let { url = it.trim() } },
                        onPlayLink = { playLink(it) },
                        onClearRecents = {
                            recents = emptyList()
                            settings.edit().remove("recent_links").apply()
                        }
                    )
                }
                }
            }

            GlassNavBar(
                selected = pager.currentPage,
                onSelect = { i -> scope.launch { pager.animateScrollToPage(i, animationSpec = glideSpec(380)) } },
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }

        SortDialog(
            visible = showSort, mode = sortMode, onDismiss = { showSort = false },
            onSort = { m ->
                sortMode = m
                settings.edit().putString("sort_by", m.name).apply()
            }
        )

        GlassDialog(visible = dlg != null, onDismiss = { dlg = null }) {
            // popup -> popup (e.g. Menu -> Rename / Delete): the content glides over to the next one,
            // same motion as the player's menus
            AnimatedContent(
                targetState = lastDlg,
                transitionSpec = {
                    (fadeIn(enterSpec(260, 90)) + slideInVertically(enterSpec(340)) { it / 14 }) togetherWith
                        fadeOut(exitSpec(120)) using SizeTransform(clip = true) { _, _ -> glideSpec(340) }
                },
                label = "dialogContent"
            ) { target ->
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when (val d = target) {
                is Dlg.Menu -> {
                    // forced left-to-right so the two options always sit on the left side of the popup,
                    // even when the phone language is Persian / RTL
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(
                                cleanTitle(d.v.name), color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold,
                                maxLines = 2, overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Left, modifier = Modifier.fillMaxWidth()
                            )
                            GlassOptionRow("Rename", false, {
                                renameText = d.v.name.substringBeforeLast('.', d.v.name)
                                dlg = Dlg.Rename(d.v)
                            })
                            GlassOptionRow("Delete", false, { dlg = Dlg.Delete(d.v) })
                        }
                    }
                }
                is Dlg.DeleteMany -> {
                    val n = d.items.size
                    val everything = n == (videos?.size ?: -1)
                    Text(
                        if (everything) "Delete all $n videos?" else "Delete $n video${if (n > 1) "s" else ""}?",
                        color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold
                    )
                    Text("The files will be removed from your phone.", color = Color.White.copy(0.6f), fontSize = 13.sp)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        GlassChip({ dlg = null }, Modifier.width(140.dp).height(52.dp), label = "Cancel")
                        GradientButton("Delete", Icons.Rounded.Delete, {
                            doDeleteMany(d.items)
                            dlg = null
                        }, Modifier.width(140.dp))
                    }
                }
                is Dlg.Rename -> {
                    Text("Rename video", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    OutlinedTextField(
                        value = renameText, onValueChange = { renameText = it }, singleLine = true,
                        shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White, unfocusedTextColor = Color.White,
                            focusedBorderColor = Purple, unfocusedBorderColor = Color.White.copy(0.3f),
                            cursorColor = Purple
                        )
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        GlassChip({ dlg = null }, Modifier.width(140.dp).height(52.dp), label = "Cancel")
                        GradientButton("Save", Icons.Rounded.Edit, {
                            doRename(d.v, renameText)
                            dlg = null
                        }, Modifier.width(140.dp))
                    }
                }
                is Dlg.Delete -> {
                    Text("Delete this video?", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text(
                        cleanTitle(d.v.name), color = Color.White.copy(0.85f),
                        maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                    Text("The file will be removed from your phone.", color = Color.White.copy(0.6f), fontSize = 13.sp)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        GlassChip({ dlg = null }, Modifier.width(140.dp).height(52.dp), label = "Cancel")
                        GradientButton("Delete", Icons.Rounded.Delete, {
                            doDelete(d.v)
                            dlg = null
                        }, Modifier.width(140.dp))
                    }
                }
                null -> {}
            }
            }
            }
        }
    }
}

// ---------------------------------------------------------------- page 1 : library

@Composable
private fun LibraryPage(
    listState: LazyListState,
    list: List<DeviceVideo>?,
    query: String,
    showSearch: Boolean,
    onToggleSearch: () -> Unit,
    onQuery: (String) -> Unit,
    granted: Boolean,
    sortMode: SortMode,
    showSort: Boolean,
    prefs: SharedPreferences,
    onToggleSort: () -> Unit,
    onSort: (SortMode) -> Unit,
    onAllow: () -> Unit,
    onPlayAt: (Int) -> Unit,
    onMore: (DeviceVideo) -> Unit,
    selectionMode: Boolean,
    selectedIds: Set<Long>,
    onExitSelect: () -> Unit,
    onToggleSelect: (DeviceVideo) -> Unit,
    onLongSelect: (DeviceVideo) -> Unit,
    onSelectAll: () -> Unit,
    onDeleteSelected: () -> Unit
) {
    // left-to-right layout even when the phone language is Persian / RTL
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    Box(Modifier.fillMaxSize()) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 130.dp)
    ) {
        item(key = "library_header") {
            // the top bar glides between the normal header and the selection bar
            AnimatedContent(
                targetState = selectionMode,
                transitionSpec = {
                    (fadeIn(enterSpec(260)) + slideInVertically(enterSpec(340)) { -it / 2 }) togetherWith
                        (fadeOut(exitSpec(160)) + slideOutVertically(exitSpec(200)) { -it / 2 }) using
                        SizeTransform(clip = false) { _, _ -> glideSpec(300) }
                },
                label = "libraryHeader"
            ) { selecting ->
            if (selecting) {
                SelectionBar(list, selectedIds, onExitSelect, onSelectAll, onDeleteSelected, Modifier.padding(bottom = 12.dp))
            } else {
                Row(Modifier.padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("VX Player", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold)
                        Text(
                            if (list != null) "${list.size} videos · ${sortMode.label}" else "Your videos",
                            color = Color.White.copy(0.7f), maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                    GlassButton(Icons.Rounded.Search, onToggleSearch)
                    Spacer(Modifier.width(10.dp))
                    GlassButton(SortArrows, onToggleSort)
                }
            }
            }
        }

        item(key = "animated_search_field") {
            AnimatedVisibility(
                visible = showSearch,
                enter = fadeIn(enterSpec(240)) + expandVertically(enterSpec(340)) +
                    slideInVertically(enterSpec(340)) { -it / 3 },
                exit = fadeOut(exitSpec(140)) + shrinkVertically(exitSpec(220)) +
                    slideOutVertically(exitSpec(200)) { -it / 3 }
            ) {
                val focus = remember { FocusRequester() }
                LaunchedEffect(showSearch) {
                    if (showSearch) focus.requestFocus()
                }
                OutlinedTextField(
                    value = query,
                    onValueChange = onQuery,
                    singleLine = true,
                    placeholder = { Text("Search videos", color = Color.White.copy(0.4f)) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            Icon(
                                Icons.Rounded.Close, null, tint = Color.White.copy(0.7f),
                                modifier = Modifier.clip(CircleShape).clickable { onQuery("") }.padding(6.dp)
                            )
                        }
                    },
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.padding(bottom = 12.dp).fillMaxWidth().focusRequester(focus),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White, unfocusedTextColor = Color.White,
                        focusedBorderColor = Purple, unfocusedBorderColor = Color.White.copy(0.3f),
                        cursorColor = Purple
                    )
                )
            }
        }

        if (!granted) {
            item {
                Glass(Modifier.fillMaxWidth(), RoundedCornerShape(24.dp)) {
                    Column(
                        Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(Icons.Rounded.VideoLibrary, null, tint = Purple, modifier = Modifier.size(40.dp))
                        Text(
                            "Allow access to show all the videos on your phone.",
                            color = Color.White, fontWeight = FontWeight.Medium
                        )
                        GradientButton("Allow access", Icons.Rounded.PlayArrow, onAllow, Modifier.fillMaxWidth())
                    }
                }
            }
        } else if (list == null) {
            item {
                Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) {
                    val breathe = rememberInfiniteTransition(label = "loading")
                    val la by breathe.animateFloat(
                        0.4f, 1f, infiniteRepeatable(tween<Float>(800, easing = EaseInOutCubic), RepeatMode.Reverse), label = "la"
                    )
                    Text("Loading…", color = Color.White.copy(0.7f), modifier = Modifier.graphicsLayer { alpha = la })
                }
            }
        } else if (list.isEmpty()) {
            item {
                Text(if (query.isNotBlank()) "No videos match your search." else "No videos found on this phone.", color = Color.White.copy(0.7f), modifier = Modifier.padding(24.dp))
            }
        } else {
            itemsIndexed(list, key = { _, v -> v.id }) { i, v ->
                VideoRow(v, i, prefs,
                    Modifier.animateItem(
                        fadeInSpec = enterSpec(420),
                        placementSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium, visibilityThreshold = IntOffset.VisibilityThreshold),
                        fadeOutSpec = tween(120)
                    ),
                    selectionMode = selectionMode, selected = v.id in selectedIds,
                    onClick = { if (selectionMode) onToggleSelect(v) else onPlayAt(i) },
                    onLongClick = { if (selectionMode) onToggleSelect(v) else onLongSelect(v) },
                    onMore = { onMore(v) })
            }
        }
    }
    // while selecting, the options bar stays pinned to the very top of the screen once the list is scrolled
    val scrolled by remember(listState) {
        derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0 }
    }
    if (selectionMode && scrolled) {
        SelectionBar(
            list, selectedIds, onExitSelect, onSelectAll, onDeleteSelected,
            Modifier.align(Alignment.TopCenter).fillMaxWidth()
                .background(PanelBg.copy(alpha = 0.94f))
                .statusBarsPadding()
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp)
        )
    }
    }
    }
}

@Composable
private fun SelectionBar(
    list: List<DeviceVideo>?,
    selectedIds: Set<Long>,
    onExitSelect: () -> Unit,
    onSelectAll: () -> Unit,
    onDeleteSelected: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shownIds = list?.map { it.id } ?: emptyList()
    val allSelected = shownIds.isNotEmpty() && shownIds.all { it in selectedIds }
    val count = selectedIds.size
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        GlassButton(Icons.Rounded.Close, onExitSelect)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "$count selected", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            Text("of ${list?.size ?: 0} videos", color = Color.White.copy(0.7f), fontSize = 13.sp, maxLines = 1)
        }
        GlassChip(onSelectAll, icon = Icons.Rounded.SelectAll, label = if (allSelected) "None" else "All")
        Spacer(Modifier.width(10.dp))
        GlassButton(
            Icons.Rounded.Delete, { if (count > 0) onDeleteSelected() },
            modifier = Modifier.alpha(if (count > 0) 1f else 0.4f), tint = Color.White
        )
    }
}

/** Stroke-only icon on a 24 x 24 grid with round ends. */
private fun lineIcon(name: String, width: Float, draw: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        .addPath(
            pathData = androidx.compose.ui.graphics.vector.PathData(draw),
            stroke = androidx.compose.ui.graphics.SolidColor(Color.White),
            strokeLineWidth = width,
            strokeLineCap = androidx.compose.ui.graphics.StrokeCap.Round,
            strokeLineJoin = androidx.compose.ui.graphics.StrokeJoin.Round
        )
        .build()

/** Sort button: one arrow down, one arrow up. */
private val SortArrows: ImageVector by lazy {
    lineIcon("SortArrows", 2f) {
        moveTo(8f, 5f); verticalLineTo(19f); moveTo(4f, 15f); lineTo(8f, 19f); lineTo(12f, 15f)
        moveTo(16f, 19f); verticalLineTo(5f); moveTo(12f, 9f); lineTo(16f, 5f); lineTo(20f, 9f)
    }
}

/** A over Z with a down arrow. */
private val SortLetters: ImageVector by lazy {
    lineIcon("SortLetters", 1.8f) {
        moveTo(4f, 10f); lineTo(7f, 3f); lineTo(10f, 10f); moveTo(5.2f, 7.6f); horizontalLineTo(8.8f)
        moveTo(4.5f, 14f); horizontalLineTo(9.5f); lineTo(4.5f, 21f); horizontalLineTo(9.5f)
        moveTo(17f, 3.5f); verticalLineTo(20f); moveTo(13.5f, 16.5f); lineTo(17f, 20f); lineTo(20.5f, 16.5f)
    }
}

@Composable
private fun SortDialog(visible: Boolean, mode: SortMode, onDismiss: () -> Unit, onSort: (SortMode) -> Unit) {
    val byName = mode == SortMode.NameAsc || mode == SortMode.NameDesc
    val first = mode == SortMode.NameAsc || mode == SortMode.TimeDesc   // A → Z / Newest
    Box(Modifier.fillMaxSize()) {
        Scrim(visible, onDismiss, 0.55f)
        PopIn(visible, Modifier.align(Alignment.Center)) {
            // same surface as the video cards: glass over the page colour
            Glass(
                Modifier.padding(16.dp).widthIn(max = 420.dp).fillMaxWidth()
                    .background(HomeBg, RoundedCornerShape(28.dp))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
                RoundedCornerShape(28.dp)
            ) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SortChoice("Name", byName, { if (!byName) onSort(SortMode.NameAsc) }, Modifier.fillMaxWidth(), SortLetters)
                    SortChoice("Date", !byName, { if (byName) onSort(SortMode.TimeDesc) }, Modifier.fillMaxWidth(), Icons.Rounded.CalendarMonth)
                    Box(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(1.dp).background(Color.White.copy(0.10f)))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        SortChoice(
                            if (byName) "A → Z" else "Newest", first,
                            { onSort(if (byName) SortMode.NameAsc else SortMode.TimeDesc) }, Modifier.weight(1f)
                        )
                        SortChoice(
                            if (byName) "Z → A" else "Oldest", !first,
                            { onSort(if (byName) SortMode.NameDesc else SortMode.TimeAsc) }, Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }
}

/** A rounded row with a radio dot, a label and an optional icon on the right. */
@Composable
private fun SortChoice(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null
) {
    val bg by animateColorAsState(if (selected) Purple.copy(0.20f) else Color.White.copy(0.04f), glideSpec(240), label = "sortBg")
    val border by animateColorAsState(if (selected) Purple else Color.White.copy(0.06f), glideSpec(240), label = "sortBorder")
    val ring by animateColorAsState(if (selected) Purple else Color.White.copy(0.35f), glideSpec(240), label = "sortRing")
    val dot by animateFloatAsState(if (selected) 1f else 0f, pressSpec(), label = "sortDot")
    val src = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier.height(if (icon != null) 64.dp else 56.dp)
            .pressScale(src, 0.96f)
            .clip(shape)
            .background(bg)
            .border(1.5.dp, border, shape)
            .clickable(interactionSource = src, indication = null, onClick = onClick)
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(22.dp).border(2.dp, ring, RoundedCornerShape(50)), contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(12.dp)
                    .graphicsLayer { scaleX = dot; scaleY = dot; alpha = dot.coerceIn(0f, 1f) }
                    .background(Purple, RoundedCornerShape(50))
            )
        }
        Text(
            label, color = Color.White, fontSize = 17.sp, maxLines = 1, fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f).padding(start = 16.dp)
        )
        if (icon != null) Icon(icon, null, tint = Color.White.copy(if (selected) 1f else 0.65f), modifier = Modifier.size(28.dp))
    }
}

// ---------------------------------------------------------------- page 2 : link + pick

@Composable
private fun LinkPage(
    url: String,
    onUrlChange: (String) -> Unit,
    recents: List<String>,
    onPaste: () -> Unit,
    onPlayLink: (String) -> Unit,
    onClearRecents: () -> Unit
) {
    // left-to-right layout even when the phone language is Persian / RTL
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    Column(
        Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 130.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Column(Modifier.enterRise(0)) {
            Text("Play from link", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold)
            Text("MP4, HLS (.m3u8), DASH and more", color = Color.White.copy(0.7f))
        }

        Glass(Modifier.fillMaxWidth().enterRise(70), RoundedCornerShape(26.dp)) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = url,
                    onValueChange = onUrlChange,
                    singleLine = true,
                    placeholder = { Text("https://…/video.m3u8", color = Color.White.copy(0.4f), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { onPlayLink(url) }),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White, unfocusedTextColor = Color.White,
                        focusedBorderColor = Purple, unfocusedBorderColor = Color.White.copy(0.3f),
                        cursorColor = Purple
                    )
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    GlassChip(onPaste, label = "Paste")
                    GradientButton("Play link", Icons.Rounded.PlayArrow, { onPlayLink(url) }, Modifier.weight(1f))
                }
            }
        }

        if (recents.isNotEmpty()) {
            Row(Modifier.enterRise(140), verticalAlignment = Alignment.CenterVertically) {
                Text("Recent links", color = Color.White, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                GlassChip(onClearRecents, label = "Clear")
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                recents.forEachIndexed { idx, link ->
                    val src = remember { MutableInteractionSource() }
                    Glass(
                        Modifier.fillMaxWidth().enterRise(200 + 50 * idx.coerceAtMost(5), 16).pressScale(src, 0.97f).clickable(
                            interactionSource = src, indication = null
                        ) { onPlayLink(link) },
                        RoundedCornerShape(18.dp)
                    ) {
                        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Link, null, tint = Purple, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(10.dp))
                            Text(link, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                        }
                    }
                }
            }
        }

    }
    }
}

// ---------------------------------------------------------------- bottom bar + dialog

/** Camera icon with softer corners than the stock Material one. */
private val RoundVideocam: ImageVector by lazy {
    val white = androidx.compose.ui.graphics.SolidColor(Color.White)
    ImageVector.Builder("RoundVideocam", 24.dp, 24.dp, 24f, 24f)
        .addPath(
            // body: 3..17.4 x 6..18, corner radius 4
            pathData = androidx.compose.ui.graphics.vector.PathData {
                moveTo(7f, 6f)
                horizontalLineTo(13.4f)
                arcTo(4f, 4f, 0f, false, true, 17.4f, 10f)
                verticalLineTo(14f)
                arcTo(4f, 4f, 0f, false, true, 13.4f, 18f)
                horizontalLineTo(7f)
                arcTo(4f, 4f, 0f, false, true, 3f, 14f)
                verticalLineTo(10f)
                arcTo(4f, 4f, 0f, false, true, 7f, 6f)
                close()
            },
            fill = white
        )
        .addPath(
            // lens: the round stroke softens its corners
            pathData = androidx.compose.ui.graphics.vector.PathData {
                moveTo(18f, 11f)
                lineTo(20.4f, 8.8f)
                verticalLineTo(15.2f)
                lineTo(18f, 13f)
                close()
            },
            fill = white, stroke = white, strokeLineWidth = 2f,
            strokeLineJoin = androidx.compose.ui.graphics.StrokeJoin.Round
        )
        .build()
}

@Composable
private fun GlassNavBar(selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    // one flat layer at 70% opacity (30% see-through)
    Box(
        modifier.navigationBarsPadding().padding(horizontal = 40.dp, vertical = 14.dp).fillMaxWidth()
            .clip(RoundedCornerShape(50))
            .background(Color(0xFF0B0B1A).copy(alpha = 0.70f))
            .border(1.dp, GlassBorder, RoundedCornerShape(50))
    ) {
        Row(Modifier.padding(6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            NavItem(RoundVideocam, "Videos", selected == 0, { onSelect(0) }, Modifier.weight(1f))
            NavItem(Icons.Rounded.Link, "Link", selected == 1, { onSelect(1) }, Modifier.weight(1f))
        }
    }
}

@Composable
private fun NavItem(icon: ImageVector, label: String, active: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val a by animateFloatAsState(if (active) 1f else 0f, glideSpec(300), label = "nav")
    val iconScale by animateFloatAsState(if (active) 1.12f else 1f, pressSpec(), label = "navIcon")
    val src = remember { MutableInteractionSource() }
    Box(
        modifier.height(48.dp).pressScale(src, 0.93f).clip(RoundedCornerShape(50))
            .background(Purple.copy(alpha = a))
            .clickable(interactionSource = src, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(icon, null, tint = Color.White, modifier = Modifier.graphicsLayer { scaleX = iconScale; scaleY = iconScale })
            AnimatedVisibility(
                active,
                enter = expandHorizontally(enterSpec(340)) + fadeIn(enterSpec(260, 60)),
                exit = shrinkHorizontally(exitSpec(220)) + fadeOut(exitSpec(120))
            ) {
                Text(label, color = Color.White, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun GlassDialog(visible: Boolean, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize()) {
        Scrim(visible, onDismiss, 0.55f)
        PopIn(visible, Modifier.align(Alignment.Center)) {
            PopupPanel(
                Modifier.padding(24.dp).widthIn(max = 420.dp).fillMaxWidth()
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
                RoundedCornerShape(28.dp)
            ) {
                Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
            }
        }
    }
}

// ---------------------------------------------------------------- video row

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VideoRow(
    v: DeviceVideo,
    index: Int,
    prefs: SharedPreferences,
    modifier: Modifier,
    selectionMode: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onMore: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val done = remember(v.id) { prefs.getBoolean("done_${v.uri}", false) }
    val frac = remember(v.id, done) {
        when {
            done -> 1f
            v.durationMs > 0 -> (prefs.getLong(v.uri.toString(), 0L).toFloat() / v.durationMs).coerceIn(0f, 1f)
            else -> 0f
        }
    }
    val src = remember { MutableInteractionSource() }
    // a hold of 0.25 s starts selection (the system default is 0.4 s)
    val baseVc = LocalViewConfiguration.current
    val fastVc = remember(baseVc) {
        object : ViewConfiguration by baseVc {
            override val longPressTimeoutMillis: Long get() = 250L
        }
    }
    CompositionLocalProvider(LocalViewConfiguration provides fastVc) {
    Box(modifier) {
        Glass(
            Modifier.padding(vertical = 4.dp).fillMaxWidth()
                .pressScale(src, 0.97f)
                .combinedClickable(
                    interactionSource = src, indication = null, onClick = onClick,
                    onLongClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onLongClick()
                    }
                ),
            RoundedCornerShape(22.dp)
        ) {
            Column {
                Row(Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    // compact watch progress under the thumbnail
                    Column(Modifier.width(108.dp)) {
                        Box(Modifier.fillMaxWidth().aspectRatio(16 / 9f).clip(RoundedCornerShape(12.dp))) {
                            VideoThumb(v, Modifier.fillMaxSize())
                            Text(
                                fmtTime(v.durationMs), color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.SemiBold, lineHeight = 9.sp,
                                modifier = Modifier.align(Alignment.BottomEnd).padding(5.dp)
                                    .background(Color.Black.copy(0.65f), RoundedCornerShape(6.dp))
                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                            )
                        }
                        Row(Modifier.padding(top = 5.dp, start = 2.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier.weight(1f).height(3.dp).clip(RoundedCornerShape(50))
                                    .background(Color.White.copy(0.15f))
                            ) {
                                Box(
                                    Modifier.fillMaxHeight().fillMaxWidth(frac).clip(RoundedCornerShape(50))
                                        .background(Purple)
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                            Text(
                                when {
                                    done -> "Watched"
                                    frac <= 0f -> "New"
                                    else -> "${(frac * 100).toInt()}%"
                                },
                                color = if (done) Purple else Color.White.copy(0.75f),
                                fontSize = 10.sp, fontWeight = FontWeight.SemiBold, maxLines = 1
                            )
                        }
                    }
                    Column(
                        Modifier.weight(1f).align(Alignment.CenterVertically),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            cleanTitle(v.name), color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
                            maxLines = 2, overflow = TextOverflow.Ellipsis
                        )
                        Text(fmtSize(v.size), color = Color.White.copy(0.6f), fontSize = 11.sp)
                    }
                    if (selectionMode) {
                        val fill by animateColorAsState(if (selected) Purple else Color.Transparent, glideSpec(40), label = "checkFill")
                        Box(Modifier.size(32.dp).align(Alignment.CenterVertically), contentAlignment = Alignment.Center) {
                            Box(
                                Modifier.size(24.dp).clip(CircleShape).background(fill)
                                    .border(2.dp, if (selected) Purple else Color.White.copy(0.6f), CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                if (selected) Icon(Icons.Rounded.Check, null, tint = Color.White, modifier = Modifier.size(16.dp))
                            }
                        }
                    } else {
                        val moreSrc = remember { MutableInteractionSource() }
                        Box(
                            Modifier.size(32.dp).align(Alignment.CenterVertically).pressScale(moreSrc, 0.8f).clip(CircleShape)
                                .clickable(interactionSource = moreSrc, indication = null, onClick = onMore),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.MoreVert, null, tint = Color.White.copy(0.85f))
                        }
                    }
                }
            }
        }
    }
    }
}

@Suppress("DEPRECATION")
@Composable
private fun VideoThumb(v: DeviceVideo, modifier: Modifier) {
    // default system thumbnail, like other players
    val ctx = LocalContext.current
    val bmp by produceState<Bitmap?>(Thumbs.cache.get(v.id), v.id) {
        if (value == null) {
            value = withContext(Dispatchers.IO) {
                Thumbs.gate.acquire()
                try { Thumbs.systemThumb(ctx, v) } finally { Thumbs.gate.release() }
            }?.also { Thumbs.cache.put(v.id, it) }
        }
    }
    Box(modifier.background(Color.White.copy(0.08f))) {
        bmp?.let {
            Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}
