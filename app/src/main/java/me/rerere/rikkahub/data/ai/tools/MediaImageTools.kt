package me.rerere.rikkahub.data.ai.tools

import android.util.Log
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.Modality
import me.rerere.ai.provider.Model
import me.rerere.ai.ui.GeneratedImageMetadata
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.metadataAs
import me.rerere.ai.ui.toMetadata
import me.rerere.common.http.await
import me.rerere.mediagen.model.ImageRole
import me.rerere.mediagen.model.MediaGenerationInput
import me.rerere.mediagen.model.MediaGenerationOutput
import me.rerere.mediagen.model.MediaGenerationRequest
import me.rerere.mediagen.model.MediaGenerationStatus
import me.rerere.mediagen.model.MediaGenerationTask
import me.rerere.mediagen.model.MediaKind
import me.rerere.mediagen.provider.MediaGenerationCapabilities
import me.rerere.mediagen.provider.MediaGenerationManager
import me.rerere.mediagen.provider.MediaGenerationParameter
import me.rerere.mediagen.provider.MediaGenerationProviderSetting
import me.rerere.rikkahub.data.datastore.MediaImageModelCandidate
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.allMediaImageModels
import me.rerere.rikkahub.data.datastore.resolveMediaImageModel
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.files.MediaCreationFiles
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.remote.RemoteFileStore
import me.rerere.rikkahub.ui.pages.mediacreation.presets
import okhttp3.Headers.Companion.toHeaders
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.Collections
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

const val MEDIA_IMAGE_GENERATION_TOOL_NAME = "generate_image"

private const val TAG = "MediaImageTools"
private const val MAX_IMAGES_PER_CALL = 4
private const val MAX_REFERENCE_IMAGES = 8
private const val DOWNLOAD_ATTEMPTS = 3
private val POLL_INTERVAL = 2.seconds
private val GENERATION_TIMEOUT = 5.minutes
private val PIXEL_SIZE_REGEX = Regex("""^\d+[xX]\d+$""")

/**
 * 为普通聊天构造媒体创作生图工具。
 *
 * 只有助手开启了聊天生图且「媒体创作」里至少配置了一个生图模型时才返回工具，
 * 避免未配置生图模型时污染聊天提示词或让模型误调用。
 */
fun createMediaImageTools(
    settings: Settings,
    assistant: Assistant,
    chatModel: Model,
    initialMessages: List<UIMessage>,
    mediaGenerationManager: MediaGenerationManager,
    filesManager: FilesManager,
    remoteFileStore: RemoteFileStore,
    okHttpClient: OkHttpClient,
): List<Tool> {
    if (!assistant.enableMediaGeneration) return emptyList()
    val candidates = settings.allMediaImageModels()
    if (candidates.isEmpty()) return emptyList()

    val defaultCandidate = settings.resolveMediaImageModel(assistant.mediaGenerationModelId) ?: candidates.first()
    val systemPromptText = buildMediaImageSystemPrompt(candidates, defaultCandidate)
    val imageIndex = ConversationImageIndex(initialMessages)
    val chatModelSupportsVision = Modality.IMAGE in chatModel.inputModalities

    return listOf(
        Tool(
            name = MEDIA_IMAGE_GENERATION_TOOL_NAME,
            description = buildToolDescription(defaultCandidate, candidates.size),
            parameters = { buildMediaImageInputSchema() },
            systemPrompt = { _, _ -> systemPromptText },
            execute = { args ->
                executeMediaImageGeneration(
                    params = args.jsonObject,
                    candidates = candidates,
                    defaultCandidate = defaultCandidate,
                    imageIndex = imageIndex,
                    chatModelSupportsVision = chatModelSupportsVision,
                    mediaGenerationManager = mediaGenerationManager,
                    filesManager = filesManager,
                    remoteFileStore = remoteFileStore,
                    okHttpClient = okHttpClient,
                )
            },
        )
    )
}

