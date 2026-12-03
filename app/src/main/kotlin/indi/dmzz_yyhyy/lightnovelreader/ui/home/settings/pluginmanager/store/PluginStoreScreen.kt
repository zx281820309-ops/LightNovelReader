package indi.dmzz_yyhyy.lightnovelreader.ui.home.settings.pluginmanager.store

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme.colorScheme
import androidx.compose.material3.MaterialTheme.typography
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import indi.dmzz_yyhyy.lightnovelreader.R
import indi.dmzz_yyhyy.lightnovelreader.data.customsource.BuiltInStorePlugin
import indi.dmzz_yyhyy.lightnovelreader.data.customsource.CustomSourceParser
import indi.dmzz_yyhyy.lightnovelreader.data.customsource.CustomSourceRepository
import indi.dmzz_yyhyy.lightnovelreader.data.customsource.CustomSourceRule
import indi.dmzz_yyhyy.lightnovelreader.data.pet.ReadingPetConfig
import indi.dmzz_yyhyy.lightnovelreader.data.pet.ReadingPetRepository
import indi.dmzz_yyhyy.lightnovelreader.ui.book.reader.pet.ReadingPetSettingsDialog
import indi.dmzz_yyhyy.lightnovelreader.ui.components.SectionHeader
import indi.dmzz_yyhyy.lightnovelreader.ui.home.settings.sourcechange.navigateToSettingsSourceChangeDestination
import indi.dmzz_yyhyy.lightnovelreader.utils.isResumed
import indi.dmzz_yyhyy.lightnovelreader.utils.popBackStackIfResumed
import io.nightfish.lightnovelreader.api.Route
import io.nightfish.lightnovelreader.api.ui.LocalNavController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class PluginStoreViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val customSourceRepository: CustomSourceRepository,
    private val readingPetRepository: ReadingPetRepository
) : ViewModel() {
    val builtInPlugins: List<BuiltInStorePlugin> = CustomSourceRepository.BUILTIN_STORE_PLUGINS
    val enabledBuiltIns = customSourceRepository.enabledBuiltIns
    val customSources = customSourceRepository.customSources
    val hideSwitchSourceTip = customSourceRepository.hideSwitchSourceTip
    val petConfig = readingPetRepository.config

    fun updatePetConfig(transform: (ReadingPetConfig) -> ReadingPetConfig) {
        readingPetRepository.updateConfig(transform)
    }

    var isFetchingUrl by mutableStateOf(false)
        private set

    private val _toastFlow = MutableSharedFlow<String>()
    val toastFlow = _toastFlow.asSharedFlow()

    fun dismissSwitchSourceTipPermanently() {
        viewModelScope.launch(Dispatchers.IO) {
            customSourceRepository.setHideSwitchSourceTip(true)
        }
    }

    fun toggleBuiltIn(pluginId: String, enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            if (pluginId == ReadingPetRepository.PLUGIN_ID) {
                readingPetRepository.setEnabled(enabled)
                val msg = if (enabled) {
                    context.getString(R.string.reading_pet_enabled_toast)
                } else {
                    context.getString(R.string.reading_pet_disabled_toast)
                }
                _toastFlow.emit(msg)
                return@launch
            }
            customSourceRepository.toggleBuiltInPlugin(pluginId, enabled)
            val msg = if (enabled) {
                context.getString(R.string.plugin_store_enabled_hint)
            } else {
                context.getString(R.string.plugin_store_disabled_hint)
            }
            _toastFlow.emit(msg)
        }
    }

    fun toggleCustomSource(sourceId: String, enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            customSourceRepository.toggleCustomSource(sourceId, enabled)
        }
    }

    fun deleteCustomSource(sourceId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            customSourceRepository.deleteCustomSource(sourceId)
            _toastFlow.emit(context.getString(R.string.custom_source_deleted))
        }
    }

    fun importJsonText(rawJson: String, onSuccess: () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = customSourceRepository.importJsonText(rawJson)
            result.fold(
                onSuccess = { list ->
                    _toastFlow.emit(context.getString(R.string.custom_source_import_success, list.size))
                    withContext(Dispatchers.Main) { onSuccess() }
                },
                onFailure = { err ->
                    _toastFlow.emit(
                        context.getString(
                            R.string.custom_source_import_failed,
                            err.message ?: "JSON 格式错误"
                        )
                    )
                }
            )
        }
    }

    fun importJsonFile(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val textResult = runCatching {
                context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                    ?: error("无法读取文件内容")
            }
            textResult.fold(
                onSuccess = { raw ->
                    customSourceRepository.importJsonText(raw).fold(
                        onSuccess = { list ->
                            _toastFlow.emit(context.getString(R.string.custom_source_import_success, list.size))
                        },
                        onFailure = { err ->
                            _toastFlow.emit(
                                context.getString(
                                    R.string.custom_source_import_failed,
                                    err.message ?: "JSON 格式错误"
                                )
                            )
                        }
                    )
                },
                onFailure = { err ->
                    _toastFlow.emit(
                        context.getString(
                            R.string.custom_source_import_failed,
                            err.message ?: "读取失败"
                        )
                    )
                }
            )
        }
    }

    fun importFromUrl(url: String, onSuccess: () -> Unit) {
        if (isFetchingUrl) return
        isFetchingUrl = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val result = customSourceRepository.importFromUrl(url)
                result.fold(
                    onSuccess = { list ->
                        _toastFlow.emit(context.getString(R.string.custom_source_import_success, list.size))
                        withContext(Dispatchers.Main) { onSuccess() }
                    },
                    onFailure = { err ->
                        _toastFlow.emit(
                            context.getString(
                                R.string.custom_source_import_failed,
                                err.message ?: "网络请求失败"
                            )
                        )
                    }
                )
            } finally {
                withContext(Dispatchers.Main) { isFetchingUrl = false }
            }
        }
    }

    fun exportSingleJson(rule: CustomSourceRule): String =
        customSourceRepository.exportSingleJson(rule)
}

