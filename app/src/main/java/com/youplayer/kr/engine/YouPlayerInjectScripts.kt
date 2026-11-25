package com.youplayer.kr.engine

/**
 * YouPlayer KR v5 올인원 인젝션 스크립트 엔진:
 * 1) [하얀색 버퍼(Readahead) 4중 초고속 대량 확보]
 *    - JSON 플레이어 설정(dynamicReadaheadConfig)의 미리 불러오기 한도를 15초 -> 최대 180초(3분)로 강제 확장.
 *    - navigator.connection을 100Mbps 무제한 광랜(rtt: 10ms, saveData: false)으로 고정해 청크 전송 속도 극대화.
 *    - <video preload="auto"> 상시 강제.
 * 2) [첫 재생 시 '탭하여 음소거 해제' 없이 첫 0초부터 즉시 소리 출력]
 *    - 영상 로드 즉시 #movie_player.unMute(), setVolume(100), video.muted = false 강제 및 음소거 오버레이 자동 제거.
 * 3) [일시정지 상태에서 PiP 전환 시 자동 재생 방지]
 *    - 사용자가 화면에서 영상을 멈춘 상태(video.paused)를 정확히 기억하여, 멈춘 상태로 PiP에 진입하면 절대 자동 재생하지 않고 멈춘 상태를 그대로 유지.
 * 4) [미디어 출력 창 이전 영상(⏮) / 다음 영상(⏭) 완벽 연동]
 *    - 시청 히스토리 스택과 플레이어 nextVideo/추천 다음 영상 DOM 탐색을 결합해 알림창에서 즉시 이전/다음 영상 전환.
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
            window.__ypTransitioningModeUntil = 0;
            window.__ypExplicitUserPause = false;
            window.__ypLastUserTapTime = 0;
            window.__ypLastSkippedAdSrc = '';
            window.__ypLastAdCountTime = 0;
            window.__ypAppliedQualityVideoId = '';
            window.__ypIsLongPress2xActive = false;
            window.__ypWatchHistory = [];

            // =========================================================================
            // 0. [하얀색 버퍼 가속 1단계] navigator.connection을 100Mbps 초고속 무제한 망으로 고정
            //    -> 유튜브 스트리밍 서버가 모바일 데이터 절약 모드를 끄고 최대 청크 크기로 버퍼를 빠르게 채움
            // =========================================================================
            try {
                var fastConnection = {
                    effectiveType: '4g',
                    type: 'wifi',
                    downlink: 100,
                    downlinkMax: 1000,
                    rtt: 10,
                    saveData: false,
                    onchange: null,
                    addEventListener: function() {},
                    removeEventListener: function() {},
                    dispatchEvent: function() { return true; }
                };
                Object.defineProperty(navigator, 'connection', {
                    get: function() { return fastConnection; },
                    configurable: true
                });
            } catch (e) {}

            // =========================================================================
            // [1계층 전용] 홈/검색 탐색 뷰: 영상 클릭 가로채기 & 미리보기 오디오/디코더 완벽 차단
            // =========================================================================
            if (window.__ypConfig.isBrowseLayer) {
                var downX = 0, downY = 0;
                window.addEventListener('pointerdown', function(e) {
                    downX = e.clientX || 0;
                    downY = e.clientY || 0;
                }, true);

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
            // 1. JSON 플레이어 응답 단계에서:
            //    (A) 광고 슬롯(adPlacements/adSlots) 0초 사전 제거
            //    (B) [하얀색 버퍼 가속 2단계] dynamicReadaheadConfig 버퍼 한도를 최대 3분(180초)으로 확장!
            // =========================================================================
            function optimizePlayerResponseObject(obj, depth) {
                if (!obj || typeof obj !== 'object' || depth > 5) return obj;

                // (A) 광고 슬롯 제거
                if (window.__ypConfig && window.__ypConfig.adBlock) {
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
                    if (removed) {
                        notifyAdBlockedOnce();
                    }
                }

                // (B) 하얀색 버퍼(Readahead) 한도 3분(180,000ms)으로 대폭 확장 (2배속 및 10초 스킵 시 버퍼링 방지)
                try {
                    if (obj.playerConfig && typeof obj.playerConfig === 'object') {
                        if (!obj.playerConfig.mediaCommonConfig) {
                            obj.playerConfig.mediaCommonConfig = {};
                        }
                        obj.playerConfig.mediaCommonConfig.dynamicReadaheadConfig = {
                            maxReadAheadMediaTimeMs: 180000,
                            minReadAheadMediaTimeMs: 60000,
                            readAheadGrowthRateMs: 30000
                        };
                        obj.playerConfig.mediaCommonConfig.predictableReadaheadConfig = {
                            readaheadMs: 180000
                        };
                    }
                } catch (e) {}

                if (obj.playerResponse && typeof obj.playerResponse === 'object') {
                    optimizePlayerResponseObject(obj.playerResponse, depth + 1);
                }
                if (Array.isArray(obj)) {
                    for (var j = 0; j < obj.length; j++) {
                        optimizePlayerResponseObject(obj[j], depth + 1);
                    }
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
                    if (res && typeof res === 'object') {
                        if (res.adPlacements || res.playerAds || res.adSlots || res.playerConfig || res.playerResponse) {
                            optimizePlayerResponseObject(res, 0);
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
                            if (data && typeof data === 'object') {
                                optimizePlayerResponseObject(data, 0);
                            }
                            return data;
                        });
                    };
                }
            } catch (e) {}

            try {
                var _ytInitResp = window.ytInitialPlayerResponse;
                if (_ytInitResp) {
                    optimizePlayerResponseObject(_ytInitResp, 0);
                }
                Object.defineProperty(window, 'ytInitialPlayerResponse', {
                    configurable: true,
                    get: function() { return _ytInitResp; },
                    set: function(val) {
                        _ytInitResp = optimizePlayerResponseObject(val, 0);
                    }
                });
            } catch (e) {}

            // =========================================================================
            // 2. [2계층 플레이어 전용]
            //    - 첫 재생 시 '탭하여 음소거 해제' 없이 즉시 소리 출력
            //    - 사용자가 직접 멈춘 상태(일시정지) 정확히 추적 -> PiP 진입 시 자동재생 방지!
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

                // 사용자의 화면 터치 시점 기록
                window.addEventListener('pointerdown', function() {
                    window.__ypLastUserTapTime = Date.now();
                }, true);

                // HTMLMediaElement.prototype.pause 후킹:
                // - 일반 시청 화면에서 사용자가 직접 터치해 일시정지한 경우 window.__ypExplicitUserPause = true로 정확히 기록!
                // - 반대로 PiP 전환이나 화면 꺼짐, 미니 카드 축소 전환 때문에 시스템이 혼자 멈추려 할 때만 방어!
                try {
                    var origPause = HTMLMediaElement.prototype.pause;
                    HTMLMediaElement.prototype.pause = function() {
                        var isEnded = this.ended || (isFinite(this.duration) && this.duration > 0 && this.currentTime >= this.duration - 0.35);
                        if (isEnded) {
                            return origPause.apply(this, arguments);
                        }

                        // 사용자가 화면을 직접 터치(1.2초 이내)해서 일시정지 버튼을 누른 경우 -> 명시적 일시정지로 기록!
                        var userRecentlyTapped = (Date.now() - window.__ypLastUserTapTime) < 1200;
                        if (userRecentlyTapped && Date.now() >= window.__ypTransitioningModeUntil) {
                            window.__ypExplicitUserPause = true;
                            return origPause.apply(this, arguments);
                        }

                        if (window.__ypExplicitUserPause) {
                            return origPause.apply(this, arguments);
                        }

                        var protectedMode = window.__ypInPipMode ||
                                            window.__ypInMiniCardMode ||
                                            window.__ypInBackground ||
                                            (Date.now() < window.__ypTransitioningModeUntil);

                        if (protectedMode) {
                            var self = this;
                            setTimeout(function() {
                                if (!window.__ypExplicitUserPause && self.paused) {
                                    try { self.play(); } catch (e) {}
                                }
                            }, 30);
                            return;
                        }

                        // 일반 시청 중 화면 터치 없이 pause가 호출된 경우에도 사용자가 멈춘 상태 반영
                        window.__ypExplicitUserPause = true;
                        return origPause.apply(this, arguments);
                    };

                    var origPlay = HTMLMediaElement.prototype.play;
                    HTMLMediaElement.prototype.play = function() {
                        window.__ypExplicitUserPause = false;
                        // 재생 시작 시 음소거 자동 해제 및 preload="auto" 강제
                        try {
                            this.preload = 'auto';
                            var player = document.querySelector('#movie_player');
                            var isAd = player && (player.classList.contains('ad-showing') || player.classList.contains('ad-interrupting'));
                            if (!isAd) {
                                this.muted = false;
                                if (this.volume === 0) this.volume = 1.0;
                            }
                        } catch (e) {}
                        return origPlay.apply(this, arguments);
                    };
                } catch (e) {}

                // =====================================================================
                // 편의 장치: 화면 길게 눌러 2.0배속 쾌속 재생 제스처 (Long-Press 2x)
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
            // 3. 첫 재생 시 즉시 음소거 해제 & '계속 시청' 자동 응답 & 고화질 고정 & 버퍼 플래그 가속
            // =========================================================================
            function ensureInstantUnmuteAndSmoothPlayback() {
                if (window.__ypConfig.isBrowseLayer) return;

                try { window._lact = Date.now(); } catch (e) {}

                // 1) [즉시 소리 출력] 유튜브 모바일 웹의 '탭하여 음소거 해제' 오버레이 자동 클릭 및 unMute() 강제!
                try {
                    var player = document.querySelector('#movie_player');
                    var isAd = player && (player.classList.contains('ad-showing') || player.classList.contains('ad-interrupting'));
                    if (!isAd) {
                        var unmuteSelectors = [
                            '.ytp-unmute',
                            'ytm-sound-off-overlay button',
                            'button[aria-label*="음소거 해제"]',
                            'button[aria-label*="탭하여 음소거 해제"]',
                            'button[aria-label*="Unmute"]',
                            'button[aria-label*="Tap to unmute"]'
                        ];
                        for (var u = 0; u < unmuteSelectors.length; u++) {
                            var uBtn = document.querySelector(unmuteSelectors[u]);
                            if (uBtn && uBtn.offsetParent !== null) {
                                try { uBtn.click(); } catch (e) {}
                            }
                        }

                        var v = document.querySelector('video');
                        if (v) {
                            // [하얀색 버퍼 가속 3단계] preload="auto" 상시 유지
                            if (v.preload !== 'auto') v.preload = 'auto';
                            if (v.muted) v.muted = false;
                            if (v.volume === 0) v.volume = 1.0;
                        }
                        if (player) {
                            if (typeof player.isMuted === 'function' && player.isMuted() && typeof player.unMute === 'function') {
                                player.unMute();
                            }
                            if (typeof player.setVolume === 'function') {
                                player.setVolume(100);
                            }
                        }
                    }
                } catch (e) {}

                // 2) [하얀색 버퍼 가속 4단계] ytcfg 실험 플래그에서 버퍼 제한 해제
                try {
                    if (window.ytcfg && window.ytcfg.data_ && window.ytcfg.data_.EXPERIMENT_FLAGS) {
                        var flags = window.ytcfg.data_.EXPERIMENT_FLAGS;
                        flags.html5_ReadAhead_seconds = 180;
                        flags.html5_max_read_ahead_media_time_ms = 180000;
                        flags.html5_min_read_ahead_media_time_ms = 60000;
                        flags.html5_enable_high_res_logging = false;
                    }
                } catch (e) {}

                // 3) '동영상이 일시중지되었습니다. 계속 시청하시겠습니까?' 팝업 자동 클릭
                try {
                    var dialogs = document.querySelectorAll(
                        'ytm-confirm-dialog-renderer, yt-confirm-dialog-renderer, tp-yt-paper-dialog, .dialog-container'
                    );
                    for (var i = 0; i < dialogs.length; i++) {
                        var dlg = dialogs[i];
                        var txt = (dlg.textContent || '');
                        if (txt.indexOf('계속 시청') !== -1 || txt.indexOf('일시중지') !== -1 || txt.indexOf('Continue watching') !== -1 || txt.indexOf('Video paused') !== -1) {
                            var confirmBtn = dlg.querySelector('#confirm-button button, c3-material-button button, button');
                            if (confirmBtn) confirmBtn.click();
                            var vid = document.querySelector('video');
                            if (vid && vid.paused && !window.__ypExplicitUserPause) {
                                vid.play();
                            }
                        }
                    }
                } catch (e) {}

                // 4) 고화질(1080p / 720p) 자동 우선 고정
                if (window.__ypConfig.autoHighQuality) {
                    try {
                        var nowTs = Date.now();
                        var expTs = nowTs + 30 * 86400 * 1000;
                        localStorage.setItem('yt-player-quality', JSON.stringify({
                            data: JSON.stringify({ quality: 1080, previousQuality: 1080 }),
                            expiration: expTs,
                            creation: nowTs
                        }));

                        var p = document.querySelector('#movie_player');
                        if (p && typeof p.getAvailableQualityLevels === 'function') {
                            var curVid = location.search || '';
                            if (curVid && window.__ypAppliedQualityVideoId !== curVid) {
                                var levels = p.getAvailableQualityLevels() || [];
                                if (levels.length > 0) {
                                    window.__ypAppliedQualityVideoId = curVid;
                                    var targetQ = levels.indexOf('hd1080') !== -1 ? 'hd1080' :
                                                  (levels.indexOf('hd720') !== -1 ? 'hd720' : levels[0]);
                                    if (typeof p.setPlaybackQualityRange === 'function') {
                                        p.setPlaybackQualityRange(targetQ, targetQ);
                                    }
                                    if (typeof p.setPlaybackQuality === 'function') {
                                        p.setPlaybackQuality(targetQ);
                                    }
                                }
                            }
                        }
                    } catch (e) {}
                }
            }

            // =========================================================================
            // 4. CSS 엔진:
            //    - yp-mini-card-pin (앱 내 스와이프 다운 미니모드): WebView 해상도와 16:9 비율(100vw x 56.25vw)을
            //      1픽셀도 바꾸지 않고 상단 헤더만 숨겨 top:0에 정렬 -> 다시 큰 화면으로 켜도 비율 깨짐 0%!
            //    - yp-system-pip-only (홈 버튼 시스템 PiP): 16:9 시스템 팝업창 전체에 비디오 고정
            // =========================================================================
            function updatePlayerLayoutClasses() {
                var body = document.body;
                if (!body || window.__ypConfig.isBrowseLayer) return;

                if (window.__ypInPipMode) {
                    body.classList.add('yp-system-pip-only');
                    body.classList.remove('yp-mini-card-pin');
                } else if (window.__ypInMiniCardMode) {
                    body.classList.add('yp-mini-card-pin');
                    body.classList.remove('yp-system-pip-only');
                } else {
                    body.classList.remove('yp-mini-card-pin');
                    body.classList.remove('yp-system-pip-only');
                }
            }

            function ensureStyles() {
                var head = document.head || document.documentElement;
                if (!head) return;

                var pipStyle = document.getElementById('youplayer-pip-layout-css');
                if (!pipStyle) {
                    pipStyle = document.createElement('style');
                    pipStyle.id = 'youplayer-pip-layout-css';
                    head.appendChild(pipStyle);
                    pipStyle.textContent = `
                        /* 탭하여 음소거 해제 버튼 깜빡임 숨김 */
                        .ytp-unmute,
                        ytm-sound-off-overlay {
                            display: none !important;
                        }

                        /* [A] 앱 내 스와이프 다운 미니 카드 모드:
                           비디오의 원본 16:9 크기(100vw x 56.25vw)를 절대 변형하지 않고 상단(top: 0)에만 고정 */
                        body.yp-mini-card-pin ytm-mobile-topbar-renderer,
                        body.yp-mini-card-pin #header-bar,
                        body.yp-mini-card-pin .player-controls-content,
                        body.yp-mini-card-pin .ytp-chrome-top,
                        body.yp-mini-card-pin .ytp-chrome-bottom {
                            display: none !important;
                        }
                        body.yp-mini-card-pin #player-container-id,
                        body.yp-mini-card-pin .player-container {
                            position: fixed !important;
                            top: 0 !important;
                            left: 0 !important;
                            right: 0 !important;
                            width: 100vw !important;
                            height: 56.25vw !important;
                            z-index: 2147483640 !important;
                            background: #000000 !important;
                        }

                        /* [B] 안드로이드 홈 화면 시스템 PiP 팝업 모드 */
                        body.yp-system-pip-only ytm-mobile-topbar-renderer,
                        body.yp-system-pip-only #header-bar,
                        body.yp-system-pip-only ytm-pivot-bar-renderer,
                        body.yp-system-pip-only .player-controls-content,
                        body.yp-system-pip-only .ytp-chrome-top,
                        body.yp-system-pip-only .ytp-chrome-bottom,
                        body.yp-system-pip-only ytm-single-column-watch-next-results-renderer,
                        body.yp-system-pip-only .watch-below-the-player {
                            display: none !important;
                        }
                        body.yp-system-pip-only #player-container-id,
                        body.yp-system-pip-only .player-container,
                        body.yp-system-pip-only #player,
                        body.yp-system-pip-only #movie_player {
                            position: fixed !important;
                            top: 0 !important;
                            left: 0 !important;
                            width: 100vw !important;
                            height: 100vh !important;
                            z-index: 2147483645 !important;
                            background: #000000 !important;
                        }
                        body.yp-system-pip-only video.html5-main-video,
                        body.yp-system-pip-only video {
                            width: 100vw !important;
                            height: 100vh !important;
                            left: 0 !important;
                            top: 0 !important;
                            object-fit: contain !important;
                        }
                    `;
                }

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
            // 5. 잔여 프리롤/미드롤 영상 광고 안전 스킵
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
            // 6. 플레이어 워치독 & 시청 히스토리 기록 & 메타데이터 브릿지 보고
            // =========================================================================
            function watchdogAndReportMetadata() {
                if (window.__ypConfig.isBrowseLayer) return;
                try {
                    var video = document.querySelector('video');
                    var isWatchPage = location.pathname.indexOf('/watch') === 0;

                    if (isWatchPage && location.href.indexOf('v=') !== -1) {
                        var hList = window.__ypWatchHistory;
                        if (hList.length === 0 || hList[hList.length - 1] !== location.href) {
                            hList.push(location.href);
                            if (hList.length > 30) hList.shift();
                        }
                    }

                    var shouldKeepAlive = window.__ypInPipMode ||
                                          window.__ypInMiniCardMode ||
                                          window.__ypInBackground ||
                                          (Date.now() < window.__ypTransitioningModeUntil);

                    // 중요: window.__ypExplicitUserPause가 false(즉 원래 재생 중이던 상태)일 때만 자동 재개!
                    // 영상을 멈춘 상태에서 PiP나 백그라운드로 들어간 경우에는 절대 마음대로 자동 재생하지 않음!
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
            // 7. 네이티브 Kotlin 제어 API (일시정지 상태 존중 + 이전/다음 영상 전환)
            // =========================================================================
            window.__youPlayerApplyConfig = function(cfg) {
                var wasBrowse = window.__ypConfig.isBrowseLayer;
                window.__ypConfig = cfg;
                window.__ypConfig.isBrowseLayer = wasBrowse;
                ensureStyles();
                applyShortsDomFilter();
            };

            // 새 영상 로드 시에는 명시적 일시정지 플래그를 초기화하고 즉시 소리 켜고 재생
            window.__youPlayerPrepareNewVideo = function() {
                window.__ypExplicitUserPause = false;
                window.__ypTransitioningModeUntil = Date.now() + 2000;
            };

            // 미니 카드 모드로 축소/확대 시:
            // WebView 크기를 바꾸지 않고 상단 16:9 영역만 클리핑하므로 원본 비디오 비율이 100% 그대로 보존됨!
            window.__youPlayerSetMiniCardMode = function(mini) {
                var v = document.querySelector('video');
                if (v && v.paused) {
                    window.__ypExplicitUserPause = true;
                }
                window.__ypInMiniCardMode = !!mini;
                window.__ypTransitioningModeUntil = Date.now() + 1200;
                if (mini) {
                    try { window.scrollTo(0, 0); } catch (e) {}
                }
                updatePlayerLayoutClasses();
                if (!mini) {
                    // 큰 화면 복귀 시 유튜브 레이아웃 강제 동기화
                    try { window.dispatchEvent(new Event('resize')); } catch (e) {}
                } else if (v && !window.__ypExplicitUserPause) {
                    v.muted = false;
                    if (v.paused) {
                        try { v.play(); } catch (e) {}
                    }
                }
            };

            // 시스템 PiP 모드로 진입/해제 시:
            window.__youPlayerSetPipMode = function(enabled) {
                var v = document.querySelector('video');
                if (enabled && v && v.paused) {
                    window.__ypExplicitUserPause = true;
                }
                window.__ypInPipMode = !!enabled;
                window.__ypTransitioningModeUntil = Date.now() + 1500;
                updatePlayerLayoutClasses();
                if (!enabled) {
                    setTimeout(function() {
                        try { window.dispatchEvent(new Event('resize')); } catch (e) {}
                    }, 80);
                    setTimeout(function() {
                        try { window.dispatchEvent(new Event('resize')); } catch (e) {}
                    }, 260);
                } else if (v && !window.__ypExplicitUserPause && v.paused) {
                    try { v.play(); } catch (e) {}
                }
            };

            window.__youPlayerSetBackgroundState = function(inBg) {
                var v = document.querySelector('video');
                if (inBg && v && v.paused) {
                    window.__ypExplicitUserPause = true;
                }
                window.__ypInBackground = !!inBg;
                window.__ypTransitioningModeUntil = Date.now() + 1500;
                if (inBg && v && !window.__ypExplicitUserPause && v.paused) {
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

            // [미디어 출력 ⏭ 다음 영상 이동]
            window.__youPlayerNextVideo = function() {
                window.__ypExplicitUserPause = false;
                var player = document.querySelector('#movie_player');
                // 1) 재생목록/큐 안에서 nextVideo() 지원 시 호출
                if (player && typeof player.nextVideo === 'function') {
                    var beforeUrl = location.href;
                    try { player.nextVideo(); } catch (e) {}
                    setTimeout(function() {
                        if (location.href === beforeUrl) {
                            clickOrNavigateNextRecommendedVideo();
                        }
                    }, 350);
                    return;
                }
                clickOrNavigateNextRecommendedVideo();
            };

            function clickOrNavigateNextRecommendedVideo() {
                // 2) 플레이어 컨트롤의 다음 버튼 탐색
                var nextBtn = document.querySelector(
                    '.player-controls-middle-core-buttons button[aria-label*="다음"], ' +
                    '.player-controls-middle-core-buttons button[aria-label*="Next"], ' +
                    '.ytp-next-button'
                );
                if (nextBtn && !nextBtn.disabled) {
                    try { nextBtn.click(); return; } catch (e) {}
                }
                // 3) 하단 추천 다음 영상 첫 번째 항목으로 즉시 이동
                var nextAnchors = document.querySelectorAll(
                    'ytm-playlist-panel-video-renderer a[href*="/watch"], ' +
                    'ytm-video-with-context-renderer a[href*="/watch"], ' +
                    'ytm-compact-video-renderer a[href*="/watch"], ' +
                    'a.compact-media-item-image[href*="/watch"]'
                );
                var curVideoId = (location.search.match(/[?&]v=([^&]+)/) || [])[1] || '';
                for (var i = 0; i < nextAnchors.length; i++) {
                    var href = nextAnchors[i].href || '';
                    if (href.indexOf('/watch') !== -1 && (!curVideoId || href.indexOf(curVideoId) === -1)) {
                        location.href = href;
                        return;
                    }
                }
            }

            // [미디어 출력 ⏮ 이전 영상 이동]
            window.__youPlayerPreviousVideo = function() {
                window.__ypExplicitUserPause = false;
                // 1) 시청 히스토리 스택에 이전 영상이 있으면 즉시 이전 영상으로 이동
                var hList = window.__ypWatchHistory;
                if (hList && hList.length >= 2) {
                    hList.pop(); // 현재 영상 제거
                    var prevUrl = hList.pop();
                    if (prevUrl) {
                        location.href = prevUrl;
                        return;
                    }
                }
                // 2) 플레이어 컨트롤의 이전 버튼 확인
                var prevBtn = document.querySelector(
                    '.player-controls-middle-core-buttons button[aria-label*="이전"], ' +
                    '.player-controls-middle-core-buttons button[aria-label*="Previous"], ' +
                    '.ytp-prev-button'
                );
                if (prevBtn && !prevBtn.disabled) {
                    try { prevBtn.click(); return; } catch (e) {}
                }
                // 3) 이전 영상이 없으면 현재 영상의 처음(0초)부터 재생
                var v = document.querySelector('video');
                if (v) {
                    v.currentTime = 0;
                    try { v.play(); } catch (e) {}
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
                    ensureInstantUnmuteAndSmoothPlayback();
                    watchdogAndReportMetadata();
                }
            }, 200);
        })();
        """.trimIndent()
    }
}