private fun buildToolDescription(defaultCandidate: MediaImageModelCandidate, totalCount: Int): String {
    val modelSummary = if (totalCount == 1) {
        "${defaultCandidate.provider.name}/${defaultCandidate.model.modelId}"
    } else {
        "${defaultCandidate.provider.name}/${defaultCandidate.model.modelId} (plus ${totalCount - 1} other configured model(s))"
    }
    return """
        Generate or edit images using the user's configured Media Creation image generation models (default: $modelSummary).
        Expand abstract, emotional, or underspecified user requests into detailed, vivid image prompts before calling this tool.
        Generated images are rendered directly inline in the chat at the exact position of this tool call, allowing arbitrary interleaving of text and images.
        Supports single or multiple images (count 1-$MAX_IMAGES_PER_CALL), aspect ratio/resolution control, model selection, and reference-image editing from images in the conversation.
    """.trimIndent().replace("\n", " ")
}

private fun buildMediaImageInputSchema(): InputSchema.Obj = InputSchema.Obj(
    properties = buildJsonObject {
        put("prompt", buildJsonObject {
            put("type", "string")
            put(
                "description",
                "Detailed, vivid image generation prompt crafted for the image model (subject, composition, style, lighting, mood, colors, fine details). Preserve any text to render in the image verbatim."
            )
        })
        put("caption", buildJsonObject {
            put("type", "string")
            put(
                "description",
                "Optional short title/caption in the user's language describing this image (shown subtly alongside the image)."
            )
        })
        put("model", buildJsonObject {
            put("type", "string")
            put(
                "description",
                "Optional target Media Creation image model_id or 'provider/model_id'. Omit to use the user's default image model."
            )
        })
        put("count", buildJsonObject {
            put("type", "integer")
            put("description", "Number of images to generate (1-$MAX_IMAGES_PER_CALL, default 1).")
        })
        put("aspect_ratio", buildJsonObject {
            put("type", "string")
            put(
                "description",
                "Desired aspect ratio such as '1:1', '16:9', '9:16', '3:2', '2:3', '4:3', '3:4', '21:9'."
            )
        })
        put("resolution", buildJsonObject {
            put("type", "string")
            put(
                "description",
                "Optional resolution tier (e.g. '1K', '2K', '4K') or pixel size (e.g. '1024x1024', '1536x1024', '1024x1536')."
            )
        })
        put("reference_images", buildJsonObject {
            put("type", "array")
            put("items", buildJsonObject { put("type", "string") })
            put(
                "description",
                "Optional reference images from this conversation for editing, restyling, or consistency. " +
                    "Use aliases ('latest_user_image', 'user_image_1', 'latest_generated_image', 'generated_image_1') " +
                    "or an exact 'image_id' returned by a previous generate_image call."
            )
        })
        put("seed", buildJsonObject {
            put("type", "integer")
            put("description", "Optional non-negative random seed (used when supported by the target model).")
        })
        put("watermark", buildJsonObject {
            put("type", "boolean")
            put("description", "Optional watermark toggle (used when supported by the target model).")
        })
        put("prompt_enhancement", buildJsonObject {
            put("type", "boolean")
            put("description", "Optional provider-side prompt enhancement toggle (used when supported).")
        })
        put("inspect_result", buildJsonObject {
            put("type", "boolean")
            put(
                "description",
                "Default false. Set to true only when you specifically need to visually inspect the generated image pixels in the next step (e.g. to check text spelling or verify an edit)."
            )
        })
    },
    required = listOf("prompt"),
)

