package com.youplayer.kr

import android.Manifest
import android.annotation.SuppressLint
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
import android.graphics.Outline
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.os.CountDownTimer
import android.os.Handler
import android.os.Looper
import android.util.Rational
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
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
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private enum class PlayerLayerState {
        HIDDEN,
        FULL_WATCH,
        MINI_FLOATING
    }

    private lateinit var prefs: PreferenceManager

    // 1계층: 홈 피드('/') · 검색('/results') · 채널 탐색 전용 WebView
    private lateinit var browseWebView: YouPlayerWebView

    // 2계층: 영상 재생('/watch') 전용 독립 컨테이너 & WebView
    private lateinit var stageContainer: FrameLayout
    private lateinit var playerCardContainer: FrameLayout
    private lateinit var playerWebView: YouPlayerWebView
    private lateinit var miniVideoDragOverlay: FrameLayout
    private lateinit var btnMiniCardClose: ImageButton

    private lateinit var webProgressBar: ProgressBar
    private lateinit var topControlBar: LinearLayout
    private lateinit var topDivider: View
    private lateinit var bottomDivider: View
    private lateinit var bottomControlBar: LinearLayout
    private lateinit var fullscreenContainer: FrameLayout

    private lateinit var tvAdBlockBadge: TextView
    private lateinit var btnQuickShortsToggle: TextView
    private lateinit var tvNavBgStatus: TextView

    // 하단 플로팅 미니바
    private lateinit var miniPlayerBar: LinearLayout
    private lateinit var tvMiniTitle: TextView
    private lateinit var tvMiniSubtitle: TextView
    private lateinit var btnMiniPlayPause: ImageButton
    private lateinit var btnMiniReturnVideo: TextView
    private lateinit var btnMiniClose: ImageButton

    // HTML5 전체화면(CustomView) 상태
    private var customFullscreenView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    // 플레이어 레이어 상태 및 드래그 위치 기억
    private var playerLayerState: PlayerLayerState = PlayerLayerState.HIDDEN
    private var savedMiniTranslationX: Float = 0f
    private var savedMiniTranslationY: Float = 0f

    // 현재 미디어 메타데이터
    private var currentVideoTitle: String = "YouPlayer 미디어"
    private var currentChannelName: String = "YouPlayer KR"
    private var currentWatchUrl: String = ""
    private var isVideoPlaying: Boolean = false
    private var lastBackPressedTime: Long = 0L

    // 취침 예약 타이머 (Sleep Timer)
    private var sleepCountDownTimer: CountDownTimer? = null
    private var sleepTimerRemainingMinutes: Int = 0

    private val mainHandler = Handler(Looper.getMainLooper())
    private var settingsDialog: BottomSheetDialog? = null

    private val mediaControlReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                PlaybackForegroundService.BROADCAST_MEDIA_CONTROL,
                ACTION_PIP_CONTROL -> {
                    val cmd = intent.getStringExtra(PlaybackForegroundService.EXTRA_COMMAND)
                    handleExternalMediaCommand(cmd)
                }
                Intent.ACTION_SCREEN_OFF -> {
                    if (prefs.isBackgroundPlayEnabled && playerLayerState != PlayerLayerState.HIDDEN) {
                        playerWebView.isInPipOrBackgroundMode = true
                        playerWebView.evaluateJavascript(
                            "window.__youPlayerSetBackgroundState && window.__youPlayerSetBackgroundState(true);",
                            null
                        )
                        scheduleBackgroundKeepAliveResumes()
                    }
                }
                Intent.ACTION_SCREEN_ON -> {
                    if (prefs.isBackgroundPlayEnabled && !isInPictureInPictureMode && playerLayerState != PlayerLayerState.HIDDEN) {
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
        setupDraggableMiniVideoOverlay()
        setupDualLayerWebViews()
        setupSmartBackButtonHandler()
        registerMediaControlReceivers()
        requestNotificationPermissionIfNeeded()

        // 1계층 탐색 뷰는 항상 유튜브 홈 피드를 유지
        browseWebView.loadUrl(YOUTUBE_MOBILE_HOME)

        // 외부 공유로 유튜브 영상 링크가 들어온 경우 2계층 플레이어 뷰에서 즉시 재생
        extractSharedYoutubeUrl(intent)?.let { sharedUrl ->
            if (sharedUrl.contains("/watch") || sharedUrl.contains("youtu.be")) {
                openVideoInPlayerLayer(sharedUrl)
            } else {
                browseWebView.loadUrl(sharedUrl)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractSharedYoutubeUrl(intent)?.let { sharedUrl ->
            if (sharedUrl.contains("/watch") || sharedUrl.contains("youtu.be")) {
                openVideoInPlayerLayer(sharedUrl)
            } else {
                browseWebView.loadUrl(sharedUrl)
            }
        }
    }

    private fun bindViews() {
        stageContainer = findViewById(R.id.stageContainer)
        browseWebView = findViewById(R.id.browseWebView)
        playerCardContainer = findViewById(R.id.playerCardContainer)
        playerWebView = findViewById(R.id.playerWebView)
        miniVideoDragOverlay = findViewById(R.id.miniVideoDragOverlay)
        btnMiniCardClose = findViewById(R.id.btnMiniCardClose)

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

        // 미니 영상 카드의 라운드 코너 클리핑 설정
        playerCardContainer.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val radius = if (playerLayerState == PlayerLayerState.MINI_FLOATING && !isInPictureInPictureMode) {
                    dpToPx(12).toFloat()
                } else {
                    0f
                }
                outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }
        playerCardContainer.clipToOutline = true

        refreshTopAndBottomStatusBadges()
    }

    private fun setupTopAndBottomControls() {
        // 상단 로고 클릭: 전체 영상 시청 중이면 미니 영상으로 축소하고 홈 피드 표시
        findViewById<View>(R.id.brandHeader).setOnClickListener {
            if (playerLayerState == PlayerLayerState.FULL_WATCH) {
                minimizePlayerToFloatingMiniMode()
            }
            browseWebView.loadUrl(YOUTUBE_MOBILE_HOME)
        }

        tvAdBlockBadge.setOnClickListener {
            showSettingsBottomSheet()
        }

        btnQuickShortsToggle.setOnClickListener {
            prefs.isHideShortsEnabled = !prefs.isHideShortsEnabled
            applyLiveConfigToBothWebViews()
            refreshTopAndBottomStatusBadges()
            val msg = if (prefs.isHideShortsEnabled) {
                "쇼츠(Shorts) 탭 및 선반이 화면에서 숨겨졌습니다."
            } else {
                "쇼츠(Shorts)가 다시 표시됩니다."
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }

        findViewById<ImageButton>(R.id.btnTopPip).setOnClickListener {
            enterNativePipMode(autoTriggered = false)
        }

        findViewById<ImageButton>(R.id.btnTopSettings).setOnClickListener {
            showSettingsBottomSheet()
        }

        // 미니바 및 미니카드 컨트롤러
        val expandClickListener = View.OnClickListener {
            expandPlayerToFullWatchMode()
        }
        findViewById<View>(R.id.miniPlayerInfoArea).setOnClickListener(expandClickListener)
        btnMiniReturnVideo.setOnClickListener(expandClickListener)

        btnMiniPlayPause.setOnClickListener {
            playerWebView.evaluateJavascript("window.__youPlayerTogglePlayPause && window.__youPlayerTogglePlayPause();") { result ->
                val nowPlaying = result?.contains("true") == true
                isVideoPlaying = nowPlaying
                updateMiniPlayerPlayIcon()
                syncForegroundPlaybackService()
            }
        }

        val closeMiniListener = View.OnClickListener {
            closePlayerLayerCompletely()
        }
        btnMiniClose.setOnClickListener(closeMiniListener)
        btnMiniCardClose.setOnClickListener(closeMiniListener)

        // 하단 바 컨트롤러
        findViewById<View>(R.id.navBtnBack).setOnClickListener {
            onBackPressedDispatcher.onBackPressed()
        }
        findViewById<View>(R.id.navBtnHome).setOnClickListener {
            if (playerLayerState == PlayerLayerState.FULL_WATCH) {
                minimizePlayerToFloatingMiniMode()
            }
            browseWebView.loadUrl(YOUTUBE_MOBILE_HOME)
        }
        findViewById<View>(R.id.navBtnBgPlay).setOnClickListener {
            prefs.isBackgroundPlayEnabled = !prefs.isBackgroundPlayEnabled
            playerWebView.allowBackgroundPlayback = prefs.isBackgroundPlayEnabled
            applyLiveConfigToBothWebViews()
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
            if (playerLayerState == PlayerLayerState.FULL_WATCH) {
                playerWebView.reload()
            } else {
                browseWebView.reload()
            }
        }
        findViewById<View>(R.id.navBtnSettings).setOnClickListener {
            showSettingsBottomSheet()
        }
    }

    /**
     * 미니 영상 팝업창을 손가락으로 자유롭게 드래그해서 위치를 옮기거나,
     * 한 번 탭하여 전체 영상 화면으로 즉시 확대하는 터치 핸들러
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun setupDraggableMiniVideoOverlay() {
        var startRawX = 0f
        var startRawY = 0f
        var initialTransX = 0f
        var initialTransY = 0f
        var isDragging = false
        val touchSlop = dpToPx(10)

        miniVideoDragOverlay.setOnTouchListener { _, event ->
            if (playerLayerState != PlayerLayerState.MINI_FLOATING) {
                return@setOnTouchListener false
            }

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startRawX = event.rawX
                    startRawY = event.rawY
                    initialTransX = playerCardContainer.translationX
                    initialTransY = playerCardContainer.translationY
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - startRawX
                    val dy = event.rawY - startRawY
                    if (!isDragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        isDragging = true
                    }
                    if (isDragging) {
                        val maxLeft = -(stageContainer.width - playerCardContainer.width - dpToPx(24)).toFloat().coerceAtLeast(0f)
                        val maxUp = -(stageContainer.height - playerCardContainer.height - dpToPx(84)).toFloat().coerceAtLeast(0f)

                        val newX = (initialTransX + dx).coerceIn(maxLeft, dpToPx(4).toFloat())
                        val newY = (initialTransY + dy).coerceIn(maxUp, dpToPx(4).toFloat())

                        playerCardContainer.translationX = newX
                        playerCardContainer.translationY = newY
                        savedMiniTranslationX = newX
                        savedMiniTranslationY = newY
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!isDragging) {
                        // 드래그가 아닌 단일 탭이면 즉시 큰 화면(/watch)으로 0초 확대!
                        expandPlayerToFullWatchMode()
                    }
                    true
                }
                else -> false
            }
        }
    }

    /**
     * 핵심 아키텍처:
     * - 1계층(browseWebView): 홈/검색/구독 탐색 전담 (미리보기 소리 차단 & 영상 클릭 시 2계층으로 즉시 전달)
     * - 2계층(playerWebView): 영상(/watch) 재생 전담 (뒤로가기 시 페이지 이동 없이 뷰 크기만 16:9 미니창으로 0초 축소)
     */
    private fun setupDualLayerWebViews() {
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(browseWebView, true)
        cookieManager.setAcceptThirdPartyCookies(playerWebView, true)
        cookieManager.flush()

        configureCommonWebSettings(browseWebView, allowBg = false)
        configureCommonWebSettings(playerWebView, allowBg = prefs.isBackgroundPlayEnabled)

        // 1계층 탐색 뷰 브릿지 & 클라이언트
        browseWebView.addJavascriptInterface(YouPlayerBrowseJsBridge(), "YouPlayerBrowseBridge")
        browseWebView.addJavascriptInterface(YouPlayerJsBridge(), "YouPlayerBridge")

        browseWebView.webViewClient = object : WebViewClient() {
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
                if (url.contains("/watch")) {
                    openVideoInPlayerLayer(url)
                    return true
                }
                return handleCustomSchemeUrl(view, url)
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                injectScriptsToWebView(browseWebView, isBrowseLayer = true)
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                // 만약 SPA pushState로 탐색 뷰가 /watch로 진입하려 하면 즉시 가로채서 2계층 플레이어 뷰에서 열고 탐색 뷰는 복귀!
                if (!url.isNullOrBlank() && url.contains("/watch")) {
                    openVideoInPlayerLayer(url)
                    if (browseWebView.canGoBack()) {
                        browseWebView.goBack()
                    } else {
                        browseWebView.loadUrl(YOUTUBE_MOBILE_HOME)
                    }
                    return
                }
                injectScriptsToWebView(browseWebView, isBrowseLayer = true)
                syncCookiesImmediately()
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                injectScriptsToWebView(browseWebView, isBrowseLayer = true)
                syncCookiesImmediately()
            }
        }

        browseWebView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (playerLayerState != PlayerLayerState.FULL_WATCH) {
                    updateProgressBar(newProgress)
                }
            }
        }

        // 2계층 플레이어 뷰 브릿지 & 클라이언트
        playerWebView.addJavascriptInterface(YouPlayerJsBridge(), "YouPlayerBridge")

        playerWebView.webViewClient = object : WebViewClient() {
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
                return handleCustomSchemeUrl(view, url)
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                url?.let { currentWatchUrl = it }
                injectScriptsToWebView(playerWebView, isBrowseLayer = false)
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                if (!url.isNullOrBlank()) {
                    // 만약 플레이어 뷰 안에서 사용자가 홈 아이콘이나 검색 결과로 이동한 경우, 미니 모드로 축소하고 탐색 뷰에 반영
                    if (!url.contains("/watch") && (url.contains("/results") || isCurrentlyOnHomeFeed(url))) {
                        if (url.contains("/results")) {
                            browseWebView.loadUrl(url)
                        }
                        if (playerLayerState == PlayerLayerState.FULL_WATCH && currentWatchUrl.isNotBlank()) {
                            playerWebView.goBack()
                            minimizePlayerToFloatingMiniMode()
                            return
                        }
                    } else if (url.contains("/watch")) {
                        currentWatchUrl = url
                        prefs.lastWatchUrl = url
                    }
                }
                injectScriptsToWebView(playerWebView, isBrowseLayer = false)
                syncCookiesImmediately()
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                injectScriptsToWebView(playerWebView, isBrowseLayer = false)
                syncCookiesImmediately()
            }
        }

        playerWebView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (playerLayerState == PlayerLayerState.FULL_WATCH) {
                    updateProgressBar(newProgress)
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

    private fun configureCommonWebSettings(wv: YouPlayerWebView, allowBg: Boolean) {
        wv.allowBackgroundPlayback = allowBg
        wv.setBackgroundColor(Color.BLACK)
        wv.settings.apply {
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
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(false)
            userAgentString = YouPlayerWebView.buildStandardChromeUserAgent(this@MainActivity)
        }
    }

    private fun handleCustomSchemeUrl(view: WebView?, url: String): Boolean {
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

    private fun updateProgressBar(newProgress: Int) {
        if (newProgress in 1..99) {
            webProgressBar.visibility = View.VISIBLE
            webProgressBar.progress = newProgress
        } else {
            webProgressBar.visibility = View.GONE
        }
    }

    /**
     * 1계층 탐색 뷰에서 영상을 클릭했을 때 2계층(playerWebView)을 전체 화면으로 올리고 영상을 재생합니다.
     */
    private fun openVideoInPlayerLayer(watchUrl: String) {
        val normalizedUrl = if (watchUrl.startsWith("/")) {
            "https://m.youtube.com$watchUrl"
        } else {
            watchUrl
        }
        val isSameVideoAlreadyLoaded = (normalizedUrl == currentWatchUrl) && (playerLayerState != PlayerLayerState.HIDDEN)

        currentWatchUrl = normalizedUrl
        prefs.lastWatchUrl = normalizedUrl

        // 1계층 탐색 뷰의 미리보기 비디오가 혹시 켜져 있다면 즉시 정지
        browseWebView.evaluateJavascript(
            "(function(){ var vs = document.querySelectorAll('video'); for(var i=0;i<vs.length;i++){ vs[i].muted=true; vs[i].pause(); } })();",
            null
        )

        expandPlayerToFullWatchMode()
        if (!isSameVideoAlreadyLoaded) {
            playerWebView.loadUrl(normalizedUrl)
        } else {
            playerWebView.evaluateJavascript(
                "window.__youPlayerForceResumeIfAllowed && window.__youPlayerForceResumeIfAllowed();",
                null
            )
        }
    }

    /**
     * 2계층 플레이어를 전체 시청 모드(MATCH_PARENT x MATCH_PARENT)로 전환
     */
    private fun expandPlayerToFullWatchMode() {
        playerLayerState = PlayerLayerState.FULL_WATCH
        playerCardContainer.visibility = View.VISIBLE
        miniVideoDragOverlay.visibility = View.GONE
        miniPlayerBar.visibility = View.GONE

        val params = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        playerCardContainer.layoutParams = params
        playerCardContainer.translationX = 0f
        playerCardContainer.translationY = 0f
        playerCardContainer.setBackgroundColor(Color.BLACK)
        playerCardContainer.invalidateOutline()

        playerWebView.evaluateJavascript(
            "window.__youPlayerSetMiniCardMode && window.__youPlayerSetMiniCardMode(false);",
            null
        )
    }

    /**
     * 2계층 플레이어를 페이지 이동 없이 우측 하단 16:9 플로팅 미니 영상창(196dp x 110dp)으로 0.00초 즉시 축소!
     * -> 페이지를 이동하지 않으므로 뒤로가기 시 0.1초의 멈춤도 발생하지 않으며,
     *    배경의 1계층(browseWebView) 홈 화면이 즉시 나타나 동시에 다른 영상을 스크롤·검색할 수 있습니다!
     */
    private fun minimizePlayerToFloatingMiniMode() {
        if (!prefs.isKeepMiniBarOnBackEnabled) {
            closePlayerLayerCompletely()
            return
        }

        playerLayerState = PlayerLayerState.MINI_FLOATING
        playerCardContainer.visibility = View.VISIBLE
        miniVideoDragOverlay.visibility = View.VISIBLE

        val widthPx = dpToPx(196)
        val heightPx = dpToPx(110)
        val params = FrameLayout.LayoutParams(widthPx, heightPx).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            marginEnd = dpToPx(12)
            bottomMargin = dpToPx(70)
        }
        playerCardContainer.layoutParams = params
        playerCardContainer.translationX = savedMiniTranslationX
        playerCardContainer.translationY = savedMiniTranslationY
        playerCardContainer.setBackgroundResource(R.drawable.bg_mini_player)
        playerCardContainer.invalidateOutline()

        // 플레이어 뷰 내부를 100vw x 100vh 순수 비디오 모드로 전환하여 16:9 미니창에 영상만 꽉 차게 표시
        playerWebView.evaluateJavascript(
            "window.__youPlayerSetMiniCardMode && window.__youPlayerSetMiniCardMode(true);",
            null
        )
        showMiniPlayerBar()
        scheduleBackgroundKeepAliveResumes()
    }

    private fun closePlayerLayerCompletely() {
        playerLayerState = PlayerLayerState.HIDDEN
        miniPlayerBar.visibility = View.GONE
        miniVideoDragOverlay.visibility = View.GONE
        playerCardContainer.visibility = View.GONE
        playerWebView.evaluateJavascript(
            "window.__youPlayerStopAndPause && window.__youPlayerStopAndPause();",
            null
        )
        isVideoPlaying = false
        stopForegroundPlaybackService()
    }

    /**
     * 스마트 뒤로가기 핸들러:
     * 1) 전체화면 시청 중 -> 전체화면만 해제
     * 2) 2계층 영상 전체 시청(FULL_WATCH) 중 -> 이전 영상으로 가지 않고 0.00초 만에 미니 영상으로 축소 + 1계층 홈 화면 노출!
     * 3) 1계층 탐색 뷰가 검색 결과(/results) 등 서브 페이지일 때 -> 1계층 탐색 뷰를 홈 화면(/)으로 이동 (미니 영상은 그대로 재생 유지!)
     * 4) 1계층 홈 화면에서 2초 내 2회 클릭 시 앱 종료
     */
    private fun setupSmartBackButtonHandler() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // 1순위: 전체화면 시청 중이면 전체화면만 해제
                if (customFullscreenView != null) {
                    exitCustomFullscreen()
                    return
                }

                // 2순위: 2계층 플레이어가 전체 화면(FULL_WATCH)일 때 뒤로가기를 누르면
                //        여러 영상을 봤거나 재생목록이더라도 이전 영상으로 돌아가지 않고 즉시 미니 영상으로 축소 + 홈 화면 노출!
                if (playerLayerState == PlayerLayerState.FULL_WATCH) {
                    minimizePlayerToFloatingMiniMode()
                    // 배경의 1계층 탐색 뷰가 만약 홈 화면이 아니면 홈 화면으로 깔끔하게 정렬
                    val browseUrl = browseWebView.url ?: YOUTUBE_MOBILE_HOME
                    if (!isCurrentlyOnHomeFeed(browseUrl)) {
                        browseWebView.loadUrl(YOUTUBE_MOBILE_HOME)
                    }
                    return
                }

                // 3순위: 1계층 탐색 뷰에서 검색 결과나 서브 페이지에 있는 경우 홈 피드로 이동
                val browseUrl = browseWebView.url ?: YOUTUBE_MOBILE_HOME
                if (!isCurrentlyOnHomeFeed(browseUrl)) {
                    if (browseWebView.canGoBack()) {
                        browseWebView.goBack()
                    } else {
                        browseWebView.loadUrl(YOUTUBE_MOBILE_HOME)
                    }
                    return
                }

                // 4순위: 이미 홈 화면(/)에 있는 경우 -> 2초 내 2회 클릭 시 종료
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

    private fun showMiniPlayerBar() {
        if (isInPictureInPictureMode) return
        tvMiniTitle.text = currentVideoTitle.ifBlank { prefs.lastVideoTitle }
        tvMiniSubtitle.text = "${currentChannelName.ifBlank { prefs.lastChannelName }} · 미니창 드래그 이동 · 탭하여 확대"
        updateMiniPlayerPlayIcon()
        miniPlayerBar.visibility = View.VISIBLE
    }

    private fun updateMiniPlayerPlayIcon() {
        val iconRes = if (isVideoPlaying) R.drawable.ic_pause else R.drawable.ic_play
        btnMiniPlayPause.setImageResource(iconRes)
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
     * 홈 버튼 클릭 또는 다른 앱 전환 시(onUserLeaveHint) 16:9 시스템 PiP 모드 자동 진입
     */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val hasActiveMedia = (playerLayerState != PlayerLayerState.HIDDEN) &&
                (isVideoPlaying || currentWatchUrl.isNotBlank())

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
            if (playerLayerState == PlayerLayerState.HIDDEN) {
                if (!autoTriggered) {
                    Toast.makeText(this, "먼저 재생할 영상을 선택해 주세요.", Toast.LENGTH_SHORT).show()
                }
                return
            }
            try {
                playerWebView.isInPipOrBackgroundMode = true
                playerWebView.evaluateJavascript(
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
            val activeMedia = (playerLayerState != PlayerLayerState.HIDDEN) && isVideoPlaying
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
        playerWebView.isInPipOrBackgroundMode = isInPictureInPictureMode

        if (isInPictureInPictureMode) {
            // 시스템 PiP 팝업창에서는 playerCardContainer가 창 전체를 꽉 채우도록 전환
            topControlBar.visibility = View.GONE
            topDivider.visibility = View.GONE
            bottomDivider.visibility = View.GONE
            bottomControlBar.visibility = View.GONE
            miniPlayerBar.visibility = View.GONE
            miniVideoDragOverlay.visibility = View.GONE
            settingsDialog?.dismiss()

            playerCardContainer.visibility = View.VISIBLE
            playerCardContainer.layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            playerCardContainer.translationX = 0f
            playerCardContainer.translationY = 0f
            playerCardContainer.setBackgroundColor(Color.BLACK)
            playerCardContainer.invalidateOutline()

            playerWebView.evaluateJavascript(
                "window.__youPlayerSetPipMode && window.__youPlayerSetPipMode(true);",
                null
            )
            scheduleBackgroundKeepAliveResumes()
        } else {
            topControlBar.visibility = View.VISIBLE
            topDivider.visibility = View.VISIBLE
            bottomDivider.visibility = View.VISIBLE
            bottomControlBar.visibility = View.VISIBLE

            playerWebView.evaluateJavascript(
                "window.__youPlayerSetPipMode && window.__youPlayerSetPipMode(false);",
                null
            )

            // 시스템 PiP 진입 전 상태(전체 시청 또는 앱 내 미니 영상)로 복원
            if (playerLayerState == PlayerLayerState.MINI_FLOATING) {
                minimizePlayerToFloatingMiniMode()
            } else if (playerLayerState == PlayerLayerState.FULL_WATCH) {
                expandPlayerToFullWatchMode()
            }
        }
    }

    private fun scheduleBackgroundKeepAliveResumes() {
        val delays = longArrayOf(100L, 320L, 750L, 1400L)
        for (d in delays) {
            mainHandler.postDelayed({
                playerWebView.evaluateJavascript(
                    "window.__youPlayerForceResumeIfAllowed && window.__youPlayerForceResumeIfAllowed();",
                    null
                )
            }, d)
        }
    }

    private fun injectScriptsToWebView(wv: YouPlayerWebView, isBrowseLayer: Boolean) {
        val script = YouPlayerInjectScripts.buildMasterInjectionScript(
            isBrowseLayer = isBrowseLayer,
            adBlockEnabled = prefs.isAdBlockEnabled,
            hideShortsEnabled = prefs.isHideShortsEnabled,
            backgroundPlayEnabled = prefs.isBackgroundPlayEnabled,
            autoHighQualityEnabled = prefs.isAutoHighQualityEnabled,
            longPress2xEnabled = prefs.isLongPress2xEnabled,
            hideEndScreenEnabled = prefs.isHideEndScreenEnabled
        )
        wv.evaluateJavascript(script, null)
    }

    private fun applyLiveConfigToBothWebViews() {
        val js = """
            if (window.__youPlayerApplyConfig) {
                window.__youPlayerApplyConfig({
                    adBlock: ${prefs.isAdBlockEnabled},
                    hideShorts: ${prefs.isHideShortsEnabled},
                    bgPlay: ${prefs.isBackgroundPlayEnabled},
                    autoHighQuality: ${prefs.isAutoHighQualityEnabled},
                    longPress2x: ${prefs.isLongPress2xEnabled},
                    hideEndScreen: ${prefs.isHideEndScreenEnabled}
                });
            }
        """.trimIndent()
        browseWebView.evaluateJavascript(js, null)
        playerWebView.evaluateJavascript(js, null)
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

    /**
     * 취침 예약 타이머 (Sleep Timer) 설정 및 카운트다운
     */
    private fun startOrCancelSleepTimer(minutes: Int, statusTextView: TextView? = null) {
        sleepCountDownTimer?.cancel()
        sleepCountDownTimer = null
        sleepTimerRemainingMinutes = minutes

        if (minutes <= 0) {
            statusTextView?.text = "사용 안 함"
            Toast.makeText(this, "취침 예약 타이머가 해제되었습니다.", Toast.LENGTH_SHORT).show()
            return
        }

        statusTextView?.text = "${minutes}분 후 자동 정지"
        Toast.makeText(this, "${minutes}분 후 영상 및 백그라운드 재생이 자동으로 종료됩니다.", Toast.LENGTH_SHORT).show()

        val totalMillis = minutes * 60 * 1000L
        sleepCountDownTimer = object : CountDownTimer(totalMillis, 30_000L) {
            override fun onTick(millisUntilFinished: Long) {
                val remainMin = ((millisUntilFinished + 59_999L) / 60_000L).toInt()
                sleepTimerRemainingMinutes = remainMin
                settingsDialog?.findViewById<TextView>(R.id.tvSleepTimerStatus)?.text =
                    "${remainMin}분 남음"
            }

            override fun onFinish() {
                sleepTimerRemainingMinutes = 0
                settingsDialog?.findViewById<TextView>(R.id.tvSleepTimerStatus)?.text = "사용 안 함"
                playerWebView.evaluateJavascript(
                    "window.__youPlayerStopAndPause && window.__youPlayerStopAndPause();",
                    null
                )
                isVideoPlaying = false
                updateMiniPlayerPlayIcon()
                stopForegroundPlaybackService()
                Toast.makeText(
                    this@MainActivity,
                    "취침 예약 타이머가 종료되어 재생을 멈추었습니다.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }.start()
    }

    private fun showSettingsBottomSheet() {
        val dialog = BottomSheetDialog(this)
        val view = layoutInflater.inflate(R.layout.bottom_sheet_settings, null)
        dialog.setContentView(view)
        settingsDialog = dialog

        val tvSheetAdBlockStatus = view.findViewById<TextView>(R.id.tvSheetAdBlockStatus)
        val tvSheetAdBlockCount = view.findViewById<TextView>(R.id.tvSheetAdBlockCount)
        val tvSleepTimerStatus = view.findViewById<TextView>(R.id.tvSleepTimerStatus)

        val switchAdBlock = view.findViewById<SwitchCompat>(R.id.switchAdBlock)
        val switchHideShorts = view.findViewById<SwitchCompat>(R.id.switchHideShorts)
        val switchKeepMiniBarOnBack = view.findViewById<SwitchCompat>(R.id.switchKeepMiniBarOnBack)
        val switchAutoHighQuality = view.findViewById<SwitchCompat>(R.id.switchAutoHighQuality)
        val switchLongPress2x = view.findViewById<SwitchCompat>(R.id.switchLongPress2x)
        val switchBackgroundPlay = view.findViewById<SwitchCompat>(R.id.switchBackgroundPlay)
        val switchAutoPip = view.findViewById<SwitchCompat>(R.id.switchAutoPip)

        fun updateSheetSummary() {
            tvSheetAdBlockStatus.text = if (prefs.isAdBlockEnabled) {
                "광고 0초 차단 & 자동멈춤 해제 활성"
            } else {
                "광고 차단 엔진 일시 중지됨"
            }
            tvSheetAdBlockStatus.setTextColor(
                Color.parseColor(if (prefs.isAdBlockEnabled) "#10B981" else "#94A3B8")
            )
            tvSheetAdBlockCount.text = "누적 ${prefs.blockedAdsCount}건 차단"
            tvSleepTimerStatus.text = if (sleepTimerRemainingMinutes > 0) {
                "${sleepTimerRemainingMinutes}분 남음"
            } else {
                "사용 안 함"
            }
        }

        updateSheetSummary()

        // 취침 타이머 버튼 연동
        view.findViewById<Button>(R.id.btnTimerOff).setOnClickListener {
            startOrCancelSleepTimer(0, tvSleepTimerStatus)
        }
        view.findViewById<Button>(R.id.btnTimer15).setOnClickListener {
            startOrCancelSleepTimer(15, tvSleepTimerStatus)
        }
        view.findViewById<Button>(R.id.btnTimer30).setOnClickListener {
            startOrCancelSleepTimer(30, tvSleepTimerStatus)
        }
        view.findViewById<Button>(R.id.btnTimer60).setOnClickListener {
            startOrCancelSleepTimer(60, tvSleepTimerStatus)
        }

        switchAdBlock.isChecked = prefs.isAdBlockEnabled
        switchHideShorts.isChecked = prefs.isHideShortsEnabled
        switchKeepMiniBarOnBack.isChecked = prefs.isKeepMiniBarOnBackEnabled
        switchAutoHighQuality.isChecked = prefs.isAutoHighQualityEnabled
        switchLongPress2x.isChecked = prefs.isLongPress2xEnabled
        switchBackgroundPlay.isChecked = prefs.isBackgroundPlayEnabled
        switchAutoPip.isChecked = prefs.isAutoPipEnabled

        switchAdBlock.setOnCheckedChangeListener { _, isChecked ->
            prefs.isAdBlockEnabled = isChecked
            applyLiveConfigToBothWebViews()
            refreshTopAndBottomStatusBadges()
            updateSheetSummary()
        }

        switchHideShorts.setOnCheckedChangeListener { _, isChecked ->
            prefs.isHideShortsEnabled = isChecked
            applyLiveConfigToBothWebViews()
            refreshTopAndBottomStatusBadges()
        }

        switchKeepMiniBarOnBack.setOnCheckedChangeListener { _, isChecked ->
            prefs.isKeepMiniBarOnBackEnabled = isChecked
            if (!isChecked && playerLayerState == PlayerLayerState.MINI_FLOATING) {
                closePlayerLayerCompletely()
            }
        }

        switchAutoHighQuality.setOnCheckedChangeListener { _, isChecked ->
            prefs.isAutoHighQualityEnabled = isChecked
            applyLiveConfigToBothWebViews()
        }

        switchLongPress2x.setOnCheckedChangeListener { _, isChecked ->
            prefs.isLongPress2xEnabled = isChecked
            prefs.isHideEndScreenEnabled = isChecked
            applyLiveConfigToBothWebViews()
        }

        switchBackgroundPlay.setOnCheckedChangeListener { _, isChecked ->
            prefs.isBackgroundPlayEnabled = isChecked
            playerWebView.allowBackgroundPlayback = isChecked
            applyLiveConfigToBothWebViews()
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
            browseWebView.clearCache(true)
            playerWebView.clearCache(true)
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
                closePlayerLayerCompletely()
                browseWebView.clearCache(true)
                browseWebView.clearHistory()
                browseWebView.loadUrl(YOUTUBE_MOBILE_HOME)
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
        if (!prefs.isBackgroundPlayEnabled || playerLayerState == PlayerLayerState.HIDDEN) {
            stopForegroundPlaybackService()
            return
        }

        if (isVideoPlaying || playerLayerState != PlayerLayerState.HIDDEN) {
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
                playerWebView.evaluateJavascript(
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
                playerWebView.evaluateJavascript(
                    "window.__youPlayerStopAndPause && window.__youPlayerStopAndPause();",
                    null
                )
                isVideoPlaying = false
                updateMiniPlayerPlayIcon()
            }
            PlaybackForegroundService.CMD_REWIND_10 -> {
                playerWebView.evaluateJavascript(
                    "window.__youPlayerSeekBy && window.__youPlayerSeekBy(-10);",
                    null
                )
            }
            PlaybackForegroundService.CMD_FORWARD_10 -> {
                playerWebView.evaluateJavascript(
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

    private fun dpToPx(dp: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    override fun onPause() {
        syncCookiesImmediately()
        if (prefs.isBackgroundPlayEnabled || isInPictureInPictureMode) {
            playerWebView.isInPipOrBackgroundMode = true
            playerWebView.evaluateJavascript(
                "window.__youPlayerSetBackgroundState && window.__youPlayerSetBackgroundState(true);",
                null
            )
            scheduleBackgroundKeepAliveResumes()
        } else {
            playerWebView.onPause()
        }
        super.onPause()
    }

    override fun onStop() {
        syncCookiesImmediately()
        if (prefs.isBackgroundPlayEnabled && playerLayerState != PlayerLayerState.HIDDEN) {
            playerWebView.isInPipOrBackgroundMode = true
            playerWebView.evaluateJavascript(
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
        browseWebView.onResume()
        playerWebView.onResume()
        if (!isInPictureInPictureMode) {
            playerWebView.isInPipOrBackgroundMode = false
            playerWebView.evaluateJavascript(
                "window.__youPlayerSetBackgroundState && window.__youPlayerSetBackgroundState(false);",
                null
            )
        }
        refreshTopAndBottomStatusBadges()
    }

    override fun onDestroy() {
        syncCookiesImmediately()
        sleepCountDownTimer?.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        try {
            unregisterReceiver(mediaControlReceiver)
        } catch (_: Exception) {
        }
        stopForegroundPlaybackService()
        super.onDestroy()
    }

    /**
     * 1계층 탐색 뷰(browseWebView)에서 영상 클릭 시 호출되는 브릿지
     */
    inner class YouPlayerBrowseJsBridge {
        @JavascriptInterface
        fun onVideoSelected(watchUrl: String) {
            if (watchUrl.isBlank()) return
            runOnUiThread {
                openVideoInPlayerLayer(watchUrl)
            }
        }
    }

    /**
     * 2계층 플레이어 뷰(playerWebView)와 네이티브 UI 간의 실시간 브릿지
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
                expandPlayerToFullWatchMode()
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
                    (title.isNotBlank() && title != currentVideoTitle)

            if (title.isNotBlank() && title != "YouTube") {
                currentVideoTitle = title
                prefs.lastVideoTitle = title
            }
            if (channel.isNotBlank()) {
                currentChannelName = channel
                prefs.lastChannelName = channel
            }
            if (url.contains("/watch")) {
                currentWatchUrl = url
                prefs.lastWatchUrl = url
                prefs.lastWatchPositionSec = currentTimeSec
            }
            isVideoPlaying = playing

            if (stateChanged) {
                runOnUiThread {
                    if (miniPlayerBar.visibility == View.VISIBLE) {
                        tvMiniTitle.text = currentVideoTitle
                        updateMiniPlayerPlayIcon()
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
