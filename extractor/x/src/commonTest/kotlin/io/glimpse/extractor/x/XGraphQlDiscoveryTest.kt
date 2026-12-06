package io.glimpse.extractor.x

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class XGraphQlDiscoveryTest {
    @Test
    fun `extracts script urls from x html and prioritizes main bundle`() {
        val html = """
            <html>
              <script src="https://abs.twimg.com/responsive-web/client-web/vendor.12345a.js"></script>
              <script src="https://abs.twimg.com/responsive-web/client-web/main.abcdef12.js"></script>
              <script src="https://abs.twimg.com/responsive-web/client-web-legacy/api.998877a.js"></script>
            </html>
        """.trimIndent()

        val urls = XGraphQlDiscovery.extractScriptUrlsFromHtml(html)
        assertEquals(3, urls.size)
        assertTrue(urls.first().contains("/main.abcdef12.js"))
    }

    @Test
    fun `extracts queryId from js in both forward and reverse property order`() {
        val js = """
            e.exports={queryId:"NEW_REST_ID_123456",operationName:"TweetResultByRestId",operationType:"query"};
            t.exports={operationName:'TweetDetail',metadata:{featureSwitches:[]},queryId:'NEW_DETAIL_789012'};
        """.trimIndent()

        assertEquals("NEW_REST_ID_123456", XGraphQlDiscovery.extractQueryIdFromJs(js, "TweetResultByRestId"))
        assertEquals("NEW_DETAIL_789012", XGraphQlDiscovery.extractQueryIdFromJs(js, "TweetDetail"))
        assertNull(XGraphQlDiscovery.extractQueryIdFromJs(js, "UnknownOperation"))
    }

    @Test
    fun `extracts api chunk urls and missing features from 400 error body`() {
        val webpackChunkMap = """{"api":"1a2b3c4d","endpoints":"deadbeef","bundle.TweetDetail":"98765432"}"""
        val chunkUrls = XGraphQlDiscovery.extractApiChunkUrls(webpackChunkMap)
        assertTrue(chunkUrls.contains("https://abs.twimg.com/responsive-web/client-web/api.1a2b3c4da.js"))
        assertTrue(chunkUrls.contains("https://abs.twimg.com/responsive-web/client-web/endpoints.deadbeefa.js"))
        assertTrue(chunkUrls.contains("https://abs.twimg.com/responsive-web/client-web/bundle.TweetDetail.98765432a.js"))

        val errBody = """
            {"errors":[{"message":"The following features cannot be null: rweb_new_feature_enabled, grok_something_enabled","code":336}]}
        """.trimIndent()
        val missing = XGraphQlDiscovery.extractMissingFeatures(errBody)
        assertEquals(listOf("rweb_new_feature_enabled", "grok_something_enabled"), missing)
    }
}
