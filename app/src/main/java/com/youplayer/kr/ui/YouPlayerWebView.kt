package com.youplayer.kr.ui

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.webkit.WebSettings
import android.webkit.WebView

/**
 * 백그라운드(화면 꺼짐) 및 네이티브 PiP 모드 진입 시 Android WebView가
 * 포커스 상실(onWindowFocusChanged)이나 가시성 변경(onWindowVisibilityChanged)을 감지해
 * 자동으로 비디오 디코더와 미디어 스트림을 일시정지하는 현상을 네이티브 레벨에서 원천 차단하는 커스텀 WebView.
 */
class YouPlayerWebView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.webViewStyle
) : WebView(context, attrs, defStyleAttr) {

    var allowBackgroundPlayback: Boolean = true
    var isInPipOrBackgroundMode: Boolean = false

    init {
        // 입력창 포커스 및 소프트 키보드(IME) 타이핑이 항상 정상 동작하도록 보장
        isFocusable = true
        isFocusableInTouchMode = true
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        if ((allowBackgroundPlayback || isInPipOrBackgroundMode) && visibility != View.VISIBLE) {
            // 화면이 꺼지거나 백그라운드/PiP로 전환되어도 WebView 미디어 파이프라인은 VISIBLE 상태를 유지
            super.onWindowVisibilityChanged(View.VISIBLE)
        } else {
            super.onWindowVisibilityChanged(visibility)
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        if ((allowBackgroundPlayback || isInPipOrBackgroundMode) && !hasWindowFocus) {
            // PiP 팝업 상태나 화면 꺼짐 상태에서 포커스 상실 이벤트로 인해 유튜브 플레이어가 멈추는 현상 방지
            super.onWindowFocusChanged(true)
        } else {
            super.onWindowFocusChanged(hasWindowFocus)
        }
    }

    companion object {
        /**
         * Google OAuth 로그인 시 '403 disallowed_useragent' 오류가 발생하는 원인은
         * WebView 기본 UA에 포함된 '; wv' 및 'Version/4.0' 토큰 때문입니다.
         * 기기의 실제 Chrome 엔진 버전은 유지하면서 WebView 식별 토큰만 정교하게 제거하여
         * 표준 Chrome Mobile 브라우저로 인식되도록 구성합니다.
         */
        fun buildStandardChromeUserAgent(context: Context): String {
            return try {
                val rawUa = WebSettings.getDefaultUserAgent(context)
                val cleanedUa = rawUa
                    .replace("; wv)", ")")
                    .replace("; wv;", ";")
                    .replace(Regex("""\s*Version/\d+(\.\d+)*"""), "")
                    .trim()

                if (cleanedUa.contains("Chrome/") && !cleanedUa.contains("wv")) {
                    cleanedUa
                } else {
                    FALLBACK_CHROME_MOBILE_UA
                }
            } catch (_: Exception) {
                FALLBACK_CHROME_MOBILE_UA
            }
        }

        private const val FALLBACK_CHROME_MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 14; SM-S928N) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.6478.122 Mobile Safari/537.36"
    }
}
