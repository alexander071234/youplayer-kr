package com.youplayer.kr

import android.Manifest
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Rational
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.youplayer.kr.data.PreferenceManager
import com.youplayer.kr.engine.AdBlockEngine
import com.youplayer.kr.engine.YouPlayerInjectScripts
import com.youplayer.kr.service.PlaybackForegroundService
import com.youplayer.kr.ui.YouPlayerWebView

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: PreferenceManager
    private lateinit var webView: YouPlayerWebView
    private lateinit var webProgressBar: ProgressBar

    private lateinit var topControlBar: LinearLayout
    private lateinit var topDivider: View
    private lateinit var bottomDivider: View
    private lateinit var bottomControlBar: LinearLayout
    private lateinit var fullscreenContainer: FrameLayout

    private lateinit var tvAdBlockBadge: TextView
    private lateinit var btnQuickShortsToggle: TextView
    private lateinit var tvNavBgStatus: TextView

    // 뒤로가기 시 탐색 목록 위에서 우측 하단 미니 영상창과 함께 유지되는 하단 컨트롤 바
    private lateinit var miniPlayerBar: LinearLayout
    private lateinit var tvMiniTitle: TextView
    private lateinit var tvMiniSubtitle: TextView
    private lateinit var btnMiniPlayPause: ImageButton
    private lateinit var btnMiniReturnVideo: TextView
    private lateinit var btnMiniClose: ImageButton

    // HTML5 전체화면(CustomView) 상태 관리
    private var customFullscreenView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    // 현재 미디어 재생 및 페이지 상태
    private var currentVideoTitle: String = "YouPlayer 미디어"
    private var currentChannelName: String = "YouPlayer KR"
    private var currentPageUrl: String = YOUTUBE_MOBILE_HOME
    private var isVideoPlaying: Boolean = false
    private var isWatchPageActive: Boolean = false
    private var isMiniBarDismissedManually: Boolean = false
    private var lastBackPressedTime: Long = 0L

    private val mainHandler = Handler(Looper.getMainLooper())
    private var settingsDialog: BottomSheetDialog? = null

    // 알림바, PiP 리모트 컨트롤 및 화면 꺼짐(ACTION_SCREEN_OFF) 감지 리시버
    private val mediaControlReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                PlaybackForegroundService.BROADCAST_MEDIA_CONTROL,
                ACTION_PIP_CONTROL -> {
                    val cmd = intent.getStringExtra(PlaybackForegroundService.EXTRA_COMMAND)
                    handleExternalMediaCommand(cmd)
                }
                Intent.ACTION_SCREEN_OFF -> {
                    // 화면을 끌 때(Screen Off) 비디오 디코더 일시정지를 즉시 방어하여 음원 무중단 재생 보장
                    if (prefs.isBackgroundPlayEnabled) {
                        webView.isInPipOrBackgroundMode = true
                        webView.evaluateJavascript(
                            "window.__youPlayerSetBackgroundState && window.__youPlayerSetBackgroundState(true);",
                            null
                        )
                        scheduleBackgroundKeepAliveResumes()
                    }
                }
                Intent.ACTION_SCREEN_ON -> {
                    if (prefs.isBackgroundPlayEnabled && !isInPictureInPictureMode) {
                        scheduleBackgroundKeepAliveResumes()
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = PreferenceManager(this)
        bindViews()
        setupTopAndBottomControls()
        setupPersistentCookiesAndWebView()
        setupSmartBackButtonHandler()
        registerMediaControlReceivers()
        requestNotificationPermissionIfNeeded()

        val initialUrl = extractSharedYoutubeUrl(intent) ?: YOUTUBE_MOBILE_HOME
        webView.loadUrl(initialUrl)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractSharedYoutubeUrl(intent)?.let { sharedUrl ->
            webView.loadUrl(sharedUrl)
        }
    }

    private fun bindViews() {
        webView = findViewById(R.id.webView)
        webProgressBar = findViewById(R.id.webProgressBar)
        topControlBar = findViewById(R.id.topControlBar)
        topDivider = findViewById(R.id.topDivider)
        bottomDivider = findViewById(R.id.bottomDivider)
        bottomControlBar = findViewById(R.id.bottomControlBar)
        fullscreenContainer = findViewById(R.id.fullscreenContainer)

        tvAdBlockBadge = findViewById(R.id.tvAdBlockBadge)
        btnQuickShortsToggle = findViewById(R.id.btnQuickShortsToggle)
        tvNavBgStatus = findViewById(R.id.tvNavBgStatus)

        miniPlayerBar = findViewById(R.id.miniPlayerBar)
        tvMiniTitle = findViewById(R.id.tvMiniTitle)
        tvMiniSubtitle = findViewById(R.id.tvMiniSubtitle)
        btnMiniPlayPause = findViewById(R.id.btnMiniPlayPause)
        btnMiniReturnVideo = findViewById(R.id.btnMiniReturnVideo)
        btnMiniClose = findViewById(R.id.btnMiniClose)

        refreshTopAndBottomStatusBadges()
    }

    private fun setupTopAndBottomControls() {
        // 상단 로고 클릭 시 홈 피드 이동
        findViewById<View>(R.id.brandHeader).setOnClickListener {
            if (isWatchPageActive && prefs.isKeepMiniBarOnBackEnabled) {
                triggerInAppMiniVideoAndNavigateBack()
            } else {
                webView.loadUrl(YOUTUBE_MOBILE_HOME)
            }
        }

        // 상단 광고차단 배지 클릭 시 설정 시트 오픈
        tvAdBlockBadge.setOnClickListener {
            showSettingsBottomSheet()
        }

        // 상단 쇼츠 숨김 원터치 토글
        btnQuickShortsToggle.setOnClickListener {
            prefs.isHideShortsEnabled = !prefs.isHideShortsEnabled
            applyLiveConfigToWebView()
            refreshTopAndBottomStatusBadges()
            val msg = if (prefs.isHideShortsEnabled) {
                "쇼츠(Shorts) 탭 및 선반이 화면에서 숨겨졌습니다."
            } else {
                "쇼츠(Shorts)가 다시 표시됩니다."
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }

        // 상단 네이티브 PiP 진입 버튼
        findViewById<ImageButton>(R.id.btnTopPip).setOnClickListener {
            enterNativePipMode(autoTriggered = false)
        }

        // 상단 설정 버튼
        findViewById<ImageButton>(R.id.btnTopSettings).setOnClickListener {
            showSettingsBottomSheet()
        }

        // 미니 플레이어 바: 영상 화면으로 즉시 복귀
        val returnToVideoClickListener = View.OnClickListener {
            returnToActiveWatchVideo()
        }
        findViewById<View>(R.id.miniPlayerInfoArea).setOnClickListener(returnToVideoClickListener)
        btnMiniReturnVideo.setOnClickListener(returnToVideoClickListener)

        // 미니 플레이어 바: 재생/일시정지 토글
        btnMiniPlayPause.setOnClickListener {
            webView.evaluateJavascript("window.__youPlayerTogglePlayPause && window.__youPlayerTogglePlayPause();") { result ->
                val nowPlaying = result?.contains("true") == true
                isVideoPlaying = nowPlaying
                updateMiniPlayerPlayIcon()
                syncForegroundPlaybackService()
            }
        }

        // 미니 플레이어 바: 닫기 (우측 하단 플로팅 미니 영상창 & 백그라운드 스트림 모두 정지)
        btnMiniClose.setOnClickListener {
            isMiniBarDismissedManually = true
            miniPlayerBar.visibility = View.GONE
            webView.evaluateJavascript(
                "window.__youPlayerCloseMiniPlayer && window.__youPlayerCloseMiniPlayer();",
                null
            )
            isVideoPlaying = false
            stopForegroundPlaybackService()
        }

        // 하단 바 컨트롤러
        findViewById<View>(R.id.navBtnBack).setOnClickListener {
            onBackPressedDispatcher.onBackPressed()
        }
        findViewById<View>(R.id.navBtnHome).setOnClickListener {
            if (isWatchPageActive && prefs.isKeepMiniBarOnBackEnabled) {
                triggerInAppMiniVideoAndNavigateBack()
            } else {
                webView.loadUrl(YOUTUBE_MOBILE_HOME)
            }
        }
        findViewById<View>(R.id.navBtnBgPlay).setOnClickListener {
            prefs.isBackgroundPlayEnabled = !prefs.isBackgroundPlayEnabled
            webView.allowBackgroundPlayback = prefs.isBackgroundPlayEnabled
            applyLiveConfigToWebView()
            refreshTopAndBottomStatusBadges()
            syncForegroundPlaybackService()
            val msg = if (prefs.isBackgroundPlayEnabled) {
                "백그라운드 & 화면 꺼짐 재생이 활성화되었습니다."
            } else {
                "백그라운드 재생이 해제되었습니다."
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
        findViewById<View>(R.id.navBtnRefresh).setOnClickListener {
            syncCookiesImmediately()
            webView.reload()
        }
        findViewById<View>(R.id.navBtnSettings).setOnClickListener {
            showSettingsBottomSheet()
        }
    }

    /**
     * 핵심 과제 1: Google OAuth 403 disallowed_useragent 완벽 우회 및 영구 쿠키 동기화 설정
     */
    private fun setupPersistentCookiesAndWebView() {
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)
        cookieManager.flush()

        webView.allowBackgroundPlayback = prefs.isBackgroundPlayEnabled
        webView.setBackgroundColor(Color.BLACK)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            loadsImagesAutomatically = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            cacheMode = WebSettings.LOAD_DEFAULT
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true

            // 구글 OAuth 팝업이 외부 창으로 이탈해 세션이 유실되지 않도록 동일 WebView 내에서 처리
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(false)

            // '; wv' 및 'Version/4.0'을 제거한 순정 Chrome Mobile User-Agent 적용
            userAgentString = YouPlayerWebView.buildStandardChromeUserAgent(this@MainActivity)
        }

        webView.addJavascriptInterface(YouPlayerJsBridge(), "YouPlayerBridge")

        webView.webViewClient = object : WebViewClient() {

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                if (request != null && AdBlockEngine.shouldBlockRequest(request, prefs.isAdBlockEnabled)) {
                    return AdBlockEngine.createEmptyResponse()
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url?.toString() ?: return false

                if (url.startsWith("http://") || url.startsWith("https://")) {
                    return false
                }

                if (url.startsWith("intent://")) {
                    try {
                        val parsed = Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
                        val fallbackUrl = parsed.getStringExtra("browser_fallback_url")
                        if (!fallbackUrl.isNullOrBlank()) {
                            view?.loadUrl(fallbackUrl)
                            return true
                        }
                    } catch (_: Exception) {
                    }
                    return true
                }
                return true
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                url?.let { currentPageUrl = it }
                injectMasterScripts()
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                if (!url.isNullOrBlank()) {
                    currentPageUrl = url
                    val onWatch = url.contains("/watch")
                    isWatchPageActive = onWatch
                    if (onWatch) {
                        prefs.lastWatchUrl = url
                        isMiniBarDismissedManually = false
                        // 영상 본 화면(/watch)에 진입하면 하단 플로팅 미니바는 숨김
                        miniPlayerBar.visibility = View.GONE
                    }
                }
                injectMasterScripts()
                syncCookiesImmediately()
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (!url.isNullOrBlank()) {
                    currentPageUrl = url
                }
                injectMasterScripts()
                syncCookiesImmediately()
            }
        }

        webView.webChromeClient = object : WebChromeClient() {

            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                super.onProgressChanged(view, newProgress)
                if (newProgress in 1..99) {
                    webProgressBar.visibility = View.VISIBLE
                    webProgressBar.progress = newProgress
                } else {
                    webProgressBar.visibility = View.GONE
                }
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (customFullscreenView != null) {
                    callback?.onCustomViewHidden()
                    return
                }
                customFullscreenView = view
                customViewCallback = callback

                fullscreenContainer.addView(
                    view,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
                fullscreenContainer.visibility = View.VISIBLE
                setSystemBarsFullscreen(true)
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }

            override fun onHideCustomView() {
                exitCustomFullscreen()
            }
        }
    }

    /**
     * 핵심 과제 2 & 유튜브 스타일 앱 내 미니 영상 PiP 전환 (v3 개선):
     * - 전체화면 중 뒤로가기 -> 전체화면만 해제
     * - 일반 영상/재생목록 시청(/watch) 중 뒤로가기 -> 여러 영상을 연속 시청했더라도 이전 영상으로 돌아가지 않고
     *   무조건 '홈 화면(/)'으로 즉시 이동하면서 우측 하단 16:9 미니 영상 PiP + 미니바 유지!
     * - 홈 화면(/)에서 뒤로가기 -> 이전 영상으로 되돌아가지 않고 2초 내 2회 클릭 시 앱 종료
     */
    private fun setupSmartBackButtonHandler() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // 1순위: 전체화면 시청 중이면 전체화면만 해제
                if (customFullscreenView != null) {
                    exitCustomFullscreen()
                    return
                }

                val url = webView.url ?: currentPageUrl
                val isWatchingVideo = url.contains("/watch") || isWatchPageActive

                // 2순위: 영상/재생목록 시청(/watch) 중 뒤로가기를 누른 경우 -> 이전 영상이 아닌 '홈 화면'으로 직행 + 미니 영상 유지
                if (isWatchingVideo) {
                    triggerInAppMiniVideoAndNavigateBack()
                    return
                }

                // 3순위: 홈 화면이 아닌 서브 탐색 페이지(검색 결과 /results, 채널, 보관함 등)에 있는 경우
                if (!isCurrentlyOnHomeFeed(url)) {
                    val prevUrl = getPreviousHistoryUrl()
                    // 만약 바로 직전 히스토리가 탐색 목록이 아니라 과거에 봤던 영상(/watch)이라면, 이전 영상으로 가지 않고 바로 홈 화면으로 이동
                    if (prevUrl != null && !prevUrl.contains("/watch") && webView.canGoBack()) {
                        webView.goBack()
                    } else {
                        navigateSpaToHomeKeepingMiniVideo()
                    }
                    return
                }

                // 4순위: 이미 홈 화면(/)에 있는 경우 -> 뒤로가기를 눌러도 과거 영상으로 돌아가지 않고 2회 클릭 시 앱 종료
                val now = System.currentTimeMillis()
                if (now - lastBackPressedTime < 2000L) {
                    syncCookiesImmediately()
                    finish()
                } else {
                    lastBackPressedTime = now
                    Toast.makeText(
                        this@MainActivity,
                        "뒤로가기를 한 번 더 누르면 앱이 종료됩니다.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        })
    }

    private fun isCurrentlyOnHomeFeed(url: String): Boolean {
        val clean = url.substringBefore("?").substringBefore("#").trimEnd('/')
        return clean == "https://m.youtube.com" || clean == "https://www.youtube.com" || clean.isEmpty()
    }

    private fun getPreviousHistoryUrl(): String? {
        return try {
            val list = webView.copyBackForwardList()
            val prevIndex = list.currentIndex - 1
            if (prevIndex >= 0) {
                list.getItemAtIndex(prevIndex)?.url
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun navigateSpaToHomeKeepingMiniVideo() {
        webView.evaluateJavascript(
            "window.__youPlayerNavigateToHomeWithMiniVideo && window.__youPlayerNavigateToHomeWithMiniVideo();",
            null
        )
    }

    private fun triggerInAppMiniVideoAndNavigateBack() {
        val url = webView.url ?: currentPageUrl
        prefs.lastWatchUrl = url
        prefs.lastVideoTitle = currentVideoTitle
        prefs.lastChannelName = currentChannelName

        if (prefs.isKeepMiniBarOnBackEnabled) {
            isMiniBarDismissedManually = false
            showMiniPlayerBar()
            // 이전 영상 히스토리(webView.goBack)로 가지 않고 무조건 SPA 홈 화면('/')으로 직행하며 미니 영상+소리 유지!
            navigateSpaToHomeKeepingMiniVideo()
            scheduleBackgroundKeepAliveResumes()
        } else {
            webView.loadUrl(YOUTUBE_MOBILE_HOME)
        }
    }

    private fun showMiniPlayerBar() {
        if (isInPictureInPictureMode) return
        tvMiniTitle.text = currentVideoTitle.ifBlank { prefs.lastVideoTitle }
        tvMiniSubtitle.text = "${currentChannelName.ifBlank { prefs.lastChannelName }} · 미니 영상+소리 재생 중 (터치하여 확대)"
        updateMiniPlayerPlayIcon()
        miniPlayerBar.visibility = View.VISIBLE
    }

    private fun updateMiniPlayerPlayIcon() {
        val iconRes = if (isVideoPlaying) R.drawable.ic_pause else R.drawable.ic_play
        btnMiniPlayPause.setImageResource(iconRes)
    }

    private fun returnToActiveWatchVideo() {
        miniPlayerBar.visibility = View.GONE
        webView.evaluateJavascript(
            """
            (function() {
                window.__ypInAppMiniVideo = false;
                if (document.body) {
                    document.body.classList.remove('yp-inapp-mini-video');
                }
            })();
            """.trimIndent(),
            null
        )
        val prevUrl = getPreviousHistoryUrl()
        if (prevUrl != null && prevUrl.contains("/watch") && webView.canGoBack()) {
            // 홈 화면으로 SPA 전환하기 직전의 현재 영상(/watch) 화면으로 0초 만에 즉시 복귀
            webView.goBack()
        } else if (webView.canGoForward()) {
            webView.goForward()
        } else if (prefs.lastWatchUrl.isNotBlank()) {
            webView.loadUrl(prefs.lastWatchUrl)
        }
    }

    fun exitCustomFullscreen() {
        val view = customFullscreenView ?: return
        fullscreenContainer.removeView(view)
        fullscreenContainer.visibility = View.GONE
        customFullscreenView = null
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null

        setSystemBarsFullscreen(false)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }

    private fun setSystemBarsFullscreen(fullscreen: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val controller = window.insetsController ?: return
            if (fullscreen) {
                controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else {
                controller.show(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
            }
        } else {
            @Suppress("DEPRECATION")
            if (fullscreen) {
                window.decorView.systemUiVisibility = (
                        View.SYSTEM_UI_FLAG_FULLSCREEN
                                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                                or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        )
            } else {
                window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
            }
        }
    }

    /**
     * 핵심 과제 3: 홈 버튼 클릭 또는 앱 전환 시(onUserLeaveHint) 16:9 네이티브 PiP 모드 자동 진입
     */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val hasActiveMedia = isVideoPlaying ||
                isWatchPageActive ||
                (webView.url?.contains("/watch") == true) ||
                (miniPlayerBar.visibility == View.VISIBLE)

        if (prefs.isAutoPipEnabled && hasActiveMedia) {
            enterNativePipMode(autoTriggered = true)
        }
    }

    private fun enterNativePipMode(autoTriggered: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
                if (!autoTriggered) {
                    Toast.makeText(this, "이 기기는 PiP 모드를 지원하지 않습니다.", Toast.LENGTH_SHORT).show()
                }
                return
            }
            try {
                // PiP 진입 직전 WebView 포커스/가시성 보호 및 100vw x 100vh 전체화면 플레이어 고정 활성화
                webView.isInPipOrBackgroundMode = true
                webView.evaluateJavascript(
                    "window.__youPlayerSetPipMode && window.__youPlayerSetPipMode(true);",
                    null
                )
                val params = buildPipParams()
                enterPictureInPictureMode(params)
                scheduleBackgroundKeepAliveResumes()
            } catch (_: Exception) {
                if (!autoTriggered) {
                    Toast.makeText(this, "PiP 모드로 전환할 수 없습니다.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun buildPipParams(): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(16, 9))

        val actions = ArrayList<RemoteAction>()

        val rewindIntent = PendingIntent.getBroadcast(
            this,
            201,
            Intent(ACTION_PIP_CONTROL).apply {
                setPackage(packageName)
                putExtra(
                    PlaybackForegroundService.EXTRA_COMMAND,
                    PlaybackForegroundService.CMD_REWIND_10
                )
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        actions.add(
            RemoteAction(
                Icon.createWithResource(this, R.drawable.ic_back),
                "-10초",
                "10초 뒤로",
                rewindIntent
            )
        )

        val playPauseIntent = PendingIntent.getBroadcast(
            this,
            202,
            Intent(ACTION_PIP_CONTROL).apply {
                setPackage(packageName)
                putExtra(
                    PlaybackForegroundService.EXTRA_COMMAND,
                    PlaybackForegroundService.CMD_TOGGLE_PLAY
                )
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val playIcon = if (isVideoPlaying) R.drawable.ic_pause else R.drawable.ic_play
        val playTitle = if (isVideoPlaying) "일시정지" else "재생"
        actions.add(
            RemoteAction(
                Icon.createWithResource(this, playIcon),
                playTitle,
                playTitle,
                playPauseIntent
            )
        )

        val forwardIntent = PendingIntent.getBroadcast(
            this,
            203,
            Intent(ACTION_PIP_CONTROL).apply {
                setPackage(packageName)
                putExtra(
                    PlaybackForegroundService.EXTRA_COMMAND,
                    PlaybackForegroundService.CMD_FORWARD_10
                )
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        actions.add(
            RemoteAction(
                Icon.createWithResource(this, R.drawable.ic_play),
                "+10초",
                "10초 앞으로",
                forwardIntent
            )
        )

        builder.setActions(actions)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val activeMedia = isVideoPlaying || isWatchPageActive || (miniPlayerBar.visibility == View.VISIBLE)
            builder.setAutoEnterEnabled(prefs.isAutoPipEnabled && activeMedia)
            builder.setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        webView.isInPipOrBackgroundMode = isInPictureInPictureMode

        if (isInPictureInPictureMode) {
            // PiP 작은 팝업창에서는 상/하단 바를 모두 숨기고 영상을 100vw x 100vh로 고정해 멈춤 없이 재생
            topControlBar.visibility = View.GONE
            topDivider.visibility = View.GONE
            bottomDivider.visibility = View.GONE
            bottomControlBar.visibility = View.GONE
            miniPlayerBar.visibility = View.GONE
            settingsDialog?.dismiss()

            webView.evaluateJavascript(
                "window.__youPlayerSetPipMode && window.__youPlayerSetPipMode(true);",
                null
            )
            scheduleBackgroundKeepAliveResumes()
        } else {
            topControlBar.visibility = View.VISIBLE
            topDivider.visibility = View.VISIBLE
            bottomDivider.visibility = View.VISIBLE
            bottomControlBar.visibility = View.VISIBLE

            webView.evaluateJavascript(
                "window.__youPlayerSetPipMode && window.__youPlayerSetPipMode(false);",
                null
            )
            // 목록 탐색 상태에서 PiP로부터 복귀한 경우 미니바 다시 표시
            val onWatch = (webView.url ?: currentPageUrl).contains("/watch")
            if (!onWatch && isVideoPlaying && prefs.isKeepMiniBarOnBackEnabled && !isMiniBarDismissedManually) {
                showMiniPlayerBar()
            }
        }
    }

    /**
     * PiP 전환, 화면 꺼짐(Screen-Off), 뒤로가기 직후 OS/브라우저의 레이아웃 리사이즈로 인해
     * 비디오가 일시적으로 멈추더라도 즉시 재생을 복구하는 다중 타임아웃 가드
     */
    private fun scheduleBackgroundKeepAliveResumes() {
        val delays = longArrayOf(120L, 350L, 800L, 1500L)
        for (d in delays) {
            mainHandler.postDelayed({
                webView.evaluateJavascript(
                    "window.__youPlayerForceResumeIfAllowed && window.__youPlayerForceResumeIfAllowed();",
                    null
                )
            }, d)
        }
    }

    private fun injectMasterScripts() {
        val script = YouPlayerInjectScripts.buildMasterInjectionScript(
            adBlockEnabled = prefs.isAdBlockEnabled,
            hideShortsEnabled = prefs.isHideShortsEnabled,
            backgroundPlayEnabled = prefs.isBackgroundPlayEnabled
        )
        webView.evaluateJavascript(script, null)
    }

    private fun applyLiveConfigToWebView() {
        val js = """
            if (window.__youPlayerApplyConfig) {
                window.__youPlayerApplyConfig({
                    adBlock: ${prefs.isAdBlockEnabled},
                    hideShorts: ${prefs.isHideShortsEnabled},
                    bgPlay: ${prefs.isBackgroundPlayEnabled}
                });
            }
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    private fun refreshTopAndBottomStatusBadges() {
        if (prefs.isAdBlockEnabled) {
            val count = prefs.blockedAdsCount
            tvAdBlockBadge.text = if (count > 0) "광고차단 ON · $count" else "광고차단 ON"
            tvAdBlockBadge.setBackgroundResource(R.drawable.bg_chip_active)
            tvAdBlockBadge.setTextColor(Color.parseColor("#10B981"))
        } else {
            tvAdBlockBadge.text = "광고차단 OFF"
            tvAdBlockBadge.setBackgroundResource(R.drawable.bg_chip_inactive)
            tvAdBlockBadge.setTextColor(Color.parseColor("#94A3B8"))
        }

        if (prefs.isHideShortsEnabled) {
            btnQuickShortsToggle.text = "쇼츠숨김 ON"
            btnQuickShortsToggle.setBackgroundResource(R.drawable.bg_chip_active)
            btnQuickShortsToggle.setTextColor(Color.parseColor("#10B981"))
        } else {
            btnQuickShortsToggle.text = "쇼츠표시 중"
            btnQuickShortsToggle.setBackgroundResource(R.drawable.bg_chip_inactive)
            btnQuickShortsToggle.setTextColor(Color.parseColor("#94A3B8"))
        }

        if (prefs.isBackgroundPlayEnabled) {
            tvNavBgStatus.text = "백그라운드 ON"
            tvNavBgStatus.setTextColor(Color.parseColor("#10B981"))
        } else {
            tvNavBgStatus.text = "백그라운드 OFF"
            tvNavBgStatus.setTextColor(Color.parseColor("#94A3B8"))
        }
    }

    private fun showSettingsBottomSheet() {
        val dialog = BottomSheetDialog(this)
        val view = layoutInflater.inflate(R.layout.bottom_sheet_settings, null)
        dialog.setContentView(view)
        settingsDialog = dialog

        val tvSheetAdBlockStatus = view.findViewById<TextView>(R.id.tvSheetAdBlockStatus)
        val tvSheetAdBlockCount = view.findViewById<TextView>(R.id.tvSheetAdBlockCount)

        val switchAdBlock = view.findViewById<SwitchCompat>(R.id.switchAdBlock)
        val switchHideShorts = view.findViewById<SwitchCompat>(R.id.switchHideShorts)
        val switchBackgroundPlay = view.findViewById<SwitchCompat>(R.id.switchBackgroundPlay)
        val switchAutoPip = view.findViewById<SwitchCompat>(R.id.switchAutoPip)
        val switchKeepMiniBarOnBack = view.findViewById<SwitchCompat>(R.id.switchKeepMiniBarOnBack)

        fun updateSheetSummary() {
            tvSheetAdBlockStatus.text = if (prefs.isAdBlockEnabled) {
                "광고 0초 차단 엔진 활성화됨"
            } else {
                "광고 차단 엔진 일시 중지됨"
            }
            tvSheetAdBlockStatus.setTextColor(
                Color.parseColor(if (prefs.isAdBlockEnabled) "#10B981" else "#94A3B8")
            )
            tvSheetAdBlockCount.text = "누적 ${prefs.blockedAdsCount}건 차단"
        }

        updateSheetSummary()

        switchAdBlock.isChecked = prefs.isAdBlockEnabled
        switchHideShorts.isChecked = prefs.isHideShortsEnabled
        switchBackgroundPlay.isChecked = prefs.isBackgroundPlayEnabled
        switchAutoPip.isChecked = prefs.isAutoPipEnabled
        switchKeepMiniBarOnBack.isChecked = prefs.isKeepMiniBarOnBackEnabled

        switchAdBlock.setOnCheckedChangeListener { _, isChecked ->
            prefs.isAdBlockEnabled = isChecked
            applyLiveConfigToWebView()
            refreshTopAndBottomStatusBadges()
            updateSheetSummary()
        }

        switchHideShorts.setOnCheckedChangeListener { _, isChecked ->
            prefs.isHideShortsEnabled = isChecked
            applyLiveConfigToWebView()
            refreshTopAndBottomStatusBadges()
        }

        switchBackgroundPlay.setOnCheckedChangeListener { _, isChecked ->
            prefs.isBackgroundPlayEnabled = isChecked
            webView.allowBackgroundPlayback = isChecked
            applyLiveConfigToWebView()
            refreshTopAndBottomStatusBadges()
            syncForegroundPlaybackService()
        }

        switchAutoPip.setOnCheckedChangeListener { _, isChecked ->
            prefs.isAutoPipEnabled = isChecked
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                try {
                    setPictureInPictureParams(buildPipParams())
                } catch (_: Exception) {
                }
            }
        }

        switchKeepMiniBarOnBack.setOnCheckedChangeListener { _, isChecked ->
            prefs.isKeepMiniBarOnBackEnabled = isChecked
            if (!isChecked) {
                miniPlayerBar.visibility = View.GONE
                webView.evaluateJavascript(
                    "window.__youPlayerCloseMiniPlayer && window.__youPlayerCloseMiniPlayer();",
                    null
                )
            }
        }

        view.findViewById<ImageButton>(R.id.btnCloseSettings).setOnClickListener {
            dialog.dismiss()
        }

        view.findViewById<Button>(R.id.btnFlushCookies).setOnClickListener {
            syncCookiesImmediately()
            Toast.makeText(
                this,
                "구글/유튜브 로그인 쿠키가 영구 저장소에 즉시 동기화되었습니다.",
                Toast.LENGTH_SHORT
            ).show()
        }

        view.findViewById<Button>(R.id.btnEnterPipNow).setOnClickListener {
            dialog.dismiss()
            enterNativePipMode(autoTriggered = false)
        }

        view.findViewById<Button>(R.id.btnClearCacheOnly).setOnClickListener {
            webView.clearCache(true)
            syncCookiesImmediately()
            Toast.makeText(
                this,
                "로그인 세션을 유지한 채 임시 웹 캐시만 정리했습니다.",
                Toast.LENGTH_SHORT
            ).show()
        }

        view.findViewById<Button>(R.id.btnClearAllCookies).setOnClickListener {
            CookieManager.getInstance().removeAllCookies {
                CookieManager.getInstance().flush()
                webView.clearCache(true)
                webView.clearHistory()
                webView.loadUrl(YOUTUBE_MOBILE_HOME)
                Toast.makeText(
                    this,
                    "모든 쿠키와 세션 데이터가 초기화되었습니다.",
                    Toast.LENGTH_SHORT
                ).show()
            }
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun syncCookiesImmediately() {
        try {
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.flush()
        } catch (_: Exception) {
        }
    }

    private fun syncForegroundPlaybackService() {
        if (!prefs.isBackgroundPlayEnabled) {
            stopForegroundPlaybackService()
            return
        }

        if (isVideoPlaying || isWatchPageActive || miniPlayerBar.visibility == View.VISIBLE) {
            val serviceIntent = Intent(this, PlaybackForegroundService::class.java).apply {
                action = PlaybackForegroundService.ACTION_START_OR_UPDATE
                putExtra(PlaybackForegroundService.EXTRA_TITLE, currentVideoTitle)
                putExtra(PlaybackForegroundService.EXTRA_CHANNEL, currentChannelName)
                putExtra(PlaybackForegroundService.EXTRA_IS_PLAYING, isVideoPlaying)
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    ContextCompat.startForegroundService(this, serviceIntent)
                } else {
                    startService(serviceIntent)
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun stopForegroundPlaybackService() {
        try {
            val stopIntent = Intent(this, PlaybackForegroundService::class.java)
            stopService(stopIntent)
        } catch (_: Exception) {
        }
    }

    private fun handleExternalMediaCommand(cmd: String?) {
        when (cmd) {
            PlaybackForegroundService.CMD_TOGGLE_PLAY -> {
                webView.evaluateJavascript(
                    "window.__youPlayerTogglePlayPause && window.__youPlayerTogglePlayPause();",
                    { res ->
                        val nowPlaying = res?.contains("true") == true
                        isVideoPlaying = nowPlaying
                        updateMiniPlayerPlayIcon()
                        syncForegroundPlaybackService()
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            try {
                                setPictureInPictureParams(buildPipParams())
                            } catch (_: Exception) {
                            }
                        }
                    }
                )
            }
            PlaybackForegroundService.CMD_PAUSE_ONLY -> {
                webView.evaluateJavascript(
                    "(function(){ window.__ypExplicitUserPause = true; var v = document.querySelector('video'); if(v) v.pause(); })();",
                    null
                )
                isVideoPlaying = false
                updateMiniPlayerPlayIcon()
            }
            PlaybackForegroundService.CMD_REWIND_10 -> {
                webView.evaluateJavascript(
                    "window.__youPlayerSeekBy && window.__youPlayerSeekBy(-10);",
                    null
                )
            }
            PlaybackForegroundService.CMD_FORWARD_10 -> {
                webView.evaluateJavascript(
                    "window.__youPlayerSeekBy && window.__youPlayerSeekBy(10);",
                    null
                )
            }
        }
    }

    private fun registerMediaControlReceivers() {
        val filter = IntentFilter().apply {
            addAction(PlaybackForegroundService.BROADCAST_MEDIA_CONTROL)
            addAction(ACTION_PIP_CONTROL)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(mediaControlReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(mediaControlReceiver, filter)
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    REQ_POST_NOTIFICATIONS
                )
            }
        }
    }

    private fun extractSharedYoutubeUrl(intent: Intent?): String? {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return null
            val urlRegex = Regex("""https?://(www\.|m\.)?(youtube\.com|youtu\.be)/[^\s]+""")
            return urlRegex.find(sharedText)?.value
        }
        return null
    }

    override fun onPause() {
        syncCookiesImmediately()
        if (prefs.isBackgroundPlayEnabled || isInPictureInPictureMode) {
            webView.isInPipOrBackgroundMode = true
            webView.evaluateJavascript(
                "window.__youPlayerSetBackgroundState && window.__youPlayerSetBackgroundState(true);",
                null
            )
            scheduleBackgroundKeepAliveResumes()
        } else {
            webView.onPause()
        }
        super.onPause()
    }

    override fun onStop() {
        syncCookiesImmediately()
        if (prefs.isBackgroundPlayEnabled && (isVideoPlaying || isWatchPageActive || miniPlayerBar.visibility == View.VISIBLE)) {
            webView.isInPipOrBackgroundMode = true
            webView.evaluateJavascript(
                "window.__youPlayerSetBackgroundState && window.__youPlayerSetBackgroundState(true);",
                null
            )
            syncForegroundPlaybackService()
            scheduleBackgroundKeepAliveResumes()
        }
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
        if (!isInPictureInPictureMode) {
            webView.isInPipOrBackgroundMode = false
            webView.evaluateJavascript(
                "window.__youPlayerSetBackgroundState && window.__youPlayerSetBackgroundState(false);",
                null
            )
        }
        refreshTopAndBottomStatusBadges()
    }

    override fun onDestroy() {
        syncCookiesImmediately()
        mainHandler.removeCallbacksAndMessages(null)
        try {
            unregisterReceiver(mediaControlReceiver)
        } catch (_: Exception) {
        }
        stopForegroundPlaybackService()
        super.onDestroy()
    }

    /**
     * WebView 내부 JS 엔진과 네이티브 Kotlin UI 간의 실시간 양방향 브릿지
     */
    inner class YouPlayerJsBridge {

        @JavascriptInterface
        fun onAdBlocked() {
            val total = prefs.incrementBlockedAds()
            runOnUiThread {
                refreshTopAndBottomStatusBadges()
                settingsDialog?.findViewById<TextView>(R.id.tvSheetAdBlockCount)?.text =
                    "누적 ${total}건 차단"
            }
        }

        @JavascriptInterface
        fun onRequestReturnToWatch() {
            runOnUiThread {
                returnToActiveWatchVideo()
            }
        }

        @JavascriptInterface
        fun onPlaybackStateChanged(
            title: String,
            channel: String,
            url: String,
            playing: Boolean,
            watchPage: Boolean,
            currentTimeSec: Float
        ) {
            val stateChanged = (playing != isVideoPlaying) ||
                    (title.isNotBlank() && title != currentVideoTitle) ||
                    (watchPage != isWatchPageActive)

            // 목록 탐색 중에는 이전 영상 제목을 유지하고, /watch 페이지일 때만 새 제목으로 갱신
            if (watchPage && title.isNotBlank() && title != "YouTube") {
                currentVideoTitle = title
                prefs.lastVideoTitle = title
            }
            if (watchPage && channel.isNotBlank()) {
                currentChannelName = channel
                prefs.lastChannelName = channel
            }
            currentPageUrl = url
            isVideoPlaying = playing
            isWatchPageActive = watchPage

            if (watchPage) {
                prefs.lastWatchUrl = url
                prefs.lastWatchPositionSec = currentTimeSec
            }

            if (stateChanged) {
                runOnUiThread {
                    if (miniPlayerBar.visibility == View.VISIBLE) {
                        tvMiniTitle.text = currentVideoTitle
                        updateMiniPlayerPlayIcon()
                    }
                    if (!watchPage && playing && prefs.isKeepMiniBarOnBackEnabled && !isMiniBarDismissedManually && !isInPictureInPictureMode) {
                        showMiniPlayerBar()
                    }
                    syncForegroundPlaybackService()
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        try {
                            setPictureInPictureParams(buildPipParams())
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        }
    }

    companion object {
        private const val YOUTUBE_MOBILE_HOME = "https://m.youtube.com/"
        private const val ACTION_PIP_CONTROL = "com.youplayer.kr.action.PIP_CONTROL"
        private const val REQ_POST_NOTIFICATIONS = 1001
    }
}
