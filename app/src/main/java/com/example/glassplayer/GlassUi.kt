package com.example.glassplayer

import android.net.Uri
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// ---------- Palette ----------
val Purple = Color(0xFF8255DC)    // the one accent colour (buttons, progress bars, selected tab ...)
val PanelBg = Color(0xFF0F1B27)   // background of the home / link pages and of every popup

// Every text style gets an LTR paragraph direction, so Persian / Arabic text is
// left-aligned too instead of being pushed to the right edge.
private fun Typography.leftAligned(): Typography {
    val ltr = TextStyle(textDirection = TextDirection.Ltr)
    return copy(
        displayLarge = displayLarge.merge(ltr), displayMedium = displayMedium.merge(ltr),
        displaySmall = displaySmall.merge(ltr), headlineLarge = headlineLarge.merge(ltr),
        headlineMedium = headlineMedium.merge(ltr), headlineSmall = headlineSmall.merge(ltr),
        titleLarge = titleLarge.merge(ltr), titleMedium = titleMedium.merge(ltr),
        titleSmall = titleSmall.merge(ltr), bodyLarge = bodyLarge.merge(ltr),
        bodyMedium = bodyMedium.merge(ltr), bodySmall = bodySmall.merge(ltr),
        labelLarge = labelLarge.merge(ltr), labelMedium = labelMedium.merge(ltr),
        labelSmall = labelSmall.merge(ltr)
    )
}

@Composable
fun GlassTheme(content: @Composable () -> Unit) {
    // Whole app is left-to-right, whatever the phone language is.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        MaterialTheme(
            colorScheme = darkColorScheme(primary = Purple, secondary = Purple, background = PanelBg, surface = PanelBg),
            typography = Typography().leftAligned(),
            content = content
        )
    }
}

// Colour of text / icons on glass controls, and whether glass sits on a light background (home screen).
val LocalInk = compositionLocalOf { Color.White }
val LocalLightGlass = compositionLocalOf { false }

// ---------- Glass surface ----------
// Brushes without a fixed size are created once and shared by every glass surface
// (the old version allocated three brushes per surface on every recomposition).
private val GlassFill = Brush.linearGradient(listOf(Color.White.copy(alpha = 0.22f), Color.White.copy(alpha = 0.06f)))
internal val GlassBorder = Brush.linearGradient(listOf(Color.White.copy(0.55f), Color.White.copy(0.06f), Color.White.copy(0.22f)))
private val GlassDim = Color.Black.copy(alpha = 0.28f)

@Composable
fun Glass(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(24.dp),
    tint: Color = Color.White,
    animateSize: Boolean = false,
    content: @Composable BoxScope.() -> Unit
) {
    val fill = if (tint == Color.White) GlassFill
    else remember(tint) { Brush.linearGradient(listOf(tint.copy(alpha = 0.22f), tint.copy(alpha = 0.06f))) }
    Box(
        // size animation is opt-in: on every surface it made lists and the player controls heavy
        modifier.then(if (animateSize) Modifier.animateContentSize(glideSpec(300)) else Modifier)
            .clip(shape)
            .background(if (LocalLightGlass.current) Color.White.copy(alpha = 0.32f) else GlassDim)
            .background(fill)
            .border(1.dp, GlassBorder, shape),
        content = content
    )
}

// Popup surface: one flat colour (no glass tint on top), thin light border.
@Composable
fun PopupPanel(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(28.dp),
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier.clip(shape).background(PanelBg).border(1.dp, GlassBorder, shape),
        content = content
    )
}

@Composable
fun GlassButton(
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 46.dp,
    iconSize: Dp = 24.dp,
    tint: Color = Color.Unspecified
) {
    val iconTint = if (tint == Color.Unspecified) LocalInk.current else tint
    val src = remember { MutableInteractionSource() }
    Glass(
        modifier.size(size)
            .pressScale(src, 0.86f)
            .clickable(interactionSource = src, indication = null, onClick = onClick),
        CircleShape
    ) {
        Icon(icon, null, tint = iconTint, modifier = Modifier.align(Alignment.Center).size(iconSize))
    }
}

