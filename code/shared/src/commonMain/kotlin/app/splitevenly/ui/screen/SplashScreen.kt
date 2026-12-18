package app.splitevenly.ui.screen

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.splitevenly.platform.isReduceMotionEnabled
import app.splitevenly.ui.components.EVENLY_MARK_PATH
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The brand blue the splash paints, on both platforms and in both themes.
 *
 * Deliberately NOT a theme token. The splash is the one surface that must not adapt: the Android
 * windowSplashScreenBackground and the iOS UILaunchScreen colour are baked into resources that
 * cannot read the Compose theme, so this composable has to match them exactly or the hand-off
 * flickers. White-on-blue also means one asset serves light and dark mode.
 */
val EvenlySplashBlue: Color = Color(0xFF3762E3)

/** On-screen size of the feather; the same 96 the old static launch mark used. */
private val MarkSize = 96.dp

/** The mark's path is authored on a 100-unit square viewport (`EvWordmark.kt`). */
private const val VIEWPORT = 100f

/** Peak of the one slight swell after the fill, the web loader's `scale(1.04)`. */
private const val SWELL_SCALE = 1.04f

/** Outline width in the mark's 100-unit viewport, matching `stroke-width: 1.6` in the web loader. */
private const val STROKE_WIDTH = 1.6f

private const val DRAW_MS = 900
private const val FILL_MS = 400
private const val SWELL_MS = 900

/** Pause on the filled feather before telling the app to fade the splash out. */
private const val SETTLE_MS = 150L

/** The web loader's 2.4 s loop, split into its phases, for a launch that is still loading. */
private const val LOOP_HOLD_MS = 600L
private const val LOOP_ERASE_MS = 290
private const val LOOP_DRAW_MS = 910
private const val LOOP_FILL_MS = 600

/**
 * Full-bleed brand splash: the white feather draws in on brand blue, the same animation as the web's
 * `FeatherLoader` (`web/src/components/FeatherLoader.svelte`) minus its pulse ring.
 *
 * Both OS launch screens are plain blue with no mark, so the feather's first appearance is this
 * draw-in rather than a static mark that would blink out and redraw. One draw (outline, then fill)
 * always plays, even when the app is ready sooner, because a signed-in launch resolves in a few
 * hundred ms and would otherwise cut the feather off mid-stroke. If the app is still loading after
 * that, the web's loop (fade out, redraw) repeats until [ready]. [onFinished] then asks `App.kt` to
 * fade the splash off the screen; the feather's one slight swell plays out under that fade.
 *
 * Reduce Motion shows the filled feather and waits for [ready] without moving.
 */
@Composable
fun SplashScreen(
    ready: Boolean,
    onFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = remember { isReduceMotionEnabled() }
    val start = if (reduceMotion) 1f else 0f
    // Visible stretch of the outline as fractions of its length, so the loop can erase from the
    // start (web `stroke-dashoffset` 0 -> -100) after drawing from it (100 -> 0).
    val traceFrom = remember { Animatable(0f) }
    val traceTo = remember { Animatable(start) }
    val fill = remember { Animatable(start) }
    val swell = remember { Animatable(1f) }
    val isReady by rememberUpdatedState(ready)
    val finish by rememberUpdatedState(onFinished)

    LaunchedEffect(Unit) {
        if (!reduceMotion) {
            traceTo.animateTo(1f, tween(DRAW_MS, easing = FastOutSlowInEasing))
            fill.animateTo(1f, tween(FILL_MS, easing = FastOutSlowInEasing))
            while (withTimeoutOrNull(LOOP_HOLD_MS) { snapshotFlow { isReady }.first { it } } == null) {
                coroutineScope {
                    launch { traceFrom.animateTo(1f, tween(LOOP_ERASE_MS)) }
                    fill.animateTo(0f, tween(LOOP_ERASE_MS))
                }
                traceFrom.snapTo(0f)
                traceTo.snapTo(0f)
                traceTo.animateTo(1f, tween(LOOP_DRAW_MS, easing = FastOutSlowInEasing))
                fill.animateTo(1f, tween(LOOP_FILL_MS, easing = FastOutSlowInEasing))
            }
            launch {
                swell.animateTo(SWELL_SCALE, tween(SWELL_MS / 2, easing = FastOutSlowInEasing))
                swell.animateTo(1f, tween(SWELL_MS / 2, easing = FastOutSlowInEasing))
            }
            delay(SETTLE_MS)
        }
        snapshotFlow { isReady }.first { it }
        finish()
    }

    val feather = remember { PathParser().parsePathString(EVENLY_MARK_PATH).toPath() }
    val measure = remember { PathMeasure().apply { setPath(feather, false) } }
    val segment = remember { Path() }

    Box(
        modifier = modifier.fillMaxSize().background(EvenlySplashBlue),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(MarkSize)) {
            val scaleBy = size.minDimension / VIEWPORT
            // Map the mark's 100-unit viewport onto the canvas, scaled about the centre for the swell.
            withTransform({
                scale(swell.value, swell.value, pivot = center)
                scale(scaleBy, scaleBy, pivot = Offset.Zero)
            }) {
                if (fill.value > 0f) drawPath(feather, Color.White, alpha = fill.value)
                if (traceTo.value > traceFrom.value) {
                    val length = measure.length
                    segment.reset()
                    measure.getSegment(traceFrom.value * length, traceTo.value * length, segment, true)
                    drawPath(segment, Color.White, style = Stroke(width = STROKE_WIDTH))
                }
            }
        }
    }
}

@Preview
@Composable
private fun SplashPreview() {
    SplashScreen(ready = false, onFinished = {})
}
