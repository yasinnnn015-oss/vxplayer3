package com.example.glassplayer

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

/**
 * One motion language for the whole app, so every screen moves the same way:
 *  - things that appear decelerate softly into place (EaseOutQuint),
 *  - things that leave are quicker and accelerate away (EaseInCubic),
 *  - things that only change state glide with a symmetric curve (EaseInOutCubic),
 *  - touch feedback uses a springy press so it feels physical.
 * Only transform / alpha are animated (graphicsLayer), never layout, wherever possible.
 */
val EaseOutQuint = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
val EaseInCubic = CubicBezierEasing(0.32f, 0f, 0.67f, 0f)
val EaseInOutCubic = CubicBezierEasing(0.65f, 0f, 0.35f, 1f)

fun <T> enterSpec(ms: Int = 320, delayMs: Int = 0): FiniteAnimationSpec<T> =
    tween(durationMillis = ms, delayMillis = delayMs, easing = EaseOutQuint)

fun <T> exitSpec(ms: Int = 200): FiniteAnimationSpec<T> = tween(durationMillis = ms, easing = EaseInCubic)

fun <T> glideSpec(ms: Int = 320): FiniteAnimationSpec<T> = tween(durationMillis = ms, easing = EaseInOutCubic)

/** Press / release feedback. */
fun <T> pressSpec(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.62f, stiffness = 700f)

/** Pop-in used by dialogs, menus and the HUD bubble. */
fun popEnter(from: Float = 0.9f): EnterTransition =
    fadeIn(enterSpec(200)) + scaleIn(enterSpec(320), initialScale = from) +
        slideInVertically(enterSpec(340)) { it / 14 }

fun popExit(to: Float = 0.95f): ExitTransition =
    fadeOut(exitSpec(140)) + scaleOut(exitSpec(180), targetScale = to) +
        slideOutVertically(exitSpec(180)) { it / 18 }

/** Bars that slide in from the screen edge (top = from above, otherwise from below). */
fun barEnter(fromTop: Boolean): EnterTransition =
    fadeIn(enterSpec(260)) + slideInVertically(enterSpec(380)) { if (fromTop) -it / 2 else it / 2 }

fun barExit(toTop: Boolean): ExitTransition =
    fadeOut(exitSpec(170)) + slideOutVertically(exitSpec(220)) { if (toTop) -it / 2 else it / 2 }

/** Squeezes the element a little while a finger is down on it. */
fun Modifier.pressScale(source: InteractionSource, pressed: Float = 0.92f): Modifier = composed {
    val down by source.collectIsPressedAsState()
    val s by animateFloatAsState(if (down) pressed else 1f, pressSpec(), label = "press")
    graphicsLayer { scaleX = s; scaleY = s }
}

/** Fades the element in while it floats up a few dp; [delayMs] staggers neighbours. */
fun Modifier.enterRise(delayMs: Int = 0, distance: Int = 22): Modifier = composed {
    val a = remember { Animatable(0f) }
    LaunchedEffect(Unit) { a.animateTo(1f, enterSpec(420, delayMs)) }
    graphicsLayer {
        alpha = a.value
        translationY = (1f - a.value) * distance.dp.toPx()
    }
}

/** Dark layer behind dialogs; fades separately from the card so the card can pop on top. */
@Composable
fun Scrim(visible: Boolean, onDismiss: () -> Unit, alpha: Float = 0.5f) {
    AnimatedVisibility(visible, enter = fadeIn(enterSpec(240)), exit = fadeOut(exitSpec(200))) {
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss)
        )
    }
}

@Composable
fun PopIn(visible: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    AnimatedVisibility(visible, modifier, enter = popEnter(), exit = popExit()) { content() }
}
