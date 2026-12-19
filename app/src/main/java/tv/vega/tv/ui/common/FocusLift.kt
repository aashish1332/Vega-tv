package tv.vega.tv.ui.common

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight

/**
 * The D-pad focus lift, applied in the DRAW phase.
 *
 * tv-material's `Card` scale is read during composition: the AAR's
 * `SurfaceKt` computes the animated float in composition and passes it as a
 * parameter (`ClickableSurfaceDefaults.scale(...)F` before constructing the
 * surface lambda), so every frame of the 150 ms lift recomposes the whole
 * card - poster, scrim, badges and caption included.
 *
 * The graphicsLayer lambda form reads the animated value in the draw phase
 * instead: one layer transform per card, no recomposition and no relayout.
 * 150 ms matches tv-material's own focus animation, so the lift looks the
 * same.
 */
@Composable
fun Modifier.focusLift(
    focused: State<Boolean>,
    focusedScale: Float = 1.05f,
): Modifier {
    val scale by animateFloatAsState(
        targetValue = if (focused.value) focusedScale else 1f,
        animationSpec = tween(durationMillis = 150),
        label = "focusLift",
    )
    return this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * [MarqueeText] whose on/off state is read here instead of in the caller.
 *
 * A card that reads its own focus to pass `active = focused` recomposes the
 * whole tile on every D-pad move. Passing the [State] and reading it inside
 * this tiny composable confines that recomposition to the caption.
 */
@Composable
fun FocusedMarqueeText(
    text: String,
    focused: State<Boolean>,
    modifier: Modifier = Modifier,
    style: TextStyle = androidx.tv.material3.MaterialTheme.typography.bodyMedium,
    color: Color = Color.Unspecified,
    fontWeight: FontWeight? = null,
) {
    MarqueeText(
        text = text,
        active = focused.value,
        modifier = modifier,
        style = style,
        color = color,
        fontWeight = fontWeight,
    )
}
