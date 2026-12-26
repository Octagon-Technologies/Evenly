package app.splitevenly.ui.screen.auth

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import app.splitevenly.ui.components.EvenlyMark
import app.splitevenly.ui.screen.EvenlySplashBlue
import evenly.shared.generated.resources.Res
import evenly.shared.generated.resources.app_name
import evenly.shared.generated.resources.sign_in_scene
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import kotlin.math.PI
import kotlin.math.sin

/** One step lighter than [EvenlySplashBlue]: the hill behind the friends. */
private val HillBlue = Color(0xFF4C74EA)

/** The mock's phone width. Horizontal wave positions are authored against it and stretched to fit. */
private const val DESIGN_WIDTH = 393f

/** Height the art needs below the status bar at full size. */
private const val DESIGN_HEIGHT = 535f

/** Below this scale the faces are unreadable (a phone on its side), so only the feather is drawn. */
private const val MIN_SCENE_SCALE = 0.45f

/** Keeps the art from ballooning on an iPad. */
private const val MAX_SCALE = 1.4f

/**
 * The blue top of the sign-in screen: feather, then friends over the things they share, ending in a
 * wave. It starts on the splash's exact blue so the splash fades into it with no colour change.
 *
 * Everything is placed up from the bottom wave and scaled as one, so a short phone gets a smaller
 * picture instead of a cropped one. The mock is `design/brainstorm/sign-in-hero-f2.html`.
 */
@Composable
internal fun SignInHero(modifier: Modifier = Modifier) {
    val statusBar = with(LocalDensity.current) { WindowInsets.statusBars.getTop(this).toDp() }
    BoxWithConstraints(modifier) {
        val room = (maxHeight - statusBar).coerceAtLeast(0.dp)
        val scale = minOf(maxWidth.value / DESIGN_WIDTH, room.value / DESIGN_HEIGHT, MAX_SCALE)
        val showScene = scale >= MIN_SCENE_SCALE
        val shore = maxHeight - 82.dp * scale
        val ground = shore - 72.dp * scale
        val sceneHeight = SceneHeight * scale
        val markSpace = (if (showScene) ground - sceneHeight else shore) - statusBar
        val mark = if (showScene) 104.dp * scale else min(104.dp, markSpace.coerceAtLeast(0.dp) * 0.7f)

        Box(Modifier.fillMaxSize().waves(shore, ground, scale, showScene))
        Icon(
            imageVector = EvenlyMark,
            contentDescription = stringResource(Res.string.app_name),
            tint = Color.White,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .offset(y = statusBar + (markSpace * (if (showScene) 0.43f else 0.5f) - mark / 2))
                .size(mark),
        )
        if (showScene) {
            Image(
                painter = painterResource(Res.drawable.sign_in_scene),
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .offset(y = ground - sceneHeight)
                    .size(SceneWidth * scale, sceneHeight),
            )
        }
    }
}

/** 85% of the scene drawable's own size, which leaves the feather the most prominent thing. */
private val SceneWidth = 334.dp
private val SceneHeight = 209.dp

private fun Modifier.waves(shore: Dp, ground: Dp, scale: Float, showScene: Boolean): Modifier =
    drawWithCache {
        val unit = scale * density
        val stretch = size.width / DESIGN_WIDTH
        val shoreY = shore.toPx()
        val groundY = ground.toPx()

        val sea = wave(size) { x -> shoreY + unit * (12f * swell(x, 460f, 2.4f) + 5f * swell(x, 230f, 0.3f)) }
        val groundLine = wave(size) { x -> groundY + unit * (2.5f * swell(x, 420f, 0.8f) + 1.2f * swell(x, 150f, 0f)) }
        val blue = Path().apply {
            addPath(sea)
            lineTo(size.width, 0f)
            lineTo(0f, 0f)
            close()
        }
        // The hill's outline, as offsets from the ground line. Its bottom is hidden by clipping to the sea.
        val hill = Path().apply {
            fun x(v: Float) = v * stretch
            fun y(v: Float) = groundY + (v - 378f) * unit
            moveTo(x(-20f), y(262f))
            cubicTo(x(40f), y(226f), x(78f), y(250f), x(128f), y(190f))
            cubicTo(x(182f), y(126f), x(262f), y(150f), x(300f), y(190f))
            cubicTo(x(340f), y(230f), x(420f), y(196f), x(424f), y(280f))
            lineTo(x(424f), size.height)
            lineTo(x(-20f), size.height)
            close()
        }
        val hillAboveSea = Path.combine(PathOperation.Intersect, hill, blue)
        val stroke = Stroke(width = 3.3f * unit, cap = StrokeCap.Round)
        onDrawBehind {
            drawPath(blue, EvenlySplashBlue)
            if (showScene) {
                drawPath(hillAboveSea, HillBlue)
                drawPath(groundLine, Color.White, style = stroke)
            }
        }
    }

private fun swell(x: Float, period: Float, phase: Float): Float = sin(2 * PI.toFloat() * x / period + phase)

/** Left-to-right line across [size], with [y] given the horizontal position in design units. */
private fun wave(size: Size, y: (Float) -> Float): Path =
    Path().apply {
        moveTo(0f, y(0f))
        for (i in 1..WAVE_STEPS) {
            val t = i / WAVE_STEPS.toFloat()
            lineTo(size.width * t, y(DESIGN_WIDTH * t))
        }
    }

private const val WAVE_STEPS = 96
