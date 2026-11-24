package com.youplayer.kr.engine

/**
 * YouPlayer KR 전용 올인원 인젝션 스크립트 엔진:
 * 1) 광고 0초 스킵 & 스폰서 배너/프로모션 팝업 CSS/DOM 완벽 제거
 * 2) 쇼츠(Shorts) 하단 탭 및 피드 쇼츠 선반(Shelf) 실시간 ON/OFF 토글
 * 3) 백그라운드(화면 꺼짐) 재생을 위한 Page Visibility API 우회 & 자동 일시정지 방어
 * 4) 영상 시청(/watch) 중 뒤로가기(WebView.goBack) 시 오디오/미니바 재생 유지 보정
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
            window.__ypKeepPlayingOnBackUntil = 0;
            window.__ypExplicitUserPause = false;
            window.__ypLastAdSkipStamp = 0;

            // =========================================================================
            // 1. 백그라운드 & 화면 꺼짐 재생 + 뒤로가기 시 재생 끊김 방지 (Visibility & Pause 방어)
            // =========================================================================
            try {
                Object.defineProperty(document, 'hidden', { get: function() { return false; }, configurable: true });
                Object.defineProperty(document, 'webkitHidden', { get: function() { return false; }, configurable: true });
                Object.defineProperty(document, 'visibilityState', { get: function() { return 'visible'; }, configurable: true });
                Object.defineProperty(document, 'webkitVisibilityState', { get: function() { return 'visible'; }, configurable: true });
            } catch (e) {}

            var blockedEvents = ['visibilitychange', 'webkitvisibilitychange', 'mozvisibilitychange', 'pagehide', 'blur'];
            var origDocAddEvent = document.addEventListener.bind(document);
            var origWinAddEvent = window.addEventListener.bind(window);

            document.addEventListener = function(type, listener, options) {
                if (window.__ypConfig && window.__ypConfig.bgPlay && blockedEvents.indexOf(type) !== -1) {
                    return;
                }
                return origDocAddEvent(type, listener, options);
            };

            window.addEventListener = function(type, listener, options) {
                if (window.__ypConfig && window.__ypConfig.bgPlay && (type === 'blur' || type === 'pagehide' || type === 'visibilitychange')) {
                    return;
                }
                return origWinAddEvent(type, listener, options);
            };

            // 유튜브 내부 _lact (사용자 활동 타이머)를 주기적으로 갱신하여 장시간 백그라운드 재생 시 자동 멈춤 방지
            setInterval(function() {
                if (window.__ypConfig && window.__ypConfig.bgPlay) {
                    try { window._lact = Date.now(); } catch (e) {}
                }
            }, 4000);

            // 뒤로가기(WebView.goBack) 직전 호출되어 SPA 라우터의 강제 pause()를 3.5초간 방어
            window.__youPlayerPrepareBackgroundBack = function() {
                window.__ypKeepPlayingOnBackUntil = Date.now() + 3500;
                window.__ypExplicitUserPause = false;
                var v = document.querySelector('video');
                if (v && !v.paused) {
                    window.__ypWasPlayingBeforeBack = true;
                    window.__ypSavedTimeBeforeBack = v.currentTime || 0;
                }
            };

            // HTMLMediaElement.prototype.pause 후킹: 뒤로가기 전환 중 시스템이 강제 일시정지하는 것을 차단
            try {
                var origPause = HTMLMediaElement.prototype.pause;
                HTMLMediaElement.prototype.pause = function() {
                    if (Date.now() < window.__ypKeepPlayingOnBackUntil && !window.__ypExplicitUserPause) {
                        var self = this;
                        setTimeout(function() {
                            try { self.play(); } catch (e) {}
                        }, 80);
                        return;
                    }
                    return origPause.apply(this, arguments);
                };
            } catch (e) {}

            // =========================================================================
            // 2. 다크 미니멀 UI 보정 & 광고 DOM 제거 & 쇼츠(Shorts) 숨김 CSS 엔진
            // =========================================================================
            function ensureStyles() {
                var head = document.head || document.documentElement;
                if (!head) return;

                // (A) 광고 및 프로모션 배너 숨김 스타일
                var adStyle = document.getElementById('youplayer-adblock-css');
                if (!adStyle) {
                    adStyle = document.createElement('style');
                    adStyle.id = 'youplayer-adblock-css';
                    head.appendChild(adStyle);
                }
                if (window.__ypConfig.adBlock) {
                    adStyle.textContent = `
                        .video-ads,
                        .ytp-ad-module,
                        .ytp-ad-overlay-container,
                        .ytp-ad-message-container,
                        .ytp-ad-image-overlay,
                        .ytp-ad-text-overlay,
                        .ytp-ad-player-overlay,
                        .ytp-ad-action-interstitial,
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
                        ytd-DisplayAdRenderer,
                        ytm-mealbar-promo-renderer,
                        ytm-statement-banner-renderer,
                        ytm-brand-video-shelf-renderer,
                        ytm-clarification-renderer,
                        .upsell-dialog-renderer,
                        .ytp-paid-content-overlay {
                            display: none !important;
                            height: 0 !important;
                            min-height: 0 !important;
                            margin: 0 !important;
                            padding: 0 !important;
                            opacity: 0 !important;
                            pointer-events: none !important;
                        }
                    `;
                } else {
                    adStyle.textContent = '';
                }

                // (B) 쇼츠(Shorts) 탭 및 피드 선반 숨김 스타일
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

            // 구형 WebView 엔진(:has 미지원 환경)까지 완벽 대응하는 쇼츠 DOM 직접 제어 함수
            function applyShortsDomFilter() {
                var hide = !!(window.__ypConfig && window.__ypConfig.hideShorts);

                // 1) 하단 네비게이션 Shorts 탭 숨김/복원
                var pivotItems = document.querySelectorAll('ytm-pivot-bar-item-renderer');
                for (var i = 0; i < pivotItems.length; i++) {
                    var item = pivotItems[i];
                    var html = item.innerHTML || '';
                    var text = (item.textContent || '').trim().toLowerCase();
                    if (html.indexOf('pivot-shorts') !== -1 || text === 'shorts' || text === '쇼츠') {
                        item.style.setProperty('display', hide ? 'none' : '', 'important');
                    }
                }

                // 2) 피드 중간의 쇼츠 선반(Shelf) 및 쇼츠 카드 컨테이너 숨김/복원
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

                // 3) 만약 쇼츠 숨김 상태에서 /shorts/ URL로 직접 진입한 경우 홈으로 부드럽게 이동
                if (hide && location.pathname.indexOf('/shorts/') === 0) {
                    location.replace('https://m.youtube.com/');
                }
            }

            // =========================================================================
            // 3. 프리롤/미드롤 영상 광고 0초 즉시 스킵 엔진
            // =========================================================================
            function skipVideoAdsImmediately() {
                if (!window.__ypConfig || !window.__ypConfig.adBlock) return;

                var player = document.querySelector('#movie_player, .html5-video-player');
                var isAdShowing = false;

                if (player && (player.classList.contains('ad-showing') || player.classList.contains('ad-interrupting'))) {
                    isAdShowing = true;
                }
                if (document.querySelector('.ytp-ad-player-overlay, .ytp-ad-player-overlay-layout, .ad-showing video')) {
                    isAdShowing = true;
                }

                // 스킵 버튼이 존재하면 대기 시간 없이 즉시 클릭
                var skipSelectors = [
                    '.ytp-ad-skip-button',
                    '.ytp-ad-skip-button-modern',
                    '.ytp-skip-ad-button',
                    '.ytp-ad-skip-button-container button',
                    '.ytp-ad-skip-button-slot button',
                    '.ytp-ad-overlay-close-button'
                ];
                for (var s = 0; s < skipSelectors.length; s++) {
                    var btn = document.querySelector(skipSelectors[s]);
                    if (btn) {
                        try { btn.click(); } catch (e) {}
                        isAdShowing = true;
                    }
                }

                if (isAdShowing) {
                    var video = document.querySelector('video.html5-main-video, video');
                    if (video) {
                        try {
                            video.muted = true;
                            video.playbackRate = 16.0;
                            if (isFinite(video.duration) && video.duration > 0.5) {
                                video.currentTime = video.duration;
                            } else {
                                video.currentTime += 120;
                            }
                        } catch (e) {}
                    }

                    var now = Date.now();
                    if (now - window.__ypLastAdSkipStamp > 1800) {
                        window.__ypLastAdSkipStamp = now;
                        try {
                            if (window.YouPlayerBridge && window.YouPlayerBridge.onAdBlocked) {
                                window.YouPlayerBridge.onAdBlocked();
                            }
                        } catch (e) {}
                    }
                } else {
                    // 광고 종료 후 일반 영상의 재생 속도가 16배속에 머물지 않도록 1배속 복원
                    var mainVideo = document.querySelector('video.html5-main-video, video');
                    if (mainVideo && mainVideo.playbackRate > 2.0) {
                        mainVideo.playbackRate = 1.0;
                        mainVideo.muted = false;
                    }
                }
            }

            // =========================================================================
            // 4. 현재 재생 영상 메타데이터 및 재생 상태 브릿지 동기화
            // =========================================================================
            function reportPlaybackMetadata() {
                try {
                    var video = document.querySelector('video');
                    var isWatchPage = location.pathname.indexOf('/watch') === 0;
                    var isPlaying = !!(video && !video.paused && !video.ended && video.readyState > 1);

                    // 뒤로가기 직후(/watch -> 목록)에도 백그라운드에서 video가 재생 중이면 미니바 유지
                    if (!isWatchPage && Date.now() < window.__ypKeepPlayingOnBackUntil && video && video.paused && window.__ypWasPlayingBeforeBack) {
                        try { video.play(); isPlaying = true; } catch (e) {}
                    }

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

                    var rawTitle = titleEl ? (titleEl.textContent || '').trim() : (document.title || '').replace(' - YouTube', '').trim();
                    var rawChannel = channelEl ? (channelEl.textContent || '').trim() : 'YouPlayer KR';
                    var curTime = (video && isFinite(video.currentTime)) ? video.currentTime : 0;

                    if (window.YouPlayerBridge && window.YouPlayerBridge.onPlaybackStateChanged) {
                        window.YouPlayerBridge.onPlaybackStateChanged(
                            rawTitle || 'YouTube 미디어',
                            rawChannel || 'YouPlayer KR',
                            location.href,
                            isPlaying,
                            isWatchPage,
                            curTime
                        );
                    }
                } catch (e) {}
            }

            // =========================================================================
            // 5. 외부(네이티브 UI)에서 즉시 호출 가능한 제어 API
            // =========================================================================
            window.__youPlayerApplyConfig = function(cfg) {
                window.__ypConfig = cfg;
                ensureStyles();
                applyShortsDomFilter();
                skipVideoAdsImmediately();
            };

            window.__youPlayerSetShortsHidden = function(hide) {
                window.__ypConfig.hideShorts = !!hide;
                ensureStyles();
                applyShortsDomFilter();
            };

            window.__youPlayerTogglePlayPause = function() {
                var v = document.querySelector('video');
                if (!v) return false;
                if (v.paused) {
                    window.__ypExplicitUserPause = false;
                    v.play();
                    return true;
                } else {
                    window.__ypExplicitUserPause = true;
                    v.pause();
                    return false;
                }
            };

            window.__youPlayerSeekBy = function(seconds) {
                var v = document.querySelector('video');
                if (v && isFinite(v.currentTime)) {
                    v.currentTime = Math.max(0, v.currentTime + seconds);
                }
            };

            // 초기 실행 및 주기적 감시 루프
            ensureStyles();
            applyShortsDomFilter();
            skipVideoAdsImmediately();

            setInterval(function() {
                ensureStyles();
                applyShortsDomFilter();
                skipVideoAdsImmediately();
                reportPlaybackMetadata();
            }, 220);

            var observer = new MutationObserver(function() {
                skipVideoAdsImmediately();
                applyShortsDomFilter();
            });
            if (document.documentElement) {
                observer.observe(document.documentElement, { childList: true, subtree: true });
            }
        })();
        """.trimIndent()
    }
}
