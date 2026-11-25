package com.youplayer.kr

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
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
import android.view.animation.DecelerateInterpolator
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
import com.youplayer.kr.ui.SwipeDownPlayerContainer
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

    // 2계층: 영상 재생('/watch') 전용 스와이프 다운 모핑 컨테이너 & WebView
    private lateinit var stageContainer: FrameLayout
    private lateinit var playerCardContainer: SwipeDownPlayerContainer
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

    // 플레이어 레이어 상태, 무리사이즈 모핑 진행률(0.0f=전체화면, 1.0f=미니화면) 및 드래그 오프셋 기억
    private var playerLayerState: PlayerLayerState = PlayerLayerState.HIDDEN
    private var currentMorphProgress: Float = 0f
    private var currentMorphClipBottomPx: Int = 0
    private var currentMorphCornerRadiusPx: Float = 0f
    private var activeMorphAnimator: ValueAnimator? = null
    private var savedMiniOffsetX: Float = 0f
    private var savedMiniOffsetY: Float = 0f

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
                        if (isVideoPlaying) {
                            scheduleBackgroundKeepAliveResumes()
                        }
                    }
                }
                Intent.ACTION_SCREEN_ON -> {
                    if (prefs.isBackgroundPlayEnabled && !isInPictureInPictureMode && playerLayerState != PlayerLayerState.HIDDEN && isVideoPlaying) {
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
        setupSwipeDownToMinimizeAndDraggableMiniOverlay()
        setupDualLayerWebViews()
        setupSmartBackButtonHandler()
        registerMediaControlReceivers()
        requestNotificationPermissionIfNeeded()

        browseWebView.loadUrl(YOUTUBE_MOBILE_HOME)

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

        playerCardContainer.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                if (isInPictureInPictureMode || currentMorphProgress <= 0.001f) {
                    outline.setRect(0, 0, view.width, view.height)
                } else {
                    val clipBottom = currentMorphClipBottomPx.coerceIn(1, view.height.coerceAtLeast(1))
                    outline.setRoundRect(0, 0, view.width, clipBottom, currentMorphCornerRadiusPx)
                }
            }
        }
        playerCardContainer.clipToOutline = true

        refreshTopAndBottomStatusBadges()
    }

    private fun setupTopAndBottomControls() {
        findViewById<View>(R.id.brandHeader).setOnClickListener {
            if (playerLayerState == PlayerLayerState.FULL_WATCH) {
                animateMinimizeToFloatingMiniMode(fromProgress = 0f)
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

        val expandClickListener = View.OnClickListener {
            expandPlayerToFullWatchMode(animate = true)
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

        findViewById<View>(R.id.navBtnBack).setOnClickListener {
            onBackPressedDispatcher.onBackPressed()
        }
        findViewById<View>(R.id.navBtnHome).setOnClickListener {
            if (playerLayerState == PlayerLayerState.FULL_WATCH) {
                animateMinimizeToFloatingMiniMode(fromProgress = 0f)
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
     * 1) 세로 전체 시청 모드(FULL_WATCH): 상단 영상 영역을 잡고 아래로 끌어내리면 손가락을 따라
     *    실시간으로 창이 줄어들며 뒤쪽 홈 화면(browseWebView)이 드러나는 60~120fps 모핑 애니메이션
     * 2) 미니 영상 모드(MINI_FLOATING): 미니창을 화면 어디로든 드래그해 이동하거나 한 번 탭해 즉시 확대
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun setupSwipeDownToMinimizeAndDraggableMiniOverlay() {
        // (A) 전체 시청 화면에서 상단 영상을 아래로 끌어내리는 실시간 스와이프 모핑 콜백
        playerCardContainer.onSwipeProgressChanged = { progress, _ ->
            activeMorphAnimator?.cancel()
            if (progress > 0.01f) {
                playerWebView.evaluateJavascript(
                    "window.__youPlayerSetMiniCardMode && window.__youPlayerSetMiniCardMode(true);",
                    null
                )
            }
            applySwipeMorphTransform(progress)
        }

        playerCardContainer.onSwipeReleased = { shouldMinimize, currentProgress ->
            if (shouldMinimize) {
                animateMinimizeToFloatingMiniMode(fromProgress = currentProgress)
            } else {
                animateRestoreToFullWatchMode(fromProgress = currentProgress)
            }
        }

        // (B) 축소된 미니 영상창을 자유롭게 드래그 이동하거나 탭해서 다시 확대하는 오버레이 터치 핸들러
        var startRawX = 0f
        var startRawY = 0f
        var initialOffsetX = 0f
        var initialOffsetY = 0f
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
                    initialOffsetX = savedMiniOffsetX
                    initialOffsetY = savedMiniOffsetY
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
                        savedMiniOffsetX = initialOffsetX + dx
                        savedMiniOffsetY = initialOffsetY + dy
                        applySwipeMorphTransform(1.0f)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!isDragging) {
                        expandPlayerToFullWatchMode(animate = true)
                    }
                    true
                }
                else -> false
            }
        }
    }

    /**
     * [핵심 v6 무리사이즈 모핑 엔진]
     * WebView의 LayoutParams(화면 가로/세로 해상도)를 1픽셀도 변경하지 않고(MATCH_PARENT 고정),
     * 상단 16:9 비디오 박스(0..videoBoxH)만 Outline 클리핑 + pivot(0,0) 기준 Scale/Translation으로 축소합니다.
     * -> 미니 화면으로 갔다가 다시 큰 화면으로 돌아와도 WebView 리플로우나 작은 비율 고착 버그가 절대 발생하지 않습니다!
     */
    private fun applySwipeMorphTransform(progress: Float) {
        val p = progress.coerceIn(0f, 1f)
        currentMorphProgress = p

        val stageW = stageContainer.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val stageH = stageContainer.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val videoBoxH = (stageW * 9f / 16f).toInt().coerceAtLeast(1)

        val miniWidthPx = dpToPx(196).toFloat()
        val miniScale = (miniWidthPx / stageW.toFloat()).coerceIn(0.32f, 0.75f)
        val miniHeightPx = videoBoxH * miniScale

        val defaultMiniLeft = stageW - miniWidthPx - dpToPx(12)
        val defaultMiniTop = stageH - miniHeightPx - dpToPx(70)

        val minLeft = dpToPx(8).toFloat()
        val maxLeft = (stageW - miniWidthPx - dpToPx(8)).coerceAtLeast(minLeft)
        val minTop = dpToPx(8).toFloat()
        val maxTop = (stageH - miniHeightPx - dpToPx(64)).coerceAtLeast(minTop)

        val targetMiniLeft = (defaultMiniLeft + savedMiniOffsetX).coerceIn(minLeft, maxLeft)
        val targetMiniTop = (defaultMiniTop + savedMiniOffsetY).coerceIn(minTop, maxTop)

        // 드래그 오프셋이 화면 밖으로 누적되지 않도록 정규화
        savedMiniOffsetX = targetMiniLeft - defaultMiniLeft
        savedMiniOffsetY = targetMiniTop - defaultMiniTop

        playerCardContainer.pivotX = 0f
        playerCardContainer.pivotY = 0f

        val scale = 1.0f - ((1.0f - miniScale) * p)
        playerCardContainer.scaleX = scale
        playerCardContainer.scaleY = scale
        playerCardContainer.translationX = targetMiniLeft * p
        playerCardContainer.translationY = targetMiniTop * p

        currentMorphClipBottomPx = (stageH - ((stageH - videoBoxH) * p)).toInt()
        currentMorphCornerRadiusPx = (dpToPx(22) * p)
        playerCardContainer.invalidateOutline()
    }

    private fun resetMorphTransform() {
        applySwipeMorphTransform(0f)
    }

    private fun animateMinimizeToFloatingMiniMode(fromProgress: Float = 0f) {
        if (!prefs.isKeepMiniBarOnBackEnabled) {
            closePlayerLayerCompletely()
            return
        }
        activeMorphAnimator?.cancel()
        playerCardContainer.isSwipeDownEnabled = false
        playerWebView.evaluateJavascript(
            "window.__youPlayerSetMiniCardMode && window.__youPlayerSetMiniCardMode(true);",
            null
        )

        val startP = fromProgress.coerceIn(0f, 0.99f)
        activeMorphAnimator = ValueAnimator.ofFloat(startP, 1.0f).apply {
            duration = ((1.0f - startP) * 200L).toLong().coerceAtLeast(80L)
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                applySwipeMorphTransform(anim.animatedValue as Float)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    minimizePlayerToFloatingMiniMode()
                }
            })
            start()
        }
    }

    private fun animateRestoreToFullWatchMode(fromProgress: Float) {
        activeMorphAnimator?.cancel()
        playerCardContainer.isMiniFloatingMode = false
        miniVideoDragOverlay.visibility = View.GONE
        miniPlayerBar.visibility = View.GONE

        val startP = fromProgress.coerceIn(0.01f, 1.0f)
        activeMorphAnimator = ValueAnimator.ofFloat(startP, 0.0f).apply {
            duration = (startP * 190L).toLong().coerceAtLeast(80L)
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                applySwipeMorphTransform(anim.animatedValue as Float)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    expandPlayerToFullWatchMode(animate = false)
                }
            })
            start()
        }
    }

    private fun setupDualLayerWebViews() {
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(browseWebView, true)
        cookieManager.setAcceptThirdPartyCookies(playerWebView, true)
        cookieManager.flush()

        configureCommonWebSettings(browseWebView, allowBg = false)
        configureCommonWebSettings(playerWebView, allowBg = prefs.isBackgroundPlayEnabled)

        // [하얀색 버퍼 가속 4단계] 2계층 영상 플레이어 렌더러 프로세스에 최우선 CPU/네트워크 우선순위 부여
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                playerWebView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
            } catch (_: Exception) {
            }
        }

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
                    if (!url.contains("/watch") && (url.contains("/results") || isCurrentlyOnHomeFeed(url))) {
                        if (url.contains("/results")) {
                            browseWebView.loadUrl(url)
                        }
                        if (playerLayerState == PlayerLayerState.FULL_WATCH && currentWatchUrl.isNotBlank()) {
                            playerWebView.goBack()
                            animateMinimizeToFloatingMiniMode(fromProgress = 0f)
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
                playerCardContainer.isSwipeDownEnabled = false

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

    private fun openVideoInPlayerLayer(watchUrl: String) {
        val normalizedUrl = if (watchUrl.startsWith("/")) {
            "https://m.youtube.com$watchUrl"
        } else {
            watchUrl
        }
        val isSameVideoAlreadyLoaded = (normalizedUrl == currentWatchUrl) && (playerLayerState != PlayerLayerState.HIDDEN)

        currentWatchUrl = normalizedUrl
        prefs.lastWatchUrl = normalizedUrl
        isVideoPlaying = true

        browseWebView.evaluateJavascript(
            "(function(){ var vs = document.querySelectorAll('video'); for(var i=0;i<vs.length;i++){ vs[i].muted=true; vs[i].pause(); } })();",
            null
        )

        expandPlayerToFullWatchMode()
        if (!isSameVideoAlreadyLoaded) {
            playerWebView.evaluateJavascript(
                "window.__youPlayerPrepareNewVideo && window.__youPlayerPrepareNewVideo();",
                null
            )
            playerWebView.loadUrl(normalizedUrl)
        } else {
            playerWebView.evaluateJavascript(
                "window.__youPlayerForceResumeIfAllowed && window.__youPlayerForceResumeIfAllowed();",
                null
            )
        }
        syncForegroundPlaybackService()
    }

    private fun expandPlayerToFullWatchMode(animate: Boolean = false) {
        if (animate && playerLayerState == PlayerLayerState.MINI_FLOATING && currentMorphProgress > 0.05f) {
            animateRestoreToFullWatchMode(fromProgress = currentMorphProgress)
            return
        }

        activeMorphAnimator?.cancel()
        playerLayerState = PlayerLayerState.FULL_WATCH
        playerCardContainer.isMiniFloatingMode = false
        playerCardContainer.isSwipeDownEnabled = (customFullscreenView == null)
        playerCardContainer.visibility = View.VISIBLE
        miniVideoDragOverlay.visibility = View.GONE
        miniPlayerBar.visibility = View.GONE

        applySwipeMorphTransform(0f)

        playerWebView.evaluateJavascript(
            "window.__youPlayerSetMiniCardMode && window.__youPlayerSetMiniCardMode(false);",
            null
        )
    }

    private fun minimizePlayerToFloatingMiniMode() {
        if (!prefs.isKeepMiniBarOnBackEnabled) {
            closePlayerLayerCompletely()
            return
        }

        activeMorphAnimator?.cancel()
        playerLayerState = PlayerLayerState.MINI_FLOATING
        playerCardContainer.isSwipeDownEnabled = false
        playerCardContainer.isMiniFloatingMode = true
        playerCardContainer.visibility = View.VISIBLE

        // 미니 드래그 오버레이는 클리핑된 상단 16:9 영상 박스 영역(0..videoBoxH)에만 정확히 배치
        val stageW = stageContainer.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val videoBoxH = (stageW * 9f / 16f).toInt().coerceAtLeast(1)
        miniVideoDragOverlay.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            videoBoxH
        )
        miniVideoDragOverlay.visibility = View.VISIBLE

        // 주의: playerCardContainer.layoutParams는 절대 변경하지 않고 MATCH_PARENT를 유지한 채
        //       applySwipeMorphTransform(1.0f)로 클리핑 및 스케일만 적용하여 WebView 비율 깨짐을 원천 차단!
        applySwipeMorphTransform(1.0f)

        playerWebView.evaluateJavascript(
            "window.__youPlayerSetMiniCardMode && window.__youPlayerSetMiniCardMode(true);",
            null
        )
        showMiniPlayerBar()
        if (isVideoPlaying) {
            scheduleBackgroundKeepAliveResumes()
        }
    }

    private fun closePlayerLayerCompletely() {
        activeMorphAnimator?.cancel()
        playerLayerState = PlayerLayerState.HIDDEN
        playerCardContainer.isSwipeDownEnabled = false
        playerCardContainer.isMiniFloatingMode = false
        miniPlayerBar.visibility = View.GONE
        miniVideoDragOverlay.visibility = View.GONE
        playerCardContainer.visibility = View.GONE
        resetMorphTransform()
        playerWebView.evaluateJavascript(
            "window.__youPlayerStopAndPause && window.__youPlayerStopAndPause();",
            null
        )
        isVideoPlaying = false
        stopForegroundPlaybackService()
    }

    private fun setupSmartBackButtonHandler() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (customFullscreenView != null) {
                    exitCustomFullscreen()
                    return
                }

                if (playerLayerState == PlayerLayerState.FULL_WATCH) {
                    animateMinimizeToFloatingMiniMode(fromProgress = 0f)
                    val browseUrl = browseWebView.url ?: YOUTUBE_MOBILE_HOME
                    if (!isCurrentlyOnHomeFeed(browseUrl)) {
                        browseWebView.loadUrl(YOUTUBE_MOBILE_HOME)
                    }
                    return
                }

                val browseUrl = browseWebView.url ?: YOUTUBE_MOBILE_HOME
                if (!isCurrentlyOnHomeFeed(browseUrl)) {
                    if (browseWebView.canGoBack()) {
                        browseWebView.goBack()
                    } else {
                        browseWebView.loadUrl(YOUTUBE_MOBILE_HOME)
                    }
                    return
                }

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

        playerCardContainer.isSwipeDownEnabled = (playerLayerState == PlayerLayerState.FULL_WATCH)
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
     * 홈 버튼 클릭 시:
     * - 영상이 재생 중(isVideoPlaying == true)일 때만 자동 시스템 PiP로 진입하거나,
     * - 이미 PiP로 진입하더라도 영상이 멈춰 있던 상태(isVideoPlaying == false)면 절대 자동 재생하지 않고 일시정지 상태를 그대로 유지합니다!
     */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val hasOpenPlayer = (playerLayerState != PlayerLayerState.HIDDEN) && currentWatchUrl.isNotBlank()
        if (prefs.isAutoPipEnabled && hasOpenPlayer && isVideoPlaying) {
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
                // 중요: PiP 진입 직전에 재생 중(isVideoPlaying == true)이었을 때만 재생 유지 가드 실행!
                // 멈춘 상태에서 PiP 버튼을 눌러 들어간 경우에는 멈춘 상태를 그대로 유지합니다.
                if (isVideoPlaying) {
                    scheduleBackgroundKeepAliveResumes()
                }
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

        val prevIntent = PendingIntent.getBroadcast(
            this,
            201,
            Intent(ACTION_PIP_CONTROL).apply {
                setPackage(packageName)
                putExtra(
                    PlaybackForegroundService.EXTRA_COMMAND,
                    PlaybackForegroundService.CMD_PREV_VIDEO
                )
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        actions.add(
            RemoteAction(
                Icon.createWithResource(this, R.drawable.ic_skip_previous),
                "이전 영상",
                "이전 영상",
                prevIntent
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

        val nextIntent = PendingIntent.getBroadcast(
            this,
            203,
            Intent(ACTION_PIP_CONTROL).apply {
                setPackage(packageName)
                putExtra(
                    PlaybackForegroundService.EXTRA_COMMAND,
                    PlaybackForegroundService.CMD_NEXT_VIDEO
                )
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        actions.add(
            RemoteAction(
                Icon.createWithResource(this, R.drawable.ic_skip_next),
                "다음 영상",
                "다음 영상",
                nextIntent
            )
        )

        builder.setActions(actions)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val shouldAutoPip = prefs.isAutoPipEnabled && (playerLayerState != PlayerLayerState.HIDDEN) && isVideoPlaying
            builder.setAutoEnterEnabled(shouldAutoPip)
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
            activeMorphAnimator?.cancel()
            resetMorphTransform()
            playerCardContainer.isSwipeDownEnabled = false
            playerCardContainer.isMiniFloatingMode = false

            topControlBar.visibility = View.GONE
            topDivider.visibility = View.GONE
            bottomDivider.visibility = View.GONE
            bottomControlBar.visibility = View.GONE
            miniPlayerBar.visibility = View.GONE
            miniVideoDragOverlay.visibility = View.GONE
            settingsDialog?.dismiss()

            playerCardContainer.visibility = View.VISIBLE
            playerCardContainer.invalidateOutline()

            playerWebView.evaluateJavascript(
                "window.__youPlayerSetPipMode && window.__youPlayerSetPipMode(true);",
                null
            )
            if (isVideoPlaying) {
                scheduleBackgroundKeepAliveResumes()
            }
        } else {
            topControlBar.visibility = View.VISIBLE
            topDivider.visibility = View.VISIBLE
            bottomDivider.visibility = View.VISIBLE
            bottomControlBar.visibility = View.VISIBLE

            playerWebView.evaluateJavascript(
                "window.__youPlayerSetPipMode && window.__youPlayerSetPipMode(false);",
                null
            )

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
                if (isVideoPlaying) {
                    playerWebView.evaluateJavascript(
                        "window.__youPlayerForceResumeIfAllowed && window.__youPlayerForceResumeIfAllowed();",
                        null
                    )
                }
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
                syncForegroundPlaybackService()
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
                "광고 0초 차단 & 3분 버퍼 가속 활성"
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

    /**
     * 영상을 일시정지하고 나가도(isVideoPlaying == false) 플레이어 창이 열려 있는 동안에는
     * 포그라운드 미디어 출력 패널에 고화질 썸네일 및 이전/재생/다음 버튼이 계속 유지됩니다.
     */
    private fun syncForegroundPlaybackService() {
        if (!prefs.isBackgroundPlayEnabled || playerLayerState == PlayerLayerState.HIDDEN) {
            stopForegroundPlaybackService()
            return
        }

        val serviceIntent = Intent(this, PlaybackForegroundService::class.java).apply {
            action = PlaybackForegroundService.ACTION_START_OR_UPDATE
            putExtra(PlaybackForegroundService.EXTRA_TITLE, currentVideoTitle)
            putExtra(PlaybackForegroundService.EXTRA_CHANNEL, currentChannelName)
            putExtra(PlaybackForegroundService.EXTRA_VIDEO_URL, currentWatchUrl)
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
                closePlayerLayerCompletely()
            }
            PlaybackForegroundService.CMD_PREV_VIDEO -> {
                isVideoPlaying = true
                playerWebView.evaluateJavascript(
                    "window.__youPlayerPreviousVideo && window.__youPlayerPreviousVideo();",
                    null
                )
                updateMiniPlayerPlayIcon()
                syncForegroundPlaybackService()
            }
            PlaybackForegroundService.CMD_NEXT_VIDEO -> {
                isVideoPlaying = true
                playerWebView.evaluateJavascript(
                    "window.__youPlayerNextVideo && window.__youPlayerNextVideo();",
                    null
                )
                updateMiniPlayerPlayIcon()
                syncForegroundPlaybackService()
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
            if (isVideoPlaying) {
                scheduleBackgroundKeepAliveResumes()
            }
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
            // 영상을 멈추고 나갔더라도 미디어 출력 패널에 썸네일과 컨트롤이 남아 있도록 서비스 동기화
            syncForegroundPlaybackService()
            if (isVideoPlaying) {
                scheduleBackgroundKeepAliveResumes()
            }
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
        activeMorphAnimator?.cancel()
        sleepCountDownTimer?.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        try {
            unregisterReceiver(mediaControlReceiver)
        } catch (_: Exception) {
        }
        stopForegroundPlaybackService()
        super.onDestroy()
    }

    inner class YouPlayerBrowseJsBridge {
        @JavascriptInterface
        fun onVideoSelected(watchUrl: String) {
            if (watchUrl.isBlank()) return
            runOnUiThread {
                openVideoInPlayerLayer(watchUrl)
            }
        }
    }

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
            val urlChanged = url.contains("/watch") && url != currentWatchUrl
            val stateChanged = (playing != isVideoPlaying) ||
                    (title.isNotBlank() && title != currentVideoTitle) ||
                    urlChanged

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