@Composable
fun GlassChip(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    label: String? = null,
    onLongClick: (() -> Unit)? = null
) {
    val src = remember { MutableInteractionSource() }
    val haptic = LocalHapticFeedback.current
    val curClick by rememberUpdatedState(onClick)
    val curLong by rememberUpdatedState(onLongClick)
    // a chip without a long-press action keeps the plain clickable; with one, a tap and a hold are told apart
    val input = if (onLongClick == null) Modifier.clickable(interactionSource = src, indication = null, onClick = onClick)
    else Modifier.pointerInput(Unit) {
        detectTapGestures(
            onPress = { pos ->
                val press = PressInteraction.Press(pos)
                src.emit(press)
                src.emit(if (tryAwaitRelease()) PressInteraction.Release(press) else PressInteraction.Cancel(press))
            },
            onTap = { curClick() },
            onLongPress = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                curLong?.invoke()
            }
        )
    }
    // icon-only chips are round and the same size as the round buttons of the top bar
    val round = icon != null && label == null
    Glass(
        (if (round) modifier.size(46.dp) else modifier.height(40.dp))
            .pressScale(src, 0.92f)
            .then(input),
        if (round) CircleShape else RoundedCornerShape(50)
    ) {
        Row(
            Modifier.align(Alignment.Center).then(if (round) Modifier else Modifier.padding(horizontal = 14.dp)),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (icon != null) Icon(icon, null, tint = LocalInk.current, modifier = Modifier.size(if (round) 24.dp else 20.dp))
            if (label != null) Text(label, color = LocalInk.current, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
fun GradientButton(text: String, icon: ImageVector, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val src = remember { MutableInteractionSource() }
    Box(
        modifier.height(52.dp)
            .pressScale(src, 0.95f)
            .clip(RoundedCornerShape(50))
            .background(Purple)
            .clickable(interactionSource = src, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(icon, null, tint = Color.White)
            Text(text, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        }
    }
}

// ---------- Seek bar ----------
// NOTE: the old version captured stale callbacks inside pointerInput(Unit), so every seek
// jumped to the start. Now callbacks go through rememberUpdatedState and one gesture
// detector handles both tap and drag.
@Composable
fun GlassSeekBar(
    progress: Float,
    buffered: Float,
    onScrub: (Float) -> Unit,
    onScrubEnd: () -> Unit,
    modifier: Modifier = Modifier,
    bubbleText: String = ""
) {
    val curScrub by rememberUpdatedState(onScrub)
    val curEnd by rememberUpdatedState(onScrubEnd)
    var width by remember { mutableFloatStateOf(1f) }
    var bubbleW by remember { mutableFloatStateOf(0f) }
    var pressed by remember { mutableStateOf(false) }
    val thumb by animateDpAsState(if (pressed) 24.dp else 14.dp, pressSpec(), label = "thumb")
    val trackH by animateDpAsState(if (pressed) 9.dp else 5.dp, glideSpec(220), label = "track")
    val bubbleA by animateFloatAsState(if (pressed) 1f else 0f, if (pressed) enterSpec(180) else exitSpec(160), label = "bubble")
    // no gliding: the thumb sits exactly at the current position
    val shown = progress

    // the bubble follows the finger only; after release it stays where it was and just fades out
    val held = remember { floatArrayOf(progress) }
    if (pressed) held[0] = progress

    Column(modifier) {
        Box(Modifier.fillMaxWidth().height(34.dp)) {
            Box(
                Modifier
                    .offset {
                        val bp = if (pressed) progress else held[0]
                        val x = (bp * width - bubbleW / 2f).coerceIn(0f, (width - bubbleW).coerceAtLeast(0f))
                        IntOffset(x.roundToInt(), 0)
                    }
                    .graphicsLayer {
                        alpha = bubbleA
                        translationY = (1f - bubbleA) * 10.dp.toPx()
                        scaleX = 0.85f + 0.15f * bubbleA; scaleY = scaleX
                    }
                    .onSizeChanged { bubbleW = it.width.toFloat() }
            ) {
                Glass(shape = RoundedCornerShape(50), tint = Purple) {
                    Text(
                        bubbleText, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                    )
                }
            }
        }

        Box(
            Modifier
                .fillMaxWidth()
                .height(38.dp)
                .onSizeChanged { width = it.width.toFloat().coerceAtLeast(1f) }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        pressed = true
                        curScrub((down.position.x / width).coerceIn(0f, 1f))
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            change.consume()
                            if (!change.pressed) break
                            curScrub((change.position.x / width).coerceIn(0f, 1f))
                        }
                        pressed = false
                        curEnd()
                    }
                }
                .drawBehind {
                    val cy = size.height / 2
                    val th = trackH.toPx()
                    val r = CornerRadius(th / 2)
                    drawRoundRect(Color.White.copy(0.18f), Offset(0f, cy - th / 2), Size(size.width, th), r)
                    val px = size.width * shown.coerceIn(0f, 1f)
                    drawRoundRect(Purple, Offset(0f, cy - th / 2), Size(px, th), r)
                    drawCircle(Purple.copy(0.35f), thumb.toPx() * 0.95f, Offset(px, cy))
                    drawCircle(Color.White, thumb.toPx() / 2, Offset(px, cy))
                }
        )
    }
}

@Composable
fun GlassOptionRow(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val bg by animateColorAsState(if (selected) Purple.copy(0.35f) else Color.Transparent, glideSpec(240), label = "optBg")
    val tick by animateFloatAsState(if (selected) 1f else 0f, pressSpec(), label = "optTick")
    val src = remember { MutableInteractionSource() }
    Row(
        modifier.fillMaxWidth().padding(vertical = 3.dp)
            .pressScale(src, 0.97f)
            .background(bg, RoundedCornerShape(16.dp))
            .clickable(interactionSource = src, indication = null, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            label, color = Color.White, modifier = Modifier.weight(1f),
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
        )
        Icon(
            Icons.Rounded.Check, null, tint = Purple,
            modifier = Modifier.graphicsLayer { alpha = tick.coerceIn(0f, 1f); scaleX = tick; scaleY = tick }
        )
    }
}

// ---------- Aurora background ----------
@Composable
fun AuroraBackground(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    // static colour blobs: no continuous animation, so nothing is redrawn while idle
    Box(
        modifier.background(PanelBg).drawBehind {
            blob(Purple, Offset(size.width * 0.45f, size.height * 0.30f), size.minDimension * 0.8f)
            blob(Purple, Offset(size.width * 0.55f, size.height * 0.65f), size.minDimension * 0.7f)
            blob(Purple, Offset(size.width * 0.50f, size.height * 0.75f), size.minDimension * 0.65f)
        },
        content = content
    )
}

private fun DrawScope.blob(color: Color, center: Offset, radius: Float) {
    drawCircle(Brush.radialGradient(listOf(color.copy(0.45f), Color.Transparent), center, radius), radius, center)
}
