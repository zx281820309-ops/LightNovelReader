package io.nightfish.lightnovelreader.plugin.chibipet

import org.json.JSONObject
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

data class ChibiPetConfig(
    val scale: Float = 1.0f,
    val disturbMode: Int = DISTURB_NORMAL,
    val customSignText: String = "",
    val anchorX: Float = 0.92f,
    val anchorY: Float = 0.78f
) {
    companion object {
        const val DISTURB_LIVELY = 0
        const val DISTURB_NORMAL = 1
        const val DISTURB_QUIET = 2
    }
}

class ChibiPetConfigStore(dataDir: File) {
    private val file = File(dataDir, "chibi_pet_config.json")
    private val listeners = CopyOnWriteArrayList<(ChibiPetConfig) -> Unit>()

    @Volatile
    var current: ChibiPetConfig = read()
        private set

    fun addListener(listener: (ChibiPetConfig) -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: (ChibiPetConfig) -> Unit) {
        listeners.remove(listener)
    }

    fun update(transform: (ChibiPetConfig) -> ChibiPetConfig) {
        val raw = transform(current)
        val clamped = raw.copy(
            scale = raw.scale.coerceIn(0.70f, 1.40f),
            disturbMode = raw.disturbMode.coerceIn(0, 2),
            customSignText = raw.customSignText.trim().take(10),
            anchorX = raw.anchorX.coerceIn(0.03f, 0.97f),
            anchorY = raw.anchorY.coerceIn(0.10f, 0.88f)
        )
        current = clamped
        write(clamped)
        listeners.forEach { it(clamped) }
    }

    private fun read(): ChibiPetConfig = runCatching {
        if (!file.isFile) return@runCatching ChibiPetConfig()
        val obj = JSONObject(file.readText(Charsets.UTF_8))
        ChibiPetConfig(
            scale = obj.optDouble("scale", 1.0).toFloat(),
            disturbMode = obj.optInt("disturbMode", ChibiPetConfig.DISTURB_NORMAL),
            customSignText = obj.optString("customSignText", ""),
            anchorX = obj.optDouble("anchorX", 0.92).toFloat(),
            anchorY = obj.optDouble("anchorY", 0.78).toFloat()
        )
    }.getOrDefault(ChibiPetConfig())

    private fun write(cfg: ChibiPetConfig) {
        runCatching {
            file.parentFile?.mkdirs()
            val obj = JSONObject().apply {
                put("scale", cfg.scale.toDouble())
                put("disturbMode", cfg.disturbMode)
                put("customSignText", cfg.customSignText)
                put("anchorX", cfg.anchorX.toDouble())
                put("anchorY", cfg.anchorY.toDouble())
            }
            file.writeText(obj.toString(), Charsets.UTF_8)
        }
    }
}
