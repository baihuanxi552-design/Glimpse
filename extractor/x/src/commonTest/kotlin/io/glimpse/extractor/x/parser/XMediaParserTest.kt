package io.glimpse.extractor.x.parser

import io.glimpse.core.model.CredentialLevel
import io.glimpse.core.model.ImageFormat
import io.glimpse.core.model.MediaItem
import io.glimpse.core.model.Platform
import io.glimpse.core.model.QualityMode
import io.glimpse.extractor.x.XCookieUtils
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class XMediaParserTest {
    @Test
    fun `normalizes pbs twimg image urls with extension or query params to name=orig without double query`() {
        val fromPngExt = XMediaParser.normalizeOrigImageUrl("https://pbs.twimg.com/media/GAbc12345.png")
        assertEquals("https://pbs.twimg.com/media/GAbc12345?format=png&name=orig", fromPngExt.preferredUrl)
        assertEquals(ImageFormat.PNG, fromPngExt.format)
        assertTrue(fromPngExt.fallbackUrls.contains("https://pbs.twimg.com/media/GAbc12345?format=png&name=large"))
        assertEquals(1, fromPngExt.preferredUrl.count { it == '?' })

        val fromQuery = XMediaParser.normalizeOrigImageUrl("https://pbs.twimg.com/media/GAbc12345?format=png&name=large")
        assertEquals("https://pbs.twimg.com/media/GAbc12345?format=png&name=orig", fromQuery.preferredUrl)
        assertEquals(ImageFormat.PNG, fromQuery.format)
        assertEquals(1, fromQuery.preferredUrl.count { it == '?' })

        val fromJpgLegacy = XMediaParser.normalizeOrigImageUrl("https://pbs.twimg.com/media/GImg999.jpg:large")
        assertEquals("https://pbs.twimg.com/media/GImg999?format=jpg&name=orig", fromJpgLegacy.preferredUrl)
        assertEquals(ImageFormat.JPEG, fromJpgLegacy.format)
    }

    @Test
    fun `parses 4 mixed media items from extended_entities prioritizing over entities and selects highest mp4 bitrate`() {
        val graphQlJson = """
            {
              "data": {
                "tweetResult": {
                  "result": {
                    "__typename": "TweetWithVisibilityResults",
                    "tweet": {
                      "__typename": "Tweet",
                      "rest_id": "1850000000000000001",
                      "core": {
                        "user_results": {
                          "result": {
                            "legacy": {
                              "name": "微澜测试号",
                              "screen_name": "glimpse_test"
                            }
                          }
                        }
                      },
                      "legacy": {
                        "full_text": "混排测试：2张原图 + 1视频 + 1动图 https://t.co/abc123",
                        "entities": {
                          "media": [
                            {
                              "id_str": "m1",
                              "type": "photo",
                              "media_url_https": "https://pbs.twimg.com/media/OnlyOneInEntities.jpg"
                            }
                          ]
                        },
                        "extended_entities": {
                          "media": [
                            {
                              "id_str": "m1",
                              "type": "photo",
                              "media_url_https": "https://pbs.twimg.com/media/PhotoOne.png",
                              "original_info": { "width": 3840, "height": 2160 }
                            },
                            {
                              "id_str": "m2",
                              "type": "photo",
                              "media_url_https": "https://pbs.twimg.com/media/PhotoTwo?format=jpg&name=small",
                              "original_info": { "width": 2048, "height": 1536 }
                            },
                            {
                              "id_str": "m3",
                              "type": "video",
                              "media_url_https": "https://pbs.twimg.com/ext_tw_video_thumb/1850/pu/img/thumb.jpg",
                              "original_info": { "width": 1920, "height": 1080 },
                              "video_info": {
                                "duration_millis": 24500,
                                "variants": [
                                  {
                                    "content_type": "application/x-mpegURL",
                                    "url": "https://video.twimg.com/ext_tw_video/1850/pu/pl/master.m3u8"
                                  },
                                  {
                                    "bitrate": 832000,
                                    "content_type": "video/mp4",
                                    "url": "https://video.twimg.com/ext_tw_video/1850/pu/vid/avc1/640x360/low.mp4"
                                  },
                                  {
                                    "bitrate": 2176000,
                                    "content_type": "video/mp4",
                                    "url": "https://video.twimg.com/ext_tw_video/1850/pu/vid/avc1/1280x720/mid.mp4"
                                  },
                                  {
                                    "bitrate": 10368000,
                                    "content_type": "video/mp4",
                                    "url": "https://video.twimg.com/ext_tw_video/1850/pu/vid/avc1/1920x1080/high.mp4"
                                  }
                                ]
                              }
                            },
                            {
                              "id_str": "m4",
                              "type": "animated_gif",
                              "media_url_https": "https://pbs.twimg.com/tweet_video_thumb/GifThumb.jpg",
                              "original_info": { "width": 720, "height": 480 },
                              "video_info": {
                                "variants": [
                                  {
                                    "bitrate": 0,
                                    "content_type": "video/mp4",
                                    "url": "https://video.twimg.com/tweet_video/LoopAnim.mp4"
                                  }
                                ]
                              }
                            }
                          ]
                        }
                      }
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val post = XMediaParser.parseGraphQlResponse(
            jsonText = graphQlJson,
            tweetId = "1850000000000000001",
            sourceUrl = "https://x.com/glimpse_test/status/1850000000000000001",
            qualityMode = QualityMode.ABSOLUTE_BEST,
            credentialLevel = CredentialLevel.LOGGED_IN,
            extractedAtEpochMs = 1000L
        )

        assertEquals(Platform.X, post.platform)
        assertEquals(4, post.items.size)
        assertFalse(post.metadata.isQuotedMedia)

        val img1 = post.items[0] as MediaItem.StaticImageItem
        assertEquals("https://pbs.twimg.com/media/PhotoOne?format=png&name=orig", img1.image.preferredUrl)
        assertEquals(ImageFormat.PNG, img1.image.formatOrNull())
        assertTrue(img1.image.headers.isEmpty())

        val img2 = post.items[1] as MediaItem.StaticImageItem
        assertEquals("https://pbs.twimg.com/media/PhotoTwo?format=jpg&name=orig", img2.image.preferredUrl)

        val vid = post.items[2] as MediaItem.VideoItem
        assertFalse(vid.isAnimatedGif)
        assertEquals(3, vid.streams.size) // 已过滤掉 m3u8
        assertTrue(vid.streams.none { it.videoUrls.first().contains(".m3u8") })
        val bestStream = vid.streams.first()
        assertEquals(1920, bestStream.width)
        assertEquals(1080, bestStream.height)
        assertEquals(10368000L, bestStream.bitrateBps)
        assertTrue(bestStream.videoUrls.first().endsWith("high.mp4"))

        val gif = post.items[3] as MediaItem.VideoItem
        assertTrue(gif.isAnimatedGif)
        assertFalse(gif.streams.first().hasEmbeddedAudio)
        assertTrue(gif.streams.first().label.contains("GIF"))
        assertEquals("https://video.twimg.com/tweet_video/LoopAnim.mp4", gif.streams.first().videoUrls.first())
    }

    @Test
    fun `extracts media from quoted_status_result when main tweet has no media`() {
        val quotedJson = """
            {
              "data": {
                "tweetResult": {
                  "result": {
                    "__typename": "Tweet",
                    "rest_id": "200001",
                    "core": {
                      "user_results": { "result": { "legacy": { "name": "转发者", "screen_name": "quoter" } } }
                    },
                    "legacy": {
                      "full_text": "太强了转发收藏！"
                    },
                    "quoted_status_result": {
                      "result": {
                        "__typename": "TweetWithVisibilityResults",
                        "tweet": {
                          "__typename": "Tweet",
                          "rest_id": "200000",
                          "core": {
                            "user_results": { "result": { "legacy": { "name": "原作者", "screen_name": "orig_artist" } } }
                          },
                          "legacy": {
                            "full_text": "原图发布",
                            "extended_entities": {
                              "media": [
                                {
                                  "id_str": "q1",
                                  "type": "photo",
                                  "media_url_https": "https://pbs.twimg.com/media/QuotedArtwork.png",
                                  "original_info": { "width": 2560, "height": 1440 }
                                }
                              ]
                            }
                          }
                        }
                      }
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val post = XMediaParser.parseGraphQlResponse(
            jsonText = quotedJson,
            tweetId = "200001",
            sourceUrl = "https://x.com/quoter/status/200001",
            qualityMode = QualityMode.ABSOLUTE_BEST,
            credentialLevel = CredentialLevel.LOGGED_IN,
            extractedAtEpochMs = 2000L
        )

        assertTrue(post.metadata.isQuotedMedia)
        assertEquals("orig_artist", post.metadata.quotedAuthor)
        assertEquals(1, post.items.size)
        val item = post.items.first() as MediaItem.StaticImageItem
        assertEquals("https://pbs.twimg.com/media/QuotedArtwork?format=png&name=orig", item.image.preferredUrl)
    }

    @Test
    fun `unwraps retweeted_status_result and parses syndication quoted tweet`() {
        val rtJson = """
            {
              "data": {
                "tweetResult": {
                  "result": {
                    "__typename": "Tweet",
                    "rest_id": "300001",
                    "core": {
                      "user_results": { "result": { "legacy": { "name": "RT者", "screen_name": "rt_user" } } }
                    },
                    "legacy": {
                      "full_text": "RT @orig: hello",
                      "retweeted_status_result": {
                        "result": {
                          "__typename": "Tweet",
                          "rest_id": "300000",
                          "core": {
                            "user_results": { "result": { "legacy": { "name": "原推作者", "screen_name": "orig_user" } } }
                          },
                          "legacy": {
                            "full_text": "Original post with photo",
                            "extended_entities": {
                              "media": [
                                {
                                  "id_str": "rt_m1",
                                  "type": "photo",
                                  "media_url_https": "https://pbs.twimg.com/media/RetweetPic.jpg",
                                  "original_info": { "width": 1200, "height": 900 }
                                }
                              ]
                            }
                          }
                        }
                      }
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val post = XMediaParser.parseGraphQlResponse(
            jsonText = rtJson,
            tweetId = "300001",
            sourceUrl = "https://x.com/rt_user/status/300001",
            qualityMode = QualityMode.ABSOLUTE_BEST,
            credentialLevel = CredentialLevel.LOGGED_IN,
            extractedAtEpochMs = 3000L
        )
        assertEquals("orig_user", post.author.id)
        assertEquals(
            "https://pbs.twimg.com/media/RetweetPic?format=jpg&name=orig",
            (post.items.first() as MediaItem.StaticImageItem).image.preferredUrl
        )

        val syndicationQuoted = """
            {
              "id_str": "400001",
              "text": "Quote in syndication",
              "user": { "name": "Q", "screen_name": "q_user" },
              "quoted_tweet": {
                "id_str": "400000",
                "text": "Inner photo",
                "user": { "name": "Inner", "screen_name": "inner_user" },
                "mediaDetails": [
                  {
                    "type": "photo",
                    "media_url_https": "https://pbs.twimg.com/media/SynQuote.png",
                    "original_info": { "width": 1600, "height": 900 }
                  }
                ]
              }
            }
        """.trimIndent()

        val synPost = XMediaParser.parseSyndicationResponse(
            jsonText = syndicationQuoted,
            tweetId = "400001",
            sourceUrl = "https://x.com/q_user/status/400001",
            qualityMode = QualityMode.ABSOLUTE_BEST,
            credentialLevel = CredentialLevel.ANONYMOUS,
            extractedAtEpochMs = 4000L
        )
        assertTrue(synPost.metadata.isQuotedMedia)
        assertEquals("inner_user", synPost.metadata.quotedAuthor)
        assertEquals(
            "https://pbs.twimg.com/media/SynQuote?format=png&name=orig",
            (synPost.items.first() as MediaItem.StaticImageItem).image.preferredUrl
        )
    }

    @Test
    fun `raises friendly cookie prompt on NSFW unavailable tweet without cookie and validates auth pair`() {
        val nsfwJson = """
            {
              "data": {
                "tweetResult": {
                  "result": {
                    "__typename": "TweetUnavailable",
                    "reason": "NsfwLoggedOut"
                  }
                }
              }
            }
        """.trimIndent()

        val ex = assertFailsWith<XRestrictedContentException> {
            XMediaParser.parseGraphQlResponse(
                jsonText = nsfwJson,
                tweetId = "500001",
                sourceUrl = "https://x.com/user/status/500001",
                qualityMode = QualityMode.ABSOLUTE_BEST,
                credentialLevel = CredentialLevel.ANONYMOUS,
                extractedAtEpochMs = 5000L
            )
        }
        assertTrue(ex.requiresAuthCookie)
        assertTrue(ex.message!!.contains("auth_token"))
        assertTrue(ex.message!!.contains("ct0"))

        val validCookie = "guest_id=v1%3A123; auth_token=abc123456; ct0=csrf987654"
        val pair = XCookieUtils.extractAuthPair(validCookie)
        assertNotNull(pair)
        assertEquals("abc123456", pair.authToken)
        assertEquals("csrf987654", pair.ct0)

        assertNull(XCookieUtils.extractAuthPair("guest_id=v1; ct0=only_ct0"))
        assertEquals(listOf("auth_token"), XCookieUtils.missingRequiredFields("ct0=only_ct0"))
    }

    private fun io.glimpse.core.model.ImageAsset.formatOrNull(): ImageFormat = detectedFormat
}
