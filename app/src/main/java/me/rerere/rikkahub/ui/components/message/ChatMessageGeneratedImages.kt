package me.rerere.rikkahub.ui.components.message

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEach
import androidx.compose.ui.util.fastForEachIndexed
import androidx.core.content.FileProvider
import androidx.core.net.toFile
import androidx.core.net.toUri
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.request.placeholder
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.GeneratedImageMetadata
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.metadataAs
import me.rerere.common.http.jsonObjectOrNull
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.AiMagic
import me.rerere.hugeicons.stroke.AlertCircle
import me.rerere.hugeicons.stroke.Copy01
import me.rerere.hugeicons.stroke.Download01
import me.rerere.hugeicons.stroke.Eye
import me.rerere.hugeicons.stroke.Image02
import me.rerere.hugeicons.stroke.MoreVertical
import me.rerere.hugeicons.stroke.Share01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.ui.components.ui.ImagePreviewDialog
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.modifier.shimmer
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import me.rerere.rikkahub.utils.writeClipboardText
import me.rerere.ui.components.LocalExportContext
import me.rerere.ui.toast.ToastType
import org.koin.compose.koinInject
import kotlin.time.Clock

private sealed interface MediaGenSlot {
    data class Ready(
        val image: UIMessagePart.Image,
        val metadata: GeneratedImageMetadata?,
        val tool: UIMessagePart.Tool,
        val previewIndex: Int,
    ) : MediaGenSlot

    data class Generating(
        val tool: UIMessagePart.Tool,
        val prompt: String?,
        val caption: String?,
        val model: String?,
        val aspectRatio: Float,
    ) : MediaGenSlot

    data class Cancelled(
        val tool: UIMessagePart.Tool,
        val prompt: String?,
    ) : MediaGenSlot
}

/**
 * 媒体创作生图工具在聊天流中的原位渲染块。
 *
 * - 单图：保持自然宽高比的大图卡片，带浮动快捷操作（保存、分享、查看提示词与参数）及可选图注；
 * - 多图（单次 count > 1 或连续并行调用）：自适应双列画廊网格，支持手势滑动全屏预览；
 * - 生成中：在图片最终落位处原位显示流光占位卡片与实时计时，完成时平滑切换为真实图片。
 */
