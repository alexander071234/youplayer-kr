package com.youplayer.kr.data

import android.content.Context
import android.content.SharedPreferences

class PreferenceManager(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var isAdBlockEnabled: Boolean
        get() = prefs.getBoolean(KEY_AD_BLOCK, true)
        set(value) = prefs.edit().putBoolean(KEY_AD_BLOCK, value).apply()

    var isHideShortsEnabled: Boolean
        get() = prefs.getBoolean(KEY_HIDE_SHORTS, true)
        set(value) = prefs.edit().putBoolean(KEY_HIDE_SHORTS, value).apply()

    var isHideCommunityPostsEnabled: Boolean
        get() = prefs.getBoolean(KEY_HIDE_COMMUNITY_POSTS, true)
        set(value) = prefs.edit().putBoolean(KEY_HIDE_COMMUNITY_POSTS, value).apply()

    var isChannelSearchEnabled: Boolean
        get() = prefs.getBoolean(KEY_CHANNEL_SEARCH, true)
        set(value) = prefs.edit().putBoolean(KEY_CHANNEL_SEARCH, value).apply()

    var isLoopSingleTrackEnabled: Boolean
        get() = prefs.getBoolean(KEY_LOOP_SINGLE_TRACK, false)
        set(value) = prefs.edit().putBoolean(KEY_LOOP_SINGLE_TRACK, value).apply()

    var isSkipWatchedAutoNextEnabled: Boolean
        get() = prefs.getBoolean(KEY_SKIP_WATCHED_AUTO_NEXT, true)
        set(value) = prefs.edit().putBoolean(KEY_SKIP_WATCHED_AUTO_NEXT, value).apply()

    var isBackgroundPlayEnabled: Boolean
        get() = prefs.getBoolean(KEY_BG_PLAY, true)
        set(value) = prefs.edit().putBoolean(KEY_BG_PLAY, value).apply()

    var isFullscreenBackgroundPlayEnabled: Boolean
        get() = prefs.getBoolean(KEY_FULLSCREEN_BG_PLAY, true)
        set(value) = prefs.edit().putBoolean(KEY_FULLSCREEN_BG_PLAY, value).apply()

    var isIncognitoModeEnabled: Boolean
        get() = prefs.getBoolean(KEY_INCOGNITO_MODE, false)
        set(value) = prefs.edit().putBoolean(KEY_INCOGNITO_MODE, value).apply()

    var isTabletLayoutEnabled: Boolean
        get() = prefs.getBoolean(KEY_TABLET_LAYOUT, com.youplayer.kr.BuildConfig.IS_TABLET_BUILD)
        set(value) = prefs.edit().putBoolean(KEY_TABLET_LAYOUT, value).apply()

    var isAutoPipEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_PIP, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_PIP, value).apply()

    var isKeepMiniBarOnBackEnabled: Boolean
        get() = prefs.getBoolean(KEY_MINI_BAR_ON_BACK, true)
        set(value) = prefs.edit().putBoolean(KEY_MINI_BAR_ON_BACK, value).apply()

    var isAutoHighQualityEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_HIGH_QUALITY, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_HIGH_QUALITY, value).apply()

    var isLongPress2xEnabled: Boolean
        get() = prefs.getBoolean(KEY_LONG_PRESS_2X, true)
        set(value) = prefs.edit().putBoolean(KEY_LONG_PRESS_2X, value).apply()

    var isHideEndScreenEnabled: Boolean
        get() = prefs.getBoolean(KEY_HIDE_ENDSCREEN, true)
        set(value) = prefs.edit().putBoolean(KEY_HIDE_ENDSCREEN, value).apply()

    var isBlockAutoCaptionsEnabled: Boolean
        get() = prefs.getBoolean(KEY_BLOCK_AUTO_CAPTIONS, true)
        set(value) = prefs.edit().putBoolean(KEY_BLOCK_AUTO_CAPTIONS, value).apply()

    var isMusicModeEnabled: Boolean
        get() = prefs.getBoolean(KEY_MUSIC_MODE, false)
        set(value) = prefs.edit().putBoolean(KEY_MUSIC_MODE, value).apply()

    var blockedAdsCount: Int
        get() = prefs.getInt(KEY_BLOCKED_ADS_COUNT, 0)
        set(value) = prefs.edit().putInt(KEY_BLOCKED_ADS_COUNT, value).apply()

    var lastWatchUrl: String
        get() = prefs.getString(KEY_LAST_WATCH_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LAST_WATCH_URL, value).apply()

    var lastVideoTitle: String
        get() = prefs.getString(KEY_LAST_VIDEO_TITLE, "유튜브 미디어 재생") ?: "유튜브 미디어 재생"
        set(value) = prefs.edit().putString(KEY_LAST_VIDEO_TITLE, value).apply()

    var lastChannelName: String
        get() = prefs.getString(KEY_LAST_CHANNEL_NAME, "YouPlayer KR") ?: "YouPlayer KR"
        set(value) = prefs.edit().putString(KEY_LAST_CHANNEL_NAME, value).apply()

    var lastWatchPositionSec: Float
        get() = prefs.getFloat(KEY_LAST_WATCH_POS, 0f)
        set(value) = prefs.edit().putFloat(KEY_LAST_WATCH_POS, value).apply()

    var lastNotifiedUpdateVersion: String
        get() = prefs.getString(KEY_LAST_NOTIFIED_UPDATE_VER, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LAST_NOTIFIED_UPDATE_VER, value).apply()

    fun incrementBlockedAds(): Int {
        val next = blockedAdsCount + 1
        blockedAdsCount = next
        return next
    }

    fun hasSeenSurpriseMessage(messageId: String): Boolean {
        val raw = prefs.getString(KEY_SEEN_SURPRISE_IDS, "") ?: ""
        return raw.split(",").any { it == messageId }
    }

    fun markSurpriseMessageSeen(messageId: String) {
        val raw = prefs.getString(KEY_SEEN_SURPRISE_IDS, "") ?: ""
        val ids = raw.split(",").filter { it.isNotBlank() }.toMutableList()
        if (!ids.contains(messageId)) {
            ids.add(messageId)
            val trimmed = if (ids.size > 30) ids.takeLast(30) else ids
            prefs.edit().putString(KEY_SEEN_SURPRISE_IDS, trimmed.joinToString(",")).apply()
        }
    }

    companion object {
        private const val PREFS_NAME = "youplayer_kr_prefs"
        private const val KEY_AD_BLOCK = "ad_block_enabled"
        private const val KEY_HIDE_SHORTS = "hide_shorts_enabled"
        private const val KEY_HIDE_COMMUNITY_POSTS = "hide_community_posts_enabled"
        private const val KEY_CHANNEL_SEARCH = "channel_search_enabled"
        private const val KEY_LOOP_SINGLE_TRACK = "loop_single_track_enabled"
        private const val KEY_SKIP_WATCHED_AUTO_NEXT = "skip_watched_auto_next_enabled"
        private const val KEY_SEEN_SURPRISE_IDS = "seen_surprise_message_ids"
        private const val KEY_BG_PLAY = "bg_play_enabled"
        private const val KEY_FULLSCREEN_BG_PLAY = "fullscreen_bg_play_enabled"
        private const val KEY_INCOGNITO_MODE = "incognito_mode_enabled"
        private const val KEY_TABLET_LAYOUT = "tablet_layout_enabled"
        private const val KEY_AUTO_PIP = "auto_pip_enabled"
        private const val KEY_MINI_BAR_ON_BACK = "mini_bar_on_back_enabled"
        private const val KEY_AUTO_HIGH_QUALITY = "auto_high_quality_v8_opt_in"
        private const val KEY_LONG_PRESS_2X = "long_press_2x_enabled"
        private const val KEY_HIDE_ENDSCREEN = "hide_endscreen_enabled"
        private const val KEY_BLOCK_AUTO_CAPTIONS = "block_auto_captions_enabled"
        private const val KEY_MUSIC_MODE = "music_mode_enabled"
        private const val KEY_BLOCKED_ADS_COUNT = "blocked_ads_count"
        private const val KEY_LAST_WATCH_URL = "last_watch_url"
        private const val KEY_LAST_VIDEO_TITLE = "last_video_title"
        private const val KEY_LAST_CHANNEL_NAME = "last_channel_name"
        private const val KEY_LAST_WATCH_POS = "last_watch_pos_sec"
        private const val KEY_LAST_NOTIFIED_UPDATE_VER = "last_notified_update_ver"
    }
}