fun NavGraphBuilder.settingsPluginStoreDestination() {
    composable<Route.Main.Settings.PluginManager.Store> {
        val navController = LocalNavController.current
        val context = LocalContext.current
        val viewModel = hiltViewModel<PluginStoreViewModel>()
        val enabledBuiltIns by viewModel.enabledBuiltIns.collectAsState()
        val customSources by viewModel.customSources.collectAsState()
        val hideSwitchSourceTip by viewModel.hideSwitchSourceTip.collectAsState()
        val petConfig by viewModel.petConfig.collectAsState()

        val pickJsonLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri?.let(viewModel::importJsonFile)
        }

        LaunchedEffect(viewModel) {
            viewModel.toastFlow.collect { msg ->
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
        }

        PluginStoreScreen(
            builtInPlugins = viewModel.builtInPlugins,
            enabledBuiltIns = enabledBuiltIns,
            customSources = customSources,
            hideSwitchSourceTip = hideSwitchSourceTip,
            petConfig = petConfig,
            isFetchingUrl = viewModel.isFetchingUrl,
            onClickBack = navController::popBackStackIfResumed,
            onClickOpenSourceChange = navController::navigateToSettingsSourceChangeDestination,
            onDismissTipForever = viewModel::dismissSwitchSourceTipPermanently,
            onUpdatePetConfig = viewModel::updatePetConfig,
            onToggleBuiltIn = viewModel::toggleBuiltIn,
            onToggleCustomSource = viewModel::toggleCustomSource,
            onDeleteCustomSource = viewModel::deleteCustomSource,
            onPickJsonFile = {
                pickJsonLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
            },
            onSaveJsonText = viewModel::importJsonText,
            onImportUrl = viewModel::importFromUrl,
            onExportSingle = viewModel::exportSingleJson
        )
    }
}

