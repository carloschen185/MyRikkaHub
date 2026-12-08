package me.rerere.rikkahub.ui.components.message

import me.rerere.ai.ui.GeneratedImageMetadata
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.toMetadata
import me.rerere.rikkahub.data.ai.tools.MEDIA_IMAGE_GENERATION_TOOL_NAME
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatMessageCotMediaGenTest {
    private fun generatedImageTool(
        id: String,
        imageUrls: List<String>,
        executed: Boolean = true,
    ): UIMessagePart.Tool = UIMessagePart.Tool(
        toolCallId = id,
        toolName = MEDIA_IMAGE_GENERATION_TOOL_NAME,
        input = """{"prompt":"scene $id"}""",
        output = if (!executed) {
            emptyList()
        } else if (imageUrls.isEmpty()) {
            listOf(UIMessagePart.Text("""{"error":"failed"}"""))
        } else {
            listOf(UIMessagePart.Text("""{"success":true}""")) + imageUrls.mapIndexed { i, url ->
                UIMessagePart.Image(
                    url = url,
                    metadata = GeneratedImageMetadata(imageId = "img_${id}_$i").toMetadata(),
                )
            }
        },
    )

    @Test
    fun `interleaved text and generated images preserve exact chronological order`() {
        val parts = listOf(
            UIMessagePart.Text("第一幕：星际列车"),
            generatedImageTool("c1", listOf("file:///img1.png")),
            UIMessagePart.Text("第二幕：霓虹雨夜"),
            generatedImageTool("c2", listOf("file:///img2.png")),
            UIMessagePart.Text("尾声：黎明破晓"),
        )

        val blocks = parts.groupMessageParts()
        assertEquals(5, blocks.size)
        assertTrue(blocks[0] is MessagePartBlock.ContentBlock)
        assertEquals("第一幕：星际列车", ((blocks[0] as MessagePartBlock.ContentBlock).part as UIMessagePart.Text).text)
        assertTrue(blocks[1] is MessagePartBlock.MediaGenBlock)
        assertEquals(listOf("c1"), (blocks[1] as MessagePartBlock.MediaGenBlock).tools.map { it.toolCallId })
        assertTrue(blocks[2] is MessagePartBlock.ContentBlock)
        assertEquals("第二幕：霓虹雨夜", ((blocks[2] as MessagePartBlock.ContentBlock).part as UIMessagePart.Text).text)
        assertTrue(blocks[3] is MessagePartBlock.MediaGenBlock)
        assertEquals(listOf("c2"), (blocks[3] as MessagePartBlock.MediaGenBlock).tools.map { it.toolCallId })
        assertTrue(blocks[4] is MessagePartBlock.ContentBlock)
        assertEquals("尾声：黎明破晓", ((blocks[4] as MessagePartBlock.ContentBlock).part as UIMessagePart.Text).text)
    }

    @Test
    fun `consecutive generate_image tool calls merge into one gallery block even with whitespace text`() {
        val parts = listOf(
            generatedImageTool("c1", listOf("file:///spring.png")),
            UIMessagePart.Text("   \n  "),
            generatedImageTool("c2", listOf("file:///summer.png")),
            UIMessagePart.Text("两张图的风格对比如下。"),
        )

        val blocks = parts.groupMessageParts()
        assertEquals(2, blocks.size)
        val gallery = blocks[0] as MessagePartBlock.MediaGenBlock
        assertEquals(listOf("c1", "c2"), gallery.tools.map { it.toolCallId })
        assertTrue(blocks[1] is MessagePartBlock.ContentBlock)
    }

    @Test
    fun `in-progress generate_image stays inline while failed or denied calls stay in ThinkingBlock`() {
        val parts = listOf(
            UIMessagePart.Reasoning("思考构图"),
            generatedImageTool("running", emptyList(), executed = false),
            UIMessagePart.Text("补充说明"),
            generatedImageTool("failed", emptyList(), executed = true),
            generatedImageTool("denied", emptyList(), executed = false).copy(
                approvalState = ToolApprovalState.Denied("cancelled")
            ),
        )

        val blocks = parts.groupMessageParts()
        assertEquals(4, blocks.size)
        assertTrue(blocks[0] is MessagePartBlock.ThinkingBlock)
        assertTrue(blocks[1] is MessagePartBlock.MediaGenBlock)
        assertTrue(blocks[2] is MessagePartBlock.ContentBlock)
        val tailThinking = blocks[3] as MessagePartBlock.ThinkingBlock
        assertEquals(2, tailThinking.steps.size)
    }

    @Test
    fun `top-level images group consecutively and interleave cleanly with text`() {
        val parts = listOf(
            UIMessagePart.Image("file:///a.png"),
            UIMessagePart.Image("file:///b.png"),
            UIMessagePart.Text("中间说明文字"),
            UIMessagePart.Image("file:///c.png"),
        )

        val blocks = parts.groupMessageParts()
        assertEquals(3, blocks.size)
        assertEquals(2, (blocks[0] as MessagePartBlock.ImageGroupBlock).images.size)
        assertTrue(blocks[1] is MessagePartBlock.ContentBlock)
        assertEquals(1, (blocks[2] as MessagePartBlock.ImageGroupBlock).images.size)
    }
}
