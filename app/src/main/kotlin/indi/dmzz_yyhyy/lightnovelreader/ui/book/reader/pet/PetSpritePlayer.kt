package indi.dmzz_yyhyy.lightnovelreader.ui.book.reader.pet

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import indi.dmzz_yyhyy.lightnovelreader.data.pet.PetSpriteAnim
import indi.dmzz_yyhyy.lightnovelreader.data.pet.PetStartledMarkers
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Plays a frame-exact WebP sprite-atlas animation in a loop or range.
 */
@Composable
fun SpriteAnimPlayer(
    anim: PetSpriteAnim,
    modifier: Modifier = Modifier,
    startStep: Int = 0,
    endStep: Int = anim.meta.timeline.lastIndex,
    loop: Boolean = true,
    breathingAmp: Float = 0.015f,
    onStepChanged: ((Int) -> Unit)? = null,
    onCompleted: (() -> Unit)? = null
) {
    val timeline = anim.meta.timeline
    val safeStart = startStep.coerceIn(0, timeline.lastIndex.coerceAtLeast(0))
    val safeEnd = endStep.coerceIn(safeStart, timeline.lastIndex.coerceAtLeast(0))
    var stepIndex by remember(anim.meta.file, safeStart, safeEnd, loop) { mutableIntStateOf(safeStart) }
    var breathPhase by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(anim.meta.file, safeStart, safeEnd, loop) {
        if (timeline.isEmpty()) return@LaunchedEffect
        var cur = safeStart
        while (true) {
            stepIndex = cur
            onStepChanged?.invoke(cur)
            val durMs = timeline[cur].d.coerceAtLeast(24).toLong()
            delay(durMs)
            if (cur < safeEnd) {
                cur++
            } else if (loop) {
                cur = safeStart
            } else {
                onCompleted?.invoke()
                break
            }
        }
    }

    LaunchedEffect(breathingAmp) {
        if (breathingAmp <= 0f) return@LaunchedEffect
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                val dt = if (last == 0L) 0.016f else ((now - last) / 1_000_000_000f).coerceIn(0.004f, 0.05f)
                last = now
                breathPhase += dt * 2.4f
            }
        }
    }

    Canvas(modifier = modifier) {
        if (timeline.isEmpty()) return@Canvas
        val tileIdx = timeline[stepIndex.coerceIn(0, timeline.lastIndex)].t
        val b = sin(breathPhase) * breathingAmp
        withTransform({
            scale(1f - b * 0.6f, 1f + b, pivot = Offset(size.width * 0.5f, size.height))
        }) {
            drawSpriteTile(anim, tileIdx, alpha = 1f)
        }
    }
}

/**
 * Pixel-aligned silky transition between SLEEP (GIF 5) and STARTLED (GIF 4):
 * - Waking up: 85ms pixel-locked crossfade from closed-eye sleep into drowsy half-open frame,
 *   immediately snapping into the exact wide-eyed startled burst with squash-stretch jump + `!` mark!
 * - Returning to sleep: plays drowsy tail frames of startled, then 220ms pixel-locked crossfade
 *   back into peaceful closed-eye sleep.
 */
