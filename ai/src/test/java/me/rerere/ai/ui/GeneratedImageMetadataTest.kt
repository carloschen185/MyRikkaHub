package me.rerere.ai.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeneratedImageMetadataTest {
    @Test
    fun `GeneratedImageMetadata serializes cleanly and controls omitFromModelInput`() {
        val meta = GeneratedImageMetadata(
            imageId = "img_1234abcd",
            width = 1536,
            height = 1024,
            mimeType = "image/png",
            prompt = "A warm sunlit studio",
            caption = "Sunlit Studio",
            model = "gpt-image-2.5-sunburst",
            provider = "OpenAI",
            aspectRatio = "3:2",
            resolution = "1536x1024",
            omitFromModelInput = true,
        )

        val part = UIMessagePart.Image(url = "file:///tmp/out.png", metadata = meta.toMetadata())
        assertTrue(part.isOmittedFromModelInput())

        val decoded = part.metadataAs<GeneratedImageMetadata>()
        assertEquals(meta, decoded)

        val normalImage = UIMessagePart.Image(url = "file:///tmp/normal.png")
        assertFalse(normalImage.isOmittedFromModelInput())
    }
}
