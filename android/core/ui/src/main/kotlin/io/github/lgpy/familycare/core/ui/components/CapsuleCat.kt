package io.github.lgpy.familycare.core.ui.components

import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.lgpy.familycare.core.ui.theme.FamilyCareTheme
import kotlin.math.PI
import kotlin.math.cos

/** Which of the capsule cat's four faces to draw. */
enum class CapsuleCatFace {
    /** Eyes open, "ω" mouth: the loader. */
    Default,

    /** Eyes shut in a smile, hopping: everything is done. */
    Happy,

    /** A frown and a question mark, tilting its head: an empty list. */
    Confused,

    /** Asleep, breathing slowly under a "z z": nothing is due. */
    Asleep,
}

/**
 * The capsule cat, Family Care's mascot: a two-tone pill with cat ears, a
 * tail and front paws, sitting.
 *
 * The geometry is the master drawing in `docs/brand/mascot/` (a 200 × 200
 * viewBox), copied here as path data, so a change to the drawing is made in
 * both places. Every part is drawn in those units and the canvas is scaled to
 * [size].
 *
 * It animates for as long as it's on screen: it bobs, sways its tail, blinks,
 * flicks an ear and taps a paw; [CapsuleCatFace.Happy] hops, [CapsuleCatFace.Confused]
 * tilts its head, [CapsuleCatFace.Asleep] breathes. The pose is a pure function of
 * the time, like Tabbyfin's Mewdusa, so nothing about it is stored. With the
 * system's animations off (animator duration scale 0), and in previews, it
 * holds its rest pose and asks for no frames.
 *
 * It's decorative: the text beside it carries the meaning, so it has no
 * content description.
 */
@Composable
fun CapsuleCat(
    face: CapsuleCatFace,
    modifier: Modifier = Modifier,
    size: Dp = 72.dp,
) {
    val animate = rememberAnimationsEnabled()
    var seconds by remember { mutableFloatStateOf(0f) }
    if (animate) {
        LaunchedEffect(Unit) {
            val start = withFrameNanos { it }
            while (true) {
                withFrameNanos { now -> seconds = ((now - start) / 1e9 % CYCLE).toFloat() }
            }
        }
    }
    Canvas(modifier = modifier.size(size)) {
        val pose = if (animate) Pose.at(face, seconds) else Pose()
        scale(this.size.width / VIEW, this.size.height / VIEW, pivot = Offset.Zero) {
            drawCat(face, pose)
        }
    }
}

/**
 * The capsule cat as a loader, in place of a spinner on a screen that is
 * waiting: the default face, announced to accessibility services as an
 * indeterminate progress bar.
 */
@Composable
fun CapsuleCatLoader(
    modifier: Modifier = Modifier,
    size: Dp = 96.dp,
) {
    CapsuleCat(
        face = CapsuleCatFace.Default,
        size = size,
        modifier = modifier.semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate },
    )
}

@Composable
private fun rememberAnimationsEnabled(): Boolean {
    if (LocalInspectionMode.current) return false
    val resolver = LocalContext.current.contentResolver
    return remember(resolver) {
        Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f
    }
}

private const val VIEW = 200f

/**
 * Seconds after which every motion comes round together, so the clock can
 * wrap without a jump: the least common multiple of all the periods below
 * (0.9, 1.8, 2.4, 2.6, 3, 3.6, 4.2, 5.5 s).
 */
private const val CYCLE = 36036.0

private object Colors {
    val Green = Color(0xFF7CC48A)
    val EarInner = Color(0xFF5B976C)
    val Cream = Color(0xFFF6EBD0)
    val CreamShade = Color(0xFFE6D3A6)
    val Paw = Color(0xFFE2CB98)
    val Toe = Color(0xFFC2A86F)
    val Blush = Color(0xFFF2A7BD)
    val Question = Color(0xFFE07A93)
    val Zzz = Color(0xFF7FB3E6)
    val Seam = Color(0x0F000000)
    val Shine = Color(0x99FFFFFF)
}

