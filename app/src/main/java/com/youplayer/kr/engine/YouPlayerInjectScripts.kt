package com.youplayer.kr.engine

/**
 * YouPlayer KR v2 올인원 인젝션 스크립트 엔진:
 * 1) [광고 대기 0초 & 본 영상 오작동 스킵 완벽 해결]
 *    - JSON.parse / fetch / Response.json / ytInitialPlayerResponse 단계에서
 *      adPlacements, playerAds, adSlots, adBreakHeartbeatParams를 사전 삭제하여 광고 로딩 자체를 0초에 원천 제거.
 *    - 잔여 광고가 재생될 경우에만 엄격하게(#movie_player.ad-showing + 광고 길이 및 단일 src 검증) 스킵하여
 *      본 영상이 끝으로 점프해 다음 영상으로 넘어가는 버그를 100% 방지.
 * 2) [네이티브 PiP 모드 멈춤 해결]
 *    - PiP 진입 시 영상을 100vw x 100vh 전체화면으로 고정해 IntersectionObserver 가림으로 인한 일시정지 루프 차단.
 *    - 사용자 직접 터치나 명시적 일시정지가 아닌 유튜브 내부 자동 pause() 호출을 원천 무시.
 * 3) [유튜브 공식 앱 스타일 앱 내 미니 영상 PiP 플레이어]
 *    - 영상 시청(/watch) 중 뒤로가기를 눌러 목록으로 내려가면 우측 하단에 16:9 미니 영상 팝업창으로 축소되어
 *      음원뿐만 아니라 실제 영상과 소리가 함께 끊김 없이 계속 재생.
 * 4) [화면 꺼짐(Screen-Off) 백그라운드 재생 보강]
 *    - 화면이 꺼질 때 발생하는 blur / visibilitychange / decoder auto-pause를 즉시 감지해 무중단 재생 유지.
 */
object YouPlayerInjectScripts {

