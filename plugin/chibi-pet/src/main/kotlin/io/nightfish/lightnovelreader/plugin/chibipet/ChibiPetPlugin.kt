package io.nightfish.lightnovelreader.plugin.chibipet

import android.content.Context
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.util.Log
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import io.nightfish.lightnovelreader.api.PluginContext
import io.nightfish.lightnovelreader.api.plugin.LightNovelReaderPlugin
import io.nightfish.lightnovelreader.api.plugin.Plugin
import io.nightfish.lightnovelreader.api.plugin.ReaderOverlayCallback
import io.nightfish.lightnovelreader.api.plugin.ReaderOverlayController
import kotlin.math.roundToInt

@Suppress("unused")
@Plugin(
    name = "团子看书陪伴桌宠",
    version = 1,
    versionName = "1.0.0",
    author = "Custom",
    description = "100% 统一 11 骨实时 2D 团子骨架看书陪伴插件（零气泡）：支持熟睡丝滑睁眼惊醒抱枕头 NO、走来敲文字、坐地气鼓鼓、吃薯片/啃西瓜与动态粉牌。",
    updateUrl = "",
    apiVersion = 3
)
class ChibiPetPlugin(
    private val appContext: Context,
    private val pluginContext: PluginContext
) : LightNovelReaderPlugin {
    companion object {
        private const val TAG = "ChibiPetPlugin"
    }

    private lateinit var configStore: ChibiPetConfigStore
    @Volatile
    private var rigBitmaps: RigBitmaps? = null

    override fun onLoad() {
        configStore = ChibiPetConfigStore(pluginContext.dataDir)
        rigBitmaps = RigBitmaps.load(pluginContext)
        if (rigBitmaps == null) {
            Log.e(TAG, "Failed to load rig assets from ${pluginContext.getAsset("rig").absolutePath}")
        } else {
            Log.i(TAG, "ChibiPetPlugin loaded successfully")
        }
    }

    override fun onUnload() {
        rigBitmaps?.recycle()
        rigBitmaps = null
    }

    override fun createReaderOverlay(
        context: Context,
        callback: ReaderOverlayCallback
    ): ReaderOverlayController? {
        if (!::configStore.isInitialized) {
            configStore = ChibiPetConfigStore(pluginContext.dataDir)
        }
        val bitmaps = rigBitmaps ?: RigBitmaps.load(pluginContext)?.also { rigBitmaps = it }
            ?: return null

        val overlayView = ChibiPetOverlayView(
            context = context,
            rigBitmaps = bitmaps,
            configStore = configStore,
            hostCallback = callback
        )

        return object : ReaderOverlayController {
            override val view: View = overlayView
            override fun onReadingStateChanged(chapterId: String, readingProgress: Float, sessionSeconds: Int) {
                overlayView.onReadingStateChanged(chapterId, readingProgress, sessionSeconds)
            }
            override fun onDispose() {
                overlayView.dispose()
            }
        }
    }

    override fun createSettingsView(context: Context): View {
        if (!::configStore.isInitialized) {
            configStore = ChibiPetConfigStore(pluginContext.dataDir)
        }
        return ChibiPetSettingsViewBuilder.build(context, configStore)
    }
}

internal object ChibiPetSettingsViewBuilder {
    fun build(context: Context, store: ChibiPetConfigStore): View {
        val dp = context.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).roundToInt()

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20), px(16), px(20), px(24))
        }

        val cfg = store.current

        // 1. Scale slider
        val sizeLabel = TextView(context).apply {
            text = "桌宠大小：${(cfg.scale * 100f).roundToInt()}%"
            textSize = 15f
        }
        root.addView(sizeLabel)

        val seekBar = SeekBar(context).apply {
            max = 70 // 70% .. 140%
            progress = ((cfg.scale - 0.70f) * 100f).roundToInt().coerceIn(0, 70)
            setPadding(0, px(8), 0, px(16))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    val scale = 0.70f + p / 100f
                    sizeLabel.text = "桌宠大小：${(scale * 100f).roundToInt()}%"
                    if (fromUser) store.update { it.copy(scale = scale) }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        root.addView(seekBar)

        // 2. Disturb mode
        val modeTitle = TextView(context).apply {
            text = "主动走过来敲文字频率"
            textSize = 15f
            setPadding(0, px(6), 0, px(6))
        }
        root.addView(modeTitle)

        val radioGroup = RadioGroup(context).apply {
            orientation = RadioGroup.VERTICAL
            val labels = listOf(
                ChibiPetConfig.DISTURB_LIVELY to "粘人（约 3 分钟走过来敲一下文字）",
                ChibiPetConfig.DISTURB_NORMAL to "适中（约 10 分钟走过来敲一下文字）",
                ChibiPetConfig.DISTURB_QUIET to "免打扰（仅在你点她时互动）"
            )
            labels.forEach { (mode, label) ->
                val rb = RadioButton(context).apply {
                    id = 1000 + mode
                    text = label
                    isChecked = cfg.disturbMode == mode
                }
                addView(rb)
            }
            setOnCheckedChangeListener { _, checkedId ->
                val mode = (checkedId - 1000).coerceIn(0, 2)
                store.update { it.copy(disturbMode = mode) }
            }
        }
        root.addView(radioGroup)

        // 3. Custom pink sign text
        val signTitle = TextView(context).apply {
            text = "粉色举牌自定义文字（留空自动显示护眼提醒）"
            textSize = 15f
            setPadding(0, px(14), 0, px(6))
        }
        root.addView(signTitle)

        val signInput = EditText(context).apply {
            hint = "如：歇会儿嘛 / 喝口水"
            setText(cfg.customSignText)
            setSingleLine(true)
            filters = arrayOf(InputFilter.LengthFilter(10))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    store.update { it.copy(customSignText = s?.toString().orEmpty()) }
                }
            })
        }
        root.addView(signInput)

        // 4. Interaction guide
        val guide = TextView(context).apply {
            text = "手势说明：\n• 轻点桌宠：互动（熟睡时点她丝滑睁眼惊醒→抱白枕头 NO；举 NO 时连戳触发起床气走来敲文字→坐地气鼓鼓；气鼓鼓时点她投喂薯片/西瓜哄好）\n• 拖动桌宠：自由拎起并吸附屏幕两侧\n• 长按桌宠：弹出所有骨架动作试玩菜单与快捷设置"
            textSize = 13f
            alpha = 0.78f
            setPadding(0, px(16), 0, px(8))
        }
        root.addView(guide)

        return ScrollView(context).apply { addView(root) }
    }
}
