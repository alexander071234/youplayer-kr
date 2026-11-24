package com.youplayer.kr.engine

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream

/**
 * 네트워크 레벨(shouldInterceptRequest)에서 유튜브 광고/트래킹 요청을 0초에 원천 차단하는 엔진.
 * Google OAuth 로그인 관련 도메인(accounts.google.com 등)은 절대 차단하지 않도록 화이트리스트 보호가 적용되어 있습니다.
 */
object AdBlockEngine {

    private val AUTH_WHITELIST_HOSTS = listOf(
        "accounts.google.com",
        "accounts.youtube.com",
        "myaccount.google.com",
        "oauth2.googleapis.com",
        "www.gstatic.com",
        "ssl.gstatic.com",
        "fonts.gstatic.com",
        "lh3.googleusercontent.com",
        "play.google.com"
    )

    private val AD_BLOCK_HOSTS = listOf(
        "doubleclick.net",
        "googleadservices.com",
        "googlesyndication.com",
        "adservice.google.com",
        "adservice.google.co.kr",
        "pagead2.googlesyndication.com",
        "tpc.googlesyndication.com",
        "ade.googlesyndication.com",
        "s0.2mdn.net",
        "static.doubleclick.net",
        "googleads.g.doubleclick.net",
        "pubads.g.doubleclick.net",
        "securepubads.g.doubleclick.net",
        "www.googleadservices.com"
    )

    private val AD_BLOCK_PATH_PATTERNS = listOf(
        "/api/stats/ads",
        "/api/stats/qoe?adformat=",
        "/pagead/",
        "/ptracking",
        "/get_midroll_info",
        "/ad_data_204",
        "/pcs/activeview",
        "ad_break",
        "masthead_ad",
        "promoted_sparkles"
    )

    fun shouldBlockRequest(request: WebResourceRequest, isAdBlockEnabled: Boolean): Boolean {
        if (!isAdBlockEnabled) return false

        val uri = request.url ?: return false
        val host = (uri.host ?: "").lowercase()
        val fullUrl = uri.toString().lowercase()

        // 1. 구글 로그인 및 계정 인증 도메인은 절대 차단하지 않음 (로그인 풀림 및 403 오류 방지)
        if (AUTH_WHITELIST_HOSTS.any { host == it || host.endsWith(".$it") }) {
            return false
        }

        // 2. 광고 서버 도메인 차단
        if (AD_BLOCK_HOSTS.any { host == it || host.endsWith(".$it") }) {
            return true
        }

        // 3. 유튜브 내부 광고 요청 경로 차단 (실제 영상 스트림 videoplayback은 보존)
        if (!fullUrl.contains("/videoplayback") && AD_BLOCK_PATH_PATTERNS.any { fullUrl.contains(it) }) {
            return true
        }

        return false
    }

    fun createEmptyResponse(): WebResourceResponse {
        return WebResourceResponse(
            "text/plain",
            "UTF-8",
            204,
            "No Content",
            mapOf("Access-Control-Allow-Origin" to "*"),
            ByteArrayInputStream(ByteArray(0))
        )
    }
}