private fun path(d: String): Path = PathParser().parsePathString(d).toPath()

/** The drawing's shapes, parsed once. Same data as `docs/brand/mascot/capsule-cat.svg`. */
private object Shapes {
    val tail = path("M142,150 C176,150 182,112 162,104")
    val earLeft = path("M65.4,62.8 Q58,68 57,59.1 L53,24.9 Q52,16 60,20.2 L90,35.8 Q98,40 90.6,45.2 Z")
    val earLeftInner = path("M67.2,53.3 Q63,56 62.3,51.1 L59.7,33.9 Q59,29 63.5,31.2 L80.5,39.8 Q85,42 80.8,44.7 Z")
    val earRight = path("M134.6,62.8 Q142,68 143,59.1 L147,24.9 Q148,16 140,20.2 L110,35.8 Q102,40 109.4,45.2 Z")
    val earRightInner = path("M132.8,53.3 Q137,56 137.7,51.1 L140.3,33.9 Q141,29 136.5,31.2 L119.5,39.8 Q115,42 119.2,44.7 Z")
    val top = path("M50,116 V85 A50,50 0 0 1 150,85 V116 Z")
    val bottom = path("M50,116 V135 A50,50 0 0 0 150,135 V116 Z")
    val toesLeft = path("M76,178 v4 M84,178 v4")
    val toesRight = path("M116,178 v4 M124,178 v4")
    val eyesHappy = path("M70,85 Q78,75 86,85 M114,85 Q122,75 130,85")
    val eyesShut = path("M70,81 Q78,88 86,81 M114,81 Q122,88 130,81")
    val mouthW = path("M92,96 Q96,102 100,96 Q104,102 108,96")
    val mouthFrown = path("M93,101 L99,95 L107,100")
    val question = path("M160,22 C160,12 168,6 177,6 C187,6 194,13 194,21 C194,29 189,33 183,36 C180,38 179,40 179,44")
    val zBig = path("M160,34 H172 L160,46 H172")
    val zSmall = path("M178,14 H186 L178,22 H186")
}

/**
 * Where every moving part is at one moment. Angles in degrees, lengths in
 * drawing units. `Pose()` is the still pose: eyes open, nothing moved, and the
 * sleeping cat's "z z" showing.
 */