@Composable
fun SleepStartledTransitionView(
    sleepAnim: PetSpriteAnim,
    startledAnim: PetSpriteAnim,
    markers: PetStartledMarkers,
    lastSleepStep: Int,
    wakingUp: Boolean,
    modifier: Modifier = Modifier,
    onTransitionFinished: () -> Unit
) {
    var elapsedSec by remember(wakingUp) { mutableFloatStateOf(0f) }
    var activeStartledStep by remember(wakingUp) {
        mutableIntStateOf(
            if (wakingUp) markers.preWakeStep else markers.drowsyReturnStep
        )
    }

    LaunchedEffect(wakingUp) {
        val timeline = startledAnim.meta.timeline
        if (timeline.isEmpty()) {
            onTransitionFinished()
            return@LaunchedEffect
        }
        var lastNanos = 0L
        if (wakingUp) {
            // Phase 1: 0..0.085s ultra-fast pixel-locked dissolve from sleep -> preWakeStep
            // Phase 2: 0.085s..1.05s wide-eyed startled burst (burstStartStep .. drowsyReturnStep - 1)
            val burstStart = markers.burstStartStep.coerceIn(0, timeline.lastIndex)
            val burstEnd = (markers.drowsyReturnStep - 1).coerceIn(burstStart, timeline.lastIndex)
            var curStep = burstStart
            var stepAcc = 0f
            while (elapsedSec < 1.08f) {
                withFrameNanos { now ->
                    val dt = if (lastNanos == 0L) 0.016f else ((now - lastNanos) / 1_000_000_000f).coerceIn(0.004f, 0.05f)
                    lastNanos = now
                    elapsedSec += dt
                    if (elapsedSec < 0.085f) {
                        activeStartledStep = markers.preWakeStep.coerceIn(0, timeline.lastIndex)
                    } else {
                        stepAcc += dt * 1000f
                        val stepDur = timeline[curStep].d.coerceAtLeast(24).toFloat()
                        if (stepAcc >= stepDur && curStep < burstEnd) {
                            stepAcc -= stepDur
                            curStep++
                        }
                        activeStartledStep = curStep
                    }
                }
            }
            onTransitionFinished()
        } else {
            // Returning to sleep: play drowsy tail frames (drowsyReturnStep..last) then 0.24s dissolve into sleep
            val tailStart = markers.drowsyReturnStep.coerceIn(0, timeline.lastIndex)
            var curStep = tailStart
            var stepAcc = 0f
            var tailDone = false
            var fadeSec = 0f
            while (fadeSec < 0.24f) {
                withFrameNanos { now ->
                    val dt = if (lastNanos == 0L) 0.016f else ((now - lastNanos) / 1_000_000_000f).coerceIn(0.004f, 0.05f)
                    lastNanos = now
                    elapsedSec += dt
                    if (!tailDone) {
                        activeStartledStep = curStep
                        stepAcc += dt * 1000f
                        val stepDur = timeline[curStep].d.coerceAtLeast(24).toFloat()
                        if (stepAcc >= stepDur) {
                            stepAcc -= stepDur
                            if (curStep < timeline.lastIndex) curStep++ else tailDone = true
                        }
                    } else {
                        fadeSec += dt
                    }
                }
            }
            onTransitionFinished()
        }
    }

    Canvas(modifier = modifier) {
        val sleepTimeline = sleepAnim.meta.timeline
        val startledTimeline = startledAnim.meta.timeline
        if (sleepTimeline.isEmpty() || startledTimeline.isEmpty()) return@Canvas

        val sleepTile = sleepTimeline[lastSleepStep.coerceIn(0, sleepTimeline.lastIndex)].t
        val startledTile = startledTimeline[activeStartledStep.coerceIn(0, startledTimeline.lastIndex)].t

        if (wakingUp) {
            // Anticipation squash (0..0.085s) -> spring startled jump (0.085..0.42s) -> settle
            val sx: Float
            val sy: Float
            val ty: Float
            val startledAlpha: Float
            if (elapsedSec < 0.085f) {
                val u = (elapsedSec / 0.085f).coerceIn(0f, 1f)
                sx = 1f + 0.07f * u
                sy = 1f - 0.09f * u
                ty = 3f * u
                startledAlpha = u
            } else {
                val u = ((elapsedSec - 0.085f) / 0.36f).coerceIn(0f, 1f)
                val bounce = sin(u * PI.toFloat()) * (1f - u * 0.45f)
                sx = 1f - 0.07f * bounce
                sy = 1f + 0.10f * bounce
                ty = -size.height * 0.13f * bounce
                startledAlpha = 1f
            }

            withTransform({
                translate(0f, ty)
                scale(sx, sy, pivot = Offset(size.width * 0.5f, size.height * 0.92f))
            }) {
                if (startledAlpha < 1f) {
                    drawSpriteTile(sleepAnim, sleepTile, alpha = 1f - startledAlpha)
                }
                drawSpriteTile(startledAnim, startledTile, alpha = startledAlpha)
            }
        } else {
            // Returning to sleep: gentle yawn droop + pixel-aligned fade to closed eyes
            val tailTotal = startledTimeline.drop(markers.drowsyReturnStep.coerceIn(0, startledTimeline.lastIndex))
                .sumOf { it.d } / 1000f
            val fadeProgress = ((elapsedSec - tailTotal) / 0.24f).coerceIn(0f, 1f)
            drawSpriteTile(startledAnim, startledTile, alpha = 1f - fadeProgress)
            if (fadeProgress > 0f) {
                drawSpriteTile(sleepAnim, sleepTile, alpha = fadeProgress)
            }
        }
    }
}

