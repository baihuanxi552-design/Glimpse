package io.glimpse.extractor.x

import io.ktor.http.encodeURLParameter
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * X Web GraphQL 端点、QueryId 与 Features 集中配置。
 * 当 X 前端发版轮换哈希或增删 feature flag 时，仅需调整本文件常量即可。
 */
object XGraphQlConfig {
    /** X Web 客户端公开 Bearer Token */
    const val WEB_BEARER_TOKEN =
        "AAAAAAAAAAAAAAAAAAAAANRILgAAAAAAnNwIzUejRCOuH5E6I8xnZz4puTs%3D1Zv7ttfk8LF81IUq16cHjhLTvJu4FA33AGWWjCpTnA"

    /** 主单条推文查询端点（相比 TweetDetail 对风控头依赖更低） */
    const val TWEET_RESULT_BY_REST_ID_QUERY_ID = "zAz9764BcLZOJ0JU2wXsYA"

    /** 备选对话详情查询端点 */
    const val TWEET_DETAIL_QUERY_ID = "nBS-W4WiK6c366z1zX2N6g"

    const val GUEST_ACTIVATE_URL = "https://api.x.com/1.1/guest/activate.json"
    const val ACCOUNT_SETTINGS_URL = "https://x.com/i/api/1.1/account/settings.json"

    /** 多端点账号态探测顺序（主站 REST -> api.x.com -> 多账号列表），降低单端点限流或 Cloudflare 误拦截率 */
    val ACCOUNT_VALIDATION_URLS: List<String> = listOf(
        ACCOUNT_SETTINGS_URL,
        "https://api.x.com/1.1/account/settings.json",
        "https://x.com/i/api/1.1/account/multi/list.json"
    )

    val DEFAULT_FEATURES_MAP: Map<String, Boolean> = mapOf(
        "creator_subscriptions_tweet_preview_api_enabled" to true,
        "communities_web_enable_tweet_community_results_fetch" to true,
        "c9s_tweet_anatomy_moderator_badge_enabled" to true,
        "articles_preview_enabled" to true,
        "responsive_web_edit_tweet_api_enabled" to true,
        "graphql_is_translatable_rweb_tweet_is_translatable_enabled" to true,
        "view_counts_everywhere_api_enabled" to true,
        "longform_notetweets_consumption_enabled" to true,
        "responsive_web_twitter_article_tweet_consumption_enabled" to true,
        "tweet_awards_web_tipping_enabled" to false,
        "creator_subscriptions_quote_tweet_preview_enabled" to false,
        "freedom_of_speech_not_reach_fetch_enabled" to true,
        "standardized_nudges_misinfo" to true,
        "tweet_with_visibility_results_prefer_gql_limited_actions_policy_enabled" to true,
        "rweb_video_timestamps_enabled" to true,
        "longform_notetweets_rich_text_read_enabled" to true,
        "longform_notetweets_inline_media_enabled" to true,
        "responsive_web_graphql_exclude_directive_enabled" to true,
        "verified_phone_label_enabled" to false,
        "responsive_web_graphql_skip_user_profile_image_extensions_enabled" to false,
        "responsive_web_graphql_timeline_navigation_enabled" to true,
        "responsive_web_enhance_cards_enabled" to false,
        "rweb_tipjar_consumption_enabled" to true,
        "responsive_web_grok_analyze_button_fetch_trends_enabled" to false,
        "responsive_web_grok_analyze_post_followups_enabled" to false,
        "responsive_web_grok_share_attachment_enabled" to true,
        "responsive_web_jetfuel_frame" to false,
        "premium_content_api_read_enabled" to false,
        "payments_enabled" to false,
        "profile_label_improvements_pcf_label_in_post_enabled" to true
    )

    fun buildFeaturesJson(extraFeatures: Map<String, Boolean> = emptyMap()): String = buildJsonObject {
        DEFAULT_FEATURES_MAP.forEach { (k, v) -> put(k, v) }
        extraFeatures.forEach { (k, v) -> put(k, v) }
    }.toString()

    val DEFAULT_FEATURES_JSON: String = buildFeaturesJson()

    val DEFAULT_FIELD_TOGGLES_JSON: String = buildJsonObject {
        put("withArticleRichContentState", true)
        put("withArticlePlainText", false)
        put("withGrokAnalyze", false)
        put("withDisallowedReplyControls", false)
    }.toString()

    fun buildTweetResultByRestIdUrl(
        tweetId: String,
        queryId: String = TWEET_RESULT_BY_REST_ID_QUERY_ID,
        extraFeatures: Map<String, Boolean> = emptyMap()
    ): String {
        val variables = buildJsonObject {
            put("tweetId", tweetId)
            put("withCommunity", false)
            put("includePromotedContent", false)
            put("withVoice", false)
        }.toString()
        val featuresJson = if (extraFeatures.isEmpty()) DEFAULT_FEATURES_JSON else buildFeaturesJson(extraFeatures)

        return "https://x.com/i/api/graphql/$queryId/TweetResultByRestId" +
            "?variables=${variables.encodeURLParameter()}" +
            "&features=${featuresJson.encodeURLParameter()}" +
            "&fieldToggles=${DEFAULT_FIELD_TOGGLES_JSON.encodeURLParameter()}"
    }

    fun buildTweetDetailUrl(
        tweetId: String,
        queryId: String = TWEET_DETAIL_QUERY_ID,
        extraFeatures: Map<String, Boolean> = emptyMap()
    ): String {
        val variables = buildJsonObject {
            put("focalTweetId", tweetId)
            put("with_rux_injections", false)
            put("rankingMode", "Relevance")
            put("includePromotedContent", false)
            put("withCommunity", true)
            put("withQuickPromoteEligibilityTweetFields", true)
            put("withBirdwatchNotes", true)
            put("withVoice", true)
        }.toString()
        val featuresJson = if (extraFeatures.isEmpty()) DEFAULT_FEATURES_JSON else buildFeaturesJson(extraFeatures)

        return "https://x.com/i/api/graphql/$queryId/TweetDetail" +
            "?variables=${variables.encodeURLParameter()}" +
            "&features=${featuresJson.encodeURLParameter()}" +
            "&fieldToggles=${DEFAULT_FIELD_TOGGLES_JSON.encodeURLParameter()}"
    }

    fun buildSyndicationUrl(tweetId: String, token: String): String =
        "https://cdn.syndication.twimg.com/tweet-result?id=$tweetId&lang=en&token=$token"
}
