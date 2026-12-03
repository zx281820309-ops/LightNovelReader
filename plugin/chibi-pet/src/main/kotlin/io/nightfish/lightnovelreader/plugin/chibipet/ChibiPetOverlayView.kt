package io.nightfish.lightnovelreader.plugin.chibipet

import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import io.nightfish.lightnovelreader.api.plugin.ReaderOverlayCallback
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot

/**
 * Full-screen transparent overlay View that ONLY captures touches inside the pet's hitbox
 * (100% pass-through everywhere else), driving the unified 11-bone ChibiRigEngine at 60/120fps.
 * Zero speech bubbles.
 */
class ChibiPetOverlayView(
    context: Context,
    private val rigBitmaps: RigBitmaps,
    private val configStore: ChibiPetConfigStore,
    private val hostCallback: ReaderOverlayCallback
) : View(context), Choreographer.FrameCallback {

    private val engine = ChibiRigEngine(rigBitmaps)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val density = context.resources.displayMetrics.density

    private var config: ChibiPetConfig = configStore.current
    private val configListener: (ChibiPetConfig) -> Unit = { updated ->
        mainHandler.post {
            config = updated
            if (!isWalking && !isDragging) {
                targetFracX = updated.anchorX
                targetFracY = updated.anchorY
            }
            invalidate()
        }
    }

    // Current & target normalized screen coordinates (0..1)
    private var fracX = config.anchorX
    private var fracY = config.anchorY
    private var targetFracX = config.anchorX
    private var targetFracY = config.anchorY
    private var isWalking = false
    private var walkArrivedAction: PetAction? = null

    // Interaction & timing state
    private var lastFrameNanos = 0L
    private var running = false
    private var stateElapsed = 0f
    private var lastActivityMs = System.currentTimeMillis()
    private var lastPageMs = System.currentTimeMillis()
    private var lastProgress = -1f
    private var sessionSeconds = 0
    private var lastDisturbSec = 0
    private var lastMilestoneMin = 0
    private var snackToggle = 0
    private var tapCounter = 0
    private val flipTimes = ArrayDeque<Long>()

    // Touch / drag / long-press tracking
    private var pointerDownInPet = false
    private var isDragging = false
    private var downX = 0f
    private var downY = 0f
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var lastTouchTime = 0L
    private var longPressFired = false
    private val longPressRunnable = Runnable {
        if (pointerDownInPet && !isDragging) {
            longPressFired = true
            pointerDownInPet = false
            showQuickActionDialog()
        }
    }

    init {
        isClickable = false
        isFocusable = false
        setWillNotDraw(false)
        configStore.addListener(configListener)
    }

    fun onReadingStateChanged(chapterId: String, readingProgress: Float, seconds: Int) {
        sessionSeconds = seconds
        val now = System.currentTimeMillis()
        if (lastProgress >= 0f && abs(readingProgress - lastProgress) > 0.015f) {
            lastPageMs = now
            flipTimes.addLast(now)
            while (flipTimes.isNotEmpty() && now - flipTimes.first() > 5500L) {
                flipTimes.removeFirst()
            }
            if (flipTimes.size >= 4 && engine.currentAction == PetAction.IDLE) {
                flipTimes.clear()
                switchAction(PetAction.THINK_MATH)
            }
        }
        lastProgress = readingProgress
    }

    fun dispose() {
        stopLoop()
        mainHandler.removeCallbacks(longPressRunnable)
        configStore.removeListener(configListener)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startLoop()
    }

    override fun onDetachedFromWindow() {
        stopLoop()
        mainHandler.removeCallbacks(longPressRunnable)
        super.onDetachedFromWindow()
    }

    private fun startLoop() {
        if (running) return
        running = true
        lastFrameNanos = 0L
        Choreographer.getInstance().postFrameCallback(this)
    }

    private fun stopLoop() {
        if (!running) return
        running = false
        Choreographer.getInstance().removeFrameCallback(this)
    }

    private fun petDrawSizePx(): Float = 112f * density * config.scale

    private fun petCenterPx(): Pair<Float, Float> {
        val sz = petDrawSizePx()
        val half = sz * 0.5f
        val minX = half + 6f * density
        val maxX = (width - half - 6f * density).coerceAtLeast(minX)
        val minY = half + 32f * density
        val maxY = (height - half - 46f * density).coerceAtLeast(minY)
        return (minX + (maxX - minX) * fracX) to (minY + (maxY - minY) * fracY)
    }

    private fun isInsidePet(x: Float, y: Float): Boolean {
        val (cx, cy) = petCenterPx()
        val r = petDrawSizePx() * 0.46f
        return hypot(x - cx, y - cy) <= r
    }

    private fun switchAction(next: PetAction) {
        stateElapsed = 0f
        engine.setAction(next)
    }

    private fun startWalkTo(destX: Float, destY: Float, angry: Boolean, onArrived: PetAction) {
        targetFracX = destX.coerceIn(0.05f, 0.95f)
        targetFracY = destY.coerceIn(0.15f, 0.85f)
        isWalking = true
        walkArrivedAction = onArrived
        engine.facingLeft = targetFracX < fracX
        switchAction(if (angry) PetAction.WALK_ANGRY else PetAction.WALK_HAPPY)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!running) return
        val dt = if (lastFrameNanos == 0L) 1f / 60f else ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0.004f, 0.045f)
        lastFrameNanos = frameTimeNanos

        stepBehavior(dt)
        engine.step(dt) {
            hostCallback.requestContentShake()
        }
        invalidate()
        Choreographer.getInstance().postFrameCallback(this)
    }

    private fun stepBehavior(dt: Float) {
        if (isDragging) return
        stateElapsed += dt

        // Smooth positional movement while walking or snapping back to anchor
        if (isWalking) {
            val dx = targetFracX - fracX
            val dy = targetFracY - fracY
            val dist = hypot(dx, dy)
            val speed = if (engine.currentAction == PetAction.WALK_ANGRY) 0.42f else 0.34f
            if (dist <= speed * dt + 0.005f) {
                fracX = targetFracX
                fracY = targetFracY
                isWalking = false
                val arrived = walkArrivedAction ?: PetAction.IDLE
                walkArrivedAction = null
                if (arrived == PetAction.IDLE) {
                    engine.facingLeft = false
                } else if (arrived == PetAction.BONK_TEXT) {
                    // Face toward center text when bonking!
                    engine.facingLeft = fracX >= 0.5f
                }
                switchAction(arrived)
            } else {
                fracX += (dx / dist) * speed * dt
                fracY += (dy / dist) * speed * dt
            }
        } else {
            val k = 1f - exp(-9f * dt)
            fracX += (targetFracX - fracX) * k
            fracY += (targetFracY - fracY) * k
        }

        val now = System.currentTimeMillis()
        when (engine.currentAction) {
            PetAction.IDLE -> {
                // Idle -> curl into pillow & blanket sleeping after 60s of stillness
                if (now - lastPageMs > 60_000L && now - lastActivityMs > 50_000L) {
                    switchAction(PetAction.SLEEPING)
                    return
                }
                // Reading milestone pink sign every 15 minutes
                val readMin = sessionSeconds / 60
                if (readMin >= 15 && readMin % 15 == 0 && readMin != lastMilestoneMin) {
                    lastMilestoneMin = readMin
                    engine.signDisplayText = config.customSignText.ifBlank {
                        if (readMin >= 30) "歇会儿嘛" else "看${readMin}分啦"
                    }
                    switchAction(PetAction.PINK_SIGN)
                    return
                }
                // Autonomous playful text-bonk disturbance
                val interval = when (config.disturbMode) {
                    ChibiPetConfig.DISTURB_LIVELY -> 180
                    ChibiPetConfig.DISTURB_NORMAL -> 600
                    else -> Int.MAX_VALUE
                }
                if (config.disturbMode != ChibiPetConfig.DISTURB_QUIET &&
                    sessionSeconds - lastDisturbSec >= interval &&
                    now - lastActivityMs > 40_000L
                ) {
                    lastDisturbSec = sessionSeconds
                    val destX = if (fracX >= 0.5f) 0.58f else 0.42f
                    startWalkTo(destX, 0.48f, angry = true, onArrived = PetAction.BONK_TEXT)
                }
            }

            PetAction.WAKE_STARTLED -> {
                // Continuous transition directly into hugging the SAME white pillow "NO"!
                if (stateElapsed >= 0.92f) {
                    switchAction(PetAction.PILLOW_NO)
                }
            }

            PetAction.PILLOW_NO -> {
                // Untouched for 4.5s -> drowsily curl back into pillow & blanket!
                if (stateElapsed >= 4.5f) {
                    switchAction(PetAction.RETURN_TO_SLEEP)
                }
            }

            PetAction.RETURN_TO_SLEEP -> {
                if (stateElapsed >= 0.98f) {
                    switchAction(PetAction.SLEEPING)
                }
            }

            PetAction.BONK_TEXT -> {
                // Two fist slams (~1.3s) -> drop down sitting & pouting!
                if (stateElapsed >= 1.35f) {
                    switchAction(PetAction.SIT_POUT)
                }
            }

            PetAction.SIT_POUT -> {
                // Never block reading forever: if ignored for 12s, march grumpily back home
                if (stateElapsed >= 12f) {
                    startWalkTo(config.anchorX, config.anchorY, angry = true, onArrived = PetAction.IDLE)
                }
            }

            PetAction.SIGN_YES -> {
                if (stateElapsed >= 1.1f) {
                    switchAction(PetAction.EAT_CHIPS)
                }
            }

            PetAction.EAT_CHIPS, PetAction.EAT_MELON -> {
                if (stateElapsed >= 4.6f) {
                    if (hypot(fracX - config.anchorX, fracY - config.anchorY) > 0.12f) {
                        startWalkTo(config.anchorX, config.anchorY, angry = false, onArrived = PetAction.HAPPY_WINK)
                    } else {
                        switchAction(PetAction.HAPPY_WINK)
                    }
                }
            }

            PetAction.HAPPY_WINK -> {
                if (stateElapsed >= 1.45f) {
                    switchAction(PetAction.IDLE)
                }
            }

            PetAction.THINK_MATH -> {
                if (stateElapsed >= 3.8f) {
                    switchAction(PetAction.IDLE)
                }
            }

            PetAction.PINK_SIGN -> {
                if (stateElapsed >= 5.2f) {
                    switchAction(PetAction.IDLE)
                }
            }

            else -> Unit
        }
    }

    private fun handleTap() {
        lastActivityMs = System.currentTimeMillis()
        when (engine.currentAction) {
            PetAction.SLEEPING -> {
                // Smooth eyelid crack -> startled snap -> pillow NO!
                switchAction(PetAction.WAKE_STARTLED)
            }
            PetAction.WAKE_STARTLED -> {
                switchAction(PetAction.PILLOW_NO)
            }
            PetAction.PILLOW_NO, PetAction.RETURN_TO_SLEEP -> {
                // Poked again while refusing to wake up -> wake-up rage! Toss pillow, walk over, bonk text!
                val destX = if (fracX >= 0.5f) 0.58f else 0.42f
                startWalkTo(destX, 0.48f, angry = true, onArrived = PetAction.BONK_TEXT)
            }
            PetAction.SIT_POUT -> {
                // Cheer her up directly with alternating snacks (zero text buttons!)
                snackToggle++
                if (snackToggle % 2 == 1) {
                    switchAction(PetAction.SIGN_YES)
                } else {
                    switchAction(PetAction.EAT_MELON)
                }
            }
            PetAction.PINK_SIGN -> {
                switchAction(PetAction.SIGN_YES)
            }
            PetAction.IDLE -> {
                tapCounter++
                when (tapCounter % 5) {
                    1 -> switchAction(PetAction.HAPPY_WINK)
                    2 -> switchAction(PetAction.EAT_CHIPS)
                    3 -> switchAction(PetAction.EAT_MELON)
                    4 -> {
                        engine.signDisplayText = config.customSignText.ifBlank { "歇会儿嘛" }
                        switchAction(PetAction.PINK_SIGN)
                    }
                    else -> switchAction(PetAction.SLEEPING)
                }
            }
            PetAction.EAT_CHIPS, PetAction.EAT_MELON, PetAction.THINK_MATH -> {
                switchAction(PetAction.HAPPY_WINK)
            }
            else -> Unit
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!isInsidePet(event.x, event.y)) {
                    return false // 100% pass-through to reader!
                }
                pointerDownInPet = true
                isDragging = false
                longPressFired = false
                downX = event.x
                downY = event.y
                lastTouchX = event.x
                lastTouchY = event.y
                lastTouchTime = event.eventTime
                mainHandler.postDelayed(longPressRunnable, 520L)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!pointerDownInPet) return false
                val dist = hypot(event.x - downX, event.y - downY)
                if (!isDragging && dist > touchSlop) {
                    isDragging = true
                    isWalking = false
                    mainHandler.removeCallbacks(longPressRunnable)
                    switchAction(PetAction.DRAGGED)
                }
                if (isDragging && width > 0 && height > 0) {
                    val sz = petDrawSizePx()
                    val spanX = (width - sz - 12f * density).coerceAtLeast(1f)
                    val spanY = (height - sz - 78f * density).coerceAtLeast(1f)
                    val dx = event.x - lastTouchX
                    val dy = event.y - lastTouchY
                    val dtSec = ((event.eventTime - lastTouchTime).coerceAtLeast(8L)) / 1000f
                    fracX = (fracX + dx / spanX).coerceIn(0f, 1f)
                    fracY = (fracY + dy / spanY).coerceIn(0f, 1f)
                    targetFracX = fracX
                    targetFracY = fracY
                    engine.facingLeft = dx < -1f
                    engine.applyDragVelocity(dx / dtSec, dy / dtSec)
                    lastTouchX = event.x
                    lastTouchY = event.y
                    lastTouchTime = event.eventTime
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!pointerDownInPet) return false
                mainHandler.removeCallbacks(longPressRunnable)
                pointerDownInPet = false
                if (isDragging) {
                    isDragging = false
                    val snapX = if (fracX < 0.5f) 0.04f else 0.96f
                    val snapY = fracY.coerceIn(0.12f, 0.86f)
                    targetFracX = snapX
                    targetFracY = snapY
                    engine.facingLeft = false
                    configStore.update { it.copy(anchorX = snapX, anchorY = snapY) }
                    switchAction(PetAction.IDLE)
                } else if (!longPressFired && event.actionMasked == MotionEvent.ACTION_UP) {
                    handleTap()
                }
                return true
            }
        }
        return false
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width == 0 || height == 0) return
        val (cx, cy) = petCenterPx()
        engine.draw(canvas, cx, cy, petDrawSizePx())
    }

    private fun showQuickActionDialog() {
        val items = arrayOf(
            "熟睡（点她触发惊醒→抱枕头 NO）",
            "走过来敲文字 → 坐地气鼓鼓",
            "坐地气鼓鼓（点她喂零食哄好）",
            "吃薯片",
            "啃西瓜",
            "举粉牌",
            "满脑数学公式",
            "开心比耶",
            "打开桌宠设置..."
        )
        runCatching {
            AlertDialog.Builder(context)
                .setTitle("团子骨架动作试玩")
                .setItems(items) { _, which ->
                    lastActivityMs = System.currentTimeMillis()
                    when (which) {
                        0 -> {
                            isWalking = false
                            switchAction(PetAction.SLEEPING)
                        }
                        1 -> {
                            val destX = if (fracX >= 0.5f) 0.58f else 0.42f
                            startWalkTo(destX, 0.48f, angry = true, onArrived = PetAction.BONK_TEXT)
                        }
                        2 -> {
                            isWalking = false
                            switchAction(PetAction.SIT_POUT)
                        }
                        3 -> {
                            isWalking = false
                            switchAction(PetAction.EAT_CHIPS)
                        }
                        4 -> {
                            isWalking = false
                            switchAction(PetAction.EAT_MELON)
                        }
                        5 -> {
                            isWalking = false
                            engine.signDisplayText = config.customSignText.ifBlank { "歇会儿嘛" }
                            switchAction(PetAction.PINK_SIGN)
                        }
                        6 -> {
                            isWalking = false
                            switchAction(PetAction.THINK_MATH)
                        }
                        7 -> {
                            isWalking = false
                            switchAction(PetAction.HAPPY_WINK)
                        }
                        8 -> {
                            AlertDialog.Builder(context)
                                .setTitle("团子桌宠偏好")
                                .setView(ChibiPetSettingsViewBuilder.build(context, configStore))
                                .setPositiveButton("完成", null)
                                .show()
                        }
                    }
                }
                .setNegativeButton("取消", null)
                .show()
        }
    }
}
