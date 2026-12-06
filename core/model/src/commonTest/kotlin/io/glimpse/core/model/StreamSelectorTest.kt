package io.glimpse.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StreamSelectorTest {
    @Test
    fun `absolute best prefers 4K HEVC over 1080p H264`() {
        val fhd = VideoStream(
            streamId = "normal_1080_0",
            label = "1080P",
            width = 1080,
            height = 1920,
            fps = 60,
            bitrateBps = 4_000_000,
            codec = VideoCodec.H264,
            videoUrls = listOf("https://example.com/1080.mp4")
        )
        val uhd = VideoStream(
            streamId = "adapt_lowest_4_1",
            label = "4K",
            width = 2160,
            height = 3840,
            fps = 60,
            bitrateBps = 12_000_000,
            codec = VideoCodec.HEVC,
            videoUrls = listOf("https://example.com/4k.mp4")
        )

        val best = StreamSelector.selectCandidates(listOf(fhd, uhd), QualityMode.ABSOLUTE_BEST)
        assertEquals("adapt_lowest_4_1", best.first().streamId)
        assertTrue(best.first().is4K)

        val compat = StreamSelector.selectCandidates(listOf(fhd, uhd), QualityMode.HIGH_COMPAT)
        assertEquals("normal_1080_0", compat.first().streamId)
    }
}