private data class Pose(
    val bodyDy: Float = 0f,
    val bodySx: Float = 1f,
    val bodySy: Float = 1f,
    val bodyTilt: Float = 0f,
    val tail: Float = 0f,
    val eyesOpen: Float = 1f,
    val earFlick: Float = 0f,
    val pawTap: Float = 0f,
    val pawsLift: Float = 0f,
    val questionDy: Float = 0f,
    val questionTilt: Float = 0f,
    val zzzAlpha: Float = 1f,
    val zzzDx: Float = 0f,
    val zzzDy: Float = 0f,
) {
    companion object {
        fun at(face: CapsuleCatFace, t: Float): Pose {
            val tailPeriod = when (face) {
                CapsuleCatFace.Happy -> 0.9f
                CapsuleCatFace.Asleep -> 3.6f
                else -> 2.4f
            }
            val tail = -6f + 15f * wave(t, tailPeriod)
            val blink = keyframes(phase(t, 4.2f), 0f to 1f, 0.9f to 1f, 0.93f to 0.1f, 0.96f to 1f, 1f to 1f)
            val flick = keyframes(
                phase(t, 5.5f), 0f to 0f, 0.8f to 0f, 0.84f to -16f, 0.88f to 4f, 0.92f to 0f, 1f to 0f,
            )
            val tap = keyframes(
                phase(t, 3f), 0f to 0f, 0.6f to 0f, 0.66f to -14f, 0.72f to 0f, 0.78f to -14f, 0.84f to 0f, 1f to 0f,
            )
            return when (face) {
                CapsuleCatFace.Default -> bob(t).copy(tail = tail, eyesOpen = blink, earFlick = flick, pawTap = tap)

                CapsuleCatFace.Happy -> {
                    val u = phase(t, 0.9f)
                    Pose(
                        bodyDy = keyframes(u, 0f to 0f, 0.15f to 0f, 0.45f to -16f, 0.75f to 0f, 1f to 0f),
                        bodySx = keyframes(u, 0f to 1.04f, 0.15f to 0.97f, 0.45f to 0.98f, 0.75f to 1.05f, 1f to 1.04f),
                        bodySy = keyframes(u, 0f to 0.96f, 0.15f to 1.04f, 0.45f to 1.03f, 0.75f to 0.95f, 1f to 0.96f),
                        tail = tail,
                        earFlick = flick,
                        pawsLift = -6f * wave(t, 0.9f),
                    )
                }

                CapsuleCatFace.Confused -> {
                    val w = wave(t, 2.6f)
                    Pose(
                        bodyTilt = -5f + 10f * w,
                        tail = tail,
                        eyesOpen = blink,
                        earFlick = flick,
                        pawTap = tap,
                        questionDy = -5f * w,
                        questionTilt = 8f - 14f * w,
                    )
                }

                CapsuleCatFace.Asleep -> {
                    val w = wave(t, 3.6f)
                    val u = phase(t, 3.6f)
                    Pose(
                        bodySx = 1f + 0.025f * w,
                        bodySy = 1f - 0.025f * w,
                        tail = tail,
                        zzzAlpha = keyframes(u, 0f to 0f, 0.3f to 1f, 0.7f to 1f, 1f to 0f),
                        zzzDx = -6f + 10f * u,
                        zzzDy = 8f - 18f * u,
                    )
                }
            }
        }

        private fun bob(t: Float): Pose {
            val w = wave(t, 1.8f)
            return Pose(bodyDy = -5f * w, bodySx = 1f - 0.015f * w, bodySy = 1f + 0.02f * w)
        }
    }
}

/** 0 → 1 → 0 over [period] seconds, eased like CSS ease-in-out; 0 at t = 0. */
private fun wave(t: Float, period: Float): Float = (1f - cos(2f * PI.toFloat() * t / period)) / 2f

private fun phase(t: Float, period: Float): Float = (t % period) / period

/** The value at [u] between (position, value) keyframes, eased between each pair. */
private fun keyframes(u: Float, vararg frames: Pair<Float, Float>): Float {
    for (i in 1 until frames.size) {
        val (p0, v0) = frames[i - 1]
        val (p1, v1) = frames[i]
        if (u <= p1) {
            val x = if (p1 > p0) ((u - p0) / (p1 - p0)).coerceIn(0f, 1f) else 1f
            val eased = x * x * (3f - 2f * x)
            return v0 + (v1 - v0) * eased
        }
    }
    return frames.last().second
}

