package com.youplayer.kr.ui

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.webkit.WebSettings
import android.webkit.WebView

/**
 * 백그라운드(화면 꺼짐) 재생 시 Android WebView가 자동으로 미디어 스트림과 타이머를 일시정지하는 현상을
 * 네이티브 레벨에서 우회하고, Google OAuth 403 disallowed_useragent 차단을 원천 방지하는 커스텀 WebView.
 */
class YouPlayerWebView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.webViewStyle
) : WebView(context, attrs, defStyleAttr) {

    var allowBackgroundPlayback: Boolean = true

    init {
        // defStyleAttr가 누락되거나 커스텀 테마 사용 시에도 입력창 포커스 및 키보드 타이핑이 정상 동작하도록 보장
        isFocusable = true
        isFocusableInTouchMode = true
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        if (allowBackgroundPlayback && visibility != View.VISIBLE) {
            // 화면이 꺼지거나 백그라운드로 전환되어도 WebView 내부 미디어 파이프라인은 VISIBLE 상태를 유지
            super.onWindowVisibilityChanged(View.VISIBLE)
        } else {
            super.onWindowVisibilityChanged(visibility)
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