internal fun buildMediaImageSystemPrompt(
    candidates: List<MediaImageModelCandidate>,
    defaultCandidate: MediaImageModelCandidate,
): String = buildString {
    appendLine("## Built-in Media Creation Image Generation (`$MEDIA_IMAGE_GENERATION_TOOL_NAME`)")
    appendLine("You can directly invoke the user's configured Media Creation image generation models inside normal chat.")
    appendLine()
    appendLine("### Available Image Models")
    candidates.forEach { candidate ->
        val isDefault = candidate.model.id == defaultCandidate.model.id
        val presets = candidate.provider.presets(MediaKind.IMAGE)
        val caps = candidate.capabilities
        val supportedParams = buildList {
            if (MediaGenerationParameter.COUNT in caps.parameters) add("count")
            if (MediaGenerationParameter.RESOLUTION in caps.parameters) {
                val resHint = presets.resolutions.takeIf { it.isNotEmpty() }?.joinToString("/")
                add(if (resHint != null) "resolution($resHint)" else "resolution")
            }
            if (MediaGenerationParameter.ASPECT_RATIO in caps.parameters) {
                val ratioHint = presets.aspectRatios.takeIf { it.isNotEmpty() }?.joinToString("/")
                add(if (ratioHint != null) "aspect_ratio($ratioHint)" else "aspect_ratio")
            }
            if (MediaGenerationParameter.SEED in caps.parameters) add("seed")
            if (MediaGenerationParameter.WATERMARK in caps.parameters) add("watermark")
            if (MediaGenerationParameter.PROMPT_ENHANCEMENT in caps.parameters) add("prompt_enhancement")
            if (caps.imageRoles.isNotEmpty()) add("reference_images")
        }
        val displaySuffix = candidate.model.displayName
            .takeIf { it.isNotBlank() && !it.equals(candidate.model.modelId, ignoreCase = true) }
            ?.let { " ($it)" }
            .orEmpty()
        val defaultTag = if (isDefault) " [default]" else ""
        appendLine(
            "- `${candidate.provider.name}/${candidate.model.modelId}`$displaySuffix$defaultTag — supports: ${supportedParams.joinToString(", ")}"
        )
    }
    appendLine()
    appendLine("### How to Use")
    appendLine("1. **Understand abstract requests like an art director**: When the user asks for an abstract, emotional, conceptual, or vague visual idea, interpret their intent thoughtfully and craft a rich, concrete, detailed `prompt` (subject, scene, composition, lighting, color palette, artistic style, atmosphere, details) without forcing unnecessary follow-up questions unless truly ambiguous.")
    appendLine("2. **Arbitrary Text + Image Composition**: Every `$MEDIA_IMAGE_GENERATION_TOOL_NAME` call renders its generated image(s) **inline in the chat at the exact position of the call**:")
    appendLine("   - **Pure images**: Call `$MEDIA_IMAGE_GENERATION_TOOL_NAME` directly; after it succeeds you may finish briefly or with minimal text.")
    appendLine("   - **Text → Image** or **Image → Text**: Place your text before or after the tool call naturally.")
    appendLine("   - **Interleaved multi-part layout (Text → Image → Text → Image → ...)**: For illustrated stories, step-by-step guides, design boards, or multi-scene outputs, write Section 1 text and call `$MEDIA_IMAGE_GENERATION_TOOL_NAME` for Image 1; after it completes, write Section 2 text and call `$MEDIA_IMAGE_GENERATION_TOOL_NAME` for Image 2, and so on.")
    appendLine("   - **Image gallery / batch comparison**: Pass `count` (1-$MAX_IMAGES_PER_CALL) for variations of one prompt, or emit multiple `$MEDIA_IMAGE_GENERATION_TOOL_NAME` calls together in one step for distinct scenes/styles to display side-by-side.")
    appendLine("3. **Never write Markdown image links or file paths**: Do NOT output `![...](...)` or local paths for generated images — they are already displayed inline.")
    appendLine("4. **Editing & Reference Images**: To edit, restyle, or keep consistency with an existing image in the chat, pass `reference_images` using `'latest_user_image'`, `'user_image_1'`, `'latest_generated_image'`, or a specific `image_id` returned by an earlier call.")
    append("5. **Model Selection**: Omit `model` to use the default model, or specify a model from the list above if the user asks for a particular model or provider.")
}

