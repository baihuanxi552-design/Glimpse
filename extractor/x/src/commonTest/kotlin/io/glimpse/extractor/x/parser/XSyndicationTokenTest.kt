package io.glimpse.extractor.x.parser

import kotlin.test.Test
import kotlin.test.assertEquals

class XSyndicationTokenTest {
    @Test
    fun `matches NodeJS V8 syndication token golden vectors character-by-character`() {
        val goldenVectors = mapOf(
            "20" to "6dq1a2xwd93",
            "1234567890" to "6iio5bzbwyw",
            "1628832338187636740" to "3y54libozsy",
            "1744026207807234389" to "487pthi4mf",
            "1850000000000000001" to "4hfy2jnxph",
            "1900123456789012345" to "4ltewekwlbs"
        )

        goldenVectors.forEach { (tweetId, expectedToken) ->
            assertEquals(
                expectedToken,
                XSyndicationToken.compute(tweetId),
                "tweetId=$tweetId 生成的 token 与 JS/V8 黄金样本不一致"
            )
        }
    }
}