@Composable
internal fun ChatMessageMediaGenBlock(
    tools: List<UIMessagePart.Tool>,
    loading: Boolean,
    modifier: Modifier = Modifier,
) {
    val slots = remember(tools, loading) { buildMediaGenSlots(tools, loading) }
    val readyUrls = remember(slots) {
        slots.filterIsInstance<MediaGenSlot.Ready>().map { it.image.url }
    }
    var previewPage by remember { mutableStateOf<Int?>(null) }
    var showPromptSheet by remember { mutableStateOf(false) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (slots.size == 1) {
            val slot = slots.single()
            when (slot) {
                is MediaGenSlot.Ready -> {
                    val ratio = slot.metadata.resolvedAspectRatio(slot.tool)
                    SingleGeneratedImageCard(
                        image = slot.image,
                        metadata = slot.metadata,
                        aspectRatio = ratio,
                        onPreview = { previewPage = slot.previewIndex },
                        onShowDetails = { showPromptSheet = true },
                    )
                }

                is MediaGenSlot.Generating -> {
                    GeneratingImageCard(
                        slot = slot,
                        modifier = Modifier
                            .fillMaxWidth(0.92f)
                            .widthIn(max = 320.dp)
                            .heightIn(min = 176.dp, max = 300.dp)
                            .aspectRatio(slot.aspectRatio),
                    )
                }

                is MediaGenSlot.Cancelled -> {
                    CancelledImageCard(prompt = slot.prompt)
                }
            }
        } else {
            val rows = remember(slots) { slots.chunked(2) }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rows.fastForEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val isLoneItem = row.size == 1
                        row.fastForEach { slot ->
                            val tileModifier = if (isLoneItem) {
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 260.dp)
                            } else {
                                Modifier
                                    .weight(1f)
                                    .heightIn(max = 220.dp)
                            }
                            when (slot) {
                                is MediaGenSlot.Ready -> {
                                    val ratio = if (isLoneItem) {
                                        slot.metadata.resolvedAspectRatio(slot.tool).coerceIn(1.0f, 2.0f)
                                    } else {
                                        slot.metadata.resolvedAspectRatio(slot.tool).coerceIn(0.75f, 1.5f)
                                    }
                                    GalleryGeneratedImageTile(
                                        image = slot.image,
                                        caption = slot.metadata?.caption,
                                        aspectRatio = ratio,
                                        onPreview = { previewPage = slot.previewIndex },
                                        onShowDetails = { showPromptSheet = true },
                                        modifier = tileModifier,
                                    )
                                }

                                is MediaGenSlot.Generating -> {
                                    GeneratingImageCard(
                                        slot = slot,
                                        compact = !isLoneItem,
                                        modifier = tileModifier.aspectRatio(
                                            if (isLoneItem) slot.aspectRatio.coerceIn(1.0f, 1.8f) else 1f
                                        ),
                                    )
                                }

                                is MediaGenSlot.Cancelled -> {
                                    CancelledImageCard(
                                        prompt = slot.prompt,
                                        modifier = if (isLoneItem) Modifier.fillMaxWidth() else Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 底部轻量化元信息条：显示模型标签与「提示词与参数」入口
        val finishedMetas = remember(slots) {
            slots.filterIsInstance<MediaGenSlot.Ready>().mapNotNull { it.metadata }
        }
        val modelLabel = remember(finishedMetas, tools) {
            finishedMetas.mapNotNull { it.model }.distinct().joinToString(" · ").ifBlank {
                tools.firstNotNullOfOrNull { it.inputAsJson().jsonObjectOrNull?.get("model")?.jsonPrimitive?.contentOrNull }
                    .orEmpty()
            }
        }
        if (readyUrls.isNotEmpty()) {
            GeneratedImageMetaFooter(
                modelLabel = modelLabel,
                onClickDetails = { showPromptSheet = true },
            )
        }
    }

    previewPage?.let { initial ->
        if (readyUrls.isNotEmpty()) {
            ImagePreviewDialog(
                images = readyUrls,
                initialPage = initial.coerceIn(0, readyUrls.lastIndex),
                onDismissRequest = { previewPage = null },
            )
        }
    }

    if (showPromptSheet) {
        MediaGenDetailsSheet(
            tools = tools,
            onDismissRequest = { showPromptSheet = false },
        )
    }
}

/**
 * 顶层连续图片部件的原位展示块：
 * - 助手消息中的图片（原生多模态生图输出）：以与媒体创作生图一致的大图 / 画廊样式呈现；
 * - 用户消息中的图片：紧凑圆角缩略图流，点击同样支持多图滑动全屏预览。
 */
@Composable
internal fun ChatMessageImageGroupBlock(
    role: MessageRole,
    images: List<UIMessagePart.Image>,
    modifier: Modifier = Modifier,
) {
    val validUrls = remember(images) {
        images.mapNotNull { part -> part.url.takeUnless { it.isBlankImageUrl() } }
    }
    var previewPage by remember { mutableStateOf<Int?>(null) }

    if (role == MessageRole.USER) {
        FlowRow(
            modifier = modifier,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            images.fastForEach { part ->
                if (part.url.isBlankImageUrl()) {
                    Box(
                        modifier = Modifier
                            .size(72.dp)
                            .clip(MaterialTheme.shapes.large)
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .shimmer(isLoading = true)
                    )
                } else {
                    val idx = validUrls.indexOf(part.url).coerceAtLeast(0)
                    ChatImageSurface(
                        url = part.url,
                        contentScale = ContentScale.Crop,
                        onClick = { previewPage = idx },
                        modifier = Modifier
                            .sizeIn(minWidth = 72.dp, maxWidth = 140.dp)
                            .height(80.dp)
                            .clip(RoundedCornerShape(14.dp)),
                    )
                }
            }
        }
    } else {
        if (images.size == 1) {
            val part = images.single()
            if (part.url.isBlankImageUrl()) {
                StreamingImagePlaceholder(
                    modifier = modifier
                        .fillMaxWidth(0.88f)
                        .widthIn(max = 300.dp)
                        .aspectRatio(1f),
                )
            } else {
                val meta = remember(part.metadata) { part.metadataAs<GeneratedImageMetadata>() }
                SingleGeneratedImageCard(
                    image = part,
                    metadata = meta,
                    aspectRatio = meta?.let { it.width to it.height }?.let { (w, h) ->
                        if (w != null && h != null && w > 0 && h > 0) (w.toFloat() / h).coerceIn(0.55f, 2.2f) else null
                    },
                    onPreview = { previewPage = 0 },
                    onShowDetails = null,
                    modifier = modifier,
                )
            }
        } else {
            val rows = remember(images) { images.chunked(2) }
            Column(
                modifier = modifier
                    .fillMaxWidth()
                    .widthIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rows.fastForEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val isLoneItem = row.size == 1
                        row.fastForEach { part ->
                            val tileModifier = if (isLoneItem) {
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 260.dp)
                            } else {
                                Modifier
                                    .weight(1f)
                                    .heightIn(max = 220.dp)
                            }
                            if (part.url.isBlankImageUrl()) {
                                StreamingImagePlaceholder(modifier = tileModifier.aspectRatio(1f))
                            } else {
                                val idx = validUrls.indexOf(part.url).coerceAtLeast(0)
                                GalleryGeneratedImageTile(
                                    image = part,
                                    caption = part.metadataAs<GeneratedImageMetadata>()?.caption,
                                    aspectRatio = if (isLoneItem) 1.4f else 1f,
                                    onPreview = { previewPage = idx },
                                    onShowDetails = null,
                                    modifier = tileModifier,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    previewPage?.let { initial ->
        if (validUrls.isNotEmpty()) {
            ImagePreviewDialog(
                images = validUrls,
                initialPage = initial.coerceIn(0, validUrls.lastIndex),
                onDismissRequest = { previewPage = null },
            )
        }
    }
}

@Composable
private fun SingleGeneratedImageCard(
    image: UIMessagePart.Image,
    metadata: GeneratedImageMetadata?,
    aspectRatio: Float?,
    onPreview: () -> Unit,
    onShowDetails: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val imageBoxModifier = Modifier
            .fillMaxWidth(0.92f)
            .widthIn(max = 320.dp)
            .heightIn(min = 120.dp, max = 360.dp)
            .then(if (aspectRatio != null) Modifier.aspectRatio(aspectRatio) else Modifier)
            .clip(RoundedCornerShape(20.dp))

        Box(modifier = imageBoxModifier) {
            ChatImageSurface(
                url = image.url,
                contentScale = if (aspectRatio != null) ContentScale.Crop else ContentScale.Fit,
                onClick = onPreview,
                modifier = if (aspectRatio != null) Modifier.fillMaxSize() else Modifier.fillMaxWidth(),
            )
            GeneratedImageQuickMenu(
                imageUrl = image.url,
                mimeType = metadata?.mimeType ?: "image/png",
                onShowDetails = onShowDetails,
                modifier = Modifier.align(Alignment.TopEnd),
            )
        }

        metadata?.caption?.takeIf { it.isNotBlank() }?.let { caption ->
            Text(
                text = caption,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
}

@Composable
private fun GalleryGeneratedImageTile(
    image: UIMessagePart.Image,
    caption: String?,
    aspectRatio: Float,
    onPreview: () -> Unit,
    onShowDetails: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .aspectRatio(aspectRatio)
            .clip(RoundedCornerShape(16.dp)),
    ) {
        ChatImageSurface(
            url = image.url,
            contentScale = ContentScale.Crop,
            onClick = onPreview,
            modifier = Modifier.fillMaxSize(),
        )
        GeneratedImageQuickMenu(
            imageUrl = image.url,
            mimeType = image.metadataAs<GeneratedImageMetadata>()?.mimeType ?: "image/png",
            onShowDetails = onShowDetails,
            modifier = Modifier.align(Alignment.TopEnd),
        )
        if (!caption.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.65f))
                        )
                    )
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Text(
                    text = caption,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ChatImageSurface(
    url: String,
    contentScale: ContentScale,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val placeholder = if (LocalDarkMode.current) R.drawable.placeholder_dark else R.drawable.placeholder
    val export = LocalExportContext.current
    val model = remember(url, placeholder, export) {
        ImageRequest.Builder(context)
            .data(url)
            .placeholder(placeholder)
            .crossfade(!export)
            .allowHardware(!export)
            .build()
    }
    var loading by remember(url) { mutableStateOf(false) }
    AsyncImage(
        model = model,
        contentDescription = null,
        contentScale = contentScale,
        modifier = modifier
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .shimmer(isLoading = loading)
            .clickable(onClick = onClick),
        onLoading = { loading = true },
        onSuccess = { loading = false },
        onError = { loading = false },
    )
}

@Composable
private fun GeneratingImageCard(
    slot: MediaGenSlot.Generating,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val startedAt = slot.tool.startedAt
    val elapsedSeconds by produceState(initialValue = 0L, startedAt) {
        val anchor = startedAt ?: Clock.System.now()
        while (true) {
            value = (Clock.System.now() - anchor).inWholeSeconds.coerceAtLeast(0L)
            delay(500)
        }
    }
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(if (compact) 16.dp else 20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .shimmer(isLoading = true)
                .padding(if (compact) 12.dp else 16.dp),
        ) {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp),
            ) {
                ContainedLoadingIndicator(modifier = Modifier.size(if (compact) 28.dp else 36.dp))
                Text(
                    text = "${stringResource(R.string.chat_media_gen_generating)}  %d:%02d".format(
                        elapsedSeconds / 60,
                        elapsedSeconds % 60,
                    ),
                    style = if (compact) MaterialTheme.typography.labelMedium else MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val previewText = slot.caption ?: slot.prompt
                if (!previewText.isNullOrBlank()) {
                    Text(
                        text = previewText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = if (compact) 2 else 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!compact && !slot.model.isNullOrBlank()) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                    ) {
                        Text(
                            text = slot.model,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StreamingImagePlaceholder(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .shimmer(isLoading = true),
            contentAlignment = Alignment.Center,
        ) {
            ContainedLoadingIndicator(modifier = Modifier.size(32.dp))
        }
    }
}

@Composable
private fun CancelledImageCard(
    prompt: String?,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(0.92f),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = HugeIcons.AlertCircle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.chat_media_gen_cancelled),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!prompt.isNullOrBlank()) {
                    Text(
                        text = prompt,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun GeneratedImageQuickMenu(
    imageUrl: String,
    mimeType: String,
    onShowDetails: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val toaster = LocalToaster.current
    val filesManager: FilesManager = koinInject()
    val scope = rememberCoroutineScope()
    var expanded by remember { mutableStateOf(false) }

    Box(modifier = modifier) {
        Box(
            modifier = Modifier
                .padding(8.dp)
                .size(28.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.45f))
                .clickable { expanded = true },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = HugeIcons.MoreVertical,
                contentDescription = stringResource(R.string.more_options),
                tint = Color.White,
                modifier = Modifier.size(16.dp),
            )
        }

        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.chat_media_gen_save_image)) },
                leadingIcon = { Icon(HugeIcons.Download01, contentDescription = null) },
                onClick = {
                    expanded = false
                    scope.launch {
                        val saving = toaster.showProgress(context.getString(R.string.image_preview_saving))
                        runCatching { filesManager.saveMessageImage(context, imageUrl) }
                            .onSuccess {
                                saving.dismiss()
                                toaster.show(context.getString(R.string.image_preview_saved), type = ToastType.Success)
                            }
                            .onFailure {
                                saving.dismiss()
                                toaster.show(
                                    it.message ?: context.getString(R.string.media_creation_page_save_failed),
                                    type = ToastType.Error,
                                )
                            }
                    }
                },
            )
            if (imageUrl.startsWith("file:")) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.chat_media_gen_share_image)) },
                    leadingIcon = { Icon(HugeIcons.Share01, contentDescription = null) },
                    onClick = {
                        expanded = false
                        runCatching { context.shareLocalChatImage(imageUrl, mimeType) }
                            .onFailure {
                                toaster.show(
                                    it.message ?: context.getString(R.string.media_creation_page_share_failed),
                                    type = ToastType.Error,
                                )
                            }
                    },
                )
            }
            if (onShowDetails != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.chat_media_gen_view_prompt)) },
                    leadingIcon = { Icon(HugeIcons.Eye, contentDescription = null) },
                    onClick = {
                        expanded = false
                        onShowDetails()
                    },
                )
            }
        }
    }
}

