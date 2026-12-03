package indi.dmzz_yyhyy.lightnovelreader.data.customsource

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import indi.dmzz_yyhyy.lightnovelreader.data.pet.ReadingPetRepository
import indi.dmzz_yyhyy.lightnovelreader.data.web.WebBookDataSourceManager
import io.nightfish.lightnovelreader.api.web.WebDataSourceItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class BuiltInStorePlugin(
    val id: String,
    val name: String,
    val author: String,
    val version: String,
    val description: String,
    val badge: String,
    val toggleable: Boolean,
    val sourceId: Int? = null
)

@Serializable
private data class CustomSourceStorage(
    val enabledBuiltIns: Set<String> = emptySet(),
    val sources: List<CustomSourceRule> = emptyList(),
    val hideSwitchSourceTip: Boolean = false
)

@Singleton
class CustomSourceRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val webBookDataSourceManager: WebBookDataSourceManager
) {
    companion object {
        private const val TAG = "CustomSourceRepo"
        private const val STORAGE_FILE = "custom_sources_v1.json"

        val BUILTIN_STORE_PLUGINS: List<BuiltInStorePlugin> = listOf(
            BuiltInStorePlugin(
                id = "builtin.wenku8",
                name = "轻小说文库 (Wenku8)",
                author = "LightNovelReader",
                version = "内置",
                description = "官方预置中文轻小说数据源，支持探索推荐、全站搜索、分卷目录与插图阅读。",
                badge = "核心内置",
                toggleable = false,
                sourceId = "wenku8".hashCode()
            ),
            BuiltInStorePlugin(
                id = "builtin.local_epub",
                name = "本地 EPUB 轻小说引擎",
                author = "LightNovelReader Local",
                version = "1.2.4",
                description = "离线 EPUB 2/3 解析引擎，支持文件夹递归扫描一键导入、自动封面与全书插图提取。",
                badge = "离线内置",
                toggleable = false
            ),
            BuiltInStorePlugin(
                id = SyosetuWebBookDataSource.PLUGIN_ID,
                name = "成为小说家吧 (Syosetu / なろう)",
                author = "syosetu.com",
                version = "1.0.0",
                description = "内置日本公开轻小说数据源，接入官方公开 API，支持排行榜探索、搜索与全本章节阅读。开启后可在「选择数据源」中切换。",
                badge = "预置插件",
                toggleable = true,
                sourceId = SyosetuWebBookDataSource.SOURCE_ID
            ),
            BuiltInStorePlugin(
                id = ReadingPetRepository.PLUGIN_ID,
                name = "看书陪伴桌宠",
                author = "LightNovelReader Local",
                version = "1.0.0",
                description = "内置 9 骨实时 2D 团子骨架与 12 套透明无边框动图，支持熟睡丝滑惊醒抱枕头 NO、偶尔走过来敲文字气鼓鼓与动态粉牌提醒。点击卡片可调教偏好。",
                badge = "陪伴插件",
                toggleable = true
            )
        )
    }

    private val storageFile: File get() = File(context.filesDir, STORAGE_FILE)
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val _customSources = MutableStateFlow<List<CustomSourceRule>>(emptyList())
    val customSources: StateFlow<List<CustomSourceRule>> = _customSources.asStateFlow()

    private val _enabledBuiltIns = MutableStateFlow<Set<String>>(emptySet())
    val enabledBuiltIns: StateFlow<Set<String>> = _enabledBuiltIns.asStateFlow()

    private val _hideSwitchSourceTip = MutableStateFlow(false)
    val hideSwitchSourceTip: StateFlow<Boolean> = _hideSwitchSourceTip.asStateFlow()

    private var initialized = false

    @Synchronized
    fun registerAllEnabled() {
        val loaded = readStorage()
        _enabledBuiltIns.value = loaded.enabledBuiltIns
        _customSources.value = loaded.sources
        _hideSwitchSourceTip.value = loaded.hideSwitchSourceTip
        initialized = true

        if (SyosetuWebBookDataSource.PLUGIN_ID in loaded.enabledBuiltIns) {
            registerSyosetu()
        }
        loaded.sources.filter { it.enabled }.forEach(::registerCustomSource)
    }

    suspend fun setHideSwitchSourceTip(hide: Boolean) = withContext(Dispatchers.IO) {
        ensureLoaded()
        _hideSwitchSourceTip.value = hide
        saveStorage()
    }

    suspend fun toggleBuiltInPlugin(pluginId: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        ensureLoaded()
        val next = _enabledBuiltIns.value.toMutableSet().apply {
            if (enabled) add(pluginId) else remove(pluginId)
        }
        _enabledBuiltIns.value = next
        saveStorage()

        if (pluginId == SyosetuWebBookDataSource.PLUGIN_ID) {
            if (enabled) registerSyosetu()
            else webBookDataSourceManager.unregisterWebDataSource(SyosetuWebBookDataSource.SOURCE_ID)
        }
    }

    suspend fun importJsonText(rawJson: String): Result<List<CustomSourceRule>> = withContext(Dispatchers.IO) {
        runCatching {
            ensureLoaded()
            val imported = CustomSourceParser.parseJson(rawJson)
            upsertSourcesInternal(imported)
            imported
        }
    }

    suspend fun importFromUrl(url: String): Result<List<CustomSourceRule>> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmed = url.trim()
            require(trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
                "请输入有效的 http:// 或 https:// 书源 JSON 链接"
            }
            val req = Request.Builder()
                .url(trimmed)
                .header("User-Agent", "LightNovelReader/1.2.4")
                .get()
                .build()
            val body = httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("请求失败：HTTP ${resp.code}")
                resp.body.string()
            }
            ensureLoaded()
            val imported = CustomSourceParser.parseJson(body)
            upsertSourcesInternal(imported)
            imported
        }
    }

    suspend fun toggleCustomSource(sourceId: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        ensureLoaded()
        val updatedList = _customSources.value.map { rule ->
            if (rule.id == sourceId) rule.copy(enabled = enabled) else rule
        }
        _customSources.value = updatedList
        saveStorage()

        val target = updatedList.firstOrNull { it.id == sourceId } ?: return@withContext
        if (enabled) {
            registerCustomSource(target)
        } else {
            webBookDataSourceManager.unregisterWebDataSource(target.numericId)
        }
    }

    suspend fun deleteCustomSource(sourceId: String) = withContext(Dispatchers.IO) {
        ensureLoaded()
        val target = _customSources.value.firstOrNull { it.id == sourceId } ?: return@withContext
        _customSources.value = _customSources.value.filterNot { it.id == sourceId }
        saveStorage()
        webBookDataSourceManager.unregisterWebDataSource(target.numericId)
    }

    fun exportSingleJson(rule: CustomSourceRule): String =
        CustomSourceParser.json.encodeToString(rule)

    fun exportAllJson(): String =
        CustomSourceParser.json.encodeToString(_customSources.value)

    private fun upsertSourcesInternal(newRules: List<CustomSourceRule>) {
        val merged = _customSources.value.toMutableList()
        for (rule in newRules) {
            val existingIdx = merged.indexOfFirst { it.id == rule.id }
            if (existingIdx >= 0) {
                val old = merged[existingIdx]
                webBookDataSourceManager.unregisterWebDataSource(old.numericId)
                merged[existingIdx] = rule
            } else {
                merged.add(rule)
            }
            if (rule.enabled) {
                registerCustomSource(rule)
            }
        }
        _customSources.value = merged
        saveStorage()
    }

    private fun registerSyosetu() {
        webBookDataSourceManager.registerWebDataSource(
            SyosetuWebBookDataSource(),
            WebDataSourceItem(
                id = SyosetuWebBookDataSource.SOURCE_ID,
                name = "成为小说家吧 (Syosetu)",
                provider = "syosetu.com"
            )
        )
    }

    private fun registerCustomSource(rule: CustomSourceRule) {
        webBookDataSourceManager.unregisterWebDataSource(rule.numericId)
        webBookDataSourceManager.registerWebDataSource(
            JsonRuleWebBookDataSource(rule),
            WebDataSourceItem(
                id = rule.numericId,
                name = rule.name,
                provider = rule.provider.ifBlank { rule.baseUrl }
            )
        )
    }

    private fun ensureLoaded() {
        if (!initialized) registerAllEnabled()
    }

    private fun readStorage(): CustomSourceStorage {
        if (!storageFile.exists()) return CustomSourceStorage()
        return runCatching {
            CustomSourceParser.json.decodeFromString<CustomSourceStorage>(storageFile.readText())
        }.onFailure {
            Log.e(TAG, "Failed to read custom sources", it)
        }.getOrDefault(CustomSourceStorage())
    }

    private fun saveStorage() {
        runCatching {
            val payload = CustomSourceStorage(
                enabledBuiltIns = _enabledBuiltIns.value,
                sources = _customSources.value,
                hideSwitchSourceTip = _hideSwitchSourceTip.value
            )
            storageFile.writeText(CustomSourceParser.json.encodeToString(payload))
        }.onFailure {
            Log.e(TAG, "Failed to save custom sources", it)
        }
    }
}
