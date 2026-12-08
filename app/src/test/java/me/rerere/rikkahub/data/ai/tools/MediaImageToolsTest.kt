package me.rerere.rikkahub.data.ai.tools

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.GeneratedImageMetadata
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.toMetadata
import me.rerere.mediagen.model.MediaGenerationModel
import me.rerere.mediagen.model.MediaKind
import me.rerere.mediagen.provider.MediaGenerationProviderSetting
import me.rerere.mediagen.provider.capabilities
import me.rerere.rikkahub.data.datastore.MediaImageModelCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaImageToolsTest {
    private val openaiModel = MediaGenerationModel(
        modelId = "gpt-image-2.5-sunburst",
        kind = MediaKind.IMAGE,
        displayName = "GPT Image Sunburst",
    )
    private val openaiProvider = MediaGenerationProviderSetting.OpenAI(
        name = "OpenAI",
        apiKey = "sk-test",
        models = listOf(openaiModel),
    )

    private val volcengineModel = MediaGenerationModel(
        modelId = "doubao-seedream-5-0-pro-260628",
        kind = MediaKind.IMAGE,
        displayName = "Seedream Pro",
    )
    private val volcengineProvider = MediaGenerationProviderSetting.Volcengine(
        name = "Volcengine",
        apiKey = "vk-test",
        models = listOf(volcengineModel),
    )

    private val apiMartModel = MediaGenerationModel(
        modelId = "gpt-image-2.6-flare",
        kind = MediaKind.IMAGE,
    )
    private val apiMartProvider = MediaGenerationProviderSetting.ApiMart(
        name = "APIMart",
        apiKey = "am-test",
        models = listOf(apiMartModel),
    )

    private val openRouterModel = MediaGenerationModel(
        modelId = "openai/gpt-image-2.5-flare",
        kind = MediaKind.IMAGE,
    )
    private val openRouterProvider = MediaGenerationProviderSetting.OpenRouter(
        name = "OpenRouter",
        apiKey = "or-test",
        models = listOf(openRouterModel),
    )

    private fun candidateOf(
        provider: MediaGenerationProviderSetting,
        model: MediaGenerationModel,
    ) = MediaImageModelCandidate(
        provider = provider,
        model = model,
        capabilities = provider.capabilities(MediaKind.IMAGE)!!,
    )

    @Test
    fun `resolveMediaImageCandidate matches default, exact, displayName, and unique substring`() {
        val openai = candidateOf(openaiProvider, openaiModel)
        val volc = candidateOf(volcengineProvider, volcengineModel)
        val all = listOf(openai, volc)

        assertEquals(openai, resolveMediaImageCandidate(all, null, openai))
        assertEquals(volc, resolveMediaImageCandidate(all, "Volcengine/doubao-seedream-5-0-pro-260628", openai))
        assertEquals(volc, resolveMediaImageCandidate(all, "doubao-seedream-5-0-pro-260628", openai))
        assertEquals(volc, resolveMediaImageCandidate(all, "Seedream Pro", openai))
        assertEquals(volc, resolveMediaImageCandidate(all, "seedream", openai))
        assertNull(resolveMediaImageCandidate(all, "non-existent-model", openai))
    }

    @Test
    fun `adaptImageRequest maps aspect ratio to pixel size for OpenAI`() {
        val openai = candidateOf(openaiProvider, openaiModel)

        val landscape = adaptImageRequest(
            candidate = openai,
            prompt = "A cyberpunk skyline at dusk",
            count = 2,
            resolution = null,
            aspectRatio = "16:9",
            watermark = false,
            seed = 42L,
            promptEnhancement = true,
            inputs = emptyList(),
        )

        assertEquals(1, landscape.batchCalls)
        assertEquals(2, landscape.request.count)
        assertEquals("1536x1024", landscape.request.resolution)
        assertNull(landscape.request.aspectRatio)
        assertNull(landscape.request.watermark)
        assertNull(landscape.request.seed)
        assertNull(landscape.request.promptEnhancement)

        val portrait = adaptImageRequest(
            candidate = openai,
            prompt = "A vertical poster",
            count = 1,
            resolution = null,
            aspectRatio = "9:16",
            watermark = null,
            seed = null,
            promptEnhancement = null,
            inputs = emptyList(),
        )
        assertEquals("1024x1536", portrait.request.resolution)
    }

    @Test
    fun `adaptImageRequest splits multi-image requests for providers without native count`() {
        val volc = candidateOf(volcengineProvider, volcengineModel)

        val adapted = adaptImageRequest(
            candidate = volc,
            prompt = "Four seasons illustration",
            count = 3,
            resolution = "2K",
            aspectRatio = "16:9",
            watermark = false,
            seed = 99L,
            promptEnhancement = null,
            inputs = emptyList(),
        )

        assertEquals(3, adapted.batchCalls)
        assertNull(adapted.request.count)
        assertEquals("2K", adapted.request.resolution)
        assertNull(adapted.request.aspectRatio)
        assertEquals(false, adapted.request.watermark)
    }

    @Test
    fun `adaptImageRequest drops aspectRatio when pixel size is supplied to APIMart`() {
        val apiMart = candidateOf(apiMartProvider, apiMartModel)

        val withPixel = adaptImageRequest(
            candidate = apiMart,
            prompt = "Minimalist coffee cup",
            count = 1,
            resolution = "1536x1024",
            aspectRatio = "16:9",
            watermark = null,
            seed = null,
            promptEnhancement = null,
            inputs = emptyList(),
        )
        assertEquals("1536x1024", withPixel.request.resolution)
        assertNull(withPixel.request.aspectRatio)

        val withTier = adaptImageRequest(
            candidate = apiMart,
            prompt = "Minimalist coffee cup",
            count = 2,
            resolution = "2K",
            aspectRatio = "16:9",
            watermark = null,
            seed = null,
            promptEnhancement = null,
            inputs = emptyList(),
        )
        assertEquals("2K", withTier.request.resolution)
        assertEquals("16:9", withTier.request.aspectRatio)
        assertEquals(2, withTier.request.count)
    }

    @Test
    fun `ConversationImageIndex resolves user, generated, and mid-turn references safely`() {
        val messages = listOf(
            UIMessage(
                role = MessageRole.USER,
                parts = listOf(
                    UIMessagePart.Image("file:///chat/user_1.jpg"),
                    UIMessagePart.Image("file:///chat/user_2.png"),
                ),
            ),
            UIMessage(
                role = MessageRole.ASSISTANT,
                parts = listOf(
                    UIMessagePart.Tool(
                        toolCallId = "call_1",
                        toolName = MEDIA_IMAGE_GENERATION_TOOL_NAME,
                        input = """{"prompt":"sunset"}""",
                        output = listOf(
                            UIMessagePart.Text("""{"success":true}"""),
                            UIMessagePart.Image(
                                url = "file:///chat/gen_1.png",
                                metadata = GeneratedImageMetadata(imageId = "img_aaaa1111").toMetadata(),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val index = ConversationImageIndex(messages)
        assertEquals("file:///chat/user_2.png", index.resolve("latest_user_image"))
        assertEquals("file:///chat/user_1.jpg", index.resolve("user_image_1"))
        assertEquals("file:///chat/user_2.png", index.resolve("user_image_2"))
        assertEquals("file:///chat/gen_1.png", index.resolve("latest_generated_image"))
        assertEquals("file:///chat/gen_1.png", index.resolve("img_aaaa1111"))

        index.recordGenerated("img_bbbb2222", "file:///chat/gen_2.png")
        assertEquals("file:///chat/gen_2.png", index.resolve("latest_generated_image"))
        assertEquals("file:///chat/gen_2.png", index.resolve("generated_image_2"))
        assertEquals("file:///chat/gen_2.png", index.resolve("img_bbbb2222"))

        // 不允许越权引用会话之外的本地路径
        assertNull(index.resolve("/etc/passwd"))
        assertNull(index.resolve("file:///data/other/secret.png"))
    }

    @Test
    fun `buildMediaImageSystemPrompt lists available models and marks default`() {
        val openai = candidateOf(openaiProvider, openaiModel)
        val openRouter = candidateOf(openRouterProvider, openRouterModel)

        val prompt = buildMediaImageSystemPrompt(listOf(openai, openRouter), openRouter)
        assertTrue(prompt.contains("OpenAI/gpt-image-2.5-sunburst"))
        assertTrue(prompt.contains("OpenRouter/openai/gpt-image-2.5-flare` [default]"))
        assertTrue(prompt.contains(MEDIA_IMAGE_GENERATION_TOOL_NAME))
    }
}