fun NavController.navigateToSettingsPluginStoreDestination() {
    if (!this.isResumed()) return
    navigate(Route.Main.Settings.PluginManager.Store)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PluginStoreScreen(
    builtInPlugins: List<BuiltInStorePlugin>,
    enabledBuiltIns: Set<String>,
    customSources: List<CustomSourceRule>,
    hideSwitchSourceTip: Boolean,
    petConfig: ReadingPetConfig,
    isFetchingUrl: Boolean,
    onClickBack: () -> Unit,
    onClickOpenSourceChange: () -> Unit,
    onDismissTipForever: () -> Unit,
    onUpdatePetConfig: ((ReadingPetConfig) -> ReadingPetConfig) -> Unit,
    onToggleBuiltIn: (String, Boolean) -> Unit,
    onToggleCustomSource: (String, Boolean) -> Unit,
    onDeleteCustomSource: (String) -> Unit,
    onPickJsonFile: () -> Unit,
    onSaveJsonText: (String, () -> Unit) -> Unit,
    onImportUrl: (String, () -> Unit) -> Unit,
    onExportSingle: (CustomSourceRule) -> String
) {
    val context = LocalContext.current
    var editingJsonInitial by remember { mutableStateOf<String?>(null) }
    var showUrlDialog by remember { mutableStateOf(false) }
    var showFormatGuideDialog by remember { mutableStateOf(false) }
    var deletingSource by remember { mutableStateOf<CustomSourceRule?>(null) }
    var sessionDismissedTip by remember { mutableStateOf(false) }
    var showDismissTipDialog by remember { mutableStateOf(false) }
    var showPetSettingsDialog by remember { mutableStateOf(false) }
    val showSwitchTip = !hideSwitchSourceTip && !sessionDismissedTip

    fun copyToClipboard(label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(context, context.getString(R.string.custom_source_copied), Toast.LENGTH_SHORT).show()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.plugin_store_title),
                        style = typography.displayLarge,
                        color = colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onClickBack) {
                        Icon(
                            painter = painterResource(R.drawable.arrow_back_24px),
                            contentDescription = "back"
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { showFormatGuideDialog = true }) {
                        Icon(
                            painter = painterResource(R.drawable.help_24px),
                            contentDescription = stringResource(R.string.custom_source_format_guide)
                        )
                    }
                }
            )
        }
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .padding(paddingValues)
                .fillMaxSize()
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Section 1: Pre-bundled & Built-in Plugins
            item("builtin_header") {
                SectionHeader(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                    text = stringResource(R.string.plugin_store_builtin_section)
                )
            }

            items(builtInPlugins, key = { it.id }) { plugin ->
                val isPetPlugin = plugin.id == ReadingPetRepository.PLUGIN_ID
                val enabled = when {
                    isPetPlugin -> petConfig.enabled
                    !plugin.toggleable -> true
                    else -> plugin.id in enabledBuiltIns
                }
                BuiltInPluginCard(
                    plugin = plugin,
                    enabled = enabled,
                    onToggle = { onToggleBuiltIn(plugin.id, it) },
                    onClickCard = if (isPetPlugin) {
                        { showPetSettingsDialog = true }
                    } else null
                )
            }

            // Section 2: Open Custom JSON Data Sources
            item("custom_header") {
                Spacer(Modifier.height(4.dp))
                SectionHeader(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                    text = stringResource(R.string.plugin_store_custom_section)
                )
            }

            item("custom_actions") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AssistChip(
                        onClick = { editingJsonInitial = "" },
                        label = { Text(stringResource(R.string.custom_source_paste_new)) },
                        leadingIcon = {
                            Icon(
                                painter = painterResource(R.drawable.add_circle_24px),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    )
                    AssistChip(
                        onClick = onPickJsonFile,
                        label = { Text(stringResource(R.string.custom_source_import_file)) },
                        leadingIcon = {
                            Icon(
                                painter = painterResource(R.drawable.drive_file_move_24px),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    )
                    AssistChip(
                        onClick = { showUrlDialog = true },
                        label = { Text(stringResource(R.string.custom_source_import_url)) },
                        leadingIcon = {
                            Icon(
                                painter = painterResource(R.drawable.cloud_download_24px),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    )
                    AssistChip(
                        onClick = { showFormatGuideDialog = true },
                        label = { Text(stringResource(R.string.custom_source_format_guide)) },
                        leadingIcon = {
                            Icon(
                                painter = painterResource(R.drawable.code_24px),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    )
                }
            }

            if (customSources.isEmpty()) {
                item("custom_empty") {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        colors = CardDefaults.cardColors(containerColor = colorScheme.surfaceContainerLow),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.custom_source_empty_title),
                                style = typography.titleMedium
                            )
                            Text(
                                text = stringResource(R.string.custom_source_empty_desc),
                                style = typography.bodyMedium,
                                color = colorScheme.onSurfaceVariant
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilledTonalButton(onClick = { showFormatGuideDialog = true }) {
                                    Text(stringResource(R.string.custom_source_view_template))
                                }
                                Button(onClick = { editingJsonInitial = "" }) {
                                    Text(stringResource(R.string.custom_source_paste_new))
                                }
                            }
                        }
                    }
                }
            } else {
                items(customSources, key = { it.id }) { source ->
                    CustomSourceCard(
                        source = source,
                        onToggle = { onToggleCustomSource(source.id, it) },
                        onEdit = { editingJsonInitial = onExportSingle(source) },
                        onCopy = { copyToClipboard(source.name, onExportSingle(source)) },
                        onDelete = { deletingSource = source }
                    )
                }
            }

            // Quick switch data source footer card with smooth close transition
            item("switch_source_tip") {
                AnimatedVisibility(
                    visible = showSwitchTip,
                    enter = expandVertically(
                        animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing),
                        expandFrom = Alignment.Top
                    ) + fadeIn(tween(220)),
                    exit = shrinkVertically(
                        animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
                        shrinkTowards = Alignment.Top
                    ) + fadeOut(tween(200))
                ) {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .padding(top = 6.dp, bottom = 24.dp),
                        colors = CardDefaults.cardColors(containerColor = colorScheme.secondaryContainer),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.public_24px),
                                contentDescription = null,
                                tint = colorScheme.onSecondaryContainer
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(
                                modifier = Modifier.weight(1f),
                                text = stringResource(R.string.plugin_store_switch_source_tip),
                                style = typography.bodyMedium,
                                color = colorScheme.onSecondaryContainer
                            )
                            TextButton(onClick = onClickOpenSourceChange) {
                                Text(
                                    text = stringResource(R.string.plugin_store_go_switch),
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            IconButton(
                                onClick = { showDismissTipDialog = true },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.close_24px),
                                    contentDescription = stringResource(R.string.close),
                                    tint = colorScheme.onSecondaryContainer,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showPetSettingsDialog) {
        ReadingPetSettingsDialog(
            config = petConfig,
            onDismiss = { showPetSettingsDialog = false },
            onUpdateConfig = onUpdatePetConfig
        )
    }

    // Dismiss switch-source tip confirmation dialog with "don't show again" toggle
    if (showDismissTipDialog) {
        var dontShowAgain by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showDismissTipDialog = false },
            title = { Text(stringResource(R.string.plugin_store_dismiss_tip_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = stringResource(R.string.plugin_store_dismiss_tip_message),
                        style = typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { dontShowAgain = !dontShowAgain }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(R.string.dont_show_this_again),
                            style = typography.bodyMedium,
                            color = colorScheme.onSurface
                        )
                        Switch(
                            checked = dontShowAgain,
                            onCheckedChange = { dontShowAgain = it },
                            modifier = Modifier.scale(0.8f)
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDismissTipDialog = false
                        sessionDismissedTip = true
                        if (dontShowAgain) {
                            onDismissTipForever()
                        }
                    }
                ) {
                    Text(stringResource(R.string.close))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDismissTipDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    // Paste / Edit JSON Dialog
    editingJsonInitial?.let { initialText ->
        var text by remember(initialText) { mutableStateOf(initialText) }
        AlertDialog(
            onDismissRequest = { editingJsonInitial = null },
            title = {
                Text(
                    text = if (initialText.isBlank()) {
                        stringResource(R.string.custom_source_paste_new)
                    } else {
                        stringResource(R.string.custom_source_edit_title)
                    }
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 200.dp, max = 320.dp),
                        placeholder = { Text(stringResource(R.string.custom_source_json_placeholder)) },
                        textStyle = typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                    )
                    if (initialText.isBlank()) {
                        TextButton(onClick = { text = CustomSourceParser.TEMPLATE_JSON }) {
                            Text(stringResource(R.string.custom_source_fill_template))
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = text.isNotBlank(),
                    onClick = {
                        onSaveJsonText(text) { editingJsonInitial = null }
                    }
                ) {
                    Text(stringResource(R.string.custom_source_save_import))
                }
            },
            dismissButton = {
                TextButton(onClick = { editingJsonInitial = null }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    // Remote URL Subscription Dialog
    if (showUrlDialog) {
        var urlText by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { if (!isFetchingUrl) showUrlDialog = false },
            title = { Text(stringResource(R.string.custom_source_import_url)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.custom_source_import_url_desc),
                        style = typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = urlText,
                        onValueChange = { urlText = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        enabled = !isFetchingUrl,
                        placeholder = { Text("https://.../sources.json") }
                    )
                    if (isFetchingUrl) {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(28.dp))
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !isFetchingUrl && urlText.isNotBlank(),
                    onClick = {
                        onImportUrl(urlText) { showUrlDialog = false }
                    }
                ) {
                    Text(stringResource(R.string.custom_source_fetch_import))
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isFetchingUrl,
                    onClick = { showUrlDialog = false }
                ) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    // Format Guide & Template Dialog
    if (showFormatGuideDialog) {
        AlertDialog(
            onDismissRequest = { showFormatGuideDialog = false },
            title = { Text(stringResource(R.string.custom_source_format_guide)) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = CustomSourceParser.FORMAT_GUIDE,
                        style = typography.bodyMedium
                    )
                    Surface(
                        color = colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = CustomSourceParser.TEMPLATE_JSON,
                            style = typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        copyToClipboard("LightNovelReader Source Template", CustomSourceParser.TEMPLATE_JSON)
                        showFormatGuideDialog = false
                    }
                ) {
                    Text(stringResource(R.string.custom_source_copy_template))
                }
            },
            dismissButton = {
                TextButton(onClick = { showFormatGuideDialog = false }) {
                    Text(stringResource(R.string.close))
                }
            }
        )
    }

    // Delete confirmation
    deletingSource?.let { target ->
        AlertDialog(
            onDismissRequest = { deletingSource = null },
            title = { Text(stringResource(R.string.custom_source_delete_title)) },
            text = { Text(stringResource(R.string.custom_source_delete_message, target.name)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteCustomSource(target.id)
                        deletingSource = null
                    }
                ) {
                    Text(
                        text = stringResource(R.string.local_epub_delete_confirm),
                        color = colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingSource = null }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}

@Composable
private fun BuiltInPluginCard(
    plugin: BuiltInStorePlugin,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onClickCard: (() -> Unit)? = null
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(18.dp))
            .then(if (onClickCard != null) Modifier.clickable(onClick = onClickCard) else Modifier),
        colors = CardDefaults.cardColors(containerColor = colorScheme.surfaceContainer),
        shape = RoundedCornerShape(18.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.Top
        ) {
            Surface(
                color = if (enabled) colorScheme.primaryContainer else colorScheme.surfaceContainerHighest,
                contentColor = if (enabled) colorScheme.onPrimaryContainer else colorScheme.onSurfaceVariant,
                shape = RoundedCornerShape(14.dp)
            ) {
                Box(
                    modifier = Modifier.size(44.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(R.drawable.extension_24px),
                        contentDescription = null,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = plugin.name,
                        style = typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Surface(
                        color = colorScheme.primaryContainer,
                        contentColor = colorScheme.onPrimaryContainer,
                        shape = RoundedCornerShape(5.dp)
                    ) {
                        Text(
                            text = plugin.badge,
                            style = typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "${plugin.version} · ${plugin.author}",
                    style = typography.labelMedium,
                    color = colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = plugin.description,
                    style = typography.bodyMedium,
                    color = colorScheme.onSurface
                )
            }
            Spacer(Modifier.width(8.dp))
            Switch(
                checked = enabled,
                enabled = plugin.toggleable,
                onCheckedChange = onToggle
            )
        }
    }
}

@Composable
private fun CustomSourceCard(
    source: CustomSourceRule,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        colors = CardDefaults.cardColors(containerColor = colorScheme.surfaceContainer),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            Row(verticalAlignment = Alignment.Top) {
                Surface(
                    color = if (source.enabled) colorScheme.tertiaryContainer else colorScheme.surfaceContainerHighest,
                    contentColor = if (source.enabled) colorScheme.onTertiaryContainer else colorScheme.onSurfaceVariant,
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Box(
                        modifier = Modifier.size(44.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.public_24px),
                            contentDescription = null,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = source.name,
                            style = typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Surface(
                            color = colorScheme.secondaryContainer,
                            contentColor = colorScheme.onSecondaryContainer,
                            shape = RoundedCornerShape(5.dp)
                        ) {
                            Text(
                                text = "JSON",
                                style = typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = source.baseUrl,
                        style = typography.labelMedium,
                        color = colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (source.description.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = source.description,
                            style = typography.bodyMedium,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = source.enabled,
                    onCheckedChange = onToggle
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onEdit) {
                    Icon(
                        painter = painterResource(R.drawable.edit_square_24px),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.custom_source_edit))
                }
                TextButton(onClick = onCopy) {
                    Icon(
                        painter = painterResource(R.drawable.file_export_24px),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.custom_source_copy))
                }
                TextButton(onClick = onDelete) {
                    Icon(
                        painter = painterResource(R.drawable.delete_forever_24px),
                        contentDescription = null,
                        tint = colorScheme.error,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.local_epub_delete_confirm),
                        color = colorScheme.error
                    )
                }
            }
        }
    }
}
