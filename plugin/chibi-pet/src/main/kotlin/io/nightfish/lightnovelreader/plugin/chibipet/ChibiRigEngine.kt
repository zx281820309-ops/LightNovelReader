package io.nightfish.lightnovelreader.plugin.chibipet

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import io.nightfish.lightnovelreader.api.PluginContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

class RigBitmaps(
    val headBase: Bitmap,
    val ahoge: Bitmap,
    val hairLeft: Bitmap,
    val hairRight: Bitmap,
    val backHair: Bitmap,
    val torso: Bitmap,
    val armLeft: Bitmap,
    val armRight: Bitmap,
    val legLeft: Bitmap,
    val legRight: Bitmap
) {
    fun recycle() {
        listOf(
            headBase, ahoge, hairLeft, hairRight, backHair,
            torso, armLeft, armRight, legLeft, legRight
        ).forEach { if (!it.isRecycled) it.recycle() }
    }

    companion object {
        fun load(pluginContext: PluginContext): RigBitmaps? = runCatching {
            fun dec(name: String): Bitmap {
                val f = pluginContext.getAsset("rig/$name.webp")
                return BitmapFactory.decodeFile(f.absolutePath)
                    ?: error("Missing rig bitmap: ${f.absolutePath}")
            }
            RigBitmaps(
                headBase = dec("head_base"),
                ahoge = dec("ahoge"),
                hairLeft = dec("hair_left"),
                hairRight = dec("hair_right"),
                backHair = dec("back_hair"),
                torso = dec("torso"),
                armLeft = dec("arm_left"),
                armRight = dec("arm_right"),
                legLeft = dec("leg_left"),
                legRight = dec("leg_right")
            )
        }.getOrNull()
    }
}

enum class PetAction {
    IDLE,
    SLEEPING,
    WAKE_STARTLED,
    PILLOW_NO,
    RETURN_TO_SLEEP,
    WALK_ANGRY,
    BONK_TEXT,
    SIT_POUT,
    EAT_CHIPS,
    EAT_MELON,
    PINK_SIGN,
    SIGN_YES,
    HAPPY_WINK,
    THINK_MATH,
    WALK_HAPPY,
    DRAGGED
}

private enum class EyeStyle { NORMAL, BONK_SQUEEZE, CHEW_ARC, WINK }
private enum class MouthStyle { SMILE, SLEEP_O, SHOCK_O, FROWN, POUT_Y, SHOUT, CHEW }

private class Spring1D(
    private val stiffness: Float,
    private val damping: Float
) {
    var value: Float = 0f
    private var velocity: Float = 0f

    fun step(target: Float, dt: Float): Float {
        val h = dt.coerceIn(0.002f, 0.04f)
        val accel = (target - value) * stiffness
        velocity = (velocity + accel * h) * exp(-damping * h)
        value += velocity * h
        return value
    }

    fun impulse(dv: Float) {
        velocity += dv
    }
}

/**
 * 100% Unified 11-Bone Skeletal Chibi Engine with continuous bone morphing,
 * live procedural eyes/eyelids/pupils/brows/mouth, spring-physics hair & ahoge,
 * and hand-drawn anime props (pillow/blanket/chips/watermelon/pink sign).
 * Zero speech bubbles.
 */
class ChibiRigEngine(private val rig: RigBitmaps) {
    // Continuous smoothed skeletal & facial parameters (all tween seamlessly between ANY two actions!)
    private var rootX = 0f
    private var rootY = 0f
    private var bodyDeg = 0f
    private var headDeg = 0f
    private var armLeftDeg = -28f
    private var armRightDeg = 28f
    private var armLeftShiftX = 0f
    private var armLeftShiftY = 0f
    private var armRightShiftX = 0f
    private var armRightShiftY = 0f
    private var legLeftDeg = 0f
    private var legRightDeg = 0f
    private var squashX = 1f
    private var squashY = 1f
    private var facingScale = 1f

    // Continuous face parameters
    private var eyelidOpen = 1f
    private var pupilScale = 1f
    private var gazeX = 0f
    private var gazeY = 0f
    private var browAngle = 0f
    private var browAlpha = 0f
    private var darkCircleAlpha = 0f
    private var blushLinesAlpha = 0f
    private var cheekPuff = 0f
    private var eyeStyle = EyeStyle.NORMAL
    private var mouthStyle = MouthStyle.SMILE

    // Continuous prop transition parameters
    private var pillowAlpha = 0f
    private var pillowHoldMix = 0f   // 0 = bed pillow behind head, 1 = hugged in front of chest!
    private var pillowNoAlpha = 0f
    private var blanketAlpha = 0f
    private var blanketSlip = 0f
    private var chipsAlpha = 0f
    private var melonAlpha = 0f
    private var signAlpha = 0f
    private var sweatAlpha = 0f
    private var startleExclaim = 0f
    private var mathAlpha = 0f
    private var steamAlpha = 0f
    private var sparkleAlpha = 0f
    private var impactBurst = 0f
    private var chipLiftT = 0f

    // Spring physics for secondary motion
    private val ahogeSpring = Spring1D(stiffness = 210f, damping = 9.5f)
    private val hairLeftSpring = Spring1D(stiffness = 135f, damping = 8.0f)
    private val hairRightSpring = Spring1D(stiffness = 135f, damping = 8.0f)
    private val backHairSpring = Spring1D(stiffness = 100f, damping = 9.0f)

    // Action clocks & natural blink timer
    var currentAction: PetAction = PetAction.IDLE
        private set
    private var actionTime = 0f
    private var globalTime = 0f
    private var blinkTimer = 3.2f
    private var blinkProgress = 0f
    private var bonkStrikesFired = 0
    var signDisplayText: String = "歇会儿嘛"
    var facingLeft: Boolean = false

