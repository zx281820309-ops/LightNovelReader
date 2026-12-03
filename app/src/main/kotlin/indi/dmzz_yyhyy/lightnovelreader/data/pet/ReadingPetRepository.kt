package indi.dmzz_yyhyy.lightnovelreader.data.pet

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
enum class PetDisturbMode {
    LIVELY,
    NORMAL,
    QUIET
}

@Serializable
data class ReadingPetConfig(
    val enabled: Boolean = true,
    val scale: Float = 1.0f,
    val disturbMode: PetDisturbMode = PetDisturbMode.NORMAL,
    val showSpeechBubble: Boolean = true,
    val customSignText: String = "",
    val anchorFractionX: Float = 0.86f,
    val anchorFractionY: Float = 0.78f
)

@Serializable
data class PetSignRect(
    val left: Float = 0.30f,
    val top: Float = 0.58f,
    val right: Float = 0.70f,
    val bottom: Float = 0.79f
)

@Serializable
data class PetTimelineStep(
    val t: Int,
    val d: Int,
    val o: Int = 0
)

@Serializable
data class PetSpriteAnimMeta(
    val file: String,
    val frameSize: Int,
    val cols: Int,
    val rows: Int,
    val tileCount: Int,
    val timeline: List<PetTimelineStep>
)

@Serializable
data class PetStartledMarkers(
    val preWakeStep: Int = 10,
    val burstStartStep: Int = 11,
    val drowsyReturnStep: Int = 15
)

@Serializable
data class PetManifest(
    val signBlankRect: PetSignRect = PetSignRect(),
    val animations: Map<String, PetSpriteAnimMeta> = emptyMap(),
    val startledMarkers: PetStartledMarkers = PetStartledMarkers()
)

data class PetSpriteAnim(
    val bitmap: ImageBitmap,
    val meta: PetSpriteAnimMeta
)

data class PetRigAssets(
    val headHappy: ImageBitmap,
    val headPout: ImageBitmap,
    val headBonk: ImageBitmap,
    val ahoge: ImageBitmap,
    val hairLeft: ImageBitmap,
    val hairRight: ImageBitmap,
    val backHair: ImageBitmap,
    val torso: ImageBitmap,
    val armLeft: ImageBitmap,
    val armRight: ImageBitmap,
    val legLeft: ImageBitmap,
    val legRight: ImageBitmap
)

data class PetAssetBundle(
    val manifest: PetManifest,
    val eatChips: PetSpriteAnim,
    val dozePc: PetSpriteAnim,
    val thinkMath: PetSpriteAnim,
    val startled: PetSpriteAnim,
    val sleep: PetSpriteAnim,
    val happyPeace: ImageBitmap,
    val eatMelon: ImageBitmap,
    val pillowNo: ImageBitmap,
    val signYes: ImageBitmap,
    val pout: ImageBitmap,
    val bonk: ImageBitmap,
    val signBlank: ImageBitmap,
    val rig: PetRigAssets
)

@Singleton
class ReadingPetRepository @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    companion object {
        const val PLUGIN_ID = "builtin.reading_pet"
        private const val TAG = "ReadingPetRepo"
        private const val CONFIG_FILE = "reading_pet_v1.json"
        private const val ASSET_ROOT = "pet"