enum class StaticMotionStyle {
    BREATHE,
    PILLOW_GRUMPY,
    POUT_STEAM,
    CHEW_MELON,
    HAPPY_BOUNCE,
    BONK_FLASH,
    SIGN_SWAY
}

/**
 * Renders any transparent static Chibi sticker with lively 60fps procedural micro-motion
 * (breathing, grumpy pillow shiver, steam puff particles, melon chewing bounce, etc.).
 */
@Composable
fun AnimatedStickerView(
    bitmap: ImageBitmap,
    motion: StaticMotionStyle,
    modifier: Modifier = Modifier,
    signOverlayText: String? = null
) {
    var timeSec by remember(motion) { mutableFloatStateOf(0f) }

    LaunchedEffect(motion) {
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                val dt = if (last == 0L) 0.016f else ((now - last) / 1_000_000_000f).coerceIn(0.004f, 0.05f)
                last = now
                timeSec += dt
            }
        }
    }

    BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
        val boxW = maxWidth
        val boxH = maxHeight

        Canvas(modifier = Modifier.fillMaxSize()) {
            val scaleFit = minOf(size.width / bitmap.width, size.height / bitmap.height)
            val drawW = (bitmap.width * scaleFit).roundToInt().coerceAtLeast(1)
            val drawH = (bitmap.height * scaleFit).roundToInt().coerceAtLeast(1)
            val ox = ((size.width - drawW) * 0.5f).roundToInt()
            val oy = ((size.height - drawH) * 0.5f).roundToInt()

            var tx = 0f
            var ty = 0f
            var rot = 0f
            var sx = 1f
            var sy = 1f

            when (motion) {
                StaticMotionStyle.BREATHE -> {
                    val b = sin(timeSec * 2.6f)
                    sx = 1f - b * 0.015f
                    sy = 1f + b * 0.018f
                }
                StaticMotionStyle.PILLOW_GRUMPY -> {
                    // Angry tremor + grumpy pillow shake
                    val burst = if ((timeSec % 1.4f) < 0.35f) 1f else 0.25f
                    tx = sin(timeSec * 36f) * 2.2f * burst
                    rot = sin(timeSec * 12f) * 2.6f * burst
                    val b = sin(timeSec * 4.2f)
                    sx = 1f + b * 0.025f
                    sy = 1f - b * 0.02f
                }
                StaticMotionStyle.POUT_STEAM -> {
                    val puff = sin(timeSec * 3.4f)
                    tx = sin(timeSec * 22f) * 0.9f
                    sx = 1f + puff * 0.032f
                    sy = 1f - puff * 0.025f
                }
                StaticMotionStyle.CHEW_MELON -> {
                    val chew = sin(timeSec * 11f)
                    sx = 1f + chew * 0.035f
                    sy = 1f - chew * 0.032f
                    ty = -kotlin.math.abs(chew) * 2.5f
                }
                StaticMotionStyle.HAPPY_BOUNCE -> {
                    val hop = kotlin.math.abs(sin(timeSec * 6.5f))
                    ty = -hop * size.height * 0.09f
                    rot = sin(timeSec * 6.5f) * 4.5f
                    sx = 1f - hop * 0.04f
                    sy = 1f + hop * 0.05f
                }
                StaticMotionStyle.BONK_FLASH -> {
                    val j = sin(timeSec * 42f)
                    tx = j * 3.2f
                    rot = j * 4.0f
                    sx = 1.04f
                    sy = 0.96f
                }
                StaticMotionStyle.SIGN_SWAY -> {
                    rot = sin(timeSec * 2.6f) * 2.8f
                    val b = sin(timeSec * 3.2f)
                    sx = 1f - b * 0.015f
                    sy = 1f + b * 0.018f
                }
            }

            withTransform({
                translate(tx, ty)
                rotate(rot, pivot = Offset(size.width * 0.5f, size.height * 0.85f))
                scale(sx, sy, pivot = Offset(size.width * 0.5f, size.height * 0.92f))
            }) {
                drawImage(
                    image = bitmap,
                    srcOffset = IntOffset.Zero,
                    srcSize = IntSize(bitmap.width, bitmap.height),
                    dstOffset = IntOffset(ox, oy),
                    dstSize = IntSize(drawW, drawH),
                    filterQuality = FilterQuality.High
                )
            }

            // Animated warm-white steam puff cloud floating up when pouting (pops crisply on BOTH dark & light themes!)
            if (motion == StaticMotionStyle.POUT_STEAM) {
                drawPoutSteamCloud(timeSec)
            }
        }

        // Dynamic custom text centered cleanly inside the blank pink pillow sign!
        if (!signOverlayText.isNullOrBlank()) {
            val scaleFit = minOf(boxW.value / bitmap.width, boxH.value / bitmap.height)
            val dispW = bitmap.width * scaleFit
            val dispH = bitmap.height * scaleFit
            val padLeft = (boxW.value - dispW) * 0.5f
            val padTop = (boxH.value - dispH) * 0.5f

            val signLeft = padLeft + dispW * 0.30f
            val signTop = padTop + dispH * 0.59f
            val signW = dispW * 0.40f
            val signH = dispH * 0.21f
            val fontSizeSp = when {
                signOverlayText.length <= 3 -> (signH * 0.52f).coerceIn(9f, 15f)
                signOverlayText.length <= 6 -> (signH * 0.42f).coerceIn(8f, 12.5f)
                else -> (signH * 0.34f).coerceIn(7.5f, 10.5f)
            }
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .offset(
                        x = androidx.compose.ui.unit.Dp(signLeft),
                        y = androidx.compose.ui.unit.Dp(signTop)
                    )
                    .size(
                        width = androidx.compose.ui.unit.Dp(signW),
                        height = androidx.compose.ui.unit.Dp(signH)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = signOverlayText,
                    color = Color(0xFFC83E59),
                    fontSize = fontSizeSp.sp,
                    fontWeight = FontWeight.ExtraBold,
                    lineHeight = (fontSizeSp * 1.12f).sp,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

private fun DrawScope.drawSpriteTile(
    anim: PetSpriteAnim,
    tileIdx: Int,
    alpha: Float
) {
    val meta = anim.meta
    val fs = meta.frameSize
    val col = tileIdx % meta.cols
    val row = tileIdx / meta.cols
    val dstSide = minOf(size.width, size.height).roundToInt().coerceAtLeast(1)
    val ox = ((size.width - dstSide) * 0.5f).roundToInt()
    val oy = ((size.height - dstSide) * 0.5f).roundToInt()

    drawImage(
        image = anim.bitmap,
        srcOffset = IntOffset(col * fs, row * fs),
        srcSize = IntSize(fs, fs),
        dstOffset = IntOffset(ox, oy),
        dstSize = IntSize(dstSide, dstSide),
        alpha = alpha.coerceIn(0f, 1f),
        filterQuality = FilterQuality.High
    )
}

private fun DrawScope.drawPoutSteamCloud(t: Float) {
    val cycle = (t * 0.9f) % 1f
    val alpha = (1f - cycle).coerceIn(0f, 1f) * 0.92f
    val rise = cycle * size.height * 0.16f
    val base = Offset(size.width * 0.22f - cycle * size.width * 0.05f, size.height * 0.22f - rise)
    val r = size.width * (0.042f + cycle * 0.022f)
    val outline = Color(0xFF2B2022).copy(alpha = alpha)
    val fill = Color(0xFFFDF8FA).copy(alpha = alpha)

    val puffs = listOf(
        Offset(base.x, base.y),
        Offset(base.x - r * 0.85f, base.y + r * 0.35f),
        Offset(base.x + r * 0.78f, base.y + r * 0.28f)
    )
    puffs.forEach { c ->
        drawCircle(color = outline, radius = r * 1.18f, center = c)
    }
    puffs.forEach { c ->
        drawCircle(color = fill, radius = r * 0.92f, center = c)
    }
}
