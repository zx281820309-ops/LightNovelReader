package indi.dmzz_yyhyy.lightnovelreader.ui.book.reader.pet

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import indi.dmzz_yyhyy.lightnovelreader.data.pet.PetRigAssets
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

enum class RigFace {
    HAPPY,
    POUT,
    BONK
}

enum class RigClip {
    IDLE_HAPPY,
    WALK_HAPPY,
    WALK_ANGRY,
    BONK_TEXT,
    POUT_STOMP
}

data class PetRigPose(
    val face: RigFace = RigFace.HAPPY,
    val rootX: Float = 0f,
    val rootY: Float = 0f,
    val bodyDeg: Float = 0f,
    val headDeg: Float = 0f,
    val ahogeDeg: Float = 0f,
    val hairLeftDeg: Float = 0f,
    val hairRightDeg: Float = 0f,
    val backHairDeg: Float = 0f,
    val armLeftDeg: Float = -14f,
    val armRightDeg: Float = 14f,
    val legLeftDeg: Float = 0f,
    val legRightDeg: Float = 0f,
    val scaleX: Float = 1f,
    val scaleY: Float = 1f
)

private class Spring1D(
    private val stiffness: Float,
    private val damping: Float
) {
    var value: Float = 0f
    private var velocity: Float = 0f

    fun step(target: Float, dt: Float): Float {
        val clampedDt = dt.coerceIn(0.001f, 0.04f)
        val force = (target - value) * stiffness
        velocity = (velocity + force * clampedDt) * (1f - damping * clampedDt).coerceAtLeast(0f)
        value += velocity * clampedDt
        return value
    }

    fun impulse(deltaVelocity: Float) {
        velocity += deltaVelocity
    }
}

/**
 * Real-time 60fps 9-bone 2D skeletal rig for the Chibi companion pet,
 * complete with damped spring secondary physics on her ahoge and twin-tails.
 */
@Composable
fun ChibiSkeletonView(
    rig: PetRigAssets,
    clip: RigClip,
    facingLeft: Boolean,
    modifier: Modifier = Modifier,
    onBonkImpact: (() -> Unit)? = null
) {
    var pose by remember { mutableStateOf(PetRigPose()) }
    var clipTime by remember(clip) { mutableFloatStateOf(0f) }

    val ahogeSpring = remember { Spring1D(stiffness = 190f, damping = 11f) }
    val hairLeftSpring = remember { Spring1D(stiffness = 120f, damping = 9f) }
    val hairRightSpring = remember { Spring1D(stiffness = 120f, damping = 9f) }
    val backHairSpring = remember { Spring1D(stiffness = 95f, damping = 10f) }

    LaunchedEffect(clip) {
        var lastNanos = 0L
        var elapsed = 0f
        var bonkStrikeCount = 0
        while (true) {
            withFrameNanos { frameNanos ->
                val dt = if (lastNanos == 0L) 1f / 60f else ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0.004f, 0.05f)
                lastNanos = frameNanos
                elapsed += dt
                clipTime = elapsed

                val base = evaluateClipPose(
                    clip = clip,
                    t = elapsed,
                    bonkStrikeCount = bonkStrikeCount,
                    onStrike = {
                        bonkStrikeCount++
                        ahogeSpring.impulse(-380f)
                        hairLeftSpring.impulse(-240f)
                        hairRightSpring.impulse(240f)
                        onBonkImpact?.invoke()
                    }
                )

                val ahogePhys = ahogeSpring.step(base.ahogeDeg, dt)
                val hairLPhys = hairLeftSpring.step(base.hairLeftDeg, dt)
                val hairRPhys = hairRightSpring.step(base.hairRightDeg, dt)
                val backPhys = backHairSpring.step(base.backHairDeg, dt)

                pose = base.copy(
                    ahogeDeg = ahogePhys.coerceIn(-42f, 42f),
                    hairLeftDeg = hairLPhys.coerceIn(-36f, 36f),
                    hairRightDeg = hairRPhys.coerceIn(-36f, 36f),
                    backHairDeg = backPhys.coerceIn(-16f, 16f)
                )
            }
        }
    }

    Canvas(modifier = modifier) {
        drawChibiSkeleton(
            rig = rig,
            pose = pose,
            facingLeft = facingLeft
        )
    }
}