@Composable
private fun GeneratedImageMetaFooter(
    modelLabel: String,
    onClickDetails: () -> Unit,
) {
    Surface(
        onClick = onClickDetails,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = HugeIcons.AiMagic,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = if (modelLabel.isNotBlank()) {
                    "$modelLabel · ${stringResource(R.string.chat_media_gen_view_prompt)}"
                } else {
                    stringResource(R.string.chat_media_gen_view_prompt)
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun MediaGenDetailsSheet(
    tools: List<UIMessagePart.Tool>,
    onDismissRequest: () -> Unit,
) {
    val context = LocalContext.current
    val toaster = LocalToaster.current
    val copiedText = stringResource(R.string.chat_media_gen_prompt_copied)

    ModalBottomSheet(
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
        onDismissRequest = onDismissRequest,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.75f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = HugeIcons.Image02,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    text = stringResource(R.string.chat_media_gen_view_prompt),
                    style = MaterialTheme.typography.titleLarge,
                )
            }

            tools.fastForEachIndexed { index, tool ->
                val args = remember(tool.input) { tool.inputAsJson().jsonObjectOrNull }
                val firstMeta = remember(tool.output) {
                    tool.output.filterIsInstance<UIMessagePart.Image>()
                        .firstOrNull()
                        ?.metadataAs<GeneratedImageMetadata>()
                }
                val prompt = firstMeta?.prompt
                    ?: args?.get("prompt")?.jsonPrimitive?.contentOrNull
                    ?: ""
                val caption = firstMeta?.caption
                    ?: args?.get("caption")?.jsonPrimitive?.contentOrNull
                val model = firstMeta?.let {
                    listOfNotNull(it.provider, it.model).joinToString(" / ")
                } ?: args?.get("model")?.jsonPrimitive?.contentOrNull
                val paramsSummary = listOfNotNull(
                    firstMeta?.aspectRatio ?: args?.get("aspect_ratio")?.jsonPrimitive?.contentOrNull,
                    firstMeta?.resolution ?: args?.get("resolution")?.jsonPrimitive?.contentOrNull,
                    firstMeta?.let { meta ->
                        if (meta.width != null && meta.height != null) "${meta.width}×${meta.height}" else null
                    },
                ).distinct().joinToString(" · ")

                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (!caption.isNullOrBlank()) {
                            Text(
                                text = caption,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        } else if (tools.size > 1) {
                            Text(
                                text = "#${index + 1}",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }

                        if (!model.isNullOrBlank()) {
                            DetailRow(
                                label = stringResource(R.string.chat_media_gen_model_label),
                                value = model,
                            )
                        }

                        if (paramsSummary.isNotBlank()) {
                            DetailRow(
                                label = stringResource(R.string.chat_media_gen_params_label),
                                value = paramsSummary,
                            )
                        }

                        if (prompt.isNotBlank()) {
                            Text(
                                text = stringResource(R.string.chat_media_gen_prompt_label),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            SelectionContainer {
                                Text(
                                    text = prompt,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                            FilledTonalButton(
                                onClick = {
                                    context.writeClipboardText(prompt)
                                    toaster.show(copiedText, type = ToastType.Success)
                                },
                                modifier = Modifier.align(Alignment.End),
                            ) {
                                Icon(
                                    imageVector = HugeIcons.Copy01,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.size(6.dp))
                                Text(stringResource(R.string.chat_media_gen_copy_prompt))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun buildMediaGenSlots(tools: List<UIMessagePart.Tool>, loading: Boolean): List<MediaGenSlot> {
    val result = mutableListOf<MediaGenSlot>()
    var previewIndex = 0
    tools.forEach { tool ->
        val args = tool.inputAsJson().jsonObjectOrNull
        if (tool.isExecuted) {
            tool.output.filterIsInstance<UIMessagePart.Image>().forEach { image ->
                result.add(
                    MediaGenSlot.Ready(
                        image = image,
                        metadata = image.metadataAs<GeneratedImageMetadata>(),
                        tool = tool,
                        previewIndex = previewIndex++,
                    )
                )
            }
        } else if (loading) {
            val count = (args?.get("count")?.jsonPrimitive?.intOrNull ?: 1).coerceIn(1, 4)
            val prompt = args?.get("prompt")?.jsonPrimitive?.contentOrNull
            val caption = args?.get("caption")?.jsonPrimitive?.contentOrNull
            val model = args?.get("model")?.jsonPrimitive?.contentOrNull
            val aspectRatio = parseAspectRatio(
                args?.get("aspect_ratio")?.jsonPrimitive?.contentOrNull,
                args?.get("resolution")?.jsonPrimitive?.contentOrNull,
            ) ?: 1f
            repeat(count) {
                result.add(
                    MediaGenSlot.Generating(
                        tool = tool,
                        prompt = prompt,
                        caption = caption,
                        model = model,
                        aspectRatio = aspectRatio,
                    )
                )
            }
        } else {
            val prompt = args?.get("prompt")?.jsonPrimitive?.contentOrNull
            result.add(MediaGenSlot.Cancelled(tool = tool, prompt = prompt))
        }
    }
    return result
}

private fun GeneratedImageMetadata?.resolvedAspectRatio(tool: UIMessagePart.Tool): Float {
    val width = this?.width
    val height = this?.height
    if (width != null && height != null && width > 0 && height > 0) {
        return (width.toFloat() / height).coerceIn(0.55f, 2.2f)
    }
    val args = tool.inputAsJson().jsonObjectOrNull
    return parseAspectRatio(
        this?.aspectRatio ?: args?.get("aspect_ratio")?.jsonPrimitive?.contentOrNull,
        this?.resolution ?: args?.get("resolution")?.jsonPrimitive?.contentOrNull,
    ) ?: 1f
}

private fun parseAspectRatio(aspectRatio: String?, resolution: String?): Float? {
    aspectRatio?.trim()?.lowercase()?.let { ratio ->
        when (ratio) {
            "square" -> return 1f
            "landscape", "wide" -> return 1.5f
            "portrait", "tall", "vertical" -> return 0.67f
        }
        val parts = ratio.split(":")
        if (parts.size == 2) {
            val w = parts[0].toFloatOrNull()
            val h = parts[1].toFloatOrNull()
            if (w != null && h != null && w > 0f && h > 0f) return (w / h).coerceIn(0.55f, 2.2f)
        }
    }
    resolution?.trim()?.lowercase()?.let { size ->
        val parts = size.split("x")
        if (parts.size == 2) {
            val w = parts[0].toFloatOrNull()
            val h = parts[1].toFloatOrNull()
            if (w != null && h != null && w > 0f && h > 0f) return (w / h).coerceIn(0.55f, 2.2f)
        }
    }
    return null
}

private fun String.isBlankImageUrl(): Boolean =
    isBlank() || matches(Regex("^data:image/[^;]*;base64,\\s*$"))

private fun Context.shareLocalChatImage(url: String, mimeType: String) {
    val file = url.toUri().toFile()
    val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = mimeType.ifBlank { "image/*" }
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    startActivity(Intent.createChooser(intent, null))
}
