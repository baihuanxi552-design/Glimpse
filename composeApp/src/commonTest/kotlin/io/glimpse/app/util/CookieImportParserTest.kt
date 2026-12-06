package io.glimpse.app.util

import io.glimpse.core.model.Platform
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CookieImportParserTest {
    @Test
    fun `parses plain cookie curl command and netscape cookies txt`() {
        val plain = CookieImportParser.parse("Cookie: ttwid=abc; sessionid=xyz; ").getOrThrow()
        assertEquals("ttwid=abc; sessionid=xyz", plain)

        val curl = """
            curl 'https://www.douyin.com/aweme/v1/web/aweme/detail/' \
              -H 'User-Agent: Mozilla/5.0' \
              -H 'Cookie: ttwid=111; sessionid=222; msToken=333'
        """.trimIndent()
        assertEquals("ttwid=111; sessionid=222; msToken=333", CookieImportParser.parse(curl).getOrThrow())

        val netscape = """
            # Netscape HTTP Cookie File
            .douyin.com	TRUE	/	TRUE	1893456000	ttwid	t_val
            .douyin.com	TRUE	/	TRUE	1893456000	sessionid	s_val
            .google.com	TRUE	/	TRUE	1893456000	NID	ignore_me
        """.trimIndent()
        val parsedTxt = CookieImportParser.parse(netscape).getOrThrow()
        assertTrue(parsedTxt.contains("ttwid=t_val"))
        assertTrue(parsedTxt.contains("sessionid=s_val"))
        assertTrue(!parsedTxt.contains("ignore_me"))
    }

    @Test
    fun `netscape cookies txt prefers primary douyin domains and deduplicates by key`() {
        val multiDomainNetscape = """
            # Netscape HTTP Cookie File
            .bytedance.com	TRUE	/	TRUE	1893456000	ttwid	byte_ttwid
            creator.douyin.com	FALSE	/	TRUE	1893456000	s_v_web_id	creator_fp
            .douyin.com	TRUE	/	TRUE	1893456000	ttwid	old_ttwid
            www.douyin.com	FALSE	/	TRUE	1893456000	ttwid	main_ttwid
            .douyin.com	TRUE	/	TRUE	1893456000	UIFID	main_uifid
            www.douyin.com	FALSE	/	TRUE	1893456000	s_v_web_id	main_fp
        """.trimIndent()

        val parsed = CookieImportParser.parse(multiDomainNetscape).getOrThrow()
        assertEquals("ttwid=main_ttwid; UIFID=main_uifid; s_v_web_id=main_fp", parsed)
    }

    @Test
    fun `parses X cookies txt and curl and enforces auth_token plus ct0`() {
        val xNetscape = """
            # Netscape HTTP Cookie File
            .twitter.com	TRUE	/	TRUE	1893456000	ct0	old_ct0
            .x.com	TRUE	/	TRUE	1893456000	auth_token	x_auth_999
            .x.com	TRUE	/	TRUE	1893456000	ct0	x_ct0_888
            .douyin.com	TRUE	/	TRUE	1893456000	ttwid	ignore_dy
        """.trimIndent()

        val parsed = CookieImportParser.parse(xNetscape, Platform.X).getOrThrow()
        assertTrue(parsed.contains("auth_token=x_auth_999"))
        assertTrue(parsed.contains("ct0=x_ct0_888"))
        assertTrue(!parsed.contains("ignore_dy"))

        val err = assertFailsWith<IllegalArgumentException> {
            CookieImportParser.parse("guest_id=v1; ct0=only_ct0", Platform.X).getOrThrow()
        }
        assertTrue(err.message!!.contains("auth_token"))
    }

    @Test
    fun `sanitizes giant multi-site browser cookie dump with non-ascii chars for X`() {
        val messyDump = listOf(
            "unrelated_site_tz=GMT+0800 (中国标准时间)",
            "ga_tracking=GA1.2.123456.789",
            "auth_token=synthetic_valid_auth_token_abc123",
            "ct0=synthetic_valid_ct0_xyz789",
            "twid=u%3D1234567890",
            "cf_clearance=synthetic_cf_clearance_token",
            "__cf_bm=synthetic_cf_bm_token",
            "lang=zh-cn",
            "__cuid=synthetic-cuid-1234",
            "auth_token=",
            "other_chinese=测试非ASCII字符",
            "guest_id=v1%3A987654321",
            "another_domain_key=foo_bar"
        ).joinToString("; ")

        val parsed = CookieImportParser.parse(messyDump, Platform.X).getOrThrow()
        assertTrue(parsed.contains("auth_token=synthetic_valid_auth_token_abc123"))
        assertTrue(parsed.contains("ct0=synthetic_valid_ct0_xyz789"))
        assertTrue(parsed.contains("twid=u%3D1234567890"))
        assertTrue(parsed.contains("guest_id=v1%3A987654321"))
        assertTrue(parsed.contains("cf_clearance=synthetic_cf_clearance_token"))
        assertTrue(parsed.contains("__cf_bm=synthetic_cf_bm_token"))
        assertTrue(parsed.contains("lang=zh-cn"))
        assertTrue(parsed.contains("__cuid=synthetic-cuid-1234"))
        assertTrue(!parsed.contains("unrelated_site_tz"))
        assertTrue(!parsed.contains("中国标准时间"))
        assertTrue(!parsed.contains("ga_tracking"))
        assertTrue(!parsed.contains("other_chinese"))
        assertTrue(!parsed.contains("another_domain_key"))
        assertTrue(parsed.all { it in '\u0020'..'\u007E' })
    }
}
