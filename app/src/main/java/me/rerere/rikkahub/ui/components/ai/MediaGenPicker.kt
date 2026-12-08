package me.rerere.rikkahub.ui.components.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.AiMagic
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.Settings03
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.allMediaImageModels
import me.rerere.rikkahub.data.datastore.resolveMediaImageModel
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.ui.components.ui.AutoAIIcon
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.context.LocalNavController

/** 加号 sheet 里的聊天生图入口，快速开关并切换媒体创作中的默认生图模型。 */
@Composable
internal fun MediaGenPickerListItem(
    assistant: Assistant,
    settings: Settings,
    shapes: ListItemShapes,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val models = remember(settings.mediaGenerationProviders) { settings.allMediaImageModels() }
    val resolved = remember(settings.mediaGenerationProviders, assistant.mediaGenerationModelId) {
        settings.resolveMediaImageModel(assistant.mediaGenerationModelId)
    }
    val explicitSelected = remember(models, assistant.mediaGenerationModelId) {
        assistant.mediaGenerationModelId?.let { id -> models.find { it.model.id == id } }
    }

    SegmentedListItem(
        onClick = onClick,
        shapes = shapes,
        modifier = modifier,
        leadingContent = {
            if (assistant.enableMediaGeneration && resolved != null) {
                AutoAIIcon(
                    name = resolved.model.modelId,
                    modifier = Modifier.size(24.dp),
                )
            } else {
                Icon(
                    imageVector = HugeIcons.AiMagic,
                    contentDescription = null,
                )
            }
        },
        supportingContent = {
            Text(
                text = when {
                    models.isEmpty() -> stringResource(R.string.chat_media_gen_status_unconfigured)
                    !assistant.enableMediaGeneration -> stringResource(R.string.chat_media_gen_status_off)
                    explicitSelected != null -> "${explicitSelected.provider.name} · ${explicitSelected.label}"
                    resolved != null -> stringResource(R.string.chat_media_gen_status_auto, resolved.label)
                    else -> stringResource(R.string.chat_media_gen_status_off)
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        trailingContent = {
            Icon(HugeIcons.ArrowRight01, contentDescription = null)
        },
    ) {
        Text(stringResource(R.string.chat_media_gen_title))
    }
}

/** 聊天生图配置子页面，嵌在加号 sheet 内。 */
@Composable
internal fun MediaGenPickerPage(
    assistant: Assistant,
    settings: Settings,
    onUpdateAssistant: (Assistant) -> Unit,
    onBack: () -> Unit,
    onDismissAll: () -> Unit,
) {
    val navController = LocalNavController.current
    val models = remember(settings.mediaGenerationProviders) { settings.allMediaImageModels() }
    val firstModel = models.firstOrNull()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SheetHeader(
            title = stringResource(R.string.chat_media_gen_title),
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(HugeIcons.ArrowLeft01, contentDescription = stringResource(R.string.back))
                }
            },
        )

        CardGroup {
            switchItem(
                checked = assistant.enableMediaGeneration,
                onCheckedChange = { enabled ->
                    onUpdateAssistant(assistant.copy(enableMediaGeneration = enabled))
                },
                leadingContent = {
                    CardGroupIcon(
                        icon = HugeIcons.AiMagic,
                        containerColor = if (assistant.enableMediaGeneration) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        contentColor = if (assistant.enableMediaGeneration) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                },
                headlineContent = { Text(stringResource(R.string.chat_media_gen_picker_enable)) },
                supportingContent = { Text(stringResource(R.string.chat_media_gen_picker_enable_desc)) },
            )
        }

        if (models.isEmpty()) {
            Text(
                text = stringResource(R.string.chat_media_gen_picker_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        } else if (assistant.enableMediaGeneration) {
            Text(
                text = stringResource(R.string.chat_media_gen_picker_default_model),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp),
            )

            val totalItems = models.size + 1
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 300.dp),
                verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
            ) {
                item(key = "auto") {
                    val selected = assistant.mediaGenerationModelId == null ||
                        models.none { it.model.id == assistant.mediaGenerationModelId }
                    SegmentedListItem(
                        selected = selected,
                        onClick = { onUpdateAssistant(assistant.copy(mediaGenerationModelId = null)) },
                        shapes = ListItemDefaults.segmentedShapes(index = 0, count = totalItems),
                        leadingContent = {
                            Icon(HugeIcons.AiMagic, contentDescription = null)
                        },
                        supportingContent = firstModel?.let { first ->
                            {
                                Text(
                                    text = stringResource(
                                        R.string.chat_media_gen_picker_auto_model_desc,
                                        "${first.provider.name} · ${first.label}",
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        },
                        trailingContent = {
                            RadioButton(selected = selected, onClick = null)
                        },
                    ) {
                        Text(stringResource(R.string.chat_media_gen_picker_auto_model))
                    }
                }

                itemsIndexed(models, key = { _, item -> item.model.id.toString() }) { index, candidate ->
                    val selected = assistant.mediaGenerationModelId == candidate.model.id
                    SegmentedListItem(
                        selected = selected,
                        onClick = { onUpdateAssistant(assistant.copy(mediaGenerationModelId = candidate.model.id)) },
                        shapes = ListItemDefaults.segmentedShapes(index = index + 1, count = totalItems),
                        leadingContent = {
                            AutoAIIcon(
                                name = candidate.model.modelId,
                                modifier = Modifier.size(24.dp),
                            )
                        },
                        supportingContent = {
                            Text(
                                text = candidate.provider.name,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        trailingContent = {
                            RadioButton(selected = selected, onClick = null)
                        },
                    ) {
                        Text(
                            text = candidate.label,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilledTonalButton(
                onClick = {
                    onDismissAll()
                    navController.navigate(Screen.SettingMedia)
                },
            ) {
                Icon(
                    imageVector = HugeIcons.Settings03,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.size(6.dp))
                Text(stringResource(R.string.chat_media_gen_picker_manage))
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
    }
}