        private val json = Json {
            ignoreUnknownKeys = true
            prettyPrint = false
            encodeDefaults = true
        }
    }

    private val configFile: File get() = File(context.filesDir, CONFIG_FILE)
    private val _config = MutableStateFlow(readConfig())
    val config: StateFlow<ReadingPetConfig> = _config.asStateFlow()

    private val assetMutex = Mutex()
    @Volatile
    private var cachedAssets: PetAssetBundle? = null

    fun setEnabled(enabled: Boolean) {
        updateConfig { it.copy(enabled = enabled) }
    }

    fun updateConfig(transform: (ReadingPetConfig) -> ReadingPetConfig) {
        val next = transform(_config.value).let { cfg ->
            cfg.copy(
                scale = cfg.scale.coerceIn(0.65f, 1.45f),
                anchorFractionX = cfg.anchorFractionX.coerceIn(0.05f, 0.95f),
                anchorFractionY = cfg.anchorFractionY.coerceIn(0.10f, 0.90f),
                customSignText = cfg.customSignText.take(12)
            )
        }
        _config.value = next
        writeConfigAsync(next)
    }

    suspend fun loadAssets(): PetAssetBundle? {
        cachedAssets?.let { return it }
        return assetMutex.withLock {
            cachedAssets?.let { return it }
            withContext(Dispatchers.IO) {
                runCatching {
                    val manifestRaw = context.assets.open("$ASSET_ROOT/pet_manifest.json")
                        .bufferedReader(Charsets.UTF_8)
                        .use { it.readText() }
                    val manifest = json.decodeFromString<PetManifest>(manifestRaw)

                    fun decodeAsset(relPath: String): ImageBitmap {
                        val bmp = context.assets.open("$ASSET_ROOT/$relPath").use { stream ->
                            BitmapFactory.decodeStream(stream)
                        } ?: error("Failed to decode pet asset: $relPath")
                        return bmp.asImageBitmap()
                    }

                    fun loadAnim(key: String): PetSpriteAnim {
                        val meta = manifest.animations[key]
                            ?: error("Missing pet animation in manifest: $key")
                        return PetSpriteAnim(
                            bitmap = decodeAsset(meta.file),
                            meta = meta
                        )
                    }

                    val rig = PetRigAssets(
                        headHappy = decodeAsset("rig/head_happy.webp"),
                        headPout = decodeAsset("rig/head_pout.webp"),
                        headBonk = decodeAsset("rig/head_bonk.webp"),
                        ahoge = decodeAsset("rig/ahoge.webp"),
                        hairLeft = decodeAsset("rig/hair_left.webp"),
                        hairRight = decodeAsset("rig/hair_right.webp"),
                        backHair = decodeAsset("rig/back_hair.webp"),
                        torso = decodeAsset("rig/torso.webp"),
                        armLeft = decodeAsset("rig/arm_left.webp"),
                        armRight = decodeAsset("rig/arm_right.webp"),
                        legLeft = decodeAsset("rig/leg_left.webp"),
                        legRight = decodeAsset("rig/leg_right.webp")
                    )

                    PetAssetBundle(
                        manifest = manifest,
                        eatChips = loadAnim("eat_chips"),
                        dozePc = loadAnim("doze_pc"),
                        thinkMath = loadAnim("think_math"),
                        startled = loadAnim("startled"),
                        sleep = loadAnim("sleep"),
                        happyPeace = decodeAsset("pet_happy_peace.webp"),
                        eatMelon = decodeAsset("pet_eat_melon.webp"),
                        pillowNo = decodeAsset("pet_pillow_no.webp"),
                        signYes = decodeAsset("pet_sign_yes.webp"),
                        pout = decodeAsset("pet_pout.webp"),
                        bonk = decodeAsset("pet_bonk.webp"),
                        signBlank = decodeAsset("pet_sign_blank.webp"),
                        rig = rig
                    )
                }.onFailure { err ->
                    Log.e(TAG, "Failed to load pet assets", err)
                }.getOrNull()?.also { loaded ->
                    cachedAssets = loaded
                }
            }
        }
    }

    private fun readConfig(): ReadingPetConfig = runCatching {
        if (!configFile.isFile) return@runCatching ReadingPetConfig()
        json.decodeFromString<ReadingPetConfig>(configFile.readText(Charsets.UTF_8))
    }.getOrDefault(ReadingPetConfig())

    private fun writeConfigAsync(cfg: ReadingPetConfig) {
        runCatching {
            val tmp = File(configFile.parentFile, "${CONFIG_FILE}.tmp")
            tmp.writeText(json.encodeToString(cfg), Charsets.UTF_8)
            if (!tmp.renameTo(configFile)) {
                configFile.writeText(json.encodeToString(cfg), Charsets.UTF_8)
                tmp.delete()
            }
        }.onFailure {
            Log.e(TAG, "Failed to save pet config", it)
        }
    }
}
