package com.youplayer.kr.engine

/**
 * YouPlayer KR v4 올인원 인젝션 스크립트 엔진 (네이티브 2계층 분리 + 6대 편의 장치):
 * - [1계층: 탐색 전용 뷰 (isBrowseLayer = true)]
 *   홈 피드('/')와 검색('/results')을 전담하며, 썸네일 스크롤 미리보기 비디오가 재생되려 할 때
 *   즉시 음소거/일시정지시켜 2계층 미니 플레이어의 재생을 절대 방해하지 못하게 합니다.
 *   영상을 클릭하면 페이지를 이동하지 않고 즉시 2계층(playerWebView)으로 URL을 전달합니다.
 * - [2계층: 플레이어 전용 뷰 (isBrowseLayer = false)]
 *   1) JSON 광고 슬롯 0초 사전 제거 (adPlacements, playerAds, adSlots)
 *   2) 미니 카드 모드 & 시스템 PiP 모드 시 100vw x 100vh 순수 비디오 고정 (뒤로가기 시 0.00초 무중단 축소)
 *   3) '계속 시청하시겠습니까?' 자동 응답으로 음악/플레이리스트 무중단 연속 재생
 *   4) 고화질(1080p/720p) 자동 우선 고정
 *   5) 화면 길게 눌러 2.0배속 쾌속 재생 제스처
 *   6) 영상 후반부 추천 카드(End-screen) 및 앱 설치 유도 팝업 제거
 */
object YouPlayerInjectScripts {

