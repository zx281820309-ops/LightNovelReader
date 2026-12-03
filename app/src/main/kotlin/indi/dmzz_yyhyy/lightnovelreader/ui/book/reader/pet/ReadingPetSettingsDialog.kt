package indi.dmzz_yyhyy.lightnovelreader.ui.book.reader.pet

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme.colorScheme
import androidx.compose.material3.MaterialTheme.typography
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import indi.dmzz_yyhyy.lightnovelreader.R
import indi.dmzz_yyhyy.lightnovelreader.data.pet.PetDisturbMode
import indi.dmzz_yyhyy.lightnovelreader.data.pet.ReadingPetConfig
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReadingPetSettingsDialog(
    config: ReadingPetConfig,
    onDismiss: () -> Unit,
    onUpdateConfig: ((ReadingPetConfig) -> ReadingPetConfig) -> Unit,
    onTriggerAction: ((PetDebugAction) -> Unit)? = null
) {
    var signDraft by remember(config.customSignText) { mutableStateOf(config.customSignText) }

    AlertDialog(
        onDismissRequest = {
            if (signDraft != config.customSignText) {
                onUpdateConfig { it.copy(customSignText = signDraft.trim()) }
            }
            onDismiss()
        },
        title = { Text(stringResource(R.string.reading_pet_settings_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Master toggle
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.reading_pet_enable_title),
                            style = typography.titleSmall
                        )
                        Text(
                            text = stringResource(R.string.reading_pet_enable_desc),
                            style = typography.bodySmall,
                            color = colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = config.enabled,
                        onCheckedChange = { enabled -> onUpdateConfig { it.copy(enabled = enabled) } }
                    )
                }

                // Speech bubble toggle
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.reading_pet_speech_bubble),
                        style = typography.bodyMedium
                    )
                    Switch(
                        checked = config.showSpeechBubble,
                        onCheckedChange = { show -> onUpdateConfig { it.copy(showSpeechBubble = show) } }
                    )
                }

                // Size slider
                Column {
                    val pct = (config.scale * 100f).roundToInt()
                    Text(
                        text = stringResource(R.string.reading_pet_size_label, pct),
                        style = typography.bodyMedium
                    )
                    Slider(
                        value = config.scale,
                        onValueChange = { s -> onUpdateConfig { it.copy(scale = s) } },
                        valueRange = 0.70f..1.35f,
                        steps = 5
                    )
                }

                // Disturb frequency
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.reading_pet_disturb_mode),
                        style = typography.bodyMedium
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val modes = listOf(
                            PetDisturbMode.LIVELY to R.string.reading_pet_mode_lively,
                            PetDisturbMode.NORMAL to R.string.reading_pet_mode_normal,
                            PetDisturbMode.QUIET to R.string.reading_pet_mode_quiet
                        )
                        modes.forEach { (mode, labelRes) ->
                            FilterChip(
                                selected = config.disturbMode == mode,
                                onClick = { onUpdateConfig { it.copy(disturbMode = mode) } },
                                label = { Text(stringResource(labelRes)) }
                            )
                        }
                    }
                }

                // Custom blank pink sign text
                OutlinedTextField(
                    value = signDraft,
                    onValueChange = { if (it.length <= 12) signDraft = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(stringResource(R.string.reading_pet_sign_label)) },
                    placeholder = { Text(stringResource(R.string.reading_pet_sign_placeholder)) }
                )

                // Interactive live action triggers when opened inside ReaderScreen
                if (onTriggerAction != null && config.enabled) {
                    HorizontalDivider()
                    Text(
                        text = stringResource(R.string.reading_pet_preview_actions),
                        style = typography.titleSmall
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val actions = listOf(
                            PetDebugAction.SLEEP_WAKE_NO to R.string.reading_pet_act_sleep_wake,
                            PetDebugAction.BONK_TEXT to R.string.reading_pet_act_bonk,
                            PetDebugAction.POUT to R.string.reading_pet_act_pout,
                            PetDebugAction.PINK_SIGN to R.string.reading_pet_act_sign,
                            PetDebugAction.EAT_CHIPS to R.string.reading_pet_act_chips,
                            PetDebugAction.EAT_MELON to R.string.reading_pet_act_melon,
                            PetDebugAction.THINK_MATH to R.string.reading_pet_act_math
                        )
                        actions.forEach { (action, labelRes) ->
                            AssistChip(
                                onClick = {
                                    if (signDraft != config.customSignText) {
                                        onUpdateConfig { it.copy(customSignText = signDraft.trim()) }
                                    }
                                    onTriggerAction(action)
                                    onDismiss()
                                },
                                label = { Text(stringResource(labelRes)) }
                            )
                        }
                    }
                }

                Text(
                    text = stringResource(R.string.reading_pet_gesture_hint),
                    style = typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (signDraft != config.customSignText) {
                        onUpdateConfig { it.copy(customSignText = signDraft.trim()) }
                    }
                    onDismiss()
                }
            ) {
                Text(stringResource(R.string.done))
            }
        }
    )
}
