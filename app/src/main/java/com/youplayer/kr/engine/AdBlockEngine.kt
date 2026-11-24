package com.youplayer.kr.engine

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream

/**
 * 네트워크 레벨(shouldInterceptRequest)에서 외부 배너 광고 스크립트만 안전하게 차단합니다.
 * 주의: 유튜브 내부 플레이어 API(/ptracking, /pagead/, /api/stats/ads 등)를 네트워크 단에서 끊으면
 * 유튜브 플레이어가 5~6회 재시도하며 로딩이 길어지는 현상이 발생하므로,
 * 영상 광고 제거는 YouPlayerInjectScripts의 JSON 플레이어 응답(adPlacements/adSlots) 제거 엔진에서 0초로 처리합니다.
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

    // 외부 서드파티 디스플레이 배너 도메인만 경량 차단 (플레이어 로딩 지연 유발 도메인 제외)
    private val EXTERNAL_AD_HOSTS = listOf(
        "googleadservices.com",
        "www.googleadservices.com",
        "ade.googlesyndication.com",
        "tpc.googlesyndication.com",
        "s0.2mdn.net"
    )

    fun shouldBlockRequest(request: WebResourceRequest, isAdBlockEnabled: Boolean): Boolean {
        if (!isAdBlockEnabled) return false

        val uri = request.url ?: return false
        val host = (uri.host ?: "").lowercase()
        val fullUrl = uri.toString().lowercase()

        // 1. 구글 로그인 및 계정 인증 도메인은 절대 차단하지 않음
        if (AUTH_WHITELIST_HOSTS.any { host == it || host.endsWith(".$it") }) {
            return false
        }

        // 2. 유튜브 본체 및 영상 스트림(youtube.com, googlevideo.com)은 네트워크 대기열 지연이 없도록 통과시키고
        //    JS JSON 응답 필터(adPlacements 삭제)로 0초 처리
        if (host.contains("youtube.com") || host.contains("googlevideo.com") || host.contains("ytimg.com")) {
            return false
        }

        // 3. 외부 배너 광고 도메인 차단
        if (EXTERNAL_AD_HOSTS.any { host == it || host.endsWith(".$it") }) {
            return true
        }

        if (fullUrl.contains("googlesyndication.com/pagead/js/adsbygoogle.js")) {
            return true
        }

        return false
    }

    fun createEmptyResponse(): WebResourceResponse {
        return WebResourceResponse(
            "text/plain",
            "UTF-8",
            200,
            "OK",
            mapOf("Access-Control-Allow-Origin" to "*"),
            ByteArrayInputStream(ByteArray(0))
        )
    }
}
