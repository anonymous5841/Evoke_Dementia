package com.example.evoke.ui

import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.example.evoke.ui.theme.AppTheme
import com.example.evoke.ui.theme.BlueTheme
import com.example.evoke.ui.theme.GreenTheme
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.fillMaxWidth  // already added
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
// ─────────────────────────────────────────────────────────────────────────────
// Stages (labels match the design reference; move to strings.xml for translation)
// ─────────────────────────────────────────────────────────────────────────────
enum class LoadingStage(val label: String) {
    GettingReady("Getting ready"),     // fetching data
    ClearingSound("Clearing sound"),   // filtering voice
    WritingDown("Writing down"),       // transcribing
    KeyPoints("Key points")            // summarizing
}

// Fixed (theme independent) character colours
private val Skin = Color(0xFFF1BE96)
private val Hair = Color(0xFFBDBDBD)
private val Cardigan = Color(0xFFDB8089)
private val NeedleWood = Color(0xFFA9714B)
private val NeedleKnob = Color(0xFFE8A53A)
private val FaceInk = Color(0xFF5A3426)
private val HeartPink = Color(0xFFE58C9B)

// ─────────────────────────────────────────────────────────────────────────────
// Full loading screen: white background, character, label, step dots
// ─────────────────────────────────────────────────────────────────────────────
@Composable
fun LoadingScreen(
    stage: LoadingStage,
    modifier: Modifier = Modifier,
    label: String = stage.label,   // caller can override the text
    showLabel: Boolean = true,
    showDots: Boolean = true
) {
    val c = AppTheme.colors
    val step = stage.ordinal + 1

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(c.background)
            .padding(24.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = "$label, step $step of 4"
                liveRegion = LiveRegionMode.Polite
            },
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        BoxWithConstraints(
            modifier = Modifier.weight(1f, fill = false).fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            val loaderSize = minOf(maxWidth, maxHeight, 280.dp)
            KnittingLoader(stage = stage, modifier = Modifier.size(loaderSize))
        }

        if (showLabel) {
            Spacer(Modifier.height(24.dp))

            AnimatedContent(
                targetState = label,
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center,
                transitionSpec = {
                    (fadeIn(tween(450, delayMillis = 120, easing = LinearOutSlowInEasing)) +
                            slideInVertically(tween(450, delayMillis = 120, easing = FastOutSlowInEasing)) { it / 3 }) togetherWith
                            (fadeOut(tween(300, easing = FastOutLinearInEasing)) +
                                    slideOutVertically(tween(300, easing = FastOutLinearInEasing)) { -it / 3 })
                },
                label = "stageLabel"
            ) { text ->
                Text(
                    text = text,
                    fontSize = 30.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = c.pagesText,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        if (showDots) {
            Spacer(Modifier.height(if (showLabel) 20.dp else 24.dp))
            StageDots(currentIndex = stage.ordinal)
        }
    }
}

@Composable
private fun StageDots(currentIndex: Int) {
    val c = AppTheme.colors
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        repeat(4) { i ->
            val color by animateColorAsState(
                targetValue = if (i <= currentIndex) c.pagesText else c.selectedLangBtn,
                label = "dot$i"
            )
            Box(
                Modifier
                    .size(14.dp)
                    .clip(CircleShape)
                    .background(color)
            )
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// The character. Drawn in a 200 x 200 design space and scaled to fit.
// ─────────────────────────────────────────────────────────────────────────────
@Composable
fun KnittingLoader(stage: LoadingStage, modifier: Modifier = Modifier) {
    val c = AppTheme.colors
    val reduceMotion = rememberReduceMotion()
    val index = stage.ordinal

    val smooth: AnimationSpec<Float> =
        if (reduceMotion) snap() else tween(durationMillis = 900, easing = FastOutSlowInEasing)
    val bouncy: AnimationSpec<Float> =
        if (reduceMotion) snap()
        else spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow)

    // States are read inside the draw block, so only drawing is redone per frame
    val hangLength = animateFloatAsState(
        targetValue = when (index) { 0 -> 0f; 1 -> 14f; else -> 40f },
        animationSpec = smooth, label = "hang"
    )
    val eyesClosed = animateFloatAsState(
        targetValue = if (index in 1..2) 1f else 0f,
        animationSpec = smooth, label = "eyes"
    )
    val held = animateFloatAsState(
        targetValue = if (index == 3) 1f else 0f,
        animationSpec = smooth, label = "held"
    )
    val heart = animateFloatAsState(
        targetValue = if (index == 3) 1f else 0f,
        animationSpec = bouncy, label = "heart"
    )
    val wiggle = rememberInfiniteTransition(label = "knit").animateFloat(
        initialValue = -4f,
        targetValue = 4f,
        animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Reverse),
        label = "wiggle"
    )

// Theme-driven colours: lighter, softer yarn and scarf
    val ballColor   = c.scarfStripe.copy(alpha = 0.85f)      // unchanged, you like it
    val threadColor = c.staticwave
    val ballLine    = c.selectedLangBtn
    val stripeA     = c.staticwave          // mid tone, matches the ball
    val stripeB = c.scarfStripe

    // Paths built once
    val bodyPath = remember {
        Path().apply {
            moveTo(52f, 200f)
            cubicTo(52f, 125f, 72f, 100f, 100f, 100f)
            cubicTo(128f, 100f, 148f, 125f, 148f, 200f)
            close()
        }
    }
    val threadPath = remember {
        Path().apply {
            moveTo(44f, 172f)
            quadraticBezierTo(70f, 188f, 100f, 150f)
        }
    }
    val heartPath = remember {
        Path().apply {
            moveTo(0f, 0.35f)
            cubicTo(-0.65f, -0.1f, -0.4f, -0.65f, 0f, -0.25f)
            cubicTo(0.4f, -0.65f, 0.65f, -0.1f, 0f, 0.35f)
            close()
        }
    }

    Canvas(modifier = modifier.aspectRatio(1f)) {
        val s = size.minDimension / 200f
        scale(s, s, pivot = Offset.Zero) {

            // Yarn ball
            drawCircle(ballColor, radius = 22f, center = Offset(30f, 170f))
            val line = ballLine
            drawArc(line, 15f, 150f, false, Offset(10f, 160f), Size(40f, 16f), style = Stroke(2.5f, cap = StrokeCap.Round))
            drawArc(line, 15f, 150f, false, Offset(10f, 168f), Size(40f, 16f), style = Stroke(2.5f, cap = StrokeCap.Round))

            // Cardigan
            drawPath(bodyPath, Cardigan)

            // Thread from ball to needles
            if (held.value < 1f) {
                drawPath(
                    threadPath,
                    threadColor.copy(alpha = 1f - held.value),
                    style = Stroke(3f, cap = StrokeCap.Round)
                )
            }

            // Head, hair, bun
            drawCircle(Hair, 11f, Offset(100f, 34f))
            drawCircle(Hair, 26f, Offset(100f, 64f))
            drawCircle(Skin, 22f, Offset(100f, 72f))

            // Eyes: open dots fade into closed happy arcs
            val closed = eyesClosed.value
            val open = 1f - closed
            if (open > 0.01f) {
                drawCircle(FaceInk.copy(alpha = open), 2.8f, Offset(91f, 70f))
                drawCircle(FaceInk.copy(alpha = open), 2.8f, Offset(109f, 70f))
            }
            if (closed > 0.01f) {
                val eye = FaceInk.copy(alpha = closed)
                val st = Stroke(2.5f, cap = StrokeCap.Round)
                drawArc(eye, 20f, 140f, false, Offset(86f, 66f), Size(10f, 7f), style = st)
                drawArc(eye, 20f, 140f, false, Offset(104f, 66f), Size(10f, 7f), style = st)
            }

            // Smile grows at the end
            val smileW = lerp(14f, 22f, held.value)
            drawArc(
                FaceInk, 20f, 140f, false,
                Offset(100f - smileW / 2f, 76f), Size(smileW, 12f),
                style = Stroke(2.5f, cap = StrokeCap.Round)
            )

            // Scarf hanging from the needles (stages 1 to 3)
            val len = hangLength.value
            val hangAlpha = 1f - held.value
            if (len > 0.5f && hangAlpha > 0.01f) {
                clipRect(left = 82f, top = 158f, right = 118f, bottom = 158f + len) {
                    for (i in 0..6) {
                        drawRect(
                            color = (if (i % 2 == 0) stripeA else stripeB).copy(alpha = hangAlpha),
                            topLeft = Offset(82f, 158f + i * 8f),
                            size = Size(36f, 8f)
                        )
                    }
                }
            }

            // Needles with a gentle wiggle
            if (hangAlpha > 0.01f) {
                val deg = if (reduceMotion) 0f else wiggle.value
                rotate(deg, pivot = Offset(100f, 150f)) {
                    val w = NeedleWood.copy(alpha = hangAlpha)
                    drawLine(w, Offset(82f, 132f), Offset(118f, 170f), 5f, StrokeCap.Round)
                    drawLine(w, Offset(118f, 132f), Offset(82f, 170f), 5f, StrokeCap.Round)
                    drawCircle(NeedleKnob.copy(alpha = hangAlpha), 4.5f, Offset(82f, 132f))
                    drawCircle(NeedleKnob.copy(alpha = hangAlpha), 4.5f, Offset(118f, 132f))
                }
            }

            // Scarf held up with both hands (stage 4)
            val h = held.value
            if (h > 0.01f) {
                val fullW = 126f
                val w = fullW * h
                val left = 100f - w / 2f
                clipRect(left = left, top = 128f, right = left + w, bottom = 154f) {
                    val seg = fullW / 9f
                    for (i in 0..8) {
                        drawRect(
                            color = if (i % 2 == 0) stripeA else stripeB,
                            topLeft = Offset(100f - fullW / 2f + i * seg, 128f),
                            size = Size(seg, 26f)
                        )
                    }
                }
                drawCircle(Skin, 8f, Offset(left, 141f))
                drawCircle(Skin, 8f, Offset(left + w, 141f))
            }

            // Heart pops in
            val hs = heart.value
            if (hs > 0.01f) {
                translate(left = 166f, top = 40f) {
                    scale(36f * hs, pivot = Offset.Zero) {
                        drawPath(heartPath, HeartPink)
                    }
                }
            }
        }
    }
}

// Honour the system "remove animations" setting
@Composable
private fun rememberReduceMotion(): Boolean {
    val context = LocalContext.current
    return remember {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) == 0f
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Previews: auto-cycles through the four stages
// ─────────────────────────────────────────────────────────────────────────────
@Composable
public fun LoadingDemo() {
    var i by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(2500)
            i = (i + 1) % 4
        }
    }
    LoadingScreen(stage = LoadingStage.entries[i])
}

//for passing you own text
/*
    var i by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(2500)
            i = (i + 1) % 4
        }
    }

    val stage = LoadingStage.entries[i]   // define it first so `when` can use it

    LoadingScreen(
        stage = stage,
        label = when (stage) {
            LoadingStage.GettingReady -> "not now"
            LoadingStage.ClearingSound -> "yes"
            LoadingStage.WritingDown -> "writing"
            LoadingStage.KeyPoints -> "done"
        },
        showDots = false
    )
 */
@Preview(showBackground = true, backgroundColor = 0xFFFFFFFF, widthDp = 360, heightDp = 640)
@Composable
private fun GreenLoadingPreview() = GreenTheme { LoadingDemo() }

@Preview(showBackground = true, backgroundColor = 0xFFFFFFFF, widthDp = 360, heightDp = 640)
@Composable
private fun BlueLoadingPreview() = BlueTheme { LoadingDemo() }

@Preview(showBackground = true, backgroundColor = 0xFFFFFFFF, widthDp = 360, heightDp = 640)
@Composable
private fun GreenFinalStagePreview() = GreenTheme { LoadingScreen(LoadingStage.KeyPoints) }