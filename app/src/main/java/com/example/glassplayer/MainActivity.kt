package com.example.glassplayer

import android.Manifest
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

class MainActivity : ComponentActivity() {

    private var queue by mutableStateOf<List<PlayItem>?>(null)
    private var startIndex by mutableIntStateOf(0)
    private var inPip by mutableStateOf(false)

    private fun playSingle(uri: Uri) {
        queue = listOf(PlayItem(uri, displayName(uri)))
        startIndex = 0
    }

    private fun handleIntent(intent: Intent) {
        if (intent.action == ACTION_PLAY_QUEUE) {
            // buttons of the "last video" notification
            val list = loadSavedQueue(this) ?: return
            startIndex = intent.getIntExtra(EXTRA_INDEX, 0).coerceIn(0, list.lastIndex)
            queue = list
        } else {
            intent.data?.let { playSingle(it) }   // "Open with…" from other apps
        }
    }

    private fun displayName(uri: Uri): String {
        if (uri.scheme == "content") {
            runCatching {
                contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0)?.let { return it }
                }
            }
        }
        return Uri.decode(uri.lastPathSegment ?: "Video").substringAfterLast('/')
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // window colour shown before the first frame / during rotation = theme background
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0xFF0F1B27.toInt()))
        if (Build.VERSION.SDK_INT >= 29) window.decorView.isForceDarkAllowed = false
        if (Build.VERSION.SDK_INT >= 33 && savedInstanceState == null) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        intent?.let { handleIntent(it) }

        setContent {
            GlassTheme {
                val videoList = rememberLazyListState()
                // Library <-> player: the library softly shrinks away while the player fades in over it.
                // The player is only faded (never scaled) because its video surface cannot be transformed.
                AnimatedContent(
                    targetState = queue,
                    transitionSpec = {
                        if (targetState != null)
                            fadeIn(enterSpec(300)) togetherWith
                                (fadeOut(exitSpec(260)) + scaleOut(exitSpec(300), targetScale = 0.94f))
                        else
                            (fadeIn(enterSpec(320)) + scaleIn(enterSpec(420), initialScale = 1.05f)) togetherWith
                                fadeOut(exitSpec(220))
                    },
                    label = "screen"
                ) { q ->
                    if (q == null) {
                        HomeScreen(videoList, onPlay = { list, index -> queue = list; startIndex = index })
                    } else {
                        key(q, startIndex) {
                            PlayerScreen(
                                items = q,
                                startIndex = startIndex,
                                inPip = inPip,
                                onBack = { queue = null },
                                onEnterPip = ::enterPip
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (queue != null) enterPip()
    }

    private fun enterPip() {
        enterPictureInPictureMode(
            PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build()
        )
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
    }
}