private suspend fun executeMediaImageGeneration(
    params: JsonObject,
    candidates: List<MediaImageModelCandidate>,
    defaultCandidate: MediaImageModelCandidate,
    imageIndex: ConversationImageIndex,
    chatModelSupportsVision: Boolean,
    mediaGenerationManager: MediaGenerationManager,
    filesManager: FilesManager,
    remoteFileStore: RemoteFileStore,
    okHttpClient: OkHttpClient,
): List<UIMessagePart> {
    val prompt = params.string("prompt")?.trim().orEmpty()
    if (prompt.isBlank()) {
        return errorJson("prompt is required and cannot be blank.")
    }

    val requestedModel = params.string("model")?.trim()?.takeIf { it.isNotEmpty() }
    val candidate = resolveMediaImageCandidate(candidates, requestedModel, defaultCandidate)
        ?: return errorJson(
            message = "Model '$requestedModel' was not found in Media Creation settings.",
            availableModels = candidates.map { "${it.provider.name}/${it.model.modelId}" },
        )

    val caption = params.string("caption")?.trim()?.takeIf { it.isNotEmpty() }
    val requestedCount = params.int("count")
    val requestedResolution = params.string("resolution")?.trim()?.takeIf { it.isNotEmpty() }
    val requestedAspectRatio = params.string("aspect_ratio")?.trim()?.takeIf { it.isNotEmpty() }
    val requestedSeed = params.long("seed")?.takeIf { it >= 0L }
    val requestedWatermark = params.boolean("watermark")
    val requestedPromptEnhancement = params.boolean("prompt_enhancement")
    val inspectResult = params.boolean("inspect_result") == true

    val referenceRefs = (params["reference_images"] as? JsonArray)
        ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull?.trim() }
        ?.filter { it.isNotEmpty() }
        ?.take(MAX_REFERENCE_IMAGES)
        .orEmpty()

    val resolvedInputs = if (referenceRefs.isEmpty()) {
        emptyList()
    } else {
        if (candidate.capabilities.imageRoles.isEmpty()) {
            return errorJson(
                "Model '${candidate.provider.name}/${candidate.model.modelId}' does not support reference images."
            )
        }
        resolveReferenceInputs(
            refs = referenceRefs,
            imageIndex = imageIndex,
            capabilities = candidate.capabilities,
            remoteFileStore = remoteFileStore,
        ).getOrElse { return errorJson(it.message ?: "Failed to resolve reference images.") }
    }

    val adapted = adaptImageRequest(
        candidate = candidate,
        prompt = prompt,
        count = requestedCount,
        resolution = requestedResolution,
        aspectRatio = requestedAspectRatio,
        watermark = requestedWatermark,
        seed = requestedSeed,
        promptEnhancement = requestedPromptEnhancement,
        inputs = resolvedInputs,
    )

    val tasks = try {
        withTimeout(GENERATION_TIMEOUT) {
            if (adapted.batchCalls <= 1) {
                listOf(runSingleGeneration(mediaGenerationManager, candidate, adapted.request))
            } else {
                coroutineScope {
                    (0 until adapted.batchCalls).map { index ->
                        val callRequest = adapted.request.copy(
                            seed = adapted.request.seed?.let { it + index },
                        )
                        async { runSingleGeneration(mediaGenerationManager, candidate, callRequest) }
                    }.awaitAll()
                }
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Log.e(TAG, "Image generation failed", e)
        return errorJson(e.message ?: e.javaClass.simpleName)
    }

    val rawOutputs = tasks.flatMap { task ->
        if (task.status == MediaGenerationStatus.SUCCEEDED) task.outputs else emptyList()
    }
    if (rawOutputs.isEmpty()) {
        val failure = tasks.firstNotNullOfOrNull { task ->
            task.error?.let { listOfNotNull(it.code, it.message).joinToString(": ") }
                ?: task.status.takeIf { it != MediaGenerationStatus.SUCCEEDED }?.name
        } ?: "Image generation returned no images."
        return errorJson(failure)
    }

    val omitFromModel = !(inspectResult && chatModelSupportsVision)
    val savedImages = mutableListOf<SavedGeneratedImage>()
    val downloadErrors = mutableListOf<String>()

    for ((index, output) in rawOutputs.withIndex()) {
        currentCoroutineContext().ensureActive()
        try {
            val saved = persistGeneratedOutput(
                output = output,
                index = index,
                candidate = candidate,
                prompt = prompt,
                caption = caption,
                aspectRatio = requestedAspectRatio ?: output.aspectRatio,
                resolution = adapted.request.resolution ?: output.resolution,
                omitFromModel = omitFromModel,
                filesManager = filesManager,
                okHttpClient = okHttpClient,
            ) ?: continue
            savedImages.add(saved)
            imageIndex.recordGenerated(saved.imageId, saved.url)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to save generated image #$index", e)
            downloadErrors.add(e.message ?: e.javaClass.simpleName)
        }
    }

    if (savedImages.isEmpty()) {
        return errorJson(
            downloadErrors.firstOrNull() ?: "Failed to download or save generated images."
        )
    }

    val summaryJson = buildJsonObject {
        put("success", true)
        put("provider", candidate.provider.name)
        put("model", candidate.model.modelId)
        put("prompt", prompt)
        caption?.let { put("caption", it) }
        adapted.request.aspectRatio?.let { put("aspect_ratio", it) }
            ?: requestedAspectRatio?.let { put("aspect_ratio", it) }
        adapted.request.resolution?.let { put("resolution", it) }
        put("count", savedImages.size)
        put("images", buildJsonArray {
            savedImages.forEach { image ->
                add(buildJsonObject {
                    put("image_id", image.imageId)
                    image.width?.let { put("width", it) }
                    image.height?.let { put("height", it) }
                    put("mime_type", image.mimeType)
                })
            }
        })
        if (downloadErrors.isNotEmpty()) {
            put("warnings", buildJsonArray { downloadErrors.forEach { add(it) } })
        }
        put(
            "note",
            "Generated ${savedImages.size} image(s) and displayed them directly inline in the chat at this exact position. " +
                "Do NOT write markdown image syntax or file paths; continue with any accompanying text or more image calls as needed."
        )
    }

    return buildList {
        add(UIMessagePart.Text(summaryJson.toString()))
        savedImages.forEach { add(it.part) }
    }
}

private suspend fun runSingleGeneration(
    manager: MediaGenerationManager,
    candidate: MediaImageModelCandidate,
    request: MediaGenerationRequest,
): MediaGenerationTask =
    manager.generate(
        setting = candidate.provider,
        model = candidate.model,
        request = request,
        interval = POLL_INTERVAL,
    ).last()

private suspend fun persistGeneratedOutput(
    output: MediaGenerationOutput,
    index: Int,
    candidate: MediaImageModelCandidate,
    prompt: String,
    caption: String?,
    aspectRatio: String?,
    resolution: String?,
    omitFromModel: Boolean,
    filesManager: FilesManager,
    okHttpClient: OkHttpClient,
): SavedGeneratedImage? = withContext(Dispatchers.IO) {
    val bytes = when {
        output.data != null -> output.data!!
        !output.url.isNullOrBlank() -> downloadBytes(okHttpClient, candidate.provider, output.url!!)
        else -> return@withContext null
    }
    if (bytes.isEmpty()) return@withContext null

    val mimeType = output.mimeType.ifBlank { "image/png" }
    val ext = extensionForMime(mimeType, output.url)
    val uri = filesManager.createChatFilesByByteArrays(
        byteArrays = listOf(bytes),
        displayName = "generated_${index + 1}.$ext",
        mimeType = mimeType,
    ).first()
    val localFile = runCatching { File(uri.path ?: uri.toString().removePrefix("file://")) }.getOrNull()
    val info = localFile?.takeIf { it.isFile }?.let { runCatching { MediaCreationFiles.imageInfo(it) }.getOrNull() }
    val imageId = "img_${Uuid.random().toString().replace("-", "").take(8)}"

    val metadata = GeneratedImageMetadata(
        imageId = imageId,
        width = info?.width,
        height = info?.height,
        mimeType = mimeType,
        prompt = prompt,
        caption = caption,
        model = candidate.model.modelId,
        provider = candidate.provider.name,
        aspectRatio = aspectRatio,
        resolution = resolution,
        omitFromModelInput = omitFromModel,
    )
    val url = uri.toString()
    SavedGeneratedImage(
        imageId = imageId,
        url = url,
        mimeType = mimeType,
        width = info?.width,
        height = info?.height,
        part = UIMessagePart.Image(url = url, metadata = metadata.toMetadata()),
    )
}

private suspend fun downloadBytes(
    okHttpClient: OkHttpClient,
    setting: MediaGenerationProviderSetting,
    url: String,
): ByteArray {
    val request = Request.Builder()
        .url(url)
        .headers(setting.downloadHeaders(url).toHeaders())
        .build()
    var attempt = 0
    while (true) {
        attempt++
        try {
            return downloadOnce(okHttpClient, request)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            if (attempt >= DOWNLOAD_ATTEMPTS) throw e
            Log.w(TAG, "Image download failed ($attempt/$DOWNLOAD_ATTEMPTS): $url", e)
            delay(1.seconds * attempt)
        }
    }
}

private suspend fun downloadOnce(okHttpClient: OkHttpClient, request: Request): ByteArray {
    val call = okHttpClient.newCall(request)
    return coroutineScope {
        val canceller = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        try {
            call.await().use { response ->
                check(response.isSuccessful) { "Image download failed with HTTP ${response.code}" }
                response.body.bytes()
            }
        } finally {
            canceller.cancel()
        }
    }
}

private suspend fun resolveReferenceInputs(
    refs: List<String>,
    imageIndex: ConversationImageIndex,
    capabilities: MediaGenerationCapabilities,
    remoteFileStore: RemoteFileStore,
): Result<List<MediaGenerationInput>> = runCatching {
    val inputs = mutableListOf<MediaGenerationInput>()
    for (ref in refs) {
        val url = imageIndex.resolve(ref)
            ?: error("Reference image '$ref' not found in this conversation.")
        val preparedUrl = prepareInputUrl(url, capabilities, remoteFileStore)
        inputs.add(MediaGenerationInput.Image(url = preparedUrl, role = ImageRole.REFERENCE))
    }
    inputs
}

private suspend fun prepareInputUrl(
    url: String,
    capabilities: MediaGenerationCapabilities,
    remoteFileStore: RemoteFileStore,
): String {
    if (url.startsWith("http://") || url.startsWith("https://") || url.startsWith("data:")) {
        return url
    }
    val localFile = when {
        url.startsWith("file://") -> File(url.toUri().path ?: url.removePrefix("file://"))
        else -> File(url)
    }
    check(localFile.isFile) { "Reference image file does not exist." }
    return if (capabilities.requiresRemoteInputs) {
        check(remoteFileStore.isConfigured) {
            "This media provider requires public URLs for reference images. Configure S3 upload in Settings → Media first."
        }
        remoteFileStore.upload(localFile).getOrThrow().url
    } else {
        localFile.absolutePath
    }
}

internal data class AdaptedImageBatch(
    val request: MediaGenerationRequest,
    val batchCalls: Int,
)

/**
 * 将聊天模型给出的通用生图参数适配到目标媒体创作提供商的能力约束，
 * 既允许模型用统一参数（aspect_ratio / resolution / count）自然控制，
 * 又能兼容各家厂商接口的差异（如 OpenAI/Aliyun 像素尺寸、APIMart 尺寸与比例互斥、Volcengine 单次单图）。
 */
internal fun adaptImageRequest(
    candidate: MediaImageModelCandidate,
    prompt: String,
    count: Int?,
    resolution: String?,
    aspectRatio: String?,
    watermark: Boolean?,
    seed: Long?,
    promptEnhancement: Boolean?,
    inputs: List<MediaGenerationInput>,
): AdaptedImageBatch {
    val caps = candidate.capabilities
    val clampedCount = (count ?: 1).coerceIn(1, MAX_IMAGES_PER_CALL)
    val supportsCount = MediaGenerationParameter.COUNT in caps.parameters
    val supportsResolution = MediaGenerationParameter.RESOLUTION in caps.parameters
    val supportsAspectRatio = MediaGenerationParameter.ASPECT_RATIO in caps.parameters

    var effectiveResolution = resolution?.takeIf { it.isNotBlank() && !it.equals("auto", ignoreCase = true) }
    var effectiveAspectRatio = aspectRatio?.takeIf { it.isNotBlank() && !it.equals("auto", ignoreCase = true) }

    // 对于只支持像素分辨率而不单独暴露 aspectRatio 的接口（OpenAI / 阿里百炼），把常用宽高比映射为推荐像素尺寸
    if (!supportsAspectRatio && supportsResolution && effectiveAspectRatio != null && effectiveResolution == null) {
        when (candidate.provider) {
            is MediaGenerationProviderSetting.OpenAI,
            is MediaGenerationProviderSetting.Aliyun,
            -> {
                effectiveResolution = mapAspectRatioToPixelSize(effectiveAspectRatio)
            }

            else -> Unit
        }
    }

    // APIMart 不允许同时传像素尺寸（如 1536x1024）和 aspect_ratio，像素尺寸优先
    if (candidate.provider is MediaGenerationProviderSetting.ApiMart &&
        effectiveResolution != null && PIXEL_SIZE_REGEX.matches(effectiveResolution)
    ) {
        effectiveAspectRatio = null
    }

    val request = MediaGenerationRequest(
        prompt = prompt,
        inputs = inputs,
        count = if (supportsCount) clampedCount.takeIf { count != null } else null,
        resolution = effectiveResolution.takeIf { supportsResolution },
        aspectRatio = effectiveAspectRatio.takeIf { supportsAspectRatio },
        watermark = watermark.takeIf { MediaGenerationParameter.WATERMARK in caps.parameters },
        seed = seed.takeIf { MediaGenerationParameter.SEED in caps.parameters },
        promptEnhancement = promptEnhancement.takeIf { MediaGenerationParameter.PROMPT_ENHANCEMENT in caps.parameters },
    )

    return AdaptedImageBatch(
        request = request,
        batchCalls = if (supportsCount) 1 else clampedCount,
    )
}

internal fun mapAspectRatioToPixelSize(aspectRatio: String): String? {
    val normalized = aspectRatio.trim().lowercase()
    return when (normalized) {
        "1:1", "square" -> "1024x1024"
        "16:9", "3:2", "4:3", "21:9", "landscape", "wide" -> "1536x1024"
        "9:16", "2:3", "3:4", "portrait", "tall", "vertical" -> "1024x1536"
        else -> {
            val parts = normalized.split(":")
            if (parts.size == 2) {
                val w = parts[0].toDoubleOrNull()
                val h = parts[1].toDoubleOrNull()
                if (w != null && h != null && w > 0 && h > 0) {
                    when {
                        w / h > 1.15 -> "1536x1024"
                        h / w > 1.15 -> "1024x1536"
                        else -> "1024x1024"
                    }
                } else {
                    null
                }
            } else {
                null
            }
        }
    }
}

internal fun resolveMediaImageCandidate(
    candidates: List<MediaImageModelCandidate>,
    requestedModel: String?,
    defaultCandidate: MediaImageModelCandidate,
): MediaImageModelCandidate? {
    if (requestedModel.isNullOrBlank()) return defaultCandidate
    val query = requestedModel.trim()

    // 1. 精确匹配 "provider/modelId" 或 "provider:modelId"
    candidates.firstOrNull {
        "${it.provider.name}/${it.model.modelId}".equals(query, ignoreCase = true) ||
            "${it.provider.name}:${it.model.modelId}".equals(query, ignoreCase = true)
    }?.let { return it }

    // 2. 精确匹配 modelId
    candidates.firstOrNull { it.model.modelId.equals(query, ignoreCase = true) }?.let { return it }

    // 3. 精确匹配 displayName
    candidates.firstOrNull {
        it.model.displayName.isNotBlank() && it.model.displayName.equals(query, ignoreCase = true)
    }?.let { return it }

    // 4. 忽略大小写子串匹配（优先模型名，再匹配提供商名）
    val modelMatches = candidates.filter {
        it.model.modelId.contains(query, ignoreCase = true) ||
            it.model.displayName.contains(query, ignoreCase = true)
    }
    if (modelMatches.size == 1) return modelMatches.single()

    val providerMatches = candidates.filter {
        it.provider.name.contains(query, ignoreCase = true) ||
            "${it.provider.name}/${it.model.modelId}".contains(query, ignoreCase = true)
    }
    if (providerMatches.size == 1) return providerMatches.single()

    return null
}

/**
 * 追踪当前对话中的用户图片与已生成图片，支持聊天模型用稳定 ID 或语义别名引用它们做图生图 / 编辑，
 * 同时限定只能引用当前对话里已有的图片，不能越权读取任意本地路径。
 */
internal class ConversationImageIndex(messages: List<UIMessage>) {
    private val userImages = mutableListOf<String>()
    private val generatedImages = Collections.synchronizedList(mutableListOf<Pair<String?, String>>())
    private val knownUrls = Collections.synchronizedSet(linkedSetOf<String>())

    init {
        messages.forEach { message ->
            when (message.role) {
                MessageRole.USER -> {
                    message.parts.filterIsInstance<UIMessagePart.Image>().forEach { image ->
                        if (image.url.isNotBlank()) {
                            userImages.add(image.url)
                            knownUrls.add(image.url)
                        }
                    }
                }

                MessageRole.ASSISTANT -> {
                    message.parts.forEach { part ->
                        when (part) {
                            is UIMessagePart.Image -> {
                                if (part.url.isNotBlank()) {
                                    val id = part.metadataAs<GeneratedImageMetadata>()?.imageId
                                    generatedImages.add(id to part.url)
                                    knownUrls.add(part.url)
                                }
                            }

                            is UIMessagePart.Tool -> {
                                part.output.filterIsInstance<UIMessagePart.Image>().forEach { image ->
                                    if (image.url.isNotBlank()) {
                                        val id = image.metadataAs<GeneratedImageMetadata>()?.imageId
                                        generatedImages.add(id to image.url)
                                        knownUrls.add(image.url)
                                    }
                                }
                            }

                            else -> Unit
                        }
                    }
                }

                else -> Unit
            }
        }
    }

    fun recordGenerated(imageId: String, url: String) {
        generatedImages.add(imageId to url)
        knownUrls.add(url)
    }

    fun resolve(ref: String): String? {
        val key = ref.trim()
        if (key.isEmpty()) return null
        val lower = key.lowercase()

        when (lower) {
            "latest_user_image", "user_image", "last_user_image" -> return userImages.lastOrNull()
            "latest_generated_image", "generated_image", "last_generated_image" ->
                return synchronized(generatedImages) { generatedImages.lastOrNull()?.second }

            "latest_image", "last_image" ->
                return synchronized(generatedImages) { generatedImages.lastOrNull()?.second }
                    ?: userImages.lastOrNull()
        }

        USER_IMAGE_INDEX_REGEX.matchEntire(lower)?.groupValues?.get(1)?.toIntOrNull()?.let { oneBased ->
            return userImages.getOrNull(oneBased - 1)
        }
        GENERATED_IMAGE_INDEX_REGEX.matchEntire(lower)?.groupValues?.get(1)?.toIntOrNull()?.let { oneBased ->
            return synchronized(generatedImages) { generatedImages.getOrNull(oneBased - 1)?.second }
        }

        // 按生成图片的 image_id 查找
        synchronized(generatedImages) {
            generatedImages.lastOrNull { it.first?.equals(key, ignoreCase = true) == true }?.second
        }?.let { return it }

        // 仅允许当前对话里本来就出现过的 URL
        if (key in knownUrls) return key

        return null
    }

    private companion object {
        val USER_IMAGE_INDEX_REGEX = Regex("""^user_image_(\d+)$""")
        val GENERATED_IMAGE_INDEX_REGEX = Regex("""^(?:generated_image|gen_image)_(\d+)$""")
    }
}

private data class SavedGeneratedImage(
    val imageId: String,
    val url: String,
    val mimeType: String,
    val width: Int?,
    val height: Int?,
    val part: UIMessagePart.Image,
)

private fun errorJson(message: String, availableModels: List<String>? = null): List<UIMessagePart> =
    listOf(
        UIMessagePart.Text(
            buildJsonObject {
                put("error", message)
                if (!availableModels.isNullOrEmpty()) {
                    put("available_models", buildJsonArray { availableModels.forEach { add(it) } })
                }
            }.toString()
        )
    )

private fun extensionForMime(mimeType: String, url: String?): String = when (mimeType.lowercase()) {
    "image/png" -> "png"
    "image/jpeg", "image/jpg" -> "jpg"
    "image/webp" -> "webp"
    "image/gif" -> "gif"
    else -> url?.substringBefore('?')?.substringAfterLast('/')?.substringAfterLast('.', "")
        ?.lowercase()
        ?.takeIf { it in setOf("png", "jpg", "jpeg", "webp", "gif") }
        ?: "png"
}

private fun JsonObject.string(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

private fun JsonObject.int(key: String): Int? =
    (this[key] as? JsonPrimitive)?.intOrNull

private fun JsonObject.long(key: String): Long? =
    (this[key] as? JsonPrimitive)?.longOrNull

private fun JsonObject.boolean(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.booleanOrNull
