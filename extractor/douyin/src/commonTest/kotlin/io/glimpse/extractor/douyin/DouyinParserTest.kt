package io.glimpse.extractor.douyin

import io.glimpse.core.model.CredentialLevel
import io.glimpse.core.model.ImageFormat
import io.glimpse.core.model.MediaItem
import io.glimpse.core.model.QualityMode
import io.glimpse.core.model.VideoCodec
import io.glimpse.extractor.douyin.parser.DouyinMobileFallbackParser
import io.glimpse.extractor.douyin.parser.DouyinUrlResolver
import io.glimpse.extractor.douyin.parser.DouyinWebParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DouyinParserTest {
    @Test
    fun `url resolver covers share text short url video note slides and modal_id`() {
        val shareText = "7.82 复制打开抖音，看看【微澜】的作品 https://v.douyin.com/iY8K9xP2/ 记得点赞！"
        assertEquals("https://v.douyin.com/iY8K9xP2/", DouyinUrlResolver.extractDouyinUrl(shareText))

        val videoTarget = DouyinUrlResolver.extractIdFromUrl("https://www.douyin.com/video/7380308675841297704")
        assertNotNull(videoTarget)
        assertEquals("7380308675841297704", videoTarget.awemeId)
        assertEquals("video", videoTarget.kindHint)

        val noteTarget = DouyinUrlResolver.extractIdFromUrl("https://www.douyin.com/note/7411111111111111111?from=web")
        assertNotNull(noteTarget)
        assertEquals("7411111111111111111", noteTarget.awemeId)
        assertEquals("note", noteTarget.kindHint)

        val slidesTarget = DouyinUrlResolver.extractIdFromUrl("https://www.iesdouyin.com/share/slides/7422222222222222222/")
        assertNotNull(slidesTarget)
        assertEquals("7422222222222222222", slidesTarget.awemeId)
        assertEquals("slides", slidesTarget.kindHint)

        val modalTarget = DouyinUrlResolver.extractIdFromUrl("https://www.douyin.com/discover?enter_from=home&modal_id=7433333333333333333")
        assertNotNull(modalTarget)
        assertEquals("7433333333333333333", modalTarget.awemeId)
        assertEquals("modal", modalTarget.kindHint)
    }

    @Test
    fun `web parser selects 4K 60fps HEVC for absolute best and 1080p H264 for high compat`() {
        val json = """
        {
          "status_code": 0,
          "aweme_detail": {
            "aweme_id": "7380308675841297704",
            "aweme_type": 4,
            "desc": "4K 实拍风景测试",
            "create_time": 1733000000,
            "author": { "uid": "u1", "nickname": "摄影师A" },
            "video": {
              "duration": 15200,
              "origin_cover": { "url_list": ["https://p3.douyinpic.com/cover.jpeg"] },
              "bit_rate": [
                {
                  "gear_name": "normal_1080_0",
                  "FPS": 60,
                  "bit_rate": 4500000,
                  "is_h265": 0,
                  "is_bytevc1": 0,
                  "play_addr": {
                    "width": 1080,
                    "height": 1920,
                    "data_size": 8500000,
                    "url_list": ["https://v3.douyinvod.com/1080_h264.mp4"]
                  }
                },
                {
                  "gear_name": "adapt_lowest_4_1",
                  "FPS": 60,
                  "bit_rate": 16800000,
                  "is_h265": 1,
                  "is_bytevc1": 0,
                  "play_addr": {
                    "width": 2160,
                    "height": 3840,
                    "data_size": 31000000,
                    "url_list": ["https://v3.douyinvod.com/4k_hevc.mp4"]
                  }
                }
              ]
            }
          }
        }
        """.trimIndent()

        val bestPost = DouyinWebParser.parseWebDetailResponse(
            rawJson = json,
            sourceUrl = "https://www.douyin.com/video/7380308675841297704",
            qualityMode = QualityMode.ABSOLUTE_BEST,
            credentialLevel = CredentialLevel.LOGGED_IN,
            extractedAtEpochMs = 1000L
        ).getOrThrow()

        assertFalse(bestPost.metadata.isDegraded)
        val bestVideo = bestPost.items.single() as MediaItem.VideoItem
        assertEquals("adapt_lowest_4_1", bestVideo.streams.first().streamId)
        assertTrue(bestVideo.streams.first().is4K)
        assertEquals(VideoCodec.HEVC, bestVideo.streams.first().codec)

        val compatPost = DouyinWebParser.parseWebDetailResponse(
            rawJson = json,
            sourceUrl = "https://www.douyin.com/video/7380308675841297704",
            qualityMode = QualityMode.HIGH_COMPAT,
            credentialLevel = CredentialLevel.LOGGED_IN,
            extractedAtEpochMs = 1000L
        ).getOrThrow()
        val compatVideo = compatPost.items.single() as MediaItem.VideoItem
        assertEquals("normal_1080_0", compatVideo.streams.first().streamId)
        assertEquals(VideoCodec.H264, compatVideo.streams.first().codec)
    }

    @Test
    fun `web parser falls back to play_addr when bit_rate is absent`() {
        val json = """
        {
          "status_code": 0,
          "aweme_detail": {
            "aweme_id": "7399999999999999999",
            "aweme_type": 4,
            "desc": "无 bit_rate 兜底测试",
            "author": { "uid": "u2", "nickname": "作者B" },
            "video": {
              "duration": 8000,
              "width": 1080,
              "height": 1920,
              "play_addr": {
                "width": 1080,
                "height": 1920,
                "data_size": 3200000,
                "url_list": ["https://aweme.snssdk.com/aweme/v1/playwm/?video_id=abc"]
              }
            }
          }
        }
        """.trimIndent()

        val post = DouyinWebParser.parseWebDetailResponse(
            rawJson = json,
            sourceUrl = "https://www.douyin.com/video/7399999999999999999",
            qualityMode = QualityMode.ABSOLUTE_BEST,
            credentialLevel = CredentialLevel.ANONYMOUS,
            extractedAtEpochMs = 1000L
        ).getOrThrow()

        val videoItem = post.items.single() as MediaItem.VideoItem
        assertEquals("play_addr", videoItem.streams.first().streamId)
        assertEquals(
            "https://aweme.snssdk.com/aweme/v1/play/?video_id=abc",
            videoItem.streams.first().videoUrls.first()
        )
    }

    @Test
    fun `web parser cleanly separates static images live photos and global bgm`() {
        val json = """
        {
          "status_code": 0,
          "aweme_detail": {
            "aweme_id": "7411111111111111111",
            "aweme_type": 68,
            "desc": "实况与静图混排作品",
            "author": { "uid": "u3", "nickname": "作者C" },
            "music": {
              "id_str": "m100",
              "title": "晴天纯音乐",
              "author": "音乐人",
              "play_url": {
                "url_list": ["https://sf3-cdn-tos.douyinstatic.com/obj/ies-music/bgm.mp3"]
              }
            },
            "images": [
              {
                "uri": "tos-cn-i-dy/live_cover_0",
                "width": 1440,
                "height": 1920,
                "url_list": [
                  "https://p3-sign.douyinpic.com/tos-cn-i-dy/live_cover_0~tplv-dy-vqe2:1440:1920:q80.heic?x=1",
                  "https://p3.douyinpic.com/tos-cn-i-dy/live_cover_0.jpeg"
                ],
                "video": {
                  "clip_type": 3,
                  "bit_rate": [
                    {
                      "gear_name": "live_high",
                      "FPS": 60,
                      "bit_rate": 6000000,
                      "is_h265": 0,
                      "play_addr": {
                        "width": 1080,
                        "height": 1440,
                        "url_list": ["https://v3.douyinvod.com/live_0_high.mp4"]
                      }
                    }
                  ]
                }
              },
              {
                "uri": "tos-cn-i-dy/static_img_1",
                "width": 2160,
                "height": 2880,
                "url_list": [
                  "https://p3-sign.douyinpic.com/tos-cn-i-dy/static_img_1~tplv-dy-shrink:1080:1440.webp?x=2"
                ]
              }
            ]
          }
        }
        """.trimIndent()

        val post = DouyinWebParser.parseWebDetailResponse(
            rawJson = json,
            sourceUrl = "https://www.douyin.com/note/7411111111111111111",
            qualityMode = QualityMode.ABSOLUTE_BEST,
            credentialLevel = CredentialLevel.LOGGED_IN,
            extractedAtEpochMs = 2000L
        ).getOrThrow()

        assertEquals(2, post.items.size)

        val liveItem = post.items[0] as MediaItem.LivePhotoItem
        assertEquals("https://p3.douyinpic.com/tos-cn-i-dy/live_cover_0.jpeg", liveItem.image.preferredUrl)
        assertEquals(ImageFormat.JPEG, liveItem.image.detectedFormat)
        assertEquals("https://v3.douyinvod.com/live_0_high.mp4", liveItem.motionVideoStreams.first().videoUrls.first())

        val staticItem = post.items[1] as MediaItem.StaticImageItem
        assertEquals("https://p3-sign.douyinpic.com/tos-cn-i-dy/static_img_1.jpeg", staticItem.image.preferredUrl)
        assertTrue(staticItem.image.fallbackUrls.any { it.contains(".webp") })

        assertNotNull(post.backgroundMusic)
        assertEquals("晴天纯音乐", post.backgroundMusic?.title)
        assertEquals("mp3", post.backgroundMusic?.codec)
    }

    @Test
    fun `mobile fallback parser extracts router data and marks isDegraded`() {
        val html = """
        <html><head></head><body>
        <script>window._ROUTER_DATA = {
          "loaderData": {
            "video_(id)/page": {
              "videoInfoRes": {
                "item_list": [
                  {
                    "aweme_id": "7400000000000000001",
                    "aweme_type": 4,
                    "desc": "降级解析视频",
                    "author": { "uid": "u9", "nickname": "降级作者" },
                    "video": {
                      "duration": 5000,
                      "play_addr": {
                        "width": 720,
                        "height": 1280,
                        "url_list": ["https://aweme.snssdk.com/aweme/v1/playwm/?video_id=fallback"]
                      }
                    }
                  }
                ]
              }
            }
          }
        };</script>
        </body></html>
        """.trimIndent()

        val post = DouyinMobileFallbackParser.parseShareHtml(
            html = html,
            sourceUrl = "https://www.iesdouyin.com/share/video/7400000000000000001/",
            qualityMode = QualityMode.ABSOLUTE_BEST,
            credentialLevel = CredentialLevel.ANONYMOUS,
            degradeReason = "Web 接口风控",
            extractedAtEpochMs = 3000L
        ).getOrThrow()

        assertTrue(post.metadata.isDegraded)
        assertEquals("Web 接口风控", post.metadata.degradeReason)
        val item = post.items.single() as MediaItem.VideoItem
        assertEquals("https://aweme.snssdk.com/aweme/v1/play/?video_id=fallback", item.streams.first().videoUrls.first())
    }

    @Test
    fun `web detail query propagates UIFID UIFID_TEMP and s_v_web_id from cookie`() {
        val fullCookie = "ttwid=demo_ttwid; UIFID=uifid_main_val; UIFID_TEMP=uifid_temp_val; s_v_web_id=verify_abc123"
        val queryWithMain = DouyinExtractor.buildWebDetailQuery(
            awemeId = "7714657567863049481",
            msToken = "demo_ms",
            cookieHeader = fullCookie
        )
        assertTrue(queryWithMain.contains("uifid=uifid_main_val"))
        assertTrue(queryWithMain.contains("verifyFp=verify_abc123"))
        assertTrue(queryWithMain.contains("fp=verify_abc123"))

        val tempOnlyCookie = "ttwid=demo_ttwid; uifid_temp=uifid_temp_only"
        val queryWithTemp = DouyinExtractor.buildWebDetailQuery(
            awemeId = "7714657567863049481",
            msToken = "demo_ms",
            cookieHeader = tempOnlyCookie
        )
        assertTrue(queryWithTemp.contains("uifid=uifid_temp_only"))
        assertFalse(queryWithTemp.contains("verifyFp="))
    }

    @Test
    fun `signed image urls preserve signature query instead of synthesizing unsigned jpeg`() {
        val signedWebp = "https://p3-sign.douyinpic.com/tos-cn-i-dy/signed_live~tplv-dy-vqe2:1440:1920.webp?lk3s=138a59ce&x-expires=1800000000&x-signature=abc123"
        val result = DouyinWebParser.prioritizeOriginalJpegUrls(
            rawUrls = listOf(signedWebp),
            uri = "tos-cn-i-dy/signed_live"
        )
        assertEquals(signedWebp, result.first())
    }
}
