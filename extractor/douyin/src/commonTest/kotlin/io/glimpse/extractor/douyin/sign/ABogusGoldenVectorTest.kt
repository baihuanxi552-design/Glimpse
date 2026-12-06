package io.glimpse.extractor.douyin.sign

import io.glimpse.core.network.GlimpseHttpClient
import io.glimpse.extractor.api.SignInput
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class ABogusGoldenVectorTest {
    private val signer = ABogusSigner()
    private val fixedTimestampMs = 1733200000000L

    // 对应 Python 参考脚本中 fixed_rds = [1234, 5678, 9012] 的大端 16 位编码
    private val fixedSeed = byteArrayOf(
        0x04, 0xD2.toByte(),
        0x16, 0x2E,
        0x23, 0x34
    )

    @Test
    fun `pure kotlin ABogusSigner matches Python Apache-2_0 reference golden vector 0`() {
        val query = "device_platform=webapp&aid=6383&channel=channel_pc_web&aweme_id=7380308675841297704" +
            "&pc_client_type=1&version_code=290100&version_name=29.1.0&cookie_enabled=true" +
            "&screen_width=1920&screen_height=1080&browser_language=zh-CN&browser_platform=Win32" +
            "&browser_name=Chrome&browser_version=131.0.0.0&browser_online=true&engine_name=Blink" +
            "&engine_version=131.0.0.0&os_name=Windows&os_version=10&cpu_core_num=16&device_memory=8" +
            "&platform=PC&downlink=10&effective_type=4g&round_trip_time=50"

        val actual = signer.sign(
            SignInput(
                queryString = query,
                userAgent = GlimpseHttpClient.DEFAULT_WEB_USER_AGENT,
                body = "",
                timestampMs = fixedTimestampMs,
                randomSeed = fixedSeed
            )
        )

        assertEquals(
            "E7mhBdu2krjihxWT5fcLfY3q61B3Yh990SVkMD2fBdftjL39HMYD9exoZ4GvdY8jNG/pIebjy4hbO3xprQAjM36UHWwoldQ2m66kKl5Q5xSSs1feeLbQrsJx-k4lFeep5JV3EcvsqJKczbEk09Or4hqvPjoja3LkFk6FOoBA",
            actual
        )
    }

    @Test
    fun `pure kotlin ABogusSigner matches Python Apache-2_0 reference golden vector 1`() {
        val query = "device_platform=webapp&aid=6383&channel=channel_pc_web&aweme_id=7412345678901234567&msToken=test_token_1234567890"

        val actual = signer.sign(
            SignInput(
                queryString = query,
                userAgent = GlimpseHttpClient.DEFAULT_WEB_USER_AGENT,
                body = "",
                timestampMs = fixedTimestampMs,
                randomSeed = fixedSeed
            )
        )

        assertEquals(
            "E7mhBdu2krjihxWT5fcLfY3q6XM3Yh990SVkMD2fHnftjL39HMYD9exoZ4GvdY8jNG/pIebjy4hbO3xprQAjM36UHWwoldQ2m66kKl5Q5xSSs1feeLbQrsJx-k4lFeep5JV3EcvsqJKczbEk09Or4hqvPjoja3LkFk6FOom8",
            actual
        )
    }

    @Test
    fun `production random seed produces non-empty distinct signatures`() {
        val query = "device_platform=webapp&aid=6383&aweme_id=7380308675841297704"
        val s1 = signer.sign(
            SignInput(
                queryString = query,
                userAgent = GlimpseHttpClient.DEFAULT_WEB_USER_AGENT,
                timestampMs = fixedTimestampMs,
                randomSeed = null
            )
        )
        val s2 = signer.sign(
            SignInput(
                queryString = query,
                userAgent = GlimpseHttpClient.DEFAULT_WEB_USER_AGENT,
                timestampMs = fixedTimestampMs + 1000L,
                randomSeed = null
            )
        )
        assertEquals(168, s1.length)
        assertEquals(168, s2.length)
        assertNotEquals(s1, s2)
    }
}
