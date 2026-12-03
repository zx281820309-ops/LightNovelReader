package indi.dmzz_yyhyy.lightnovelreader.ui.book.reader.pet

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme.colorScheme
import androidx.compose.material3.MaterialTheme.typography
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import indi.dmzz_yyhyy.lightnovelreader.data.pet.PetAssetBundle
import indi.dmzz_yyhyy.lightnovelreader.data.pet.PetDisturbMode
import indi.dmzz_yyhyy.lightnovelreader.data.pet.ReadingPetConfig
import indi.dmzz_yyhyy.lightnovelreader.data.pet.ReadingPetRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

enum class PetState {
    DOZING_PC,
    SLEEPING,
    WAKE_STARTLED,
    PILLOW_NO,
    RETURNING_TO_SLEEP,
    MARCHING_TO_TEXT,
    BONKING_TEXT,
    BONK_FLASH,
    POUTING,
    WALKING_HOME_HAPPY,
    WALKING_HOME_GRUMPY,
    EATING_CHIPS,
    EATING_MELON,
    HAPPY_PEACE,
    SIGN_YES,
    PINK_SIGN,
    THINKING_MATH
}

enum class PetDebugAction {
    SLEEP_WAKE_NO,
    BONK_TEXT,
    POUT,
    PINK_SIGN,
    EAT_CHIPS,
    EAT_MELON,
    THINK_MATH
}