    fun buildMasterInjectionScript(
        isBrowseLayer: Boolean,
        adBlockEnabled: Boolean,
        hideShortsEnabled: Boolean,
        backgroundPlayEnabled: Boolean,
        autoHighQualityEnabled: Boolean = true,
        longPress2xEnabled: Boolean = true,
        hideEndScreenEnabled: Boolean = true
    ): String {
        return """
        (function() {
            window.__ypConfig = {
                isBrowseLayer: $isBrowseLayer,
                adBlock: $adBlockEnabled,
                hideShorts: $hideShortsEnabled,
                bgPlay: $backgroundPlayEnabled,
                autoHighQuality: $autoHighQualityEnabled,
                longPress2x: $longPress2xEnabled,
                hideEndScreen: $hideEndScreenEnabled
            };

            if (window.__youPlayerInitialized) {
                if (window.__youPlayerApplyConfig) {
                    window.__youPlayerApplyConfig(window.__ypConfig);
                }
                return;
            }
            window.__youPlayerInitialized = true;

            window.__ypInPipMode = false;
            window.__ypInMiniCardMode = false;
            window.__ypInBackground = false;
            window.__ypExplicitUserPause = false;
            window.__ypLastUserTapTime = 0;
            window.__ypLastSkippedAdSrc = '';
            window.__ypLastAdCountTime = 0;
            window.__ypAppliedQualityVideoId = '';
            window.__ypIsLongPress2xActive = false;

            // =========================================================================
            // [1계층 전용] 홈/검색 탐색 뷰: 영상 클릭 가로채기 & 미리보기 오디오/디코더 완벽 차단
            // =========================================================================
            if (window.__ypConfig.isBrowseLayer) {
                var downX = 0, downY = 0;
                window.addEventListener('pointerdown', function(e) {
                    downX = e.clientX || 0;
                    downY = e.clientY || 0;
                }, true);

                // 탐색 뷰에서 영상을 탭하면 탐색 뷰는 홈/검색 화면을 그대로 유지하고 2계층 플레이어 뷰로 전달!
                window.addEventListener('click', function(e) {
                    var dx = Math.abs((e.clientX || 0) - downX);
                    var dy = Math.abs((e.clientY || 0) - downY);
                    if (dx > 18 || dy > 18) return;

                    var anchor = e.target.closest('a[href*="/watch"]');
                    if (anchor && anchor.href) {
                        e.preventDefault();
                        e.stopPropagation();
                        if (window.YouPlayerBrowseBridge && window.YouPlayerBrowseBridge.onVideoSelected) {
                            window.YouPlayerBrowseBridge.onVideoSelected(anchor.href);
                        }
                        return false;
                    }
                }, true);

                // 탐색 뷰의 인라인 미리보기 비활성화 (2계층 미니 플레이어와 절대 충돌하지 않도록 보장)
                setInterval(function() {
                    try {
                        if (window.ytcfg && window.ytcfg.data_ && window.ytcfg.data_.EXPERIMENT_FLAGS) {
                            var flags = window.ytcfg.data_.EXPERIMENT_FLAGS;
                            flags.enable_inline_muted_on_mobile = false;
                            flags.mweb_enable_inline_playback = false;
                            flags.web_modern_inline_playback = false;
                        }
                        var previewVideos = document.querySelectorAll('video');
                        for (var i = 0; i < previewVideos.length; i++) {
                            previewVideos[i].muted = true;
                            if (!previewVideos[i].paused) {
                                previewVideos[i].pause();
                            }
                        }
                    } catch (e) {}
                }, 250);
            }

            // =========================================================================
            // 1. JSON 플레이어 응답 단계에서 광고 슬롯(adPlacements/adSlots) 0초 사전 제거
            // =========================================================================
            function stripYoutubeAdObjects(obj, depth) {
                if (!window.__ypConfig || !window.__ypConfig.adBlock) return obj;
                if (!obj || typeof obj !== 'object' || depth > 5) return obj;

                var removed = false;
                var adKeys = [
                    'adPlacements',
                    'playerAds',
                    'adSlots',
                    'adBreakParams',
                    'adBreakHeartbeatParams'
                ];
                for (var i = 0; i < adKeys.length; i++) {
                    var key = adKeys[i];
                    if (key in obj && obj[key] !== undefined) {
                        try {
                            if (Array.isArray(obj[key]) && obj[key].length > 0) {
                                removed = true;
                            }
                            delete obj[key];
                        } catch (e) {}
                    }
                }

                if (obj.playerResponse && typeof obj.playerResponse === 'object') {
                    stripYoutubeAdObjects(obj.playerResponse, depth + 1);
                }
                if (Array.isArray(obj)) {
                    for (var j = 0; j < obj.length; j++) {
                        stripYoutubeAdObjects(obj[j], depth + 1);
                    }
                }

                if (removed) {
                    notifyAdBlockedOnce();
                }
                return obj;
            }

            function notifyAdBlockedOnce() {
                var now = Date.now();
                if (now - window.__ypLastAdCountTime > 4000) {
                    window.__ypLastAdCountTime = now;
                    try {
                        if (window.YouPlayerBridge && window.YouPlayerBridge.onAdBlocked) {
                            window.YouPlayerBridge.onAdBlocked();
                        }
                    } catch (e) {}
                }
            }

            try {
                var origJsonParse = JSON.parse;
                JSON.parse = function() {
                    var res = origJsonParse.apply(this, arguments);
                    if (res && typeof res === 'object' && window.__ypConfig && window.__ypConfig.adBlock) {
                        if (res.adPlacements || res.playerAds || res.adSlots || res.playerResponse) {
                            stripYoutubeAdObjects(res, 0);
                        }
                    }
                    return res;
                };
            } catch (e) {}

            try {
                if (window.Response && Response.prototype && Response.prototype.json) {
                    var origResJson = Response.prototype.json;
                    Response.prototype.json = function() {
                        return origResJson.apply(this, arguments).then(function(data) {
                            if (data && typeof data === 'object' && window.__ypConfig && window.__ypConfig.adBlock) {
                                stripYoutubeAdObjects(data, 0);
                            }
                            return data;
                        });
                    };
                }
            } catch (e) {}

            try {
                var _ytInitResp = window.ytInitialPlayerResponse;
                if (_ytInitResp) {
                    stripYoutubeAdObjects(_ytInitResp, 0);
                }
                Object.defineProperty(window, 'ytInitialPlayerResponse', {
                    configurable: true,
                    get: function() { return _ytInitResp; },
                    set: function(val) {
                        _ytInitResp = stripYoutubeAdObjects(val, 0);
                    }
                });
            } catch (e) {}

            // =========================================================================
            // 2. [2계층 플레이어 전용] 백그라운드 · 미니카드 · 시스템 PiP 일시정지 방어
            // =========================================================================
            if (!window.__ypConfig.isBrowseLayer) {
                try {
                    Object.defineProperty(document, 'hidden', { get: function() { return false; }, configurable: true });
                    Object.defineProperty(document, 'webkitHidden', { get: function() { return false; }, configurable: true });
                    Object.defineProperty(document, 'visibilityState', { get: function() { return 'visible'; }, configurable: true });
                    Object.defineProperty(document, 'webkitVisibilityState', { get: function() { return 'visible'; }, configurable: true });
                    document.hasFocus = function() { return true; };
                } catch (e) {}

                var blockedEvents = ['visibilitychange', 'webkitvisibilitychange', 'mozvisibilitychange', 'pagehide', 'blur', 'freeze'];
                var origDocAddEvent = document.addEventListener.bind(document);
                var origWinAddEvent = window.addEventListener.bind(window);

                document.addEventListener = function(type, listener, options) {
                    if (blockedEvents.indexOf(type) !== -1) return;
                    return origDocAddEvent(type, listener, options);
                };

                window.addEventListener = function(type, listener, options) {
                    if (blockedEvents.indexOf(type) !== -1) return;
                    return origWinAddEvent(type, listener, options);
                };

                for (var b = 0; b < blockedEvents.length; b++) {
                    origDocAddEvent(blockedEvents[b], function(e) { e.stopImmediatePropagation(); }, true);
                    origWinAddEvent(blockedEvents[b], function(e) { e.stopImmediatePropagation(); }, true);
                }

                // HTMLMediaElement.prototype.pause 가드:
                // 미니 카드 모드, 시스템 PiP 모드, 화면 꺼짐(백그라운드) 상태에서는
                // 사용자의 명시적 일시정지 명령이 아니면 유튜브의 자동 pause()를 100% 차단!
                try {
                    var origPause = HTMLMediaElement.prototype.pause;
                    HTMLMediaElement.prototype.pause = function() {
                        var isEnded = this.ended || (isFinite(this.duration) && this.duration > 0 && this.currentTime >= this.duration - 0.35);
                        if (isEnded || window.__ypExplicitUserPause) {
                            return origPause.apply(this, arguments);
                        }

                        var protectedMode = window.__ypInPipMode ||
                                            window.__ypInMiniCardMode ||
                                            window.__ypInBackground;

                        if (protectedMode) {
                            var self = this;
                            setTimeout(function() {
                                if (!window.__ypExplicitUserPause && self.paused) {
                                    try { self.play(); } catch (e) {}
                                }
                            }, 30);
                            return;
                        }
                        return origPause.apply(this, arguments);
                    };
                } catch (e) {}

                // =====================================================================
                // 편의 장치 A: 화면 길게 눌러 2.0배속 쾌속 재생 제스처 (Long-Press 2x)
                // =====================================================================
                var lpTimer = null;
                var lpStartX = 0, lpStartY = 0;

                function showSpeedIndicator(show) {
                    var badge = document.getElementById('youplayer-2x-badge');
                    if (!badge && show) {
                        badge = document.createElement('div');
                        badge.id = 'youplayer-2x-badge';
                        badge.style.cssText = 'position:fixed;top:14px;left:50%;transform:translateX(-50%);background:rgba(0,0,0,0.82);color:#10B981;border:1px solid #10B981;padding:5px 14px;border-radius:999px;font-size:12px;font-weight:800;z-index:2147483647;pointer-events:none;box-shadow:0 4px 14px rgba(0,0,0,0.6);';
                        badge.textContent = '⚡ 2.0x 쾌속 재생 중';
                        document.body.appendChild(badge);
                    }
                    if (badge) {
                        badge.style.display = show ? 'block' : 'none';
                    }
                }

                function cancelLongPress2x() {
                    if (lpTimer) {
                        clearTimeout(lpTimer);
                        lpTimer = null;
                    }
                    if (window.__ypIsLongPress2xActive) {
                        window.__ypIsLongPress2xActive = false;
                        var v = document.querySelector('video');
                        if (v) v.playbackRate = 1.0;
                        showSpeedIndicator(false);
                    }
                }

                window.addEventListener('touchstart', function(e) {
                    window.__ypLastUserTapTime = Date.now();
                    if (!window.__ypConfig.longPress2x || window.__ypInMiniCardMode || window.__ypInPipMode) return;
                    if (!e.touches || e.touches.length !== 1) return;

                    var playerEl = document.querySelector('#player-container-id, #movie_player');
                    if (!playerEl || !playerEl.contains(e.target)) return;
                    // 컨트롤 버튼(일시정지, 탐색바 등) 터치 시에는 제외
                    if (e.target.closest('button, a, .ytp-chrome-bottom, .player-controls-middle')) return;

                    lpStartX = e.touches[0].clientX;
                    lpStartY = e.touches[0].clientY;

                    if (lpTimer) clearTimeout(lpTimer);
                    lpTimer = setTimeout(function() {
                        var v = document.querySelector('video');
                        if (v && !v.paused) {
                            window.__ypIsLongPress2xActive = true;
                            v.playbackRate = 2.0;
                            showSpeedIndicator(true);
                        }
                    }, 420);
                }, { passive: true, capture: true });

                window.addEventListener('touchmove', function(e) {
                    if (!lpTimer && !window.__ypIsLongPress2xActive) return;
                    if (e.touches && e.touches.length > 0) {
                        var dx = Math.abs(e.touches[0].clientX - lpStartX);
                        var dy = Math.abs(e.touches[0].clientY - lpStartY);
                        if (dx > 18 || dy > 18) {
                            cancelLongPress2x();
                        }
                    }
                }, { passive: true, capture: true });

                window.addEventListener('touchend', cancelLongPress2x, { passive: true, capture: true });
                window.addEventListener('touchcancel', cancelLongPress2x, { passive: true, capture: true });
            }

            // =========================================================================
            // 3. 편의 장치 B & C:
            //    - '계속 시청하시겠습니까?' 자동 멈춤 팝업 즉시 응답 해제
            //    - 고화질(1080p / 720p) 자동 우선 설정
            // =========================================================================
            function autoConfirmContinueWatchingAndSetHighQuality() {
                if (window.__ypConfig.isBrowseLayer) return;

                // 1) 사용자 활동 타이머 상시 갱신
                try { window._lact = Date.now(); } catch (e) {}

                // 2) '동영상이 일시중지되었습니다. 계속 시청하시겠습니까?' 팝업 자동 클릭
                try {
                    var dialogs = document.querySelectorAll(
                        'ytm-confirm-dialog-renderer, yt-confirm-dialog-renderer, tp-yt-paper-dialog, .dialog-container'
                    );
                    for (var i = 0; i < dialogs.length; i++) {
                        var dlg = dialogs[i];
                        var txt = (dlg.textContent || '');
                        if (txt.indexOf('계속 시청') !== -1 || txt.indexOf('일시중지') !== -1 || txt.indexOf('Continue watching') !== -1 || txt.indexOf('Video paused') !== -1) {
                            var confirmBtn = dlg.querySelector('#confirm-button button, c3-material-button button, button');
                            if (confirmBtn) {
                                confirmBtn.click();
                            }
                            var v = document.querySelector('video');
                            if (v && v.paused && !window.__ypExplicitUserPause) {
                                v.play();
                            }
                        }
                    }
                } catch (e) {}

                // 3) 고화질(1080p / 720p) 자동 우선 고정
                if (window.__ypConfig.autoHighQuality) {
                    try {
                        var nowTs = Date.now();
                        var expTs = nowTs + 30 * 86400 * 1000;
                        localStorage.setItem('yt-player-quality', JSON.stringify({
                            data: JSON.stringify({ quality: 1080, previousQuality: 1080 }),
                            expiration: expTs,
                            creation: nowTs
                        }));

                        var player = document.querySelector('#movie_player');
                        if (player && typeof player.getAvailableQualityLevels === 'function') {
                            var curVid = location.search || '';
                            if (curVid && window.__ypAppliedQualityVideoId !== curVid) {
                                var levels = player.getAvailableQualityLevels() || [];
                                if (levels.length > 0) {
                                    window.__ypAppliedQualityVideoId = curVid;
                                    var targetQ = levels.indexOf('hd1080') !== -1 ? 'hd1080' :
                                                  (levels.indexOf('hd720') !== -1 ? 'hd720' : levels[0]);
                                    if (typeof player.setPlaybackQualityRange === 'function') {
                                        player.setPlaybackQualityRange(targetQ, targetQ);
                                    }
                                    if (typeof player.setPlaybackQuality === 'function') {
                                        player.setPlaybackQuality(targetQ);
                                    }
                                }
                            }
                        }
                    } catch (e) {}
                }
            }

            // =========================================================================
            // 4. CSS 엔진 (미니 카드 & 시스템 PiP 100% 비디오 고정 + 광고/쇼츠/후반 추천카드 숨김)
            // =========================================================================
            function updatePlayerLayoutClasses() {
                var body = document.body;
                if (!body || window.__ypConfig.isBrowseLayer) return;

                if (window.__ypInPipMode || window.__ypInMiniCardMode) {
                    body.classList.add('yp-compact-video-only');
                    var selectors = ['#player-container-id', '.player-container', '#player', '#movie_player', 'video.html5-main-video'];
                    for (var i = 0; i < selectors.length; i++) {
                        var el = document.querySelector(selectors[i]);
                        if (el) {
                            el.removeAttribute('hidden');
                            if (el.style.display === 'none') el.style.removeProperty('display');
                            if (el.style.visibility === 'hidden') el.style.removeProperty('visibility');
                        }
                    }
                } else {
                    body.classList.remove('yp-compact-video-only');
                }
            }

            function ensureStyles() {
                var head = document.head || document.documentElement;
                if (!head) return;

                // (A) 미니 카드(196x110) 및 시스템 PiP 모드 시 100vw x 100vh 순수 비디오 고정 스타일
                var pipStyle = document.getElementById('youplayer-pip-layout-css');
                if (!pipStyle) {
                    pipStyle = document.createElement('style');
                    pipStyle.id = 'youplayer-pip-layout-css';
                    head.appendChild(pipStyle);
                    pipStyle.textContent = `
                        body.yp-compact-video-only ytm-mobile-topbar-renderer,
                        body.yp-compact-video-only #header-bar,
                        body.yp-compact-video-only ytm-pivot-bar-renderer,
                        body.yp-compact-video-only .player-controls-content,
                        body.yp-compact-video-only .ytp-chrome-top,
                        body.yp-compact-video-only .ytp-chrome-bottom,
                        body.yp-compact-video-only ytm-single-column-watch-next-results-renderer,
                        body.yp-compact-video-only .watch-below-the-player {
                            display: none !important;
                        }
                        body.yp-compact-video-only,
                        body.yp-compact-video-only #player-container-id,
                        body.yp-compact-video-only .player-container,
                        body.yp-compact-video-only #player,
                        body.yp-compact-video-only #movie_player,
                        body.yp-compact-video-only .html5-video-container {
                            display: block !important;
                            visibility: visible !important;
                            opacity: 1 !important;
                            position: fixed !important;
                            top: 0 !important;
                            left: 0 !important;
                            right: 0 !important;
                            bottom: 0 !important;
                            width: 100vw !important;
                            height: 100vh !important;
                            max-width: 100vw !important;
                            max-height: 100vh !important;
                            z-index: 2147483645 !important;
                            background: #000000 !important;
                            margin: 0 !important;
                            padding: 0 !important;
                            overflow: hidden !important;
                            transform: none !important;
                        }
                        body.yp-compact-video-only video.html5-main-video,
                        body.yp-compact-video-only video {
                            display: block !important;
                            visibility: visible !important;
                            width: 100vw !important;
                            height: 100vh !important;
                            left: 0 !important;
                            top: 0 !important;
                            object-fit: cover !important;
                        }
                    `;
                }

                // (B) 광고 배너 및 영상 후반부 추천 카드(End-screen) 숨김 스타일
                var adStyle = document.getElementById('youplayer-adblock-css');
                if (!adStyle) {
                    adStyle = document.createElement('style');
                    adStyle.id = 'youplayer-adblock-css';
                    head.appendChild(adStyle);
                }
                var cssChunks = [];
                if (window.__ypConfig.adBlock) {
                    cssChunks.push(`
                        .ytp-ad-overlay-container,
                        .ytp-ad-message-container,
                        .ytp-ad-image-overlay,
                        .ytp-ad-text-overlay,
                        ytm-promoted-sparkles-web-renderer,
                        ytm-promoted-sparkles-text-search-renderer,
                        ytm-promoted-video-renderer,
                        ytm-companion-ad-renderer,
                        ytm-in-feed-ad-layout-renderer,
                        ytm-ad-slot-renderer,
                        ad-slot-renderer,
                        ytd-ad-slot-renderer,
                        ytd-in-feed-ad-layout-renderer,
                        ytd-promoted-sparkles-web-renderer,
                        ytm-mealbar-promo-renderer,
                        ytm-statement-banner-renderer,
                        ytm-brand-video-shelf-renderer,
                        .upsell-dialog-renderer,
                        .open-in-app-bar {
                            display: none !important;
                        }
                    `);
                }
                if (window.__ypConfig.hideEndScreen || window.__ypConfig.longPress2x) {
                    cssChunks.push(`
                        .ytp-ce-element,
                        .ytp-ce-video,
                        .ytp-ce-channel,
                        .ytp-ce-playlist,
                        .ytp-ce-covering-overlay,
                        .ytp-endscreen-content,
                        .ytp-AutonavEndscreenCountdownOverlay {
                            display: none !important;
                        }
                    `);
                }
                adStyle.textContent = cssChunks.join('\n');

                // (C) 쇼츠(Shorts) 탭 및 피드 선반 숨김 스타일
                var shortsStyle = document.getElementById('youplayer-shorts-css');
                if (!shortsStyle) {
                    shortsStyle = document.createElement('style');
                    shortsStyle.id = 'youplayer-shorts-css';
                    head.appendChild(shortsStyle);
                }
                if (window.__ypConfig.hideShorts) {
                    shortsStyle.textContent = `
                        ytm-reel-shelf-renderer,
                        ytm-rich-section-renderer:has(ytm-reel-shelf-renderer),
                        ytd-reel-shelf-renderer,
                        ytd-rich-shelf-renderer[is-shorts],
                        ytm-pivot-bar-item-renderer:has(.pivot-shorts),
                        ytm-pivot-bar-item-renderer:has(a[href^="/shorts"]),
                        ytm-ShortsLockupViewModel,
                        ytm-shorts-lockup-view-model,
                        ytm-shorts-lockup-view-model-v2,
                        a[href^="/shorts/"] {
                            display: none !important;
                        }
                    `;
                } else {
                    shortsStyle.textContent = '';
                }
            }

            function applyShortsDomFilter() {
                var hide = !!(window.__ypConfig && window.__ypConfig.hideShorts);
                var pivotItems = document.querySelectorAll('ytm-pivot-bar-item-renderer');
                for (var i = 0; i < pivotItems.length; i++) {
                    var item = pivotItems[i];
                    var html = item.innerHTML || '';
                    var text = (item.textContent || '').trim().toLowerCase();
                    if (html.indexOf('pivot-shorts') !== -1 || text === 'shorts' || text === '쇼츠') {
                        item.style.setProperty('display', hide ? 'none' : '', 'important');
                    }
                }

                var reelShelves = document.querySelectorAll(
                    'ytm-reel-shelf-renderer, ytd-reel-shelf-renderer, ytm-shorts-lockup-view-model, ytm-shorts-lockup-view-model-v2'
                );
                for (var j = 0; j < reelShelves.length; j++) {
                    var shelf = reelShelves[j];
                    shelf.style.setProperty('display', hide ? 'none' : '', 'important');
                    var parentSection = shelf.closest('ytm-rich-section-renderer, ytm-item-section-renderer');
                    if (parentSection && parentSection.querySelectorAll('ytm-video-with-context-renderer').length === 0) {
                        parentSection.style.setProperty('display', hide ? 'none' : '', 'important');
                    }
                }
            }

            // =========================================================================
            // 5. 잔여 프리롤/미드롤 영상 광고 안전 스킵 (본 영상 오작동 스킵 100% 방지)
            // =========================================================================
            function safeSkipResidualVideoAd() {
                if (window.__ypConfig.isBrowseLayer || !window.__ypConfig.adBlock) return;

                var player = document.querySelector('#movie_player');
                if (!player) return;

                var isStrictlyAd = player.classList.contains('ad-showing') || player.classList.contains('ad-interrupting');
                var video = player.querySelector('video.html5-main-video, video');

                if (!isStrictlyAd) {
                    if (video && video.playbackRate > 2.5 && !window.__ypIsLongPress2xActive) {
                        video.playbackRate = 1.0;
                        video.muted = false;
                    }
                    return;
                }

                var skipSelectors = [
                    '.ytp-ad-skip-button',
                    '.ytp-ad-skip-button-modern',
                    '.ytp-skip-ad-button',
                    '.ytp-ad-skip-button-container button',
                    '.ytp-ad-skip-button-slot button'
                ];
                for (var s = 0; s < skipSelectors.length; s++) {
                    var btn = player.querySelector(skipSelectors[s]);
                    if (btn && btn.offsetParent !== null) {
                        try { btn.click(); } catch (e) {}
                    }
                }

                if (video && video.readyState >= 2 && isFinite(video.duration) && video.duration > 1 && video.duration < 180) {
                    var currentSrc = video.currentSrc || video.src || '';
                    video.muted = true;
                    if (currentSrc && window.__ypLastSkippedAdSrc !== currentSrc && video.currentTime > 0.1) {
                        window.__ypLastSkippedAdSrc = currentSrc;
                        try {
                            video.currentTime = Math.max(0, video.duration - 0.3);
                            video.play();
                        } catch (e) {}
                        notifyAdBlockedOnce();
                    }
                }
            }

            // =========================================================================
            // 6. 플레이어 워치독 & 메타데이터 브릿지 보고
            // =========================================================================
            function watchdogAndReportMetadata() {
                if (window.__ypConfig.isBrowseLayer) return;
                try {
                    var video = document.querySelector('video');
                    var isWatchPage = location.pathname.indexOf('/watch') === 0;

                    var shouldKeepAlive = window.__ypInPipMode ||
                                          window.__ypInMiniCardMode ||
                                          window.__ypInBackground;

                    if (shouldKeepAlive && video && video.paused && !video.ended && !window.__ypExplicitUserPause && video.readyState >= 2) {
                        try { video.play(); } catch (e) {}
                    }

                    updatePlayerLayoutClasses();

                    var isPlaying = !!(video && !video.paused && !video.ended && video.readyState > 1);

                    var titleEl = document.querySelector(
                        '.slim-video-metadata-header .slim-video-information-title, ' +
                        'ytm-slim-video-metadata-section-renderer h2, ' +
                        '.ytm-video-meta-block h2, ' +
                        'h1.title'
                    );
                    var channelEl = document.querySelector(
                        'ytm-slim-owner-renderer .slim-owner-icon-and-title, ' +
                        '.slim-owner-bylines, ' +
                        '#channel-name'
                    );

                    var rawTitle = titleEl ? (titleEl.textContent || '').trim() : '';
                    var rawChannel = channelEl ? (channelEl.textContent || '').trim() : '';
                    var curTime = (video && isFinite(video.currentTime)) ? video.currentTime : 0;

                    if (window.YouPlayerBridge && window.YouPlayerBridge.onPlaybackStateChanged) {
                        window.YouPlayerBridge.onPlaybackStateChanged(
                            rawTitle,
                            rawChannel,
                            location.href,
                            isPlaying,
                            isWatchPage,
                            curTime
                        );
                    }
                } catch (e) {}
            }

            // =========================================================================
            // 7. 네이티브 Kotlin 제어 API
            // =========================================================================
            window.__youPlayerApplyConfig = function(cfg) {
                var wasBrowse = window.__ypConfig.isBrowseLayer;
                window.__ypConfig = cfg;
                window.__ypConfig.isBrowseLayer = wasBrowse;
                ensureStyles();
                applyShortsDomFilter();
            };

            // 뒤로가기 시 2계층 playerWebView를 페이지 이동 없이 16:9 미니 카드로 즉시 축소/확대 (0.00초 무중단!)
            window.__youPlayerSetMiniCardMode = function(mini) {
                window.__ypInMiniCardMode = !!mini;
                if (mini) {
                    window.__ypExplicitUserPause = false;
                }
                updatePlayerLayoutClasses();
                var v = document.querySelector('video');
                if (mini && v) {
                    v.muted = false;
                    if (v.paused && !window.__ypExplicitUserPause) {
                        try { v.play(); } catch (e) {}
                    }
                }
            };

            window.__youPlayerSetPipMode = function(enabled) {
                window.__ypInPipMode = !!enabled;
                if (enabled) {
                    window.__ypExplicitUserPause = false;
                }
                updatePlayerLayoutClasses();
                var v = document.querySelector('video');
                if (enabled && v && v.paused && !window.__ypExplicitUserPause) {
                    try { v.play(); } catch (e) {}
                }
            };

            window.__youPlayerSetBackgroundState = function(inBg) {
                window.__ypInBackground = !!inBg;
                var v = document.querySelector('video');
                if (inBg && v && v.paused && !window.__ypExplicitUserPause) {
                    try { v.play(); } catch (e) {}
                }
            };

            window.__youPlayerStopAndPause = function() {
                window.__ypInMiniCardMode = false;
                window.__ypExplicitUserPause = true;
                updatePlayerLayoutClasses();
                var v = document.querySelector('video');
                if (v) {
                    try { v.pause(); } catch (e) {}
                }
            };

            window.__youPlayerTogglePlayPause = function() {
                var v = document.querySelector('video');
                if (!v) return false;
                if (v.paused) {
                    window.__ypExplicitUserPause = false;
                    try { v.play(); } catch (e) {}
                    return true;
                } else {
                    window.__ypExplicitUserPause = true;
                    try { v.pause(); } catch (e) {}
                    return false;
                }
            };

            window.__youPlayerForceResumeIfAllowed = function() {
                if (window.__ypConfig.isBrowseLayer) return;
                var v = document.querySelector('video');
                if (v && v.paused && !window.__ypExplicitUserPause && !v.ended) {
                    try { v.play(); } catch (e) {}
                }
            };

            window.__youPlayerSeekBy = function(seconds) {
                var v = document.querySelector('video');
                if (v && isFinite(v.currentTime)) {
                    v.currentTime = Math.max(0, v.currentTime + seconds);
                }
            };

            ensureStyles();
            applyShortsDomFilter();

            setInterval(function() {
                ensureStyles();
                applyShortsDomFilter();
                if (!window.__ypConfig.isBrowseLayer) {
                    safeSkipResidualVideoAd();
                    autoConfirmContinueWatchingAndSetHighQuality();
                    watchdogAndReportMetadata();
                }
            }, 220);
        })();
        """.trimIndent()
    }
}