    // Reusable draw objects (zero allocations per frame!)
    private val matrix = Matrix()
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }
    private val tmpPath = Path()
    private val tmpRect = RectF()

    private val inkColor = Color.rgb(42, 27, 29)
    private val browInkColor = Color.rgb(92, 66, 66)
    private val skinColor = Color.rgb(254, 241, 238)

    fun setAction(next: PetAction) {
        if (currentAction == next) return
        val prev = currentAction
        currentAction = next
        actionTime = 0f
        bonkStrikesFired = 0

        // Inject crisp physical impulses on expressive transitions!
        when (next) {
            PetAction.WAKE_STARTLED -> {
                ahogeSpring.impulse(-420f)
                hairLeftSpring.impulse(-260f)
                hairRightSpring.impulse(260f)
            }
            PetAction.PILLOW_NO -> {
                if (prev == PetAction.WAKE_STARTLED) {
                    ahogeSpring.impulse(180f)
                }
            }
            PetAction.HAPPY_WINK, PetAction.SIGN_YES -> {
                ahogeSpring.impulse(-260f)
                hairLeftSpring.impulse(-180f)
                hairRightSpring.impulse(180f)
            }
            PetAction.SIT_POUT -> {
                ahogeSpring.impulse(220f)
            }
            else -> Unit
        }
    }

    fun applyDragVelocity(vx: Float, vy: Float) {
        val clampVx = vx.coerceIn(-1200f, 1200f)
        hairLeftSpring.impulse(-clampVx * 0.25f)
        hairRightSpring.impulse(-clampVx * 0.25f)
        ahogeSpring.impulse(-clampVx * 0.35f)
        backHairSpring.impulse(-clampVx * 0.16f)
    }

    fun step(dt: Float, onBonkImpact: () -> Unit) {
        val h = dt.coerceIn(0.004f, 0.045f)
        globalTime += h
        actionTime += h

        // Natural periodic blink during open-eyed states
        blinkTimer -= h
        if (blinkTimer <= 0f) {
            blinkProgress += h * 7.5f
            if (blinkProgress >= 1f) {
                blinkProgress = 0f
                blinkTimer = 2.6f + (abs(sin(globalTime * 1.7f)) * 2.8f)
            }
        }
        val blinkClosed = if (blinkProgress > 0f) sin(blinkProgress * PI.toFloat()) else 0f

        if (impactBurst > 0f) {
            impactBurst = (impactBurst - h * 2.9f).coerceAtLeast(0f)
        }

        // Target pose values evaluated for currentAction
        var tRootX = 0f
        var tRootY = 0f
        var tBodyDeg = 0f
        var tHeadDeg = 0f
        var tArmL = -30f
        var tArmR = 30f
        var tArmLX = 0f
        var tArmLY = 0f
        var tArmRX = 0f
        var tArmRY = 0f
        var tLegL = 0f
        var tLegR = 0f
        var tSx = 1f
        var tSy = 1f
        var tAhoge = 0f
        var tHairL = 0f
        var tHairR = 0f
        var tBackHair = 0f

        var tEyeOpen = 1f - blinkClosed * 0.92f
        var tPupil = 1f
        var tGazeX = sin(globalTime * 0.55f) * 2.5f
        var tGazeY = 0f
        var tBrowAngle = 0f
        var tBrowAlpha = 0f
        var tDarkCircles = 0f
        var tBlushLines = 0f
        var tCheekPuff = 0f
        var nextEyeStyle = EyeStyle.NORMAL
        var nextMouth = MouthStyle.SMILE

        var tPillowA = 0f
        var tPillowHold = 0f
        var tPillowNo = 0f
        var tBlanketA = 0f
        var tBlanketSlip = 0f
        var tChipsA = 0f
        var tMelonA = 0f
        var tSignA = 0f
        var tSweatA = 0f
        var tExclaim = 0f
        var tMathA = 0f
        var tSteamA = 0f
        var tSparkleA = 0f
        var boneLerp = 12f
        var faceLerp = 14f

        when (currentAction) {
            PetAction.IDLE -> {
                val b = sin(globalTime * 2.5f)
                tRootY = b * 2.5f
                tBodyDeg = sin(globalTime * 1.1f) * 2.2f
                tHeadDeg = sin(globalTime * 1.1f - 0.6f) * 3.5f
                tArmL = -34f + b * 6f
                tArmR = 34f - b * 6f
                tAhoge = sin(globalTime * 2.6f - 0.5f) * 10f
                tHairL = sin(globalTime * 1.8f) * 5f
                tHairR = -sin(globalTime * 1.8f) * 5f
                tSx = 1f - b * 0.014f
                tSy = 1f + b * 0.016f
            }

            PetAction.SLEEPING -> {
                // Cozy curled sideways into the white pillow under the pink blanket!
                val b = sin(globalTime * 1.85f)
                tRootX = 12f
                tRootY = 26f + b * 3f
                tBodyDeg = -22f + b * 1.5f
                tHeadDeg = 14f - b * 1.8f
                tArmL = -52f + b * 4f
                tArmR = 54f - b * 4f
                tArmLX = 8f; tArmLY = 6f
                tArmRX = -10f; tArmRY = 6f
                tLegL = 22f; tLegR = -18f
                tAhoge = 14f + b * 5f
                tHairL = 18f + b * 3f
                tHairR = -12f - b * 3f
                tSx = 1f + b * 0.018f
                tSy = 1f - b * 0.018f

                tEyeOpen = 0f
                tGazeX = 0f
                nextMouth = MouthStyle.SLEEP_O
                tPillowA = 1f
                tPillowHold = 0f
                tBlanketA = 1f
                tBlanketSlip = 0f
                boneLerp = 6.5f
                faceLerp = 8f
            }

            PetAction.WAKE_STARTLED -> {
                // Stage 1 (0..0.16s): eyelids smoothly crack half-open drowsily + tiny anticipation squash
                // Stage 2 (0.16..0.95s): SNAP wide eyes, shrink trembling pupils, sweat drop, spring jolt!
                val t = actionTime
                tPillowA = 1f
                tBlanketA = 1f
                if (t < 0.16f) {
                    val u = t / 0.16f
                    tRootX = 12f
                    tRootY = 28f + 4f * u
                    tBodyDeg = -22f + 4f * u
                    tHeadDeg = 14f
                    tSx = 1f + 0.06f * u
                    tSy = 1f - 0.07f * u
                    tEyeOpen = 0.45f * u
                    tPupil = 0.95f
                    nextMouth = MouthStyle.SLEEP_O
                    tAhoge = 14f - 24f * u
                    boneLerp = 20f
                    faceLerp = 22f
                } else {
                    val u = ((t - 0.16f) / 0.35f).coerceIn(0f, 1f)
                    val jump = sin(u * PI.toFloat())
                    val tremble = sin(t * 48f)
                    tRootX = 6f + tremble * 1.8f
                    tRootY = 4f - jump * 24f
                    tBodyDeg = -8f + tremble * 2f
                    tHeadDeg = 4f
                    tArmL = 26f - jump * 20f   // flung up startled!
                    tArmR = -26f + jump * 20f
                    tLegL = -10f; tLegR = 10f
                    tSx = 1f - jump * 0.07f
                    tSy = 1f + jump * 0.10f
                    tAhoge = -30f + tremble * 6f
                    tHairL = -24f; tHairR = 24f

                    tEyeOpen = 1.14f
                    tPupil = 0.56f + tremble * 0.03f
                    tGazeX = tremble * 1.4f
                    tBrowAngle = -0.65f
                    tBrowAlpha = 1f
                    nextMouth = MouthStyle.SHOCK_O
                    tSweatA = 1f
                    tExclaim = 1f
                    tBlanketSlip = 0.55f
                    tPillowHold = ((t - 0.45f) / 0.45f).coerceIn(0f, 0.35f)
                    boneLerp = 22f
                    faceLerp = 26f
                }
            }

            PetAction.PILLOW_NO -> {
                // Smoothly upright, hugging the EXACT SAME white pillow tight with grumpy NO glare!
                val shiverWindow = if ((actionTime % 1.35f) < 0.38f) 1f else 0.25f
                val sh = sin(actionTime * 38f) * shiverWindow
                tRootX = sh * 2.0f
                tRootY = 8f + sin(actionTime * 4f) * 2f
                tBodyDeg = sh * 2.2f
                tHeadDeg = -3f + sin(actionTime * 2.2f) * 2.5f
                // Arms rotate DOWN & INWARD to genuinely hug the pillow!
                tArmL = -58f + sh * 3f
                tArmR = 58f - sh * 3f
                tArmLX = 18f; tArmLY = 8f
                tArmRX = -18f; tArmRY = 8f
                tLegL = 6f; tLegR = -6f
                tAhoge = 6f + sh * 6f
                tHairL = 6f; tHairR = -6f

                tEyeOpen = 0.58f
                tPupil = 0.96f
                tGazeX = 0f; tGazeY = 1.5f
                tBrowAngle = 1.0f
                tBrowAlpha = 1f
                tDarkCircles = 1f
                nextMouth = MouthStyle.FROWN
                tPillowA = 1f
                tPillowHold = 1f
                tPillowNo = 1f
                tBlanketA = 0f
                tBlanketSlip = 1f
                boneLerp = 11f
                faceLerp = 12f
            }

            PetAction.RETURN_TO_SLEEP -> {
                // Continuous sleepy return: lowers pillow back behind head, curls back under pink quilt, eyelids droop closed!
                val u = (actionTime / 0.95f).coerceIn(0f, 1f)
                tRootX = 12f * u
                tRootY = 8f + 18f * u
                tBodyDeg = -22f * u
                tHeadDeg = -3f + 17f * u
                tArmL = -54f
                tArmR = 54f
                tArmLX = 18f * (1f - u) + 8f * u
                tArmRX = -18f * (1f - u) - 10f * u
                tArmLY = 6f; tArmRY = 6f
                tLegL = 22f * u; tLegR = -18f * u
                tAhoge = 14f * u
                tEyeOpen = (0.52f * (1f - u)).coerceAtLeast(0f)
                tBrowAlpha = (1f - u * 1.6f).coerceAtLeast(0f)
                tDarkCircles = (1f - u * 1.4f).coerceAtLeast(0f)
                nextMouth = if (u < 0.5f) MouthStyle.FROWN else MouthStyle.SLEEP_O
                tPillowA = 1f
                tPillowHold = (1f - u * 1.35f).coerceAtLeast(0f)
                tPillowNo = (1f - u * 2.2f).coerceAtLeast(0f)
                tBlanketA = ((u - 0.2f) / 0.7f).coerceIn(0f, 1f)
                tBlanketSlip = (1f - u).coerceIn(0f, 1f)
                boneLerp = 9f
                faceLerp = 9f
            }

            PetAction.WALK_ANGRY, PetAction.WALK_HAPPY -> {
                val angry = currentAction == PetAction.WALK_ANGRY
                val freq = if (angry) 11.2f else 8.6f
                val ph = actionTime * freq
                val stride = sin(ph)
                val hop = abs(sin(ph))
                val sway = cos(ph)

                tRootY = -hop * (if (angry) 12f else 9f)
                tBodyDeg = stride * (if (angry) 8f else 5.5f)
                tHeadDeg = -stride * (if (angry) 5.5f else 3.5f)
                tArmL = -24f + stride * 36f
                tArmR = 24f + stride * 36f
                tLegL = -stride * 36f
                tLegR = stride * 36f
                tAhoge = -stride * 22f - hop * 8f
                tHairL = sway * 18f + hop * 8f
                tHairR = sway * 18f - hop * 8f
                tBackHair = -stride * 8f
                tSx = 1f + (1f - hop) * 0.04f
                tSy = 1f - (1f - hop) * 0.035f

                if (angry) {
                    tEyeOpen = 0.66f
                    tBrowAngle = 0.95f
                    tBrowAlpha = 1f
                    tCheekPuff = 0.75f
                    nextMouth = MouthStyle.POUT_Y
                } else {
                    tEyeOpen = 1f - blinkClosed * 0.9f
                    nextMouth = MouthStyle.SMILE
                }
                boneLerp = 18f
                faceLerp = 14f
            }

            PetAction.BONK_TEXT -> {
                // 0.62s fist-slam cycle: windup -> fast strike (shakes text + rays!) -> squash recoil
                val cycle = 0.62f
                val idx = (actionTime / cycle).toInt()
                val u = (actionTime % cycle) / cycle
                if (u >= 0.37f && bonkStrikesFired <= idx) {
                    bonkStrikesFired++
                    impactBurst = 1f
                    ahogeSpring.impulse(-380f)
                    hairLeftSpring.impulse(-250f)
                    hairRightSpring.impulse(250f)
                    onBonkImpact()
                }
                nextEyeStyle = EyeStyle.BONK_SQUEEZE
                tBrowAngle = 1.0f
                tBrowAlpha = 1f
                tCheekPuff = 0.6f
                nextMouth = MouthStyle.SHOUT

                when {
                    u < 0.34f -> {
                        val k = (u / 0.34f).let { it * it }
                        tRootY = -15f * k
                        tBodyDeg = -14f * k
                        tHeadDeg = -6f * k
                        tArmL = 22f * k
                        tArmR = -86f * k   // right fist raised HIGH!
                        tLegL = -20f * k; tLegR = 22f * k
                        tAhoge = 24f * k
                        tSx = 1f - 0.06f * k; tSy = 1f + 0.07f * k
                    }
                    u < 0.48f -> {
                        val k = ((u - 0.34f) / 0.14f).coerceIn(0f, 1f)
                        tRootY = -15f + 19f * k
                        tBodyDeg = -14f + 32f * k
                        tHeadDeg = -6f + 15f * k
                        tArmL = 22f - 62f * k
                        tArmR = -86f + 144f * k  // SLAM downward!
                        tLegL = -20f + 36f * k; tLegR = 22f - 44f * k
                        tAhoge = -28f * k
                        tSx = 1f + 0.10f * k; tSy = 1f - 0.09f * k
                    }
                    else -> {
                        val k = ((u - 0.48f) / 0.52f).coerceIn(0f, 1f)
                        val inv = 1f - k
                        tRootY = 4f * inv
                        tBodyDeg = 18f * inv
                        tHeadDeg = 9f * inv
                        tArmL = -40f * inv - 20f * k
                        tArmR = 58f * inv - 15f * k
                        tLegL = 16f * inv; tLegR = -22f * inv
                        tSx = 1f + 0.06f * inv; tSy = 1f - 0.05f * inv
                    }
                }
                boneLerp = 28f
                faceLerp = 22f
            }

            PetAction.SIT_POUT -> {
                // Drops down sitting, kicks stubby feet grumpily, puffed cheeks + rising steam puffs!
                val kick = sin(actionTime * 7.5f)
                val puff = sin(actionTime * 3.2f)
                val sh = sin(actionTime * 24f) * 0.9f
                tRootX = sh
                tRootY = 24f + puff * 1.5f
                tBodyDeg = -2f + sin(actionTime * 2.5f) * 2f
                tHeadDeg = 5f - puff * 2f
                tArmL = -58f + puff * 4f
                tArmR = 58f - puff * 4f
                tArmLX = 10f; tArmLY = 6f
                tArmRX = -10f; tArmRY = 6f
                tLegL = 60f + kick * 12f
                tLegR = -60f - kick * 12f
                tAhoge = 12f - kick * 8f
                tSx = 1f + puff * 0.032f
                tSy = 1f - puff * 0.025f

                tEyeOpen = 0.58f
                tGazeX = if (facingLeft) -4f else 4f
                tBrowAngle = 1.0f
                tBrowAlpha = 1f
                tCheekPuff = 1f
                nextMouth = MouthStyle.POUT_Y
                tSteamA = 1f
                boneLerp = 12f
                faceLerp = 14f
            }

            PetAction.EAT_CHIPS -> {
                // Holds golden chips bag in left hand, right arm loops scooping chips to mouth & chewing!
                val cycle = (actionTime % 1.45f) / 1.45f
                chipLiftT = cycle
                val b = sin(actionTime * 5f)
                tRootY = 6f + b * 2f
                tBodyDeg = sin(actionTime * 2.4f) * 2.5f
                tHeadDeg = if (cycle in 0.35f..0.75f) -5f + sin(actionTime * 18f) * 2.5f else 2f
                // Left arm cradles bag inward
                tArmL = -58f
                tArmLX = 16f; tArmLY = 10f
                // Right arm scoops into bag (0..0.3) -> lifts chip to mouth (0.3..0.6) -> lowers while chewing (0.6..1.0)
                val lift = when {
                    cycle < 0.25f -> cycle / 0.25f
                    cycle < 0.58f -> 1f
                    else -> (1f - (cycle - 0.58f) / 0.42f).coerceIn(0f, 1f)
                }
                tArmR = 54f - 102f * lift
                tArmRX = -16f - 8f * lift
                tArmRY = 8f - 18f * lift
                tAhoge = -8f * lift + sin(actionTime * 6f) * 6f
                tSx = 1f + sin(actionTime * 14f) * 0.02f * (if (cycle > 0.45f) 1f else 0f)
                tSy = 1f - sin(actionTime * 14f) * 0.02f * (if (cycle > 0.45f) 1f else 0f)

                if (cycle in 0.45f..0.88f) {
                    nextEyeStyle = EyeStyle.CHEW_ARC
                    nextMouth = MouthStyle.CHEW
                    tCheekPuff = 0.8f
                } else {
                    tEyeOpen = 1f - blinkClosed * 0.9f
                    nextMouth = if (cycle in 0.25f..0.45f) MouthStyle.SHOCK_O else MouthStyle.SMILE
                }
                tChipsA = 1f
                boneLerp = 14f
                faceLerp = 16f
            }

            PetAction.EAT_MELON -> {
                // Sitting & munching juicy watermelon slice with sparkly eyes!
                val chew = sin(actionTime * 10.5f)
                tRootY = 22f - abs(chew) * 2.5f
                tHeadDeg = chew * 2.5f
                tArmL = -60f + chew * 4f
                tArmR = 60f - chew * 4f
                tArmLX = 18f; tArmLY = 10f
                tArmRX = -18f; tArmRY = 10f
                tLegL = 58f + sin(actionTime * 4f) * 6f
                tLegR = -58f - sin(actionTime * 4f) * 6f
                tAhoge = -10f + chew * 10f
                tSx = 1f + chew * 0.03f
                tSy = 1f - chew * 0.028f

                tEyeOpen = 1.04f - blinkClosed * 0.85f
                tGazeY = 3f
                tCheekPuff = 0.7f
                nextMouth = MouthStyle.CHEW
                tMelonA = 1f
                boneLerp = 14f
                faceLerp = 14f
            }

            PetAction.PINK_SIGN, PetAction.SIGN_YES -> {
                val isYes = currentAction == PetAction.SIGN_YES
                val hop = if (isYes) abs(sin(actionTime * 7f)) else 0f
                val sway = sin(actionTime * 2.8f)
                tRootY = 4f - hop * 12f
                tBodyDeg = sway * 3f
                tHeadDeg = -sway * 2f
                tArmL = -58f
                tArmR = 58f
                tArmLX = 20f; tArmLY = 8f
                tArmRX = -20f; tArmRY = 8f
                tAhoge = -12f + sway * 9f
                tSx = 1f - hop * 0.04f
                tSy = 1f + hop * 0.05f

                tEyeOpen = 1.05f - blinkClosed * 0.9f
                tBlushLines = 1f
                nextMouth = MouthStyle.SMILE
                tSignA = 1f
                tSparkleA = if (isYes) 1f else 0f
                boneLerp = 13f
                faceLerp = 14f
            }

            PetAction.HAPPY_WINK -> {
                val hop = abs(sin(actionTime * 6.8f))
                val sw = sin(actionTime * 6.8f)
                tRootY = -hop * 16f
                tBodyDeg = sw * 5f
                tHeadDeg = -sw * 4f
                tArmL = 42f + hop * 14f
                tArmR = -48f - hop * 16f
                tLegL = -10f * hop; tLegR = 10f * hop
                tAhoge = -18f + sw * 14f
                tHairL = -14f * hop; tHairR = 14f * hop
                tSx = 1f - hop * 0.05f
                tSy = 1f + hop * 0.06f

                nextEyeStyle = EyeStyle.WINK
                nextMouth = MouthStyle.SMILE
                tSparkleA = 1f
                boneLerp = 16f
                faceLerp = 18f
            }

            PetAction.THINK_MATH -> {
                val sway = sin(globalTime * 2.0f)
                tRootY = 2f + sway * 2f
                tHeadDeg = -8f + sway * 3f
                tArmL = -44f
                tArmR = -22f
                tAhoge = sin(globalTime * 5f) * 14f
                tEyeOpen = 0.85f - blinkClosed * 0.8f
                tGazeX = 3f; tGazeY = -4f
                nextMouth = MouthStyle.SLEEP_O
                tMathA = 1f
                boneLerp = 10f
                faceLerp = 12f
            }

            PetAction.DRAGGED -> {
                val dangle = sin(globalTime * 11f)
                tRootY = -8f
                tBodyDeg = dangle * 6f
                tHeadDeg = -dangle * 4f
                tArmL = 48f + dangle * 10f
                tArmR = -48f + dangle * 10f
                tLegL = dangle * 22f
                tLegR = -dangle * 22f
                tEyeOpen = 1.08f
                tPupil = 0.82f
                nextMouth = MouthStyle.SHOCK_O
                boneLerp = 18f
                faceLerp = 18f
            }
        }

        // Smooth continuous exponential interpolation for ALL bones & props!
        val kb = 1f - exp(-boneLerp * h)
        val kf = 1f - exp(-faceLerp * h)
        val kp = 1f - exp(-10f * h)

        rootX += (tRootX - rootX) * kb
        rootY += (tRootY - rootY) * kb
        bodyDeg += (tBodyDeg - bodyDeg) * kb
        headDeg += (tHeadDeg - headDeg) * kb
        armLeftDeg += (tArmL - armLeftDeg) * kb
        armRightDeg += (tArmR - armRightDeg) * kb
        armLeftShiftX += (tArmLX - armLeftShiftX) * kb
        armLeftShiftY += (tArmLY - armLeftShiftY) * kb
        armRightShiftX += (tArmRX - armRightShiftX) * kb
        armRightShiftY += (tArmRY - armRightShiftY) * kb
        legLeftDeg += (tLegL - legLeftDeg) * kb
        legRightDeg += (tLegR - legRightDeg) * kb
        squashX += (tSx - squashX) * kb
        squashY += (tSy - squashY) * kb
        val targetFaceScale = if (facingLeft) -1f else 1f
        facingScale += (targetFaceScale - facingScale) * (1f - exp(-16f * h))

        eyelidOpen += (tEyeOpen - eyelidOpen) * kf
        pupilScale += (tPupil - pupilScale) * kf
        gazeX += (tGazeX - gazeX) * kf
        gazeY += (tGazeY - gazeY) * kf
        browAngle += (tBrowAngle - browAngle) * kf
        browAlpha += (tBrowAlpha - browAlpha) * kf
        darkCircleAlpha += (tDarkCircles - darkCircleAlpha) * kf
        blushLinesAlpha += (tBlushLines - blushLinesAlpha) * kf
        cheekPuff += (tCheekPuff - cheekPuff) * kf
        eyeStyle = nextEyeStyle
        mouthStyle = nextMouth

        pillowAlpha += (tPillowA - pillowAlpha) * kp
        pillowHoldMix += (tPillowHold - pillowHoldMix) * kp
        pillowNoAlpha += (tPillowNo - pillowNoAlpha) * kp
        blanketAlpha += (tBlanketA - blanketAlpha) * kp
        blanketSlip += (tBlanketSlip - blanketSlip) * kp
        chipsAlpha += (tChipsA - chipsAlpha) * kp
        melonAlpha += (tMelonA - melonAlpha) * kp
        signAlpha += (tSignA - signAlpha) * kp
        sweatAlpha += (tSweatA - sweatAlpha) * kf
        startleExclaim += (tExclaim - startleExclaim) * kf
        mathAlpha += (tMathA - mathAlpha) * kp
        steamAlpha += (tSteamA - steamAlpha) * kp
        sparkleAlpha += (tSparkleA - sparkleAlpha) * kp

        // Step spring-physics hair & ahoge!
        ahogeSpring.step(tAhoge, h)
        hairLeftSpring.step(tHairL, h)
        hairRightSpring.step(tHairR, h)
        backHairSpring.step(tBackHair, h)
    }

    fun draw(canvas: Canvas, centerX: Float, centerY: Float, drawSizePx: Float) {
        val unit = drawSizePx / 320f
        canvas.save()
        canvas.translate(centerX - 160f * unit, centerY - 160f * unit)
        canvas.scale(unit, unit)

        val flip = if (abs(facingScale) < 0.08f) 0.08f else facingScale
        canvas.scale(flip, 1f, 160f, 160f)

        val rx = 160f + rootX
        val ry = 286f + rootY

        // 1. Bed pillow behind character when pillowHoldMix < 0.5
        if (pillowAlpha > 0.02f && pillowHoldMix < 0.55f) {
            drawWhitePillow(canvas, alpha = pillowAlpha * (1f - pillowHoldMix * 1.4f).coerceIn(0f, 1f), holdMix = 0f, noAlpha = 0f)
        }

        // Apply squash-stretch around foot anchor
        canvas.save()
        canvas.scale(squashX, squashY, rx, ry)

        val bx = rx
        val by = ry - 44f
        val hDeg = bodyDeg + headDeg
        val (hx, hy) = childPos(bx, by, bodyDeg, 0f, -72f)
        val (bhx, bhy) = childPos(hx, hy, hDeg, 0f, -94f)
        val (hlx, hly) = childPos(hx, hy, hDeg, -62f, -102f)
        val (hrx, hry) = childPos(hx, hy, hDeg, 62f, -102f)
        val (ahx, ahy) = childPos(hx, hy, hDeg, 4f, -118f)

        val (alx, aly) = childPos(bx, by, bodyDeg, -34f + armLeftShiftX, -48f + armLeftShiftY)
        val (arx, ary) = childPos(bx, by, bodyDeg, 34f + armRightShiftX, -48f + armRightShiftY)
        val (llx, lly) = childPos(bx, by, bodyDeg, -18f, -4f)
        val (lrx, lry) = childPos(bx, by, bodyDeg, 18f, -4f)

        // Bone Layer 1: Back hair
        drawPart(canvas, rig.backHair, bhx, bhy, 0.50f, 0.14f, hDeg + backHairSpring.value.coerceIn(-18f, 18f), 0.96f, 0.96f)
        // Bone Layer 2: Legs
        drawPart(canvas, rig.legLeft, llx, lly, 0.50f, 0.14f, bodyDeg + legLeftDeg, 0.54f, 0.48f)
        drawPart(canvas, rig.legRight, lrx, lry, 0.50f, 0.14f, bodyDeg + legRightDeg, 0.54f, 0.48f)
        // Bone Layer 3: White sailor dress torso
        drawPart(canvas, rig.torso, bx, by, 0.50f, 0.88f, bodyDeg, 0.68f, 0.64f)
        // Bone Layer 4: Twin tails
        drawPart(canvas, rig.hairLeft, hlx, hly, 0.84f, 0.08f, hDeg + hairLeftSpring.value.coerceIn(-36f, 36f), 0.72f, 0.72f)
        drawPart(canvas, rig.hairRight, hrx, hry, 0.16f, 0.08f, hDeg + hairRightSpring.value.coerceIn(-36f, 36f), 0.72f, 0.72f)
        // Bone Layer 5: Head base + LIVE procedural vector eyes, brows, mouth, blush!
        drawHeadWithLiveFace(canvas, hx, hy, hDeg)
        // Bone Layer 6: Ahoge with spring physics
        drawPart(canvas, rig.ahoge, ahx, ahy, 0.30f, 0.94f, hDeg + ahogeSpring.value.coerceIn(-42f, 42f), 0.54f, 0.54f)

        // Handheld Props in front of torso/chin (hugged by arms!)
        if (pillowAlpha > 0.02f && pillowHoldMix >= 0.35f) {
            val frontA = pillowAlpha * ((pillowHoldMix - 0.35f) / 0.35f).coerceIn(0f, 1f)
            drawWhitePillow(canvas, alpha = frontA, holdMix = pillowHoldMix, noAlpha = pillowNoAlpha)
        }
        if (chipsAlpha > 0.02f) {
            drawChipsBagProp(canvas, bx, by, chipsAlpha)
        }
        if (melonAlpha > 0.02f) {
            drawWatermelonProp(canvas, bx, by, melonAlpha)
        }
        if (signAlpha > 0.02f) {
            val txt = if (currentAction == PetAction.SIGN_YES) "YES" else signDisplayText
            drawPinkSignProp(canvas, bx, by, signAlpha, txt, flip < 0f)
        }

        // Bone Layer 7: Arms (drawn cleanly in front of held props so paws hug the edges!)
        drawPart(canvas, rig.armLeft, alx, aly, 0.82f, 0.48f, bodyDeg + armLeftDeg, 0.60f, 0.60f)
        drawPart(canvas, rig.armRight, arx, ary, 0.18f, 0.48f, bodyDeg + armRightDeg, 0.60f, 0.60f)

        // Lifted potato chip right at right paw when eating chips!
        if (chipsAlpha > 0.2f && chipLiftT in 0.12f..0.68f) {
            val (px, py) = childPos(arx, ary, bodyDeg + armRightDeg, 46f, 0f)
            drawSingleChip(canvas, px, py, chipsAlpha)
        }

        // Cozy draped pink quilt tucked over body when sleeping / waking!
        if (blanketAlpha > 0.02f) {
            drawPinkBlanket(canvas, blanketAlpha, blanketSlip)
        }

        canvas.restore() // end squash-stretch

        // Pure comic visual effects (ZERO speech bubbles!)
        if (currentAction == PetAction.SLEEPING || currentAction == PetAction.RETURN_TO_SLEEP) {
            val zA = if (currentAction == PetAction.SLEEPING) 1f else (actionTime / 0.95f).coerceIn(0f, 1f)
            drawFloatingZzz(canvas, zA, flip < 0f)
        }
        if (startleExclaim > 0.05f) {
            drawStartleExclaim(canvas, startleExclaim, flip < 0f)
        }
        if (steamAlpha > 0.05f) {
            drawPoutSteam(canvas, steamAlpha)
        }
        if (sparkleAlpha > 0.05f) {
            drawHappySparkles(canvas, sparkleAlpha)
        }
        if (mathAlpha > 0.05f) {
            drawMathFormulas(canvas, mathAlpha, flip < 0f)
        }
        if (impactBurst > 0.02f) {
            drawBonkImpact(canvas, impactBurst)
        }

        canvas.restore()
    }

    private fun drawHeadWithLiveFace(canvas: Canvas, hx: Float, hy: Float, headDeg: Float) {
        val bmp = rig.headBase
        val sx = 0.82f
        val sy = 0.82f
        val w = bmp.width * sx
        val h = bmp.height * sy
        val left = hx - w * 0.50f
        val top = hy - h * 0.86f

        canvas.save()
        canvas.rotate(headDeg, hx, hy)
        canvas.translate(left, top)
        canvas.scale(sx, sy)

        // Draw faceless chibi head base
        canvas.drawBitmap(bmp, 0f, 0f, bmpPaint)

        // Now draw live procedural anime eyes, eyebrows, mouth, cheek blush in headBase 220x173 space!
        val bw = bmp.width.toFloat()
        val bh = bmp.height.toFloat()
        val lx = bw * 0.345f
        val rx = bw * 0.665f
        val ey = bh * 0.695f
        val mx = bw * 0.505f
        val my = bh * 0.825f

        // Extra puffy rosy cheeks when pouting or chewing
        if (cheekPuff > 0.05f) {
            fillPaint.color = Color.argb((75 * cheekPuff).toInt(), 255, 148, 162)
            canvas.drawOval(lx - 26f, ey + 10f, lx + 8f, ey + 28f, fillPaint)
            canvas.drawOval(rx - 8f, ey + 10f, rx + 26f, ey + 28f, fillPaint)
        }

        // Shy diagonal anime blush lines `///`
        if (blushLinesAlpha > 0.05f) {
            strokePaint.color = Color.argb((180 * blushLinesAlpha).toInt(), 238, 108, 128)
            strokePaint.strokeWidth = 3.2f
            for (i in -1..1) {
                val ox = mx + i * 9f
                canvas.drawLine(ox + 3f, ey + 8f, ox - 3f, ey + 21f, strokePaint)
            }
        }

        // Under-eye sleepy dark circles (Pillow NO state)
        if (darkCircleAlpha > 0.05f) {
            strokePaint.color = Color.argb((165 * darkCircleAlpha).toInt(), 170, 118, 130)
            strokePaint.strokeWidth = 3.6f
            tmpRect.set(lx - 17f, ey + 11f, lx + 17f, ey + 24f)
            canvas.drawArc(tmpRect, 15f, 150f, false, strokePaint)
            tmpRect.set(rx - 17f, ey + 11f, rx + 17f, ey + 24f)
            canvas.drawArc(tmpRect, 15f, 150f, false, strokePaint)
        }

        // Eyes
        when (eyeStyle) {
            EyeStyle.BONK_SQUEEZE -> {
                strokePaint.color = inkColor
                strokePaint.strokeWidth = 7.5f
                tmpPath.reset()
                tmpPath.moveTo(lx - 20f, ey - 13f)
                tmpPath.lineTo(lx + 14f, ey)
                tmpPath.lineTo(lx - 20f, ey + 13f)
                canvas.drawPath(tmpPath, strokePaint)

                tmpPath.reset()
                tmpPath.moveTo(rx + 20f, ey - 13f)
                tmpPath.lineTo(rx - 14f, ey)
                tmpPath.lineTo(rx + 20f, ey + 13f)
                canvas.drawPath(tmpPath, strokePaint)
            }
            EyeStyle.CHEW_ARC -> {
                strokePaint.color = inkColor
                strokePaint.strokeWidth = 6.5f
                canvas.drawLine(lx - 20f, ey + 2f, lx + 18f, ey + 2f, strokePaint)
                canvas.drawLine(rx - 18f, ey + 2f, rx + 20f, ey + 2f, strokePaint)
            }
            EyeStyle.WINK -> {
                drawAnimeOpenEye(canvas, lx, ey, 1.02f, 1.02f, gazeX, gazeY)
                strokePaint.color = inkColor
                strokePaint.strokeWidth = 7f
                tmpPath.reset()
                tmpPath.moveTo(rx + 18f, ey - 12f)
                tmpPath.lineTo(rx - 14f, ey + 1f)
                tmpPath.lineTo(rx + 18f, ey + 12f)
                canvas.drawPath(tmpPath, strokePaint)
            }
            EyeStyle.NORMAL -> {
                if (eyelidOpen < 0.14f) {
                    // Peaceful curved sleeping closed eyes
                    strokePaint.color = inkColor
                    strokePaint.strokeWidth = 6.2f
                    tmpRect.set(lx - 20f, ey - 10f, lx + 20f, ey + 12f)
                    canvas.drawArc(tmpRect, 18f, 144f, false, strokePaint)
                    tmpRect.set(rx - 20f, ey - 10f, rx + 20f, ey + 12f)
                    canvas.drawArc(tmpRect, 18f, 144f, false, strokePaint)
                } else {
                    drawAnimeOpenEye(canvas, lx, ey, eyelidOpen, pupilScale, gazeX, gazeY)
                    drawAnimeOpenEye(canvas, rx, ey, eyelidOpen, pupilScale, gazeX, gazeY)
                }
            }
        }

        // Eyebrows (delicate anime brown ink!)
        if (browAlpha > 0.04f) {
            strokePaint.color = Color.argb((235 * browAlpha).toInt(), Color.red(browInkColor), Color.green(browInkColor), Color.blue(browInkColor))
            strokePaint.strokeWidth = 4.6f
            val tilt = browAngle * 10f
            val lift = if (browAngle < 0f) -7f else 0f
            canvas.drawLine(lx - 15f, ey - 26f + lift - tilt * 0.45f, lx + 16f, ey - 24f + lift + tilt * 0.7f, strokePaint)
            canvas.drawLine(rx + 15f, ey - 26f + lift - tilt * 0.45f, rx - 16f, ey - 24f + lift + tilt * 0.7f, strokePaint)
        }

        // Sliding blue sweat drop on right temple when startled!
        if (sweatAlpha > 0.05f) {
            val dropSlide = (actionTime * 16f).coerceAtMost(14f)
            val dx = bw * 0.80f
            val dy = bh * 0.42f + dropSlide
            tmpPath.reset()
            tmpPath.moveTo(dx, dy - 12f)
            tmpPath.cubicTo(dx - 11f, dy + 4f, dx - 9f, dy + 15f, dx, dy + 15f)
            tmpPath.cubicTo(dx + 9f, dy + 15f, dx + 11f, dy + 4f, dx, dy - 12f)
            tmpPath.close()
            fillPaint.color = Color.argb((240 * sweatAlpha).toInt(), 125, 206, 255)
            canvas.drawPath(tmpPath, fillPaint)
            strokePaint.color = Color.argb((230 * sweatAlpha).toInt(), 42, 27, 29)
            strokePaint.strokeWidth = 2.8f
            canvas.drawPath(tmpPath, strokePaint)
        }

        // Mouth
        drawMouth(canvas, mx, my, mouthStyle)

        canvas.restore()
    }

    private fun drawAnimeOpenEye(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        open: Float,
        pScale: Float,
        gx: Float,
        gy: Float
    ) {
        val ew = 22f
        val eh = (21f * open.coerceIn(0.25f, 1.18f))

        canvas.save()
        // Clip cleanly to upper eyelid height when half-lidded so iris never spills above lash!
        val lidTop = if (open < 0.88f) cy - eh + eh * (1f - open) * 0.55f else cy - eh - 4f
        canvas.clipRect(cx - ew - 6f, lidTop, cx + ew + 6f, cy + eh + 8f)

        // White sclera (soft lower contour, no heavy black circle underneath!)
        fillPaint.color = Color.WHITE
        canvas.drawOval(cx - ew, cy - eh, cx + ew, cy + eh, fillPaint)
        strokePaint.color = Color.argb(120, 85, 55, 62)
        strokePaint.strokeWidth = 2.5f
        canvas.drawOval(cx - ew, cy - eh, cx + ew, cy + eh, strokePaint)

        // Glossy red-pink gradient anime iris
        val iw = 16.5f * pScale
        val ih = (17.5f * pScale).coerceAtMost(eh * 0.96f)
        val ix = cx + gx
        val iy = cy + gy + 1.5f
        fillPaint.shader = LinearGradient(
            ix, iy - ih, ix, iy + ih,
            intArrayOf(Color.rgb(122, 34, 62), Color.rgb(212, 72, 108), Color.rgb(252, 162, 182)),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawOval(ix - iw, iy - ih, ix + iw, iy + ih, fillPaint)
        fillPaint.shader = null

        // Subtle dark pupil center
        fillPaint.color = Color.argb(135, 76, 18, 38)
        canvas.drawOval(ix - iw * 0.42f, iy - ih * 0.42f, ix + iw * 0.42f, iy + ih * 0.36f, fillPaint)

        // Crisp anime specular highlights
        fillPaint.color = Color.WHITE
        canvas.drawOval(ix - iw * 0.62f, iy - ih * 0.68f, ix - iw * 0.04f, iy - ih * 0.12f, fillPaint)
        canvas.drawCircle(ix + iw * 0.34f, iy + ih * 0.34f, (3.2f * pScale).coerceAtLeast(1.8f), fillPaint)

        canvas.restore()

        // Thick iconic upper chibi eyelash
        strokePaint.color = inkColor
        strokePaint.strokeWidth = 7.2f
        if (open < 0.85f) {
            canvas.drawLine(cx - ew - 2f, lidTop, cx + ew + 2f, lidTop, strokePaint)
        } else {
            tmpRect.set(cx - ew - 1f, cy - eh - 1f, cx + ew + 1f, cy + eh)
            canvas.drawArc(tmpRect, 192f, 156f, false, strokePaint)
        }
    }

    private fun drawMouth(canvas: Canvas, mx: Float, my: Float, style: MouthStyle) {
        when (style) {
            MouthStyle.SMILE -> {
                fillPaint.color = Color.rgb(238, 122, 140)
                tmpRect.set(mx - 12f, my - 8f, mx + 12f, my + 12f)
                canvas.drawArc(tmpRect, 0f, 180f, true, fillPaint)
                strokePaint.color = inkColor
                strokePaint.strokeWidth = 3.6f
                canvas.drawArc(tmpRect, 0f, 180f, true, strokePaint)
            }
            MouthStyle.SLEEP_O -> {
                fillPaint.color = Color.rgb(236, 134, 150)
                canvas.drawOval(mx - 5f, my - 4f, mx + 5f, my + 5f, fillPaint)
                strokePaint.color = inkColor
                strokePaint.strokeWidth = 3f
                canvas.drawOval(mx - 5f, my - 4f, mx + 5f, my + 5f, strokePaint)
            }
            MouthStyle.SHOCK_O -> {
                fillPaint.color = Color.rgb(236, 118, 136)
                canvas.drawOval(mx - 7.5f, my - 6.5f, mx + 7.5f, my + 7.5f, fillPaint)
                strokePaint.color = inkColor
                strokePaint.strokeWidth = 3.2f
                canvas.drawOval(mx - 7.5f, my - 6.5f, mx + 7.5f, my + 7.5f, strokePaint)
            }
            MouthStyle.FROWN -> {
                strokePaint.color = inkColor
                strokePaint.strokeWidth = 3.8f
                tmpRect.set(mx - 9f, my - 1f, mx + 9f, my + 12f)
                canvas.drawArc(tmpRect, 200f, 140f, false, strokePaint)
            }
            MouthStyle.POUT_Y -> {
                // Cute puffed-cheek inverted-Y pout `人`
                strokePaint.color = inkColor
                strokePaint.strokeWidth = 3.6f
                canvas.drawLine(mx - 7f, my + 1f, mx + 1f, my + 1f, strokePaint)
                canvas.drawLine(mx + 1f, my + 1f, mx + 6f, my - 5f, strokePaint)
                canvas.drawLine(mx + 1f, my + 1f, mx + 6f, my + 6f, strokePaint)
            }
            MouthStyle.SHOUT -> {
                fillPaint.color = Color.rgb(235, 114, 132)
                canvas.drawOval(mx - 17f, my - 11f, mx + 17f, my + 17f, fillPaint)
                strokePaint.color = inkColor
                strokePaint.strokeWidth = 3.8f
                canvas.drawOval(mx - 17f, my - 11f, mx + 17f, my + 17f, strokePaint)
            }
            MouthStyle.CHEW -> {
                val m = abs(sin(globalTime * 12f))
                strokePaint.color = inkColor
                strokePaint.strokeWidth = 3.6f
                canvas.drawLine(mx - 8f, my + 1f, mx + 1f, my + 1f - m * 2f, strokePaint)
                canvas.drawLine(mx + 1f, my + 1f - m * 2f, mx + 7f, my - 4f, strokePaint)
                canvas.drawLine(mx + 1f, my + 1f - m * 2f, mx + 7f, my + 6f, strokePaint)
            }
        }
    }

    private fun drawWhitePillow(canvas: Canvas, alpha: Float, holdMix: Float, noAlpha: Float) {
        val a = (255 * alpha.coerceIn(0f, 1f)).toInt()
        if (a <= 4) return
        // Smoothly morphs pillow position from behind-head bed pillow -> front chest hugged pillow!
        val cx = 132f + (160f - 132f) * holdMix
        val cy = 224f + (214f - 224f) * holdMix
        val rw = 94f + (82f - 94f) * holdMix
        val rh = 44f + (40f - 44f) * holdMix

        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(-10f * (1f - holdMix))

        // Fluffy pinched-corner pillow contour
        tmpPath.reset()
        tmpPath.moveTo(-rw, -rh * 0.45f)
        tmpPath.cubicTo(-rw * 0.45f, -rh * 1.06f, rw * 0.45f, -rh * 1.06f, rw, -rh * 0.45f)
        tmpPath.cubicTo(rw * 1.08f, 0f, rw * 1.06f, rh * 0.65f, rw * 0.92f, rh * 0.85f)
        tmpPath.cubicTo(rw * 0.4f, rh * 1.05f, -rw * 0.4f, rh * 1.05f, -rw * 0.92f, rh * 0.85f)
        tmpPath.cubicTo(-rw * 1.06f, rh * 0.65f, -rw * 1.08f, 0f, -rw, -rh * 0.45f)
        tmpPath.close()

        fillPaint.color = Color.argb(a, 248, 250, 255)
        canvas.drawPath(tmpPath, fillPaint)

        // Soft cool pillow lower shade
        fillPaint.color = Color.argb((a * 0.35f).toInt(), 184, 198, 224)
        canvas.drawOval(-rw * 0.85f, rh * 0.25f, rw * 0.85f, rh * 0.92f, fillPaint)

        strokePaint.color = Color.argb(a, 42, 27, 29)
        strokePaint.strokeWidth = 5.5f
        canvas.drawPath(tmpPath, strokePaint)

        // Soft pink "NO" text fading cleanly onto the hugged pillow!
        if (noAlpha > 0.05f) {
            val na = (a * noAlpha.coerceIn(0f, 1f)).toInt()
            textPaint.style = Paint.Style.FILL
            textPaint.color = Color.argb(na, 214, 144, 152)
            textPaint.textSize = 42f
            canvas.save()
            if (facingScale < 0f) canvas.scale(-1f, 1f)
            canvas.drawText("NO", 0f, 15f, textPaint)
            canvas.restore()
        }

        canvas.restore()
    }

    private fun drawPinkBlanket(canvas: Canvas, alpha: Float, slip: Float) {
        val a = (255 * alpha.coerceIn(0f, 1f)).toInt()
        if (a <= 4) return
        val dropY = slip * 46f

        canvas.save()
        canvas.translate(0f, dropY)
        // Soft curved draped quilt covering torso & legs on right/bottom!
        tmpPath.reset()
        tmpPath.moveTo(116f, 278f)
        tmpPath.cubicTo(132f, 208f, 196f, 178f, 266f, 192f)
        tmpPath.cubicTo(286f, 224f, 286f, 266f, 268f, 294f)
        tmpPath.cubicTo(220f, 306f, 156f, 304f, 116f, 278f)
        tmpPath.close()

        fillPaint.color = Color.argb(a, 253, 216, 226)
        canvas.drawPath(tmpPath, fillPaint)

        // Folded lighter top rim highlight
        strokePaint.color = Color.argb((a * 0.85f).toInt(), 255, 240, 245)
        strokePaint.strokeWidth = 7f
        val rim = Path().apply {
            moveTo(126f, 270f)
            cubicTo(142f, 214f, 198f, 188f, 258f, 199f)
        }
        canvas.drawPath(rim, strokePaint)

        strokePaint.color = Color.argb(a, 42, 27, 29)
        strokePaint.strokeWidth = 5.5f
        canvas.drawPath(tmpPath, strokePaint)
        canvas.restore()
    }

    private fun drawChipsBagProp(canvas: Canvas, bx: Float, by: Float, alpha: Float) {
        val a = (255 * alpha.coerceIn(0f, 1f)).toInt()
        if (a <= 4) return
        canvas.save()
        canvas.translate(bx - 4f, by - 12f)
        canvas.rotate(-7f)
        tmpRect.set(-40f, -34f, 40f, 42f)
        fillPaint.color = Color.argb(a, 240, 206, 128)
        canvas.drawRoundRect(tmpRect, 12f, 12f, fillPaint)
        fillPaint.color = Color.argb((a * 0.4f).toInt(), 216, 166, 76)
        canvas.drawRoundRect(-38f, 18f, 38f, 40f, 8f, 8f, fillPaint)
        strokePaint.color = Color.argb(a, 42, 27, 29)
        strokePaint.strokeWidth = 4.8f
        canvas.drawRoundRect(tmpRect, 12f, 12f, strokePaint)

        textPaint.style = Paint.Style.FILL
        textPaint.color = Color.argb(a, 255, 252, 240)
        textPaint.textSize = 23f
        canvas.save()
        if (facingScale < 0f) canvas.scale(-1f, 1f)
        canvas.drawText("薯片", 0f, 10f, textPaint)
        canvas.restore()
        canvas.restore()
    }

    private fun drawSingleChip(canvas: Canvas, x: Float, y: Float, alpha: Float) {
        val a = (255 * alpha.coerceIn(0f, 1f)).toInt()
        fillPaint.color = Color.argb(a, 250, 224, 146)
        canvas.drawOval(x - 13f, y - 9f, x + 13f, y + 9f, fillPaint)
        strokePaint.color = Color.argb(a, 168, 122, 54)
        strokePaint.strokeWidth = 2.8f
        canvas.drawOval(x - 13f, y - 9f, x + 13f, y + 9f, strokePaint)
    }

    private fun drawWatermelonProp(canvas: Canvas, bx: Float, by: Float, alpha: Float) {
        val a = (255 * alpha.coerceIn(0f, 1f)).toInt()
        if (a <= 4) return
        canvas.save()
        canvas.translate(bx, by - 14f)
        // Curved watermelon wedge with green rind at bottom & juicy red tip up toward mouth!
        tmpRect.set(-54f, -44f, 54f, 52f)
        fillPaint.color = Color.argb(a, 78, 174, 96)
        canvas.drawArc(tmpRect, 12f, 156f, true, fillPaint)
        tmpRect.set(-46f, -38f, 46f, 44f)
        fillPaint.color = Color.argb(a, 212, 240, 190)
        canvas.drawArc(tmpRect, 15f, 150f, true, fillPaint)
        tmpRect.set(-41f, -34f, 41f, 38f)
        fillPaint.color = Color.argb(a, 238, 92, 104)
        canvas.drawArc(tmpRect, 16f, 148f, true, fillPaint)
        // Little seeds
        fillPaint.color = Color.argb(a, 42, 27, 29)
        canvas.drawOval(-18f, 6f, -12f, 13f, fillPaint)
        canvas.drawOval(-3f, 14f, 3f, 21f, fillPaint)
        canvas.drawOval(12f, 6f, 18f, 13f, fillPaint)
        // Crisp ink outline
        tmpRect.set(-54f, -44f, 54f, 52f)
        strokePaint.color = Color.argb(a, 42, 27, 29)
        strokePaint.strokeWidth = 4.8f
        canvas.drawArc(tmpRect, 12f, 156f, true, strokePaint)
        canvas.restore()
    }

    private fun drawPinkSignProp(
        canvas: Canvas,
        bx: Float,
        by: Float,
        alpha: Float,
        text: String,
        flipped: Boolean
    ) {
        val a = (255 * alpha.coerceIn(0f, 1f)).toInt()
        if (a <= 4) return
        canvas.save()
        canvas.translate(bx, by - 18f)
        tmpRect.set(-64f, -36f, 64f, 36f)
        fillPaint.color = Color.argb(a, 255, 210, 222)
        canvas.drawRoundRect(tmpRect, 18f, 18f, fillPaint)
        strokePaint.color = Color.argb(a, 42, 27, 29)
        strokePaint.strokeWidth = 5f
        canvas.drawRoundRect(tmpRect, 18f, 18f, strokePaint)

        canvas.save()
        if (flipped) canvas.scale(-1f, 1f)
        textPaint.style = Paint.Style.FILL
        textPaint.color = Color.argb(a, 206, 58, 86)
        textPaint.textSize = when {
            text.length <= 3 -> 30f
            text.length <= 5 -> 22f
            else -> 17f
        }
        canvas.drawText(text, 0f, textPaint.textSize * 0.36f, textPaint)
        canvas.restore()
        canvas.restore()
    }

    private fun drawFloatingZzz(canvas: Canvas, alpha: Float, flipped: Boolean) {
        canvas.save()
        if (flipped) canvas.scale(-1f, 1f, 160f, 160f)
        for (i in 0 until 3) {
            val ph = ((globalTime * 0.55f + i * 0.33f) % 1f)
            val a = (sin(ph * PI.toFloat()) * 245 * alpha).toInt().coerceIn(0, 255)
            val x = 216f + ph * 34f
            val y = 104f - ph * 64f
            val sz = 18f + ph * 16f
            textPaint.textSize = sz
            textPaint.style = Paint.Style.STROKE
            textPaint.strokeWidth = 4.5f
            textPaint.color = Color.argb(a, 32, 52, 118)
            canvas.drawText("Z", x, y, textPaint)
            textPaint.style = Paint.Style.FILL
            textPaint.color = Color.argb(a, 78, 152, 255)
            canvas.drawText("Z", x, y, textPaint)
        }
        canvas.restore()
    }

    private fun drawStartleExclaim(canvas: Canvas, alpha: Float, flipped: Boolean) {
        val a = (255 * alpha.coerceIn(0f, 1f)).toInt()
        canvas.save()
        if (flipped) canvas.scale(-1f, 1f, 160f, 160f)
        textPaint.textSize = 44f
        textPaint.style = Paint.Style.STROKE
        textPaint.strokeWidth = 6f
        textPaint.color = Color.argb(a, 42, 27, 29)
        canvas.drawText("!", 248f, 82f, textPaint)
        textPaint.style = Paint.Style.FILL
        textPaint.color = Color.argb(a, 255, 86, 98)
        canvas.drawText("!", 248f, 82f, textPaint)
        canvas.restore()
    }

    private fun drawPoutSteam(canvas: Canvas, alpha: Float) {
        val cyc = (globalTime * 0.95f) % 1f
        val a = ((1f - cyc) * 235 * alpha).toInt().coerceIn(0, 255)
        val cx = 82f - cyc * 14f
        val cy = 84f - cyc * 34f
        val r = 13f + cyc * 7f
        val pts = listOf(cx to cy, (cx - r * 0.85f) to (cy + r * 0.35f), (cx + r * 0.8f) to (cy + r * 0.28f))
        fillPaint.color = Color.argb(a, 42, 27, 29)
        pts.forEach { (px, py) -> canvas.drawCircle(px, py, r * 1.22f, fillPaint) }
        fillPaint.color = Color.argb(a, 252, 248, 250)
        pts.forEach { (px, py) -> canvas.drawCircle(px, py, r * 0.92f, fillPaint) }
    }

    private fun drawHappySparkles(canvas: Canvas, alpha: Float) {
        val pulse = 0.78f + 0.22f * sin(globalTime * 8f)
        val a = (240 * alpha).toInt().coerceIn(0, 255)
        val stars = listOf(Triple(52f, 84f, 18f), Triple(268f, 76f, 20f), Triple(252f, 128f, 13f))
        for ((sx, sy, sr) in stars) {
            val r = sr * pulse
            tmpPath.reset()
            tmpPath.moveTo(sx, sy - r)
            tmpPath.quadTo(sx, sy, sx + r, sy)
            tmpPath.quadTo(sx, sy, sx, sy + r)
            tmpPath.quadTo(sx, sy, sx - r, sy)
            tmpPath.quadTo(sx, sy, sx, sy - r)
            tmpPath.close()
            fillPaint.color = Color.argb(a, 255, 224, 102)
            canvas.drawPath(tmpPath, fillPaint)
            strokePaint.color = Color.argb(a, 228, 146, 46)
            strokePaint.strokeWidth = 3f
            canvas.drawPath(tmpPath, strokePaint)
        }
    }

    private fun drawMathFormulas(canvas: Canvas, alpha: Float, flipped: Boolean) {
        canvas.save()
        if (flipped) canvas.scale(-1f, 1f, 160f, 160f)
        val items = listOf("S=πR²", "f(x)", "∑", "∫dx")
        textPaint.style = Paint.Style.FILL
        textPaint.textSize = 20f
        for (i in items.indices) {
            val ph = ((globalTime * 0.45f + i * 0.25f) % 1f)
            val a = (sin(ph * PI.toFloat()) * 190 * alpha).toInt().coerceIn(0, 255)
            val x = if (i % 2 == 0) 64f + ph * 22f else 256f - ph * 22f
            val y = 148f - ph * 86f
            textPaint.color = Color.argb(a, 232, 236, 255)
            canvas.drawText(items[i], x, y, textPaint)
        }
        canvas.restore()
    }

    private fun drawBonkImpact(canvas: Canvas, burst: Float) {
        val p = 1f - burst
        val a = (255 * burst).toInt().coerceIn(0, 255)
        val cx = 258f
        val cy = 208f
        val r0 = 14f + p * 18f
        val r1 = 30f + p * 44f
        strokePaint.strokeWidth = 5.5f * (0.4f + burst * 0.6f)
        for (i in 0 until 6) {
            val ang = i * (PI / 3.0) + p * 0.35
            strokePaint.color = if (i % 2 == 0) Color.argb(a, 255, 214, 79) else Color.argb(a, 255, 108, 114)
            canvas.drawLine(
                cx + (cos(ang) * r0).toFloat(),
                cy + (sin(ang) * r0).toFloat(),
                cx + (cos(ang) * r1).toFloat(),
                cy + (sin(ang) * r1).toFloat(),
                strokePaint
            )
        }
    }

    private fun childPos(px: Float, py: Float, parentDeg: Float, lx: Float, ly: Float): Pair<Float, Float> {
        val rad = parentDeg * (PI / 180.0)
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        return (px + lx * c - ly * s) to (py + lx * s + ly * c)
    }

    private fun drawPart(
        canvas: Canvas,
        bmp: Bitmap,
        wx: Float,
        wy: Float,
        pivotX: Float,
        pivotY: Float,
        angleDeg: Float,
        scaleX: Float,
        scaleY: Float
    ) {
        matrix.reset()
        matrix.postTranslate(-bmp.width * pivotX, -bmp.height * pivotY)
        matrix.postScale(scaleX, scaleY)
        matrix.postRotate(angleDeg)
        matrix.postTranslate(wx, wy)
        canvas.drawBitmap(bmp, matrix, bmpPaint)
    }
}