private fun DrawScope.drawCat(face: CapsuleCatFace, pose: Pose) {
    val round = Stroke(width = 13f, cap = StrokeCap.Round)
    rotate(pose.tail, pivot = Offset(142f, 150f)) {
        drawPath(Shapes.tail, Colors.CreamShade, style = round)
    }

    withTransform({
        translate(0f, pose.bodyDy)
        rotate(pose.bodyTilt, pivot = Offset(100f, 186f))
        scale(pose.bodySx, pose.bodySy, pivot = Offset(100f, 186f))
    }) {
        drawPath(Shapes.earLeft, Colors.Green)
        drawPath(Shapes.earLeftInner, Colors.EarInner)
        rotate(pose.earFlick, pivot = Offset(122f, 62f)) {
            drawPath(Shapes.earRight, Colors.Green)
            drawPath(Shapes.earRightInner, Colors.EarInner)
        }
        drawPath(Shapes.top, Colors.Green)
        drawPath(Shapes.bottom, Colors.Cream)
        drawRect(Colors.Seam, topLeft = Offset(50f, 114.5f), size = Size(100f, 3f))
        drawOval(Colors.Shine, topLeft = Offset(60f, 130f), size = Size(8f, 20f))

        val toes = Stroke(width = 2f, cap = StrokeCap.Round)
        translate(0f, pose.pawsLift) {
            drawOval(Colors.Paw, topLeft = Offset(66f, 167.5f), size = Size(28f, 19f))
            drawPath(Shapes.toesLeft, Colors.Toe, style = toes)
        }
        withTransform({
            translate(0f, pose.pawsLift)
            rotate(pose.pawTap, pivot = Offset(110f, 180f))
        }) {
            drawOval(Colors.Paw, topLeft = Offset(106f, 167.5f), size = Size(28f, 19f))
            drawPath(Shapes.toesRight, Colors.Toe, style = toes)
        }

        drawBlush(Offset(73f, 101f))
        drawBlush(Offset(127f, 101f))
        drawEyes(face, pose.eyesOpen)
        drawMouth(face)
    }

    when (face) {
        CapsuleCatFace.Confused -> withTransform({
            translate(0f, pose.questionDy)
            rotate(pose.questionTilt, pivot = Offset(178f, 40f))
        }) {
            drawPath(Shapes.question, Colors.Question, style = Stroke(width = 7f, cap = StrokeCap.Round))
            drawCircle(Colors.Question, radius = 4.5f, center = Offset(179f, 56f))
        }

        CapsuleCatFace.Asleep -> translate(pose.zzzDx, pose.zzzDy) {
            val z = Stroke(width = 3.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val color = Colors.Zzz.copy(alpha = pose.zzzAlpha)
            drawPath(Shapes.zBig, color, style = z)
            drawPath(Shapes.zSmall, color, style = z)
        }

        else -> Unit
    }
}

/** A soft elliptical blush (12 × 6.5), drawn as a radial gradient squashed vertically. */
private fun DrawScope.drawBlush(center: Offset) {
    scale(1f, 6.5f / 12f, pivot = center) {
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Colors.Blush.copy(alpha = 0.95f), Colors.Blush.copy(alpha = 0f)),
                center = center,
                radius = 12f,
            ),
            radius = 12f,
            center = center,
        )
    }
}

private fun DrawScope.drawEyes(face: CapsuleCatFace, open: Float) {
    val line = Stroke(width = 4.5f, cap = StrokeCap.Round)
    when (face) {
        CapsuleCatFace.Happy -> drawPath(Shapes.eyesHappy, Color.White, style = line)
        CapsuleCatFace.Asleep -> drawPath(Shapes.eyesShut, Color.White, style = line)
        CapsuleCatFace.Default, CapsuleCatFace.Confused -> {
            val rightY = if (face == CapsuleCatFace.Confused) 79f else 82f
            scale(1f, open, pivot = Offset(100f, 82f)) {
                drawCircle(Color.White, radius = 10f, center = Offset(78f, 82f))
                drawCircle(Color.White, radius = 10f, center = Offset(122f, rightY))
            }
        }
    }
}

private fun DrawScope.drawMouth(face: CapsuleCatFace) {
    val line = Stroke(width = 3.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    when (face) {
        CapsuleCatFace.Confused -> drawPath(Shapes.mouthFrown, Color.White, style = line)
        CapsuleCatFace.Asleep -> drawCircle(Color.White, radius = 3f, center = Offset(100f, 98f))
        else -> drawPath(Shapes.mouthW, Color.White, style = line)
    }
}

@ScalePreviews
@Composable
private fun CapsuleCatPreview() {
    FamilyCareTheme(dynamicColor = false) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Row(
                modifier = Modifier.padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CapsuleCatFace.entries.forEach { CapsuleCat(face = it) }
            }
        }
    }
}