private fun evaluateClipPose(
    clip: RigClip,
    t: Float,
    bonkStrikeCount: Int,
    onStrike: () -> Unit
): PetRigPose = when (clip) {
    RigClip.IDLE_HAPPY -> {
        val breath = sin(t * 2.8f)
        PetRigPose(
            face = RigFace.HAPPY,
            rootY = breath * 2.5f,
            bodyDeg = sin(t * 1.4f) * 2.2f,
            headDeg = sin(t * 1.4f - 0.5f) * 3.0f,
            ahogeDeg = sin(t * 3.0f - 0.8f) * 9f,
            hairLeftDeg = sin(t * 2.0f) * 5f,
            hairRightDeg = -sin(t * 2.0f) * 5f,
            armLeftDeg = -14f + breath * 5f,
            armRightDeg = 14f - breath * 5f,
            scaleX = 1f - breath * 0.015f,
            scaleY = 1f + breath * 0.015f
        )
    }

    RigClip.WALK_HAPPY, RigClip.WALK_ANGRY -> {
        val angry = clip == RigClip.WALK_ANGRY
        val freq = if (angry) 10.5f else 8.2f
        val phase = t * freq
        val stride = sin(phase)
        val hop = abs(sin(phase))
        val sway = cos(phase)
        PetRigPose(
            face = if (angry) RigFace.POUT else RigFace.HAPPY,
            rootY = -hop * (if (angry) 11f else 9f),
            bodyDeg = stride * (if (angry) 7.5f else 5.5f),
            headDeg = -stride * (if (angry) 5.5f else 4.0f),
            ahogeDeg = -stride * 22f - hop * 8f,
            hairLeftDeg = sway * 16f + hop * 8f,
            hairRightDeg = sway * 16f - hop * 8f,
            backHairDeg = -stride * 7f,
            armLeftDeg = stride * 34f - 8f,
            armRightDeg = -stride * 34f + 8f,
            legLeftDeg = -stride * 34f,
            legRightDeg = stride * 34f,
            scaleX = 1f + (1f - hop) * 0.04f,
            scaleY = 1f - (1f - hop) * 0.035f
        )
    }

    RigClip.BONK_TEXT -> {
        // 0.65s per fist slam cycle: windup (0..0.34) -> strike (0.34..0.46) -> recoil (0.46..0.65)
        val cycleLen = 0.65f
        val cycleIndex = (t / cycleLen).toInt()
        val u = (t % cycleLen) / cycleLen
        if (u >= 0.38f && bonkStrikeCount <= cycleIndex) {
            onStrike()
        }
        when {
            u < 0.34f -> {
                // Wind up arm high & jump slightly
                val k = u / 0.34f
                val ease = k * k
                PetRigPose(
                    face = RigFace.BONK,
                    rootY = -14f * ease,
                    bodyDeg = -13f * ease,
                    headDeg = -7f * ease,
                    ahogeDeg = 24f * ease,
                    hairLeftDeg = 18f * ease,
                    hairRightDeg = -18f * ease,
                    armLeftDeg = -28f * ease,
                    armRightDeg = -78f * ease,
                    legLeftDeg = -18f * ease,
                    legRightDeg = 20f * ease,
                    scaleX = 1f - 0.06f * ease,
                    scaleY = 1f + 0.07f * ease
                )
            }
            u < 0.48f -> {
                // Fast strike downward!
                val k = ((u - 0.34f) / 0.14f).coerceIn(0f, 1f)
                PetRigPose(
                    face = RigFace.BONK,
                    rootY = -14f + 18f * k,
                    bodyDeg = -13f + 30f * k,
                    headDeg = -7f + 16f * k,
                    ahogeDeg = -28f * k,
                    hairLeftDeg = -22f * k,
                    hairRightDeg = 22f * k,
                    armLeftDeg = -28f + 56f * k,
                    armRightDeg = -78f + 136f * k,
                    legLeftDeg = -18f + 34f * k,
                    legRightDeg = 20f - 42f * k,
                    scaleX = 1f + 0.09f * k,
                    scaleY = 1f - 0.08f * k
                )
            }
            else -> {
                // Squash recoil back to ready stance
                val k = ((u - 0.48f) / 0.52f).coerceIn(0f, 1f)
                val inv = 1f - k
                PetRigPose(
                    face = RigFace.BONK,
                    rootY = 4f * inv,
                    bodyDeg = 17f * inv,
                    headDeg = 9f * inv,
                    ahogeDeg = -14f * inv,
                    hairLeftDeg = -12f * inv,
                    hairRightDeg = 12f * inv,
                    armLeftDeg = 28f * inv - 12f * k,
                    armRightDeg = 58f * inv + 12f * k,
                    legLeftDeg = 16f * inv,
                    legRightDeg = -22f * inv,
                    scaleX = 1f + 0.06f * inv,
                    scaleY = 1f - 0.05f * inv
                )
            }
        }
    }

    RigClip.POUT_STOMP -> {
        val stomp = sin(t * 14f)
        val shiver = sin(t * 28f)
        PetRigPose(
            face = RigFace.POUT,
            rootX = shiver * 1.4f,
            rootY = -abs(stomp) * 5f,
            bodyDeg = stomp * 4f,
            headDeg = -stomp * 3.5f + 5f,
            ahogeDeg = -stomp * 16f,
            hairLeftDeg = 10f + shiver * 4f,
            hairRightDeg = -10f - shiver * 4f,
            armLeftDeg = -36f + stomp * 8f,
            armRightDeg = 36f - stomp * 8f,
            legLeftDeg = -stomp * 18f,
            legRightDeg = stomp * 18f,
            scaleX = 1f + abs(stomp) * 0.03f,
            scaleY = 1f - abs(stomp) * 0.025f
        )
    }
}