    fun buildMasterInjectionScript(
        adBlockEnabled: Boolean,
        hideShortsEnabled: Boolean,
        backgroundPlayEnabled: Boolean
    ): String {
        return """
        (function() {
            window.__ypConfig = {
                adBlock: $adBlockEnabled,
                hideShorts: $hideShortsEnabled,
                bgPlay: $backgroundPlayEnabled
            };

            if (window.__youPlayerInitialized) {
                if (window.__youPlayerApplyConfig) {
                    window.__youPlayerApplyConfig(window.__ypConfig);
                }
                return;
            }
            window.__youPlayerInitialized = true;

            window.__ypInPipMode = false;
            window.__ypInBackground = false;
            window.__ypInAppMiniVideo = false;
            window.__ypKeepPlayingOnBackUntil = 0;
            window.__ypExplicitUserPause = false;
            window.__ypLastUserTapTime = 0;
            window.__ypLastWatchLinkTapTime = 0;
            window.__ypPointerDownX = 0;
            window.__ypPointerDownY = 0;
            window.__ypLastSkippedAdSrc = '';
            window.__ypLastAdCountTime = 0;

            // 사용자가 화면을 단순 스크롤하는지, 실제 다른 영상을 클릭(탭)했는지 구분하여
            // 스크롤 중 미리보기 자동재생이 미니 영상 PiP를 가로채는 현상을 원천 차단
            window.addEventListener('pointerdown', function(e) {
                window.__ypPointerDownX = e.clientX || 0;
                window.__ypPointerDownY = e.clientY || 0;

                // 우측 하단 미니 영상창 클릭 시에는 본 영상(/watch) 화면으로 즉시 복귀
                if (window.__ypInAppMiniVideo) {
                    var playerBox = document.querySelector('#player-container-id, .player-container');
                    if (playerBox && playerBox.contains(e.target)) {
                        e.preventDefault();
                        e.stopPropagation();
                        window.__ypInAppMiniVideo = false;
                        updatePlayerLayoutClasses();
                        if (window.YouPlayerBridge && window.YouPlayerBridge.onRequestReturnToWatch) {
                            window.YouPlayerBridge.onRequestReturnToWatch();
                        }
                        return;
                    }
                }
                window.__ypLastUserTapTime = Date.now();
            }, true);

            window.addEventListener('click', function(e) {
                if (!window.__ypInAppMiniVideo) return;
                var playerBox = document.querySelector('#player-container-id, .player-container');
                if (playerBox && playerBox.contains(e.target)) return;

                // 스크롤 드래그가 아닌 실제 클릭(이동 거리 15px 미만)으로 새 영상을 선택한 경우에만 미니 영상 잠금 해제
                var dx = Math.abs((e.clientX || 0) - window.__ypPointerDownX);
                var dy = Math.abs((e.clientY || 0) - window.__ypPointerDownY);
                if (dx < 15 && dy < 15) {
                    var watchTarget = e.target.closest(
                        'a[href*="/watch"], ytm-video-with-context-renderer, ytm-compact-video-renderer, ytm-rich-item-renderer, ytm-playlist-panel-video-renderer'
                    );
                    if (watchTarget) {
                        window.__ypLastWatchLinkTapTime = Date.now();
                        window.__ypInAppMiniVideo = false;
                        updatePlayerLayoutClasses();
                    }
                }
            }, true);

            // =========================================================================
            // 1. [핵심] JSON 플레이어 응답 단계에서 광고 슬롯(adPlacements/adSlots) 사전 제거
            //    -> 광고를 불러오느라 기다리는 시간(6회 재시도 지연) 자체가 아예 발생하지 않음!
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
                    if ( key in obj && obj[key] !== undefined ) {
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

            // JSON.parse 후킹으로 /youtubei/v1/player 응답 내 광고 정의를 0초에 제거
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

            // Response.prototype.json 후킹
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

            // window.ytInitialPlayerResponse 프로퍼티 후킹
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
            // 2. [핵심] PiP 멈춤 · 화면 꺼짐 멈춤 · 뒤로가기 멈춤 완벽 방어 (Visibility & Pause 가드)
            // =========================================================================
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
                if (blockedEvents.indexOf(type) !== -1) {
                    return;
                }
                return origDocAddEvent(type, listener, options);
            };

            window.addEventListener = function(type, listener, options) {
                if (blockedEvents.indexOf(type) !== -1) {
                    return;
                }
                return origWinAddEvent(type, listener, options);
            };

            // 이미 등록된 visibilitychange / blur 이벤트도 캡처 단계에서 즉시 소멸
            for (var b = 0; b < blockedEvents.length; b++) {
                origDocAddEvent(blockedEvents[b], function(e) {
                    e.stopImmediatePropagation();
                }, true);
                origWinAddEvent(blockedEvents[b], function(e) {
                    e.stopImmediatePropagation();
                }, true);
            }

            // 유튜브 내부 사용자 비활성 타이머(_lact) 상시 최신화
            setInterval(function() {
                try { window._lact = Date.now(); } catch (e) {}
            }, 3000);

            // HTMLMediaElement.prototype.pause 후킹:
            // PiP 모드, 화면 꺼짐(백그라운드), 앱 내 미니 영상 모드, 뒤로가기 전환 중에는
            // 사용자가 직접 일시정지를 누른 경우가 아니면 유튜브의 자동 pause()를 원천 거부!
            try {
                var origPause = HTMLMediaElement.prototype.pause;
                HTMLMediaElement.prototype.pause = function() {
                    var isEnded = this.ended || (isFinite(this.duration) && this.duration > 0 && this.currentTime >= this.duration - 0.4);
                    if (isEnded) {
                        return origPause.apply(this, arguments);
                    }

                    if (window.__ypExplicitUserPause) {
                        return origPause.apply(this, arguments);
                    }

                    var protectedMode = window.__ypInPipMode ||
                                        window.__ypInBackground ||
                                        window.__ypInAppMiniVideo ||
                                        (Date.now() < window.__ypKeepPlayingOnBackUntil);

                    // 보호 모드(PiP / 화면꺼짐 / 미니영상 / 뒤로가기)에서는 유튜브 시스템의 강제 pause()를 무시!
                    if (protectedMode) {
                        var self = this;
                        setTimeout(function() {
                            if (!window.__ypExplicitUserPause && self.paused) {
                                try { self.play(); } catch (e) {}
                            }
                        }, 50);
                        return;
                    }

                    // 일반 화면에서도 사용자가 화면을 터치한 지 700ms가 넘었는데 백그라운드 전환 등으로 혼자 멈추려 할 때 방어
                    if (window.__ypConfig && window.__ypConfig.bgPlay && (Date.now() - window.__ypLastUserTapTime > 700) && document.visibilityState !== 'visible') {
                        return;
                    }

                    return origPause.apply(this, arguments);
                };
            } catch (e) {}

            // =========================================================================
            // 3. 레이아웃 모드 제어 & 스크롤 시 인라인 미리보기 가로채기 방지:
            //    (A) 네이티브 시스템 PiP 모드 (yp-system-pip-mode): 영상을 100vw x 100vh 전체화면 고정
            //    (B) 앱 내 플로팅 미니 영상 모드 (yp-inapp-mini-video): 뒤로가기 시 홈에서 작은 영상+소리 재생
            // =========================================================================
            function disableFeedInlinePreviewAndProtectMiniVideo() {
                // 1) 유튜브 모바일 설정(ytcfg)에서 스크롤 인라인 미리보기 자동재생 비활성화
                try {
                    if (window.ytcfg && window.ytcfg.data_ && window.ytcfg.data_.EXPERIMENT_FLAGS) {
                        var flags = window.ytcfg.data_.EXPERIMENT_FLAGS;
                        flags.enable_inline_muted_on_mobile = false;
                        flags.mweb_enable_inline_playback = false;
                        flags.web_modern_inline_playback = false;
                        flags.inline_muted_at_start = false;
                    }
                } catch (e) {}

                // 2) 미니 영상 재생 중일 때 스크롤 미리보기가 #movie_player를 가로채서 다른 영상을 로드하거나 멈추는 것을 차단
                var player = document.querySelector('#movie_player');
                if (player && !player.__ypMiniGuardInstalled) {
                    player.__ypMiniGuardInstalled = true;
                    var methodsToGuard = ['loadVideoByPlayerVars', 'loadVideoById', 'cueVideoById', 'cueVideoByPlayerVars', 'stopVideo', 'clearVideo'];
                    for (var m = 0; m < methodsToGuard.length; m++) {
                        (function(methodName) {
                            var origMethod = player[methodName];
                            if (typeof origMethod === 'function') {
                                player[methodName] = function() {
                                    var userExplicitlyTappedVideo = (Date.now() - window.__ypLastWatchLinkTapTime) < 2000;
                                    var onWatch = location.pathname.indexOf('/watch') === 0;
                                    if (window.__ypInAppMiniVideo && !onWatch && !userExplicitlyTappedVideo) {
                                        // 홈/검색 피드 스크롤 중 인라인 미리보기가 미니 플레이어를 덮어쓰려는 시도 무시!
                                        return;
                                    }
                                    return origMethod.apply(this, arguments);
                                };
                            }
                        })(methodsToGuard[m]);
                    }
                }

                // 3) 미니 영상 재생 중 스크롤 미리보기 로직이 음소거(muted)시키는 현상 방어
                if (window.__ypInAppMiniVideo) {
                    var v = document.querySelector('video');
                    if (v && v.muted) {
                        v.muted = false;
                    }
                }
            }

            function updatePlayerLayoutClasses() {
                var body = document.body;
                if (!body) return;

                disableFeedInlinePreviewAndProtectMiniVideo();

                // 1) 시스템 네이티브 PiP 모드
                if (window.__ypInPipMode) {
                    body.classList.add('yp-system-pip-mode');
                    body.classList.remove('yp-inapp-mini-video');
                    forceVideoContainerVisible();
                    return;
                } else {
                    body.classList.remove('yp-system-pip-mode');
                }

                // 2) 앱 내 플로팅 미니 영상 모드 (/watch가 아닌 홈/검색 화면에서 미니 영상이 활성화된 경우)
                var isWatchPage = location.pathname.indexOf('/watch') === 0;
                var video = document.querySelector('video');
                var hasActiveVideo = !!(video && (video.src || video.currentSrc) && !video.ended);

                if (!isWatchPage && window.__ypInAppMiniVideo && hasActiveVideo) {
                    body.classList.add('yp-inapp-mini-video');
                    forceVideoContainerVisible();
                } else {
                    if (isWatchPage && (Date.now() - window.__ypKeepPlayingOnBackUntil > 0)) {
                        window.__ypInAppMiniVideo = false;
                    }
                    body.classList.remove('yp-inapp-mini-video');
                }
            }

            function forceVideoContainerVisible() {
                var selectors = ['#player-container-id', '.player-container', '#player', '#movie_player', 'video.html5-main-video'];
                for (var i = 0; i < selectors.length; i++) {
                    var el = document.querySelector(selectors[i]);
                    if (el) {
                        el.removeAttribute('hidden');
                        if (el.style.display === 'none') {
                            el.style.removeProperty('display');
                        }
                        if (el.style.visibility === 'hidden') {
                            el.style.removeProperty('visibility');
                        }
                    }
                }
            }

            // =========================================================================
            // 4. CSS 엔진 (광고 배너 숨김 + 쇼츠 숨김 + 시스템 PiP 전체화면 + 앱 내 미니 영상 PiP)
            // =========================================================================
            function ensureStyles() {
                var head = document.head || document.documentElement;
                if (!head) return;

                // (A) 시스템 PiP & 앱 내 플로팅 미니 영상 PiP 레이아웃 스타일
                var pipStyle = document.getElementById('youplayer-pip-layout-css');
                if (!pipStyle) {
                    pipStyle = document.createElement('style');
                    pipStyle.id = 'youplayer-pip-layout-css';
                    head.appendChild(pipStyle);
                    pipStyle.textContent = `
                        /* 1) 네이티브 시스템 PiP 팝업 모드: 상단 헤더를 숨기고 영상을 100% 꽉 채워 IntersectionObserver 멈춤 방지 */
                        body.yp-system-pip-mode ytm-mobile-topbar-renderer,
                        body.yp-system-pip-mode #header-bar,
                        body.yp-system-pip-mode ytm-pivot-bar-renderer,
                        body.yp-system-pip-mode .player-controls-content,
                        body.yp-system-pip-mode .ytp-chrome-top,
                        body.yp-system-pip-mode .ytp-chrome-bottom {
                            display: none !important;
                        }
                        body.yp-system-pip-mode #player-container-id,
                        body.yp-system-pip-mode .player-container,
                        body.yp-system-pip-mode #player,
                        body.yp-system-pip-mode #movie_player {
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
                            z-index: 2147483647 !important;
                            background: #000000 !important;
                            margin: 0 !important;
                            padding: 0 !important;
                            transform: none !important;
                        }
                        body.yp-system-pip-mode video.html5-main-video,
                        body.yp-system-pip-mode video {
                            display: block !important;
                            visibility: visible !important;
                            width: 100vw !important;
                            height: 100vh !important;
                            left: 0 !important;
                            top: 0 !important;
                            object-fit: contain !important;
                        }

                        /* 2) 유튜브 공식 앱 스타일: 뒤로가기/목록 탐색 시 우측 하단 16:9 플로팅 미니 영상 플레이어 */
                        body.yp-inapp-mini-video #player-container-id,
                        body.yp-inapp-mini-video .player-container {
                            display: block !important;
                            visibility: visible !important;
                            opacity: 1 !important;
                            position: fixed !important;
                            right: 12px !important;
                            bottom: 68px !important;
                            top: auto !important;
                            left: auto !important;
                            width: 184px !important;
                            height: 104px !important;
                            min-width: 184px !important;
                            min-height: 104px !important;
                            max-width: 184px !important;
                            max-height: 104px !important;
                            z-index: 2147483640 !important;
                            border-radius: 12px !important;
                            overflow: hidden !important;
                            box-shadow: 0 12px 32px rgba(0, 0, 0, 0.92) !important;
                            border: 1.5px solid #10B981 !important;
                            background: #000000 !important;
                            pointer-events: auto !important;
                            transform: none !important;
                        }
                        body.yp-inapp-mini-video #player,
                        body.yp-inapp-mini-video #movie_player,
                        body.yp-inapp-mini-video .html5-video-container {
                            display: block !important;
                            visibility: visible !important;
                            width: 100% !important;
                            height: 100% !important;
                        }
                        body.yp-inapp-mini-video video.html5-main-video,
                        body.yp-inapp-mini-video video {
                            display: block !important;
                            visibility: visible !important;
                            width: 100% !important;
                            height: 100% !important;
                            left: 0 !important;
                            top: 0 !important;
                            object-fit: cover !important;
                        }
                        body.yp-inapp-mini-video #player-container-id .player-controls-content,
                        body.yp-inapp-mini-video #player-container-id .ytp-chrome-top,
                        body.yp-inapp-mini-video #player-container-id .ytp-chrome-bottom,
                        body.yp-inapp-mini-video #player-container-id .ytm-autonav-bar,
                        ytm-thumbnail-overlay-inline-unmute-renderer,
                        .inline-player-overlay {
                            display: none !important;
                        }
                    `;
                }

                // (B) 피드 광고 배너 및 프로모션 오버레이 숨김 스타일
                var adStyle = document.getElementById('youplayer-adblock-css');
                if (!adStyle) {
                    adStyle = document.createElement('style');
                    adStyle.id = 'youplayer-adblock-css';
                    head.appendChild(adStyle);
                }
                if (window.__ypConfig.adBlock) {
                    adStyle.textContent = `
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
                        .upsell-dialog-renderer {
                            display: none !important;
                        }
                    `;
                } else {
                    adStyle.textContent = '';
                }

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

                if (hide && location.pathname.indexOf('/shorts/') === 0) {
                    location.replace('https://m.youtube.com/');
                }
            }

            // =========================================================================
            // 5. [안전 보정] 잔여 프리롤/미드롤 영상 광고 스킵 엔진
            //    (본 영상을 광고로 오인해 다음 영상으로 건너뛰는 현상을 100% 방지)
            // =========================================================================
            function safeSkipResidualVideoAd() {
                if (!window.__ypConfig || !window.__ypConfig.adBlock) return;

                var player = document.querySelector('#movie_player');
                if (!player) return;

                // 반드시 #movie_player에 ad-showing 또는 ad-interrupting 클래스가 있을 때만 광고로 판정!
                var isStrictlyAd = player.classList.contains('ad-showing') || player.classList.contains('ad-interrupting');
                var video = player.querySelector('video.html5-main-video, video');

                if (!isStrictlyAd) {
                    // 본 영상 재생 중에는 항상 정상 배속(1.0) 보장
                    if (video && video.playbackRate > 2.0) {
                        video.playbackRate = 1.0;
                        video.muted = false;
                    }
                    return;
                }

                // 1) 화면에 실제로 보이는(offsetParent !== null) 스킵 버튼이 있으면 즉시 클릭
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

                // 2) 광고 영상 스트림이 실제로 로드된 상태(readyState >= 2, duration < 180초)에서
                //    동일 광고 src당 딱 1회만 끝 직전(duration - 0.3초)으로 안전하게 이동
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
            // 6. 재생 상태 워치독 & 네이티브 브릿지 동기화
            // =========================================================================
            function watchdogAndReportMetadata() {
                try {
                    var video = document.querySelector('video');
                    var isWatchPage = location.pathname.indexOf('/watch') === 0;

                    // PiP / 백그라운드(화면꺼짐) / 앱 내 미니 영상 상태에서 비정상 일시정지 시 즉시 자동 재개
                    var shouldKeepAlive = window.__ypInPipMode ||
                                          window.__ypInBackground ||
                                          window.__ypInAppMiniVideo ||
                                          (Date.now() < window.__ypKeepPlayingOnBackUntil);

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
            // 7. 네이티브 Kotlin에서 호출하는 제어 함수들
            // =========================================================================
            window.__youPlayerApplyConfig = function(cfg) {
                window.__ypConfig = cfg;
                ensureStyles();
                applyShortsDomFilter();
            };

            // 뒤로가기(/watch -> 무조건 홈 화면 직행) 시 이전 영상 히스토리로 돌아가지 않고
            // 곧바로 SPA 홈 화면('/')으로 전환하면서 우측 하단 플로팅 미니 영상창으로 영상+소리를 유지!
            window.__youPlayerNavigateToHomeWithMiniVideo = function() {
                window.__ypKeepPlayingOnBackUntil = Date.now() + 5000;
                window.__ypExplicitUserPause = false;
                window.__ypInAppMiniVideo = true;
                var v = document.querySelector('video');
                if (v) {
                    window.__ypWasPlayingBeforeBack = !v.paused;
                    v.muted = false;
                    if (v.paused) {
                        try { v.play(); } catch (e) {}
                    }
                }

                // SPA 내부에서 페이지 새로고침 없이 즉시 홈 화면('/')으로 라우팅 (미니 영상 DOM 유지)
                var navigated = false;
                var homeSelectors = [
                    'ytm-pivot-bar-item-renderer .pivot-w2w',
                    'ytm-mobile-topbar-renderer a.mobile-topbar-header-endpoint',
                    'ytm-mobile-topbar-renderer a[href="/"]',
                    'a#home-icon',
                    '.mobile-topbar-header-content a[href="/"]'
                ];
                for (var i = 0; i < homeSelectors.length; i++) {
                    var el = document.querySelector(homeSelectors[i]);
                    if (el) {
                        var clickable = el.closest('a, ytm-pivot-bar-item-renderer, button') || el;
                        try {
                            clickable.click();
                            navigated = true;
                            break;
                        } catch (e) {}
                    }
                }

                if (!navigated) {
                    try {
                        var tempLink = document.createElement('a');
                        tempLink.href = '/';
                        tempLink.style.display = 'none';
                        (document.querySelector('ytm-app') || document.body).appendChild(tempLink);
                        tempLink.click();
                        setTimeout(function() { try { tempLink.remove(); } catch (e) {} }, 100);
                    } catch (e) {
                        history.pushState({}, '', '/');
                        window.dispatchEvent(new PopStateEvent('popstate'));
                    }
                }

                setTimeout(updatePlayerLayoutClasses, 50);
                setTimeout(updatePlayerLayoutClasses, 200);
                setTimeout(updatePlayerLayoutClasses, 500);
                setTimeout(updatePlayerLayoutClasses, 1000);
            };

            window.__youPlayerPrepareBackgroundBack = window.__youPlayerNavigateToHomeWithMiniVideo;

            // 네이티브 시스템 16:9 PiP 진입/해제 시 호출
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

            // 화면 꺼짐(Screen-Off) 또는 앱 백그라운드 전환 시 호출
            window.__youPlayerSetBackgroundState = function(inBg) {
                window.__ypInBackground = !!inBg;
                var v = document.querySelector('video');
                if (inBg && v && v.paused && !window.__ypExplicitUserPause) {
                    try { v.play(); } catch (e) {}
                }
            };

            // 앱 내 미니 영상창 및 미니바 닫기
            window.__youPlayerCloseMiniPlayer = function() {
                window.__ypInAppMiniVideo = false;
                window.__ypExplicitUserPause = true;
                updatePlayerLayoutClasses();
                var v = document.querySelector('video');
                if (v) {
                    try { v.pause(); } catch (e) {}
                }
            };

            // 미니바 / PiP / 알림바에서 재생·일시정지 버튼 클릭 시 호출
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
                safeSkipResidualVideoAd();
                watchdogAndReportMetadata();
            }, 200);
        })();
        """.trimIndent()
    }
}