@Composable
fun ReadingPetOverlay(
    repository: ReadingPetRepository,
    config: ReadingPetConfig,
    chapterId: String,
    readingProgress: Float,
    sessionReadingSeconds: Int,
    onTextBonkImpact: () -> Unit,
    onOpenSettings: () -> Unit,
    pendingDebugAction: PetDebugAction? = null,
    onDebugActionConsumed: () -> Unit = {}
) {
    if (!config.enabled) return

    var assets by remember { mutableStateOf<PetAssetBundle?>(null) }
    LaunchedEffect(repository) {
        assets = repository.loadAssets()
    }
    val bundle = assets ?: return

    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val latestOnBonk by rememberUpdatedState(onTextBonkImpact)
    val latestOnOpenSettings by rememberUpdatedState(onOpenSettings)
    val latestConfig by rememberUpdatedState(config)

    var state by remember { mutableStateOf(PetState.DOZING_PC) }
    var stateNonce by remember { mutableIntStateOf(0) }
    var speechText by remember { mutableStateOf<String?>(null) }
    var signText by remember { mutableStateOf("歇会儿嘛") }
    var lastSleepStep by remember { mutableIntStateOf(0) }
    var facingLeft by remember { mutableStateOf(false) }
    var isDragging by remember { mutableStateOf(false) }
    var impactBurstNonce by remember { mutableIntStateOf(0) }
    var lastInteractionMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var lastPageActivityMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var lastDisturbSec by remember { mutableIntStateOf(0) }
    var lastMilestoneMin by remember { mutableIntStateOf(0) }
    var fromWakeUpRage by remember { mutableStateOf(false) }

    // Normalized screen position (0..1)
    val posX = remember { Animatable(config.anchorFractionX) }
    val posY = remember { Animatable(config.anchorFractionY) }

    fun enterState(next: PetState, speech: String? = null) {
        state = next
        stateNonce++
        speechText = speech
    }

    // Track fast page turning -> THINKING_MATH easter egg
    val recentFlipTimes = remember { ArrayDeque<Long>() }
    var lastProgress by remember { mutableFloatStateOf(readingProgress) }
    LaunchedEffect(chapterId, readingProgress) {
        val now = System.currentTimeMillis()
        if (kotlin.math.abs(readingProgress - lastProgress) > 0.015f) {
            lastProgress = readingProgress
            lastPageActivityMs = now
            recentFlipTimes.addLast(now)
            while (recentFlipTimes.isNotEmpty() && now - recentFlipTimes.first() > 5500L) {
                recentFlipTimes.removeFirst()
            }
            if (recentFlipTimes.size >= 4 && state == PetState.DOZING_PC) {
                recentFlipTimes.clear()
                enterState(PetState.THINKING_MATH, "翻太快啦，大脑过载中…")
            }
        }
    }

    // Handle manual preview/test triggers from Settings sheet
    LaunchedEffect(pendingDebugAction) {
        val action = pendingDebugAction ?: return@LaunchedEffect
        lastInteractionMs = System.currentTimeMillis()
        when (action) {
            PetDebugAction.SLEEP_WAKE_NO -> {
                enterState(PetState.SLEEPING, "Zzz… 点我试试惊醒~")
            }
            PetDebugAction.BONK_TEXT -> {
                fromWakeUpRage = false
                enterState(PetState.MARCHING_TO_TEXT, "喂——看小说不理我！")
            }
            PetDebugAction.POUT -> {
                enterState(PetState.POUTING, "哼！人家生气了！")
            }
            PetDebugAction.PINK_SIGN -> {
                signText = config.customSignText.ifBlank { "歇会儿嘛" }
                enterState(PetState.PINK_SIGN, "举牌提醒你哟~")
            }
            PetDebugAction.EAT_CHIPS -> {
                enterState(PetState.EATING_CHIPS, "咔嚓咔嚓~ 陪你看书！")
            }
            PetDebugAction.EAT_MELON -> {
                enterState(PetState.EATING_MELON, "冰冰凉凉的大西瓜~")
            }
            PetDebugAction.THINK_MATH -> {
                enterState(PetState.THINKING_MATH, "这章伏笔好多…")
            }
        }
        onDebugActionConsumed()
    }

    // Autonomous ambient scheduler (doze -> sleep, reading milestones, periodic playful text bonk)
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000L)
            if (isDragging) continue
            val now = System.currentTimeMillis()
            val cfg = latestConfig

            // 1. Dozing -> Sleep after 75s without page activity or tap
            if (state == PetState.DOZING_PC &&
                now - lastPageActivityMs > 75_000L &&
                now - lastInteractionMs > 60_000L
            ) {
                enterState(PetState.SLEEPING, null)
                continue
            }

            // 2. Reading milestone pink sign every 15 minutes
            val readMin = sessionReadingSeconds / 60
            if (readMin >= 15 && readMin % 15 == 0 && readMin != lastMilestoneMin &&
                (state == PetState.DOZING_PC || state == PetState.SLEEPING)
            ) {
                lastMilestoneMin = readMin
                signText = cfg.customSignText.ifBlank {
                    when {
                        readMin >= 60 -> "看1小时啦"
                        readMin >= 30 -> "歇会儿嘛"
                        else -> "看${readMin}分啦"
                    }
                }
                enterState(PetState.PINK_SIGN, "看书好久啦，眨眨眼休息一下~")
                continue
            }

            // 3. Periodic playful text-bonk disturbance based on disturbMode
            val disturbIntervalSec = when (cfg.disturbMode) {
                PetDisturbMode.LIVELY -> 180
                PetDisturbMode.NORMAL -> 600
                PetDisturbMode.QUIET -> Int.MAX_VALUE
            }
            if (cfg.disturbMode != PetDisturbMode.QUIET &&
                sessionReadingSeconds - lastDisturbSec >= disturbIntervalSec &&
                now - lastInteractionMs > 45_000L &&
                state == PetState.DOZING_PC
            ) {
                lastDisturbSec = sessionReadingSeconds
                fromWakeUpRage = false
                enterState(PetState.MARCHING_TO_TEXT, "哼，只顾着看轻小说不理我！")
            }
        }
    }

    // State timeline choreography (movements, timed transitions, auto-recovery)
    LaunchedEffect(state, stateNonce) {
        when (state) {
            PetState.PILLOW_NO -> {
                // Hold grumpy NO pillow for 4.5s; if user stops poking, drowsily go back to sleep!
                delay(4500L)
                if (state == PetState.PILLOW_NO) {
                    enterState(PetState.RETURNING_TO_SLEEP, "呼…继续睡…")
                }
            }

            PetState.MARCHING_TO_TEXT -> {
                val targetX = if (posX.value >= 0.5f) 0.56f else 0.44f
                val targetY = 0.48f
                facingLeft = targetX < posX.value
                val jobX = launch {
                    posX.animateTo(targetX, animationSpec = tween(1050, easing = FastOutSlowInEasing))
                }
                val jobY = launch {
                    posY.animateTo(targetY, animationSpec = tween(1050, easing = FastOutSlowInEasing))
                }
                jobX.join()
                jobY.join()
                if (state == PetState.MARCHING_TO_TEXT) {
                    val bonkLine = if (fromWakeUpRage) {
                        "叫你吵我睡觉！啪啪！"
                    } else {
                        "喂——陪我玩一会儿嘛！"
                    }
                    enterState(PetState.BONKING_TEXT, bonkLine)
                }
            }

            PetState.BONKING_TEXT -> {
                // Two crisp fist slams (0.65s * 2 + settle)
                delay(1450L)
                if (state == PetState.BONKING_TEXT) {
                    val poutLine = if (fromWakeUpRage) {
                        "哼！起床气好大，快哄我！"
                    } else {
                        "气鼓鼓！给块薯片才原谅你…"
                    }
                    enterState(PetState.POUTING, poutLine)
                }
            }

            PetState.BONK_FLASH -> {
                delay(850L)
                if (state == PetState.BONK_FLASH) {
                    enterState(PetState.POUTING, "哼！不准抓我！")
                }
            }

            PetState.POUTING -> {
                // Never block reading forever: if ignored for 14s, huff and walk home
                delay(14_000L)
                if (state == PetState.POUTING) {
                    enterState(PetState.WALKING_HOME_GRUMPY, "哼，我自己回去了！")
                }
            }

            PetState.WALKING_HOME_HAPPY, PetState.WALKING_HOME_GRUMPY -> {
                val homeX = latestConfig.anchorFractionX
                val homeY = latestConfig.anchorFractionY
                facingLeft = homeX < posX.value
                val jobX = launch {
                    posX.animateTo(homeX, animationSpec = tween(980, easing = FastOutSlowInEasing))
                }
                val jobY = launch {
                    posY.animateTo(homeY, animationSpec = tween(980, easing = FastOutSlowInEasing))
                }
                jobX.join()
                jobY.join()
                facingLeft = false
                if (state == PetState.WALKING_HOME_HAPPY || state == PetState.WALKING_HOME_GRUMPY) {
                    enterState(PetState.DOZING_PC, null)
                }
            }

            PetState.SIGN_YES -> {
                delay(1100L)
                if (state == PetState.SIGN_YES) {
                    enterState(PetState.EATING_CHIPS, "好耶~ 咔嚓咔嚓！")
                }
            }

            PetState.HAPPY_PEACE -> {
                delay(1350L)
                if (state == PetState.HAPPY_PEACE) {
                    if (kotlin.math.abs(posX.value - latestConfig.anchorFractionX) > 0.12f) {
                        enterState(PetState.WALKING_HOME_HAPPY, "心满意足回去陪你~")
                    } else {
                        enterState(PetState.DOZING_PC, null)
                    }
                }
            }

            PetState.EATING_CHIPS, PetState.EATING_MELON -> {
                delay(4800L)
                if (state == PetState.EATING_CHIPS || state == PetState.EATING_MELON) {
                    if (kotlin.math.abs(posX.value - latestConfig.anchorFractionX) > 0.12f) {
                        enterState(PetState.WALKING_HOME_HAPPY, "吃饱啦，回去乖乖陪读~")
                    } else {
                        enterState(PetState.DOZING_PC, null)
                    }
                }
            }

            PetState.THINKING_MATH -> {
                delay(3800L)
                if (state == PetState.THINKING_MATH) {
                    enterState(PetState.DOZING_PC, null)
                }
            }

            PetState.PINK_SIGN -> {
                delay(5500L)
                if (state == PetState.PINK_SIGN) {
                    enterState(PetState.DOZING_PC, null)
                }
            }

            else -> Unit
        }
    }

    // Clear speech bubble gently after 3.2s when in calm states
    LaunchedEffect(speechText) {
        if (speechText != null && state != PetState.POUTING && state != PetState.PILLOW_NO) {
            delay(3200L)
            speechText = null
        }
    }

    fun handlePetTap() {
        lastInteractionMs = System.currentTimeMillis()
        when (state) {
            PetState.SLEEPING -> {
                // Signature 0ms pixel-aligned wake-up!
                enterState(PetState.WAKE_STARTLED, "呜哇？！吓我一跳！")
            }
            PetState.WAKE_STARTLED -> {
                // Already waking -> immediately jump to grumpy pillow NO
                enterState(PetState.PILLOW_NO, "NO！人家还要睡嘛…")
            }
            PetState.PILLOW_NO, PetState.RETURNING_TO_SLEEP -> {
                // Poked a second time while refusing to get up -> wake-up rage!
                fromWakeUpRage = true
                enterState(PetState.MARCHING_TO_TEXT, "不许再戳我啦！我要敲你的书！")
            }
            PetState.POUTING -> {
                // Quick headpat to cheer her up right away
                enterState(PetState.HAPPY_PEACE, "唔…勉强原谅你啦 ✨")
            }
            PetState.PINK_SIGN -> {
                enterState(PetState.SIGN_YES, "乖乖休息才对嘛~")
            }
            PetState.DOZING_PC -> {
                when ((stateNonce) % 4) {
                    0 -> enterState(PetState.HAPPY_PEACE, "贴贴~ 今天也要开心看书！")
                    1 -> enterState(PetState.EATING_CHIPS, "分你一片薯片？才不给呢~")
                    2 -> enterState(PetState.EATING_MELON, "啃口西瓜补补水 🍉")
                    else -> {
                        signText = latestConfig.customSignText.ifBlank { "好好看书" }
                        enterState(PetState.PINK_SIGN, "给你举个加油牌！")
                    }
                }
            }
            PetState.MARCHING_TO_TEXT, PetState.BONKING_TEXT -> {
                impactBurstNonce++
                latestOnBonk()
                enterState(PetState.BONK_FLASH, "呜哇别抓我！啪啪！")
            }
            PetState.EATING_CHIPS, PetState.EATING_MELON, PetState.THINKING_MATH -> {
                enterState(PetState.HAPPY_PEACE, "嘿嘿~ ✨")
            }
            else -> Unit
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val parentW = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val parentH = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
        val basePetDp = 104.dp * config.scale
        val petPx = with(density) { basePetDp.toPx() }
        val maxX = (parentW - petPx).coerceAtLeast(1f)
        val maxY = (parentH - petPx).coerceAtLeast(1f)

        val curOffsetX = (posX.value * maxX).roundToInt().coerceIn(0, maxX.roundToInt())
        val curOffsetY = (posY.value * maxY).roundToInt().coerceIn(0, maxY.roundToInt())

        Column(
            modifier = Modifier
                .offset { IntOffset(curOffsetX, curOffsetY) },
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Optional floating treat chips when pouting!
            AnimatedVisibility(
                visible = state == PetState.POUTING,
                enter = fadeIn(tween(180)) + scaleIn(tween(220)),
                exit = fadeOut(tween(140)) + scaleOut(tween(140))
            ) {
                Row(
                    modifier = Modifier.padding(bottom = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    PetQuickPill(text = "喂薯片") {
                        lastInteractionMs = System.currentTimeMillis()
                        enterState(PetState.SIGN_YES, "有薯片！原谅你啦！")
                    }
                    PetQuickPill(text = "喂西瓜") {
                        lastInteractionMs = System.currentTimeMillis()
                        enterState(PetState.EATING_MELON, "呜哇是西瓜！真香~")
                    }
                }
            }

            // Compact speech bubble (optional via settings)
            AnimatedVisibility(
                visible = config.showSpeechBubble && !speechText.isNullOrBlank() && state != PetState.POUTING,
                enter = fadeIn(tween(160)) + scaleIn(tween(200)),
                exit = fadeOut(tween(150)) + scaleOut(tween(150))
            ) {
                Surface(
                    modifier = Modifier
                        .padding(bottom = 4.dp)
                        .widthIn(max = 156.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
                    shadowElevation = 3.dp
                ) {
                    Text(
                        text = speechText.orEmpty(),
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        style = typography.labelSmall.copy(fontSize = 11.sp),
                        color = colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Main Pet Hitbox (only this area captures tap/long-press/drag; rest of screen untouched!)
            Box(
                modifier = Modifier
                    .size(basePetDp)
                    .graphicsLayer {
                        if (isDragging) {
                            scaleX = 1.07f
                            scaleY = 1.07f
                            rotationZ = if (facingLeft) -6f else 6f
                        }
                    }
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onTap = { handlePetTap() },
                            onLongPress = { latestOnOpenSettings() }
                        )
                    }
                    .pointerInput(maxX, maxY) {
                        detectDragGestures(
                            onDragStart = {
                                isDragging = true
                                lastInteractionMs = System.currentTimeMillis()
                            },
                            onDragEnd = {
                                isDragging = false
                                // Snap softly to left or right edge and save home anchor!
                                val snappedX = if (posX.value < 0.5f) 0.04f else 0.96f
                                val clampedY = posY.value.coerceIn(0.10f, 0.86f)
                                scope.launch {
                                    launch {
                                        posX.animateTo(
                                            snappedX,
                                            animationSpec = spring(
                                                dampingRatio = Spring.DampingRatioMediumBouncy,
                                                stiffness = Spring.StiffnessMediumLow
                                            )
                                        )
                                    }
                                    launch {
                                        posY.animateTo(
                                            clampedY,
                                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow)
                                        )
                                    }
                                }
                                repository.updateConfig {
                                    it.copy(
                                        anchorFractionX = snappedX,
                                        anchorFractionY = clampedY
                                    )
                                }
                            },
                            onDragCancel = { isDragging = false },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                facingLeft = dragAmount.x < 0f
                                val nx = (posX.value + dragAmount.x / maxX).coerceIn(0f, 1f)
                                val ny = (posY.value + dragAmount.y / maxY).coerceIn(0.05f, 0.92f)
                                scope.launch {
                                    posX.snapTo(nx)
                                    posY.snapTo(ny)
                                }
                            }
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                AnimatedContent(
                    targetState = state,
                    transitionSpec = {
                        // Zero-gap instant pixel handoff for sleep <-> startled <-> return_to_sleep!
                        val isSleepWakePair =
                            (initialState == PetState.SLEEPING && targetState == PetState.WAKE_STARTLED) ||
                                (initialState == PetState.RETURNING_TO_SLEEP && targetState == PetState.SLEEPING)
                        if (isSleepWakePair) {
                            fadeIn(tween(1)) togetherWith fadeOut(tween(1))
                        } else {
                            (fadeIn(tween(150)) + scaleIn(tween(180), initialScale = 0.92f)) togetherWith
                                (fadeOut(tween(120)) + scaleOut(tween(120), targetScale = 0.95f))
                        }
                    },
                    label = "PetStateAnim"
                ) { curState ->
                    when (curState) {
                        PetState.DOZING_PC -> SpriteAnimPlayer(
                            anim = bundle.dozePc,
                            modifier = Modifier.fillMaxSize(),
                            breathingAmp = 0.012f
                        )

                        PetState.SLEEPING -> SpriteAnimPlayer(
                            anim = bundle.sleep,
                            modifier = Modifier.fillMaxSize(),
                            breathingAmp = 0.018f,
                            onStepChanged = { lastSleepStep = it }
                        )

                        PetState.WAKE_STARTLED -> SleepStartledTransitionView(
                            sleepAnim = bundle.sleep,
                            startledAnim = bundle.startled,
                            markers = bundle.manifest.startledMarkers,
                            lastSleepStep = lastSleepStep,
                            wakingUp = true,
                            modifier = Modifier.fillMaxSize(),
                            onTransitionFinished = {
                                if (state == PetState.WAKE_STARTLED) {
                                    enterState(PetState.PILLOW_NO, "NO！人家还要睡嘛…")
                                }
                            }
                        )

                        PetState.RETURNING_TO_SLEEP -> SleepStartledTransitionView(
                            sleepAnim = bundle.sleep,
                            startledAnim = bundle.startled,
                            markers = bundle.manifest.startledMarkers,
                            lastSleepStep = lastSleepStep,
                            wakingUp = false,
                            modifier = Modifier.fillMaxSize(),
                            onTransitionFinished = {
                                if (state == PetState.RETURNING_TO_SLEEP) {
                                    enterState(PetState.SLEEPING, null)
                                }
                            }
                        )

                        PetState.PILLOW_NO -> AnimatedStickerView(
                            bitmap = bundle.pillowNo,
                            motion = StaticMotionStyle.PILLOW_GRUMPY,
                            modifier = Modifier.fillMaxSize()
                        )

                        PetState.MARCHING_TO_TEXT -> ChibiSkeletonView(
                            rig = bundle.rig,
                            clip = RigClip.WALK_ANGRY,
                            facingLeft = facingLeft,
                            modifier = Modifier.fillMaxSize()
                        )

                        PetState.WALKING_HOME_HAPPY -> ChibiSkeletonView(
                            rig = bundle.rig,
                            clip = RigClip.WALK_HAPPY,
                            facingLeft = facingLeft,
                            modifier = Modifier.fillMaxSize()
                        )

                        PetState.WALKING_HOME_GRUMPY -> ChibiSkeletonView(
                            rig = bundle.rig,
                            clip = RigClip.WALK_ANGRY,
                            facingLeft = facingLeft,
                            modifier = Modifier.fillMaxSize()
                        )

                        PetState.BONKING_TEXT -> ChibiSkeletonView(
                            rig = bundle.rig,
                            clip = RigClip.BONK_TEXT,
                            facingLeft = facingLeft,
                            modifier = Modifier.fillMaxSize(),
                            onBonkImpact = {
                                impactBurstNonce++
                                latestOnBonk()
                            }
                        )

                        PetState.BONK_FLASH -> AnimatedStickerView(
                            bitmap = bundle.bonk,
                            motion = StaticMotionStyle.BONK_FLASH,
                            modifier = Modifier.fillMaxSize()
                        )

                        PetState.POUTING -> AnimatedStickerView(
                            bitmap = bundle.pout,
                            motion = StaticMotionStyle.POUT_STEAM,
                            modifier = Modifier.fillMaxSize()
                        )

                        PetState.EATING_CHIPS -> SpriteAnimPlayer(
                            anim = bundle.eatChips,
                            modifier = Modifier.fillMaxSize(),
                            breathingAmp = 0.015f
                        )

                        PetState.EATING_MELON -> AnimatedStickerView(
                            bitmap = bundle.eatMelon,
                            motion = StaticMotionStyle.CHEW_MELON,
                            modifier = Modifier.fillMaxSize()
                        )

                        PetState.HAPPY_PEACE -> AnimatedStickerView(
                            bitmap = bundle.happyPeace,
                            motion = StaticMotionStyle.HAPPY_BOUNCE,
                            modifier = Modifier.fillMaxSize()
                        )

                        PetState.SIGN_YES -> AnimatedStickerView(
                            bitmap = bundle.signYes,
                            motion = StaticMotionStyle.HAPPY_BOUNCE,
                            modifier = Modifier.fillMaxSize()
                        )

                        PetState.PINK_SIGN -> AnimatedStickerView(
                            bitmap = bundle.signBlank,
                            motion = StaticMotionStyle.SIGN_SWAY,
                            modifier = Modifier.fillMaxSize(),
                            signOverlayText = signText
                        )

                        PetState.THINKING_MATH -> SpriteAnimPlayer(
                            anim = bundle.thinkMath,
                            modifier = Modifier.fillMaxSize(),
                            breathingAmp = 0.01f
                        )
                    }
                }

                // Crisp `!` startle burst when waking up
                if (state == PetState.WAKE_STARTLED) {
                    StartleExclamationEffect(modifier = Modifier.fillMaxSize())
                }

                // Impact star + comic shock burst when fist bonks text!
                if (impactBurstNonce > 0) {
                    BonkImpactBurstEffect(
                        trigger = impactBurstNonce,
                        facingLeft = facingLeft,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
    }
}

@Composable
private fun PetQuickPill(
    text: String,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(999.dp),
        color = colorScheme.primaryContainer.copy(alpha = 0.94f),
        contentColor = colorScheme.onPrimaryContainer,
        shadowElevation = 2.dp
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            style = typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
        )
    }
}

@Composable
private fun StartleExclamationEffect(modifier: Modifier = Modifier) {
    val pop = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        pop.animateTo(1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium))
    }
    Box(
        modifier = modifier,
        contentAlignment = Alignment.TopEnd
    ) {
        Text(
            text = "!",
            color = Color(0xFFFF5252),
            fontSize = 22.sp,
            fontWeight = FontWeight.Black,
            modifier = Modifier
                .padding(top = 2.dp, end = 6.dp)
                .graphicsLayer {
                    scaleX = pop.value
                    scaleY = pop.value
                    translationY = (1f - pop.value) * 14f
                }
        )
    }
}

@Composable
private fun BonkImpactBurstEffect(
    trigger: Int,
    facingLeft: Boolean,
    modifier: Modifier = Modifier
) {
    val progress = remember(trigger) { Animatable(0f) }
    LaunchedEffect(trigger) {
        progress.snapTo(0f)
        progress.animateTo(1f, tween(340, easing = FastOutSlowInEasing))
    }
    if (progress.value >= 1f) return
    Canvas(modifier = modifier) {
        val p = progress.value
        val alpha = (1f - p).coerceIn(0f, 1f)
        val cx = if (facingLeft) size.width * 0.14f else size.width * 0.86f
        val cy = size.height * 0.62f
        val baseR = size.width * (0.08f + p * 0.24f)
        val rayColor = Color(0xFFFFD54F).copy(alpha = alpha)
        val accentColor = Color(0xFFFF6E6E).copy(alpha = alpha)

        for (i in 0 until 6) {
            val angle = i * (PI / 3.0) + p * 0.4
            val r0 = baseR * 0.45f
            val r1 = baseR
            val start = Offset(cx + (cos(angle) * r0).toFloat(), cy + (sin(angle) * r0).toFloat())
            val end = Offset(cx + (cos(angle) * r1).toFloat(), cy + (sin(angle) * r1).toFloat())
            drawLine(
                color = if (i % 2 == 0) rayColor else accentColor,
                start = start,
                end = end,
                strokeWidth = (4.5f * (1f - p * 0.6f)).coerceAtLeast(1.5f)
            )
        }
    }
}
