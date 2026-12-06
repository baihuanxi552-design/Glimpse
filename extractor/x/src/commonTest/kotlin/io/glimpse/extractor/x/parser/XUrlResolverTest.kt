package io.glimpse.extractor.x.parser

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class XUrlResolverTest {
    @Test
    fun `recognizes all standard mirror and short X urls while rejecting non-X domains`() {
        assertTrue(XUrlResolver.canHandle("https://x.com/elonmusk/status/1744026207807234389"))
        assertTrue(XUrlResolver.canHandle("https://twitter.com/jack/status/20?s=20&t=abc"))
        assertTrue(XUrlResolver.canHandle("https://mobile.twitter.com/user_1/status/1628832338187636740/photo/1"))
        assertTrue(XUrlResolver.canHandle("https://x.com/i/status/1850000000000000001"))
        assertTrue(XUrlResolver.canHandle("https://x.com/i/web/status/1900123456789012345"))
        assertTrue(XUrlResolver.canHandle("https://fxtwitter.com/someuser/status/1628832338187636740"))
        assertTrue(XUrlResolver.canHandle("https://vxtwitter.com/someuser/status/1628832338187636740"))
        assertTrue(XUrlResolver.canHandle("https://fixupx.com/someuser/status/1628832338187636740"))
        assertTrue(XUrlResolver.canHandle("看这条推文 https://t.co/AbCdEf1234"))

        assertFalse(XUrlResolver.canHandle("https://www.vxreddit.com/r/kotlin/comments/123"))
        assertFalse(XUrlResolver.canHandle("https://v.douyin.com/abcdefg/"))
    }

    @Test
    fun `extracts tweetId accurately from share texts suffixes and query params`() {
        val cases = mapOf(
            "https://x.com/SpaceX/status/1628832338187636740?s=20&t=xyz999" to "1628832338187636740",
            "https://twitter.com/nasa/status/1744026207807234389/photo/2?s=46" to "1744026207807234389",
            "https://mobile.twitter.com/dev/status/1850000000000000001/video/1" to "1850000000000000001",
            "https://x.com/i/status/1900123456789012345" to "1900123456789012345",
            "https://x.com/i/web/status/1234567890?ref_src=twsrc" to "1234567890",
            "分享给你看看 https://fxtwitter.com/artist/status/1628832338187636740?s=19 超清原图" to "1628832338187636740",
            "https://fixupx.com/artist/status/1744026207807234389" to "1744026207807234389"
        )

        cases.forEach { (input, expectedId) ->
            assertEquals(expectedId, XUrlResolver.extractTweetId(input), "解析失败：$input")
        }

        assertEquals("https://t.co/xYz987Ab", XUrlResolver.extractShortUrl("附带短链 https://t.co/xYz987Ab 点击查看"))
        assertNull(XUrlResolver.extractTweetId("https://t.co/xYz987Ab"))
    }
}