private fun DrawScope.drawChibiSkeleton(
    rig: PetRigAssets,
    pose: PetRigPose,
    facingLeft: Boolean
) {
    // Design coordinate space: 320x320 matching calibrated preview_rig_dark_v2
    val unit = minOf(size.width, size.height) / 320f
    val offsetX = (size.width - 320f * unit) * 0.5f
    val offsetY = (size.height - 320f * unit) * 0.5f

    withTransform({
        translate(offsetX, offsetY)
        scale(unit, unit, pivot = Offset.Zero)
        if (facingLeft) {
            scale(-1f, 1f, pivot = Offset(160f, 160f))
        }
        scale(pose.scaleX, pose.scaleY, pivot = Offset(160f + pose.rootX, 290f + pose.rootY))
    }) {
        val rootX = 160f + pose.rootX
        val rootY = 290f + pose.rootY

        val bodyDeg = pose.bodyDeg
        val bx = rootX
        val by = rootY - 44f

        val headDeg = bodyDeg + pose.headDeg
        val (hx, hy) = childWorldPos(bx, by, bodyDeg, 0f, -72f)

        val (bhx, bhy) = childWorldPos(hx, hy, headDeg, 0f, -96f)
        val (hlx, hly) = childWorldPos(hx, hy, headDeg, -64f, -104f)
        val (hrx, hry) = childWorldPos(hx, hy, headDeg, 64f, -104f)
        val (ahx, ahy) = childWorldPos(hx, hy, headDeg, 4f, -120f)

        val (alx, aly) = childWorldPos(bx, by, bodyDeg, -34f, -48f)
        val (arx, ary) = childWorldPos(bx, by, bodyDeg, 34f, -48f)
        val (llx, lly) = childWorldPos(bx, by, bodyDeg, -18f, -4f)
        val (lrx, lry) = childWorldPos(bx, by, bodyDeg, 18f, -4f)

        val headBmp = when (pose.face) {
            RigFace.HAPPY -> rig.headHappy
            RigFace.POUT -> rig.headPout
            RigFace.BONK -> rig.headBonk
        }

        // Draw order: back to front (9 bones + back hair)
        drawRigPart(rig.backHair, bhx, bhy, 0.50f, 0.14f, headDeg + pose.backHairDeg, 0.96f, 0.96f)
        drawRigPart(rig.legLeft, llx, lly, 0.50f, 0.14f, bodyDeg + pose.legLeftDeg, 0.54f, 0.48f)
        drawRigPart(rig.legRight, lrx, lry, 0.50f, 0.14f, bodyDeg + pose.legRightDeg, 0.54f, 0.48f)
        drawRigPart(rig.torso, bx, by, 0.50f, 0.88f, bodyDeg, 0.68f, 0.64f)
        drawRigPart(rig.armLeft, alx, aly, 0.82f, 0.48f, bodyDeg + pose.armLeftDeg, 0.60f, 0.60f)
        drawRigPart(rig.armRight, arx, ary, 0.18f, 0.48f, bodyDeg + pose.armRightDeg, 0.60f, 0.60f)
        drawRigPart(rig.hairLeft, hlx, hly, 0.84f, 0.08f, headDeg + pose.hairLeftDeg, 0.72f, 0.72f)
        drawRigPart(rig.hairRight, hrx, hry, 0.16f, 0.08f, headDeg + pose.hairRightDeg, 0.72f, 0.72f)
        drawRigPart(headBmp, hx, hy, 0.50f, 0.86f, headDeg, 0.82f, 0.82f)
        drawRigPart(rig.ahoge, ahx, ahy, 0.30f, 0.94f, headDeg + pose.ahogeDeg, 0.54f, 0.54f)
    }
}

private fun childWorldPos(px: Float, py: Float, parentDeg: Float, lx: Float, ly: Float): Pair<Float, Float> {
    val rad = parentDeg * (PI / 180.0)
    val c = cos(rad).toFloat()
    val s = sin(rad).toFloat()
    return (px + lx * c - ly * s) to (py + lx * s + ly * c)
}

private fun DrawScope.drawRigPart(
    bitmap: ImageBitmap,
    wx: Float,
    wy: Float,
    pivotX: Float,
    pivotY: Float,
    angleDeg: Float,
    scaleX: Float,
    scaleY: Float
) {
    val drawW = (bitmap.width * scaleX).roundToInt().coerceAtLeast(1)
    val drawH = (bitmap.height * scaleY).roundToInt().coerceAtLeast(1)
    val ox = (wx - drawW * pivotX).roundToInt()
    val oy = (wy - drawH * pivotY).roundToInt()
    withTransform({
        rotate(degrees = angleDeg, pivot = Offset(wx, wy))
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
}
