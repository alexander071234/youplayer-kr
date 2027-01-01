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
        hideEndScreenEnabled: Boolean = true,
        blockAutoCaptionsEnabled: Boolean = true,
        musicModeEnabled: Boolean = false,
        hideCommunityPostsEnabled: Boolean = true,
        channelSearchEnabled: Boolean = true,
        loopSingleTrackEnabled: Boolean = false,
        skipWatchedAutoNextEnabled: Boolean = true,
        incognitoModeEnabled: Boolean = false,
        tabletLayoutEnabled: Boolean = false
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
                hideEndScreen: $hideEndScreenEnabled,
                blockAutoCaptions: $blockAutoCaptionsEnabled,
                musicMode: $musicModeEnabled,
                hideCommunityPosts: $hideCommunityPostsEnabled,
                channelSearch: $channelSearchEnabled,
                loopSingleTrack: $loopSingleTrackEnabled,
                skipWatchedAutoNext: $skipWatchedAutoNextEnabled,
                incognitoMode: $incognitoModeEnabled,
                tabletLayout: $tabletLayoutEnabled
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

            function extractVideoIdFromUrl(u) {
                if (!u) return '';
                var m = u.match(/[?&]v=([a-zA-Z0-9_-]{11})/);
                if (m) return m[1];
                var s = u.match(/(?:youtu\.be\/|\/shorts\/|\/embed\/)([a-zA-Z0-9_-]{11})/);
                return s ? s[1] : '';
            }

            function getPlayedVideoIds() {
                if (Array.isArray(window.__ypPlayedVideoIds)) return window.__ypPlayedVideoIds;
                try {
                    var raw = sessionStorage.getItem('yp_played_vids_v1');
                    var parsed = raw ? JSON.parse(raw) : [];
                    window.__ypPlayedVideoIds = Array.isArray(parsed) ? parsed : [];
                } catch (e) {
                    window.__ypPlayedVideoIds = [];
                }
                return window.__ypPlayedVideoIds;
            }

            function recordPlayedVideoId(vid) {
                if (!vid) return;
                var list = getPlayedVideoIds();
                if (list.indexOf(vid) === -1) {
                    list.push(vid);
                    if (list.length > 60) list.shift();
                    try {
                        sessionStorage.setItem('yp_played_vids_v1', JSON.stringify(list));
                    } catch (e) {}
                }
            }

            // =========================================================================
            // 0. 네트워크 환경 맞춤형 적응형 스트리밍(ABR) 보존
            //    (인위적인 100Mbps 속도 위장을 제거하여 실제 와이파이/데이터 환경에 맞는 최적 화질과 빠른 초기 로딩 보장)
            // =========================================================================
            try {
                if (!window.__ypConfig.autoHighQuality) {
                    localStorage.removeItem('yt-player-quality');
                }
            } catch (e) {}

            function createSvgIcon(pathD) {
                var svgNS = 'http://www.w3.org/2000/svg';
                var svg = document.createElementNS(svgNS, 'svg');
                svg.setAttribute('viewBox', '0 0 24 24');
                svg.setAttribute('width', '19');
                svg.setAttribute('height', '19');
                svg.setAttribute('fill', 'currentColor');
                var path = document.createElementNS(svgNS, 'path');
                path.setAttribute('d', pathD);
                svg.appendChild(path);
                return svg;
            }

            // =========================================================================
            // [1계층 전용] 홈/검색 탐색 뷰: 영상 클릭 가로채기 & 미리보기 오디오/디코더 완벽 차단
            // =========================================================================
            if (window.__ypConfig.isBrowseLayer) {
                // 1계층 탐색 뷰에서는 인라인 미리보기 자동재생 및 오디오를 원천 차단 (단, /shorts 시청 페이지는 정상 재생 허용)
                if (!window.__ypBrowsePlayBlocked) {
                    window.__ypBrowsePlayBlocked = true;
                    try {
                        var origBrowsePlay = HTMLMediaElement.prototype.play;
                        HTMLMediaElement.prototype.play = function() {
                            if (location.pathname.indexOf('/shorts') === 0) {
                                return origBrowsePlay.apply(this, arguments);
                            }
                            try {
                                this.muted = true;
                                this.volume = 0;
                                this.removeAttribute('autoplay');
                                this.pause();
                            } catch (e) {}
                            return Promise.resolve();
                        };

                        function killBrowsePreviewMedia(ev) {
                            if (location.pathname.indexOf('/shorts') === 0) return;
                            var el = ev && ev.target;
                            if (el && (el.tagName === 'VIDEO' || el.tagName === 'AUDIO')) {
                                try {
                                    el.muted = true;
                                    el.volume = 0;
                                    el.removeAttribute('autoplay');
                                    if (!el.paused) el.pause();
                                } catch (e) {}
                            }
                        }
                        document.addEventListener('play', killBrowsePreviewMedia, true);
                        document.addEventListener('playing', killBrowsePreviewMedia, true);
                        document.addEventListener('loadeddata', killBrowsePreviewMedia, true);
                    } catch (e) {}
                    try {
                        var previewStyle = document.createElement('style');
                        previewStyle.id = 'yp-disable-browse-preview';
                        previewStyle.textContent =
                            'ytm-inline-player, #inline-preview-player, ytm-video-preview, ' +
                            '.ytm-inline-player-renderer, ytm-thumbnail-overlay-inline-playback-renderer { ' +
                            'display: none !important; opacity: 0 !important; pointer-events: none !important; } ' +
                            /* 첫 화면 썸네일 선명도·색감(윤택) 업그레이드 + 탐색 시 한 화면에 더 많이 보이도록 여백 최적화 */
                            'ytm-video-with-context-renderer img.yt-core-image, ' +
                            'ytm-thumbnail-cover img, ' +
                            '.video-thumbnail-img { ' +
                            'filter: contrast(1.05) saturate(1.10) !important; ' +
                            'image-rendering: -webkit-optimize-contrast !important; } ' +
                            'ytm-rich-item-renderer, ytm-video-with-context-renderer { ' +
                            'margin-bottom: 4px !important; } ' +
                            'ytm-video-with-context-renderer .details { ' +
                            'padding-top: 8px !important; padding-bottom: 10px !important; }';
                        (document.head || document.documentElement).appendChild(previewStyle);
                    } catch (e) {}
                }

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

                var lastShortsNotifyPath = '';
                function getChannelBasePath(pathname) {
                    if (!pathname) return null;
                    var m = pathname.match(/^(\/@[^\/]+|\/channel\/[^\/]+|\/c\/[^\/]+|\/user\/[^\/]+)/);
                    return m ? m[1] : null;
                }

                function openChannelSearchModal(basePath) {
                    var existing = document.getElementById('yp-channel-search-modal');
                    if (existing && existing.parentNode) existing.parentNode.removeChild(existing);

                    var overlay = document.createElement('div');
                    overlay.id = 'yp-channel-search-modal';
                    overlay.style.cssText = 'position:fixed;inset:0;background:rgba(0,0,0,0.68);z-index:2147483647;display:flex;align-items:flex-start;justify-content:center;padding-top:84px;';

                    var box = document.createElement('div');
                    box.style.cssText = 'width:88%;max-width:380px;background:#14161B;border:1px solid #2D3340;border-radius:14px;padding:16px;box-shadow:0 12px 32px rgba(0,0,0,0.65);font-family:sans-serif;';

                    var title = document.createElement('div');
                    title.textContent = '🔍 채널 내 검색';
                    title.style.cssText = 'color:#F8FAFC;font-size:15px;font-weight:700;margin-bottom:10px;';

                    var input = document.createElement('input');
                    input.type = 'search';
                    input.placeholder = '이 채널에서 찾을 검색어 입력...';
                    input.style.cssText = 'width:100%;box-sizing:border-box;padding:10px 12px;border-radius:10px;border:1px solid #334155;background:#0B0D11;color:#F8FAFC;font-size:14px;outline:none;';

                    var btnRow = document.createElement('div');
                    btnRow.style.cssText = 'display:flex;justify-content:flex-end;gap:8px;margin-top:12px;';

                    var cancelBtn = document.createElement('button');
                    cancelBtn.textContent = '취소';
                    cancelBtn.style.cssText = 'padding:8px 14px;border-radius:8px;border:none;background:#222630;color:#CBD5E1;font-size:13px;font-weight:600;';

                    var goBtn = document.createElement('button');
                    goBtn.textContent = '검색';
                    goBtn.style.cssText = 'padding:8px 16px;border-radius:8px;border:none;background:#10B981;color:#052E16;font-size:13px;font-weight:700;';

                    function closeModal() {
                        if (overlay.parentNode) overlay.parentNode.removeChild(overlay);
                    }
                    function submitSearch() {
                        var q = (input.value || '').trim();
                        if (!q) return;
                        closeModal();
                        location.href = basePath + '/search?query=' + encodeURIComponent(q);
                    }

                    cancelBtn.onclick = closeModal;
                    overlay.onclick = function(ev) { if (ev.target === overlay) closeModal(); };
                    goBtn.onclick = submitSearch;
                    input.onkeydown = function(ev) { if (ev.key === 'Enter') { ev.preventDefault(); submitSearch(); } };

                    btnRow.appendChild(cancelBtn);
                    btnRow.appendChild(goBtn);
                    box.appendChild(title);
                    box.appendChild(input);
                    box.appendChild(btnRow);
                    overlay.appendChild(box);
                    (document.body || document.documentElement).appendChild(overlay);
                    setTimeout(function() { try { input.focus(); } catch (e) {} }, 60);
                }

                function updateChannelSearchButton() {
                    var btn = document.getElementById('yp-channel-search-btn');
                    var enabled = !!(window.__ypConfig && window.__ypConfig.channelSearch);
                    var basePath = getChannelBasePath(location.pathname);
                    var shouldShow = enabled && !!basePath;

                    if (!shouldShow) {
                        if (btn) btn.style.display = 'none';
                        return;
                    }
                    if (!btn) {
                        btn = document.createElement('button');
                        btn.id = 'yp-channel-search-btn';
                        btn.textContent = '🔍 채널 내 검색';
                        btn.style.cssText = 'position:fixed;right:14px;bottom:64px;z-index:2147483640;padding:9px 14px;border-radius:999px;border:1px solid #334155;background:rgba(15,23,42,0.92);color:#F8FAFC;font-size:12.5px;font-weight:700;box-shadow:0 4px 16px rgba(0,0,0,0.5);';
                        btn.onclick = function(e) {
                            e.preventDefault();
                            e.stopPropagation();
                            var curBase = getChannelBasePath(location.pathname);
                            if (curBase) openChannelSearchModal(curBase);
                        };
                        (document.body || document.documentElement).appendChild(btn);
                    }
                    btn.style.display = 'block';
                }

                function triggerFeedContinuationIfNeeded() {
                    try {
                        if (window.__ypBrowsePaused) return;
                        var viewH = window.innerHeight || 800;
                        var docH = document.documentElement ? document.documentElement.scrollHeight : 0;
                        var curBottom = (window.scrollY || 0) + viewH;
                        if (docH > 0 && (docH - curBottom < 2600 || docH < viewH * 2.5)) {
                            var cont = document.querySelector('ytm-continuation-item-renderer, c3-next-continuation');
                            if (cont) {
                                var lastTs = parseInt(cont.getAttribute('data-yp-prefetch-ts') || '0', 10);
                                if (Date.now() - lastTs > 1500) {
                                    cont.setAttribute('data-yp-prefetch-ts', String(Date.now()));
                                    if (typeof cont.onShow === 'function') cont.onShow();
                                    var btn = cont.querySelector('button');
                                    if (btn && btn.offsetParent !== null) btn.click();
                                }
                            }
                        }
                    } catch (e) {}
                }

                var scrollPrefetchTimer = null;
                window.addEventListener('scroll', function() {
                    if (window.__ypBrowsePaused || scrollPrefetchTimer) return;
                    scrollPrefetchTimer = setTimeout(function() {
                        scrollPrefetchTimer = null;
                        triggerFeedContinuationIfNeeded();
                    }, 150);
                }, { passive: true });

                function promoteNewToYouChipOnHome() {
                    try {
                        if (location.pathname !== '/' && location.pathname !== '') return;
                        var chipBars = document.querySelectorAll('ytm-feed-filter-chip-bar-renderer, .chip-bar, [role="tablist"]');
                        for (var cb = 0; cb < chipBars.length; cb++) {
                            var bar = chipBars[cb];
                            var chips = bar.querySelectorAll('ytm-chip-cloud-chip-renderer, chip-shape, button, [role="tab"]');
                            if (!chips || chips.length < 2) continue;
                            var targetChip = null;
                            for (var c = 0; c < chips.length; c++) {
                                var label = (chips[c].textContent || '').trim();
                                if (chips[c].getAttribute('data-yp-new-chip') === '1' ||
                                    label.indexOf('새로운 맞춤 동영상') !== -1 ||
                                    label.toLowerCase().indexOf('new to you') !== -1) {
                                    targetChip = chips[c];
                                    break;
                                }
                            }
                            if (targetChip && targetChip.parentNode) {
                                targetChip.setAttribute('data-yp-new-chip', '1');
                                var txtNodes = targetChip.querySelectorAll('.yt-core-attributed-string, yt-formatted-string, span, a, button');
                                var renamed = false;
                                for (var t = 0; t < txtNodes.length; t++) {
                                    var tn = txtNodes[t];
                                    if (tn.children.length === 0) {
                                        var rawTxt = (tn.textContent || '').trim();
                                        if (rawTxt.indexOf('새로운 맞춤 동영상') !== -1 || rawTxt.toLowerCase().indexOf('new to you') !== -1) {
                                            tn.textContent = '맞춤';
                                            renamed = true;
                                            break;
                                        }
                                    }
                                }
                                if (!renamed) {
                                    var curLabel = (targetChip.textContent || '').trim();
                                    if (curLabel.indexOf('새로운 맞춤 동영상') !== -1 || curLabel.toLowerCase().indexOf('new to you') !== -1) {
                                        var walker = document.createTreeWalker(targetChip, NodeFilter.SHOW_TEXT, null, false);
                                        var node;
                                        while ((node = walker.nextNode())) {
                                            var nv = (node.nodeValue || '').trim();
                                            if (nv.indexOf('새로운 맞춤 동영상') !== -1 || nv.toLowerCase().indexOf('new to you') !== -1) {
                                                node.nodeValue = '맞춤';
                                                break;
                                            }
                                        }
                                    }
                                }
                                var isSelected = targetChip.hasAttribute('selected') ||
                                                 targetChip.getAttribute('aria-selected') === 'true' ||
                                                 (targetChip.classList && targetChip.classList.contains('selected'));
                                var innerBtn = targetChip.querySelector('button, .yt-spec-button-shape-next, .chip-container') || targetChip;
                                if (innerBtn && innerBtn.style) {
                                    if (!isSelected) {
                                        innerBtn.style.backgroundColor = '#1E293B';
                                    } else {
                                        innerBtn.style.removeProperty('background-color');
                                    }
                                }
                                var firstChip = chips[0];
                                if (firstChip && firstChip.parentNode === targetChip.parentNode && firstChip.nextSibling !== targetChip) {
                                    targetChip.parentNode.insertBefore(targetChip, firstChip.nextSibling);
                                }
                            }
                        }
                    } catch (e) {}
                }

                window.__youPlayerOpenNewToYouFeed = function() {
                    var chips = document.querySelectorAll('ytm-chip-cloud-chip-renderer, chip-shape, button, [role="tab"]');
                    for (var c = 0; c < chips.length; c++) {
                        var label = (chips[c].textContent || '').trim();
                        if (chips[c].getAttribute('data-yp-new-chip') === '1' ||
                            label.indexOf('새로운 맞춤 동영상') !== -1 ||
                            label.toLowerCase().indexOf('new to you') !== -1) {
                            chips[c].click();
                            return true;
                        }
                    }
                    return false;
                };

                function ensureHeaderActionButtons() {
                    try {
                        var header = document.querySelector('ytm-mobile-topbar-renderer, header.mobile-topbar-header');
                        var isIncognito = !!(window.__ypConfig && window.__ypConfig.incognitoMode);
                        var container = document.getElementById('yp-header-actions');
                        if (!container) {
                            var parentTarget = document.body || document.documentElement;
                            if (!parentTarget) return;

                            container = document.createElement('div');
                            container.id = 'yp-header-actions';
                            container.style.cssText = 'position:fixed;top:7px;left:118px;z-index:2147483645;display:inline-flex;align-items:center;gap:10px;pointer-events:auto;';

                            var incBtn = document.createElement('button');
                            incBtn.id = 'yp-header-incognito-btn';
                            incBtn.type = 'button';
                            incBtn.setAttribute('aria-label', '시크릿 모드');
                            incBtn.style.cssText = 'width:34px;height:34px;border-radius:50%;border:none;display:inline-flex;align-items:center;justify-content:center;padding:0;cursor:pointer;background:transparent;';
                            incBtn.appendChild(createSvgIcon('M12 4C9.5 4 7.7 5.6 7.2 8H4v2h16V8h-3.2C16.3 5.6 14.5 4 12 4zm-4.5 8C5.57 12 4 13.57 4 15.5S5.57 19 7.5 19c1.6 0 2.94-1.08 3.36-2.55.72-.35 1.56-.35 2.28 0C13.56 17.92 14.9 19 16.5 19c1.93 0 3.5-1.57 3.5-3.5S18.43 12 16.5 12c-1.52 0-2.82.97-3.3 2.33-.8-.28-1.6-.28-2.4 0C10.32 12.97 9.02 12 7.5 12z'));
                            incBtn.onclick = function(e) {
                                e.preventDefault();
                                e.stopPropagation();
                                if (window.YouPlayerBrowseBridge && window.YouPlayerBrowseBridge.toggleIncognitoFromHeader) {
                                    window.YouPlayerBrowseBridge.toggleIncognitoFromHeader();
                                }
                            };

                            var setBtn = document.createElement('button');
                            setBtn.id = 'yp-header-settings-btn';
                            setBtn.type = 'button';
                            setBtn.setAttribute('aria-label', '플레이어 설정');
                            setBtn.style.cssText = 'width:34px;height:34px;border-radius:50%;border:none;background:transparent;color:#E2E8F0;display:inline-flex;align-items:center;justify-content:center;padding:0;cursor:pointer;';
                            setBtn.appendChild(createSvgIcon('M19.14 12.94c.04-.31.06-.63.06-.94s-.02-.63-.06-.94l2.03-1.58a.49.49 0 0 0 .12-.61l-1.92-3.32a.49.49 0 0 0-.59-.22l-2.39.96a7.03 7.03 0 0 0-1.62-.94l-.36-2.54A.484.484 0 0 0 14.4 3h-3.84c-.24 0-.44.17-.47.41l-.36 2.54c-.59.24-1.13.57-1.62.94l-2.39-.96a.49.49 0 0 0-.59.22L3.21 9.47a.48.48 0 0 0 .12.61l2.03 1.58c-.04.31-.06.63-.06.94s.02.63.06.94l-2.03 1.58a.49.49 0 0 0-.12.61l1.92 3.32c.12.22.37.29.59.22l2.39-.96c.5.38 1.03.7 1.62.94l.36 2.54c.05.24.24.41.48.41h3.84c.24 0 .44-.17.47-.41l.36-2.54c.59-.24 1.13-.56 1.62-.94l2.39.96c.22.08.47 0 .59-.22l1.92-3.32a.49.49 0 0 0-.12-.61l-2.01-1.58zM12 15.6c-1.98 0-3.6-1.62-3.6-3.6s1.62-3.6 3.6-3.6 3.6 1.62 3.6 3.6-1.62 3.6-3.6 3.6z'));
                            setBtn.onclick = function(e) {
                                e.preventDefault();
                                e.stopPropagation();
                                if (window.YouPlayerBrowseBridge && window.YouPlayerBrowseBridge.openSettings) {
                                    window.YouPlayerBrowseBridge.openSettings();
                                }
                            };

                            container.appendChild(incBtn);
                            container.appendChild(setBtn);
                            parentTarget.appendChild(container);
                        }

                        var isSearchPage = location.pathname.indexOf('/results') === 0;
                        var isSearchInputOpen = false;
                        try {
                            var searchEl = document.querySelector('ytm-searchbox input, .searchbox-input-wrapper input, input#search');
                            if (searchEl && (document.activeElement === searchEl || searchEl.offsetParent !== null)) {
                                isSearchInputOpen = true;
                            }
                            if (!isSearchInputOpen && header && header.getAttribute('mode') === 'searching') {
                                isSearchInputOpen = true;
                            }
                        } catch (e) {}

                        if (isSearchPage || isSearchInputOpen) {
                            container.style.display = 'none';
                        } else if (header) {
                            var hRect = header.getBoundingClientRect();
                            if (hRect.bottom <= 8 || hRect.height <= 0) {
                                container.style.display = 'none';
                            } else {
                                container.style.display = 'inline-flex';
                                var isChannelPage = !!getChannelBasePath(location.pathname);
                                var homeLogo = header.querySelector('ytm-home-logo');
                                var hLogoRect = homeLogo ? homeLogo.getBoundingClientRect() : null;
                                var hasHomeLogo = !isChannelPage && !!(hLogoRect && hLogoRect.width > 10 && hLogoRect.right > 40 && hLogoRect.right < window.innerWidth - 110);

                                if (hasHomeLogo) {
                                    container.style.left = Math.round(hLogoRect.right + 6) + 'px';
                                    container.style.top = Math.max(4, Math.round(hLogoRect.top + (hLogoRect.height - 34) / 2)) + 'px';
                                    container.style.background = 'transparent';
                                    container.style.padding = '0';
                                    container.style.borderRadius = '0';
                                    container.style.boxShadow = 'none';
                                } else {
                                    // 채널/서브페이지에서는 상단 채널명을 가리지 않도록 원래 로고 기준 살짝 아래에 배치
                                    container.style.left = '14px';
                                    container.style.top = Math.round(hRect.bottom + 8) + 'px';
                                    container.style.background = 'rgba(15, 23, 42, 0.88)';
                                    container.style.padding = '2px 6px';
                                    container.style.borderRadius = '999px';
                                    container.style.boxShadow = '0 2px 10px rgba(0, 0, 0, 0.45)';
                                }
                            }
                        } else {
                            container.style.display = 'inline-flex';
                        }

                        var incEl = document.getElementById('yp-header-incognito-btn');
                        if (incEl) {
                            incEl.style.color = isIncognito ? '#10B981' : '#E2E8F0';
                            incEl.style.background = isIncognito ? 'rgba(16, 185, 129, 0.16)' : 'transparent';
                        }
                    } catch (e) {}
                }

                window.__ypBrowseTick = function() {
                    try {
                        if (window.__ypBrowsePaused) return;
                        ensureHeaderActionButtons();
                        promoteNewToYouChipOnHome();
                        updateChannelSearchButton();
                        var isOnShortsPage = (location.pathname.indexOf('/shorts') === 0);
                        if (isOnShortsPage) {
                            if (lastShortsNotifyPath !== location.pathname) {
                                lastShortsNotifyPath = location.pathname;
                                if (window.YouPlayerBrowseBridge && window.YouPlayerBrowseBridge.onShortsEntered) {
                                    window.YouPlayerBrowseBridge.onShortsEntered();
                                }
                            }
                            return;
                        }
                        lastShortsNotifyPath = '';

                        if (window.ytcfg && window.ytcfg.data_ && window.ytcfg.data_.EXPERIMENT_FLAGS) {
                            var flags = window.ytcfg.data_.EXPERIMENT_FLAGS;
                            flags.enable_inline_muted_on_mobile = false;
                            flags.mweb_enable_inline_playback = false;
                            flags.web_modern_inline_playback = false;
                        }
                        var previewVideos = document.querySelectorAll('video, audio');
                        for (var i = 0; i < previewVideos.length; i++) {
                            previewVideos[i].muted = true;
                            previewVideos[i].volume = 0;
                            previewVideos[i].removeAttribute('autoplay');
                            if (!previewVideos[i].paused) {
                                previewVideos[i].pause();
                            }
                        }

                        // [탐색 속도 & 메모리 균형] 화면 근처(~2.5화면) 썸네일만 eager 로딩 + hqdefault 승격
                        var viewH = window.innerHeight || 800;
                        var feedImgs = document.querySelectorAll('ytm-thumbnail-cover img, img.yt-core-image, .video-thumbnail-img');
                        for (var k = 0; k < feedImgs.length; k++) {
                            var img = feedImgs[k];
                            var rect = img.getBoundingClientRect ? img.getBoundingClientRect() : null;
                            if (rect && rect.top < viewH * 2.5 && rect.bottom > -viewH) {
                                if (img.loading === 'lazy') img.loading = 'eager';
                            }
                            if (img.decoding !== 'async') img.decoding = 'async';
                            var curSrc = img.getAttribute('src') || '';
                            if (curSrc.indexOf('i.ytimg.com/vi/') !== -1 && curSrc.indexOf('/mqdefault.') !== -1 && !img.getAttribute('data-yp-hq')) {
                                img.setAttribute('data-yp-hq', curSrc);
                                img.onerror = function() {
                                    var orig = this.getAttribute('data-yp-hq');
                                    if (orig && this.src !== orig) this.src = orig;
                                };
                                img.src = curSrc.replace('/mqdefault.', '/hqdefault.');
                            }
                        }

                        triggerFeedContinuationIfNeeded();
                    } catch (e) {}
                };
                window.__ypBrowseTick();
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

                // (B) [하얀색 버퍼 가속] dynamicReadaheadConfig 버퍼 한도를 최대 3분(180초)으로 확장
                if (obj.playerConfig && obj.playerConfig.mediaCommonConfig && obj.playerConfig.mediaCommonConfig.dynamicReadaheadConfig) {
                    try {
                        var rc = obj.playerConfig.mediaCommonConfig.dynamicReadaheadConfig;
                        rc.maxReadAheadMediaTimeMs = 180000;
                        if (!rc.minReadAheadMediaTimeMs || rc.minReadAheadMediaTimeMs < 20000) {
                            rc.minReadAheadMediaTimeMs = 20000;
                        }
                        if (!rc.readAheadGrowthRateMs || rc.readAheadGrowthRateMs < 2000) {
                            rc.readAheadGrowthRateMs = 2000;
                        }
                    } catch (e) {}
                }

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

                // 사용자의 플레이어 영역 터치 시점 기록 (전환/백그라운드 중이나 댓글/목록 스크롤 터치는 제외)
                window.addEventListener('pointerdown', function(e) {
                    if (window.__ypInBackground || Date.now() < window.__ypTransitioningModeUntil) return;
                    var t = e && e.target;
                    if (t && t.closest && t.closest('#movie_player, .html5-video-player, ytm-player, #player-control-overlay, .player-controls-content')) {
                        window.__ypLastUserTapTime = Date.now();
                    }
                }, true);

                // HTMLMediaElement.prototype.pause 후킹:
                // - 일반 시청 화면에서 사용자가 직접 플레이어를 터치해 일시정지한 경우만 window.__ypExplicitUserPause = true로 기록!
                // - 반대로 PiP 전환이나 화면 꺼짐, 미니 카드 축소 전환 때문에 시스템이 혼자 멈추려 할 때만 방어!
                try {
                    var origPause = HTMLMediaElement.prototype.pause;
                    HTMLMediaElement.prototype.pause = function() {
                        var isEnded = this.ended || (isFinite(this.duration) && this.duration > 0 && this.currentTime >= this.duration - 0.35);
                        if (isEnded) {
                            return origPause.apply(this, arguments);
                        }

                        var protectedMode = window.__ypInPipMode ||
                                            window.__ypInMiniCardMode ||
                                            window.__ypInBackground ||
                                            (Date.now() < window.__ypTransitioningModeUntil);

                        // 사용자가 플레이어 영역을 직접 터치한 직후(500ms 이내) 호출된 pause()만 명시적 일시정지로 기록
                        var userRecentlyTapped = !window.__ypInBackground &&
                                                 (Date.now() >= window.__ypTransitioningModeUntil) &&
                                                 ((Date.now() - window.__ypLastUserTapTime) < 500);
                        if (userRecentlyTapped) {
                            window.__ypExplicitUserPause = true;
                            window.__ypTransitioningModeUntil = 0;
                            return origPause.apply(this, arguments);
                        }

                        if (window.__ypExplicitUserPause) {
                            return origPause.apply(this, arguments);
                        }

                        // 중요: PiP/미니/백그라운드 전환 중 사용자가 직접 일시정지하지 않았는데
                        // 시스템이 자동으로 호출하는 pause()만 방어 (일반 본 화면에서는 pause를 막지 않음)
                        if (protectedMode && !userRecentlyTapped) {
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
                        if (document.body) document.body.classList.remove('yp-longpress-2x');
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
                            if (document.body) document.body.classList.add('yp-longpress-2x');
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
                        var curVid = (location.search.match(/[?&]v=([^&]+)/) || [])[1] || '';
                        if (v) {
                            // [하얀색 버퍼 가속 3단계] preload="auto" 상시 유지
                            if (v.preload !== 'auto') v.preload = 'auto';
                            // 새 영상 진입 후 실제 재생이 시작될 때까지 음소거 해제 보장 (재생 안정화 후 1회만 완료 처리해 수동 음소거 존중)
                            if (curVid && window.__ypUnmutedVideoId !== curVid) {
                                if (v.muted) v.muted = false;
                                if (v.volume === 0) v.volume = 1.0;
                                if (player) {
                                    if (typeof player.isMuted === 'function' && player.isMuted() && typeof player.unMute === 'function') {
                                        player.unMute();
                                    }
                                    if (typeof player.setVolume === 'function') {
                                        player.setVolume(100);
                                    }
                                }
                                if (v.readyState >= 2 && !v.paused && !v.muted && v.volume > 0) {
                                    window.__ypUnmutedVideoId = curVid;
                                }
                            }
                        }
                    }
                } catch (e) {}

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
                            if (confirmBtn) confirmBtn.click();
                            var vid = document.querySelector('video');
                            if (vid && vid.paused && !window.__ypExplicitUserPause) {
                                vid.play();
                            }
                        }
                    }
                } catch (e) {}

                // 4) [상태 판별형 자동 자막(CC) 차단]
                if (window.__ypConfig.blockAutoCaptions) {
                    try {
                        if (window.__ypCaptionPrefWritten !== true) {
                            window.__ypCaptionPrefWritten = true;
                            localStorage.setItem('yt-html5-player-modules::subtitlesModuleData::module-enabled', 'false');
                        }
                        var cpPlayer = document.querySelector('#movie_player');
                        if (cpPlayer) {
                            if (typeof cpPlayer.unloadModule === 'function') {
                                cpPlayer.unloadModule('captions');
                                cpPlayer.unloadModule('cc');
                            }
                            if (typeof cpPlayer.setOption === 'function') {
                                cpPlayer.setOption('captions', 'track', {});
                                cpPlayer.setOption('cc', 'track', {});
                            }
                        }
                        var ccBtns = document.querySelectorAll(
                            '.ytm-closed-captioning-button, .ytp-subtitles-button, button[aria-label*="자막"], button[aria-label*="Captions"], button[aria-label*="Subtitles"]'
                        );
                        for (var c = 0; c < ccBtns.length; c++) {
                            var ccBtn = ccBtns[c];
                            if (ccBtn.getAttribute('aria-pressed') === 'true') {
                                ccBtn.click();
                            }
                        }
                    } catch (e) {}
                } else {
                    window.__ypCaptionPrefWritten = false;
                }

                // 5) 화질 설정 & 음악 모드/백그라운드 자동 144p 절전(저화질·저발열·저버퍼링)
                var qVid = (location.search.match(/[?&]v=([^&]+)/) || [])[1] || '';
                var isBgPowerSave = !!(window.__ypConfig.musicMode || (window.__ypConfig.bgPlay && (window.__ypInBackground || window.__ypInPipMode)));
                var qKey = qVid + '|' + isBgPowerSave + '|' + (!!window.__ypConfig.autoHighQuality);
                if (window.__ypAppliedQualityKey !== qKey) {
                    window.__ypAppliedQualityKey = qKey;
                    var qPlayer = document.querySelector('#movie_player');
                    if (isBgPowerSave) {
                        try {
                            if (qPlayer && typeof qPlayer.setPlaybackQualityRange === 'function') {
                                qPlayer.setPlaybackQualityRange('tiny', 'small');
                            }
                            if (qPlayer && typeof qPlayer.setPlaybackQuality === 'function') {
                                qPlayer.setPlaybackQuality('tiny');
                            }
                        } catch (e) {}
                    } else {
                        try {
                            if (qPlayer && typeof qPlayer.setPlaybackQualityRange === 'function') {
                                qPlayer.setPlaybackQualityRange('tiny', 'hd1080');
                            }
                        } catch (e) {}
                        if (window.__ypConfig.autoHighQuality) {
                            try {
                                var nowTs = Date.now();
                                var expTs = nowTs + 30 * 86400 * 1000;
                                localStorage.setItem('yt-player-quality', JSON.stringify({
                                    data: JSON.stringify({ quality: 720, previousQuality: 720 }),
                                    expiration: expTs,
                                    creation: nowTs
                                }));
                            } catch (e) {}
                        }
                    }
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
                        /* 2배속 길게 누르기 중에는 하단 바 및 컨트롤 오버레이를 깔끔하게 숨겨 영상만 표시 */
                        body.yp-longpress-2x .player-controls-content,
                        body.yp-longpress-2x #player-control-overlay,
                        body.yp-longpress-2x .ytp-chrome-top,
                        body.yp-longpress-2x .ytp-chrome-bottom,
                        body.yp-longpress-2x .ytp-progress-bar-container,
                        body.yp-longpress-2x .player-controls-bottom {
                            opacity: 0 !important;
                            visibility: hidden !important;
                            pointer-events: none !important;
                        }

                        /* 탭하여 음소거 해제 버튼 깜빡임 숨김 */
                        .ytp-unmute,
                        ytm-sound-off-overlay {
                            display: none !important;
                        }

                        /* [A] 앱 내 스와이프 다운 미니 카드 모드:
                           컨트롤 오버레이를 display:none으로 죽이지 않고 opacity:0으로만 투명화하여
                           본 화면 복귀 시 재생/일시정지 버튼 먹통 현상을 원천 방지! */
                        body.yp-mini-card-pin ytm-mobile-topbar-renderer,
                        body.yp-mini-card-pin #header-bar {
                            display: none !important;
                        }
                        body.yp-mini-card-pin .player-controls-content,
                        body.yp-mini-card-pin #player-control-overlay,
                        body.yp-mini-card-pin .ytp-chrome-top,
                        body.yp-mini-card-pin .ytp-chrome-bottom {
                            opacity: 0 !important;
                            pointer-events: none !important;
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

                        /* [B] 안드로이드 홈 화면 시스템 PiP 팝업 모드:
                           재생목록 패널은 display:none 대신 높이를 0으로 숨겨 DOM 상태를 유지함으로써
                           PiP 상태에서 '다음 영상'을 눌렀을 때 재생목록 다음 곡을 0초 만에 즉시 찾도록 보장 */
                        body.yp-system-pip-only ytm-mobile-topbar-renderer,
                        body.yp-system-pip-only #header-bar,
                        body.yp-system-pip-only ytm-pivot-bar-renderer {
                            display: none !important;
                        }
                        body.yp-system-pip-only ytm-single-column-watch-next-results-renderer,
                        body.yp-system-pip-only .watch-below-the-player {
                            visibility: hidden !important;
                            height: 0 !important;
                            overflow: hidden !important;
                            pointer-events: none !important;
                        }
                        body.yp-system-pip-only .player-controls-content,
                        body.yp-system-pip-only #player-control-overlay,
                        body.yp-system-pip-only .ytp-chrome-top,
                        body.yp-system-pip-only .ytp-chrome-bottom {
                            opacity: 0 !important;
                            pointer-events: none !important;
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
                if (document.body) {
                    document.body.classList.toggle('yp-tablet-mode', !!(window.__ypConfig && window.__ypConfig.tabletLayout));
                }
                var cssChunks = [];
                if (window.__ypConfig.tabletLayout) {
                    cssChunks.push(`
                        @media (min-width: 600px) {
                            body.yp-tablet-mode ytm-rich-grid-renderer > #contents,
                            body.yp-tablet-mode ytm-section-list-renderer > ytm-item-section-renderer > #contents {
                                display: grid !important;
                                grid-template-columns: repeat(auto-fill, minmax(280px, 1fr)) !important;
                                gap: 14px !important;
                                padding: 12px !important;
                                align-items: start !important;
                            }
                            body.yp-tablet-mode ytm-rich-grid-renderer > #contents > *,
                            body.yp-tablet-mode ytm-section-list-renderer > ytm-item-section-renderer > #contents > * {
                                width: 100% !important;
                                margin: 0 !important;
                            }
                            body.yp-tablet-mode:not(.yp-system-pip-only):not(.yp-mini-card-pin) #player-container-id,
                            body.yp-tablet-mode:not(.yp-system-pip-only):not(.yp-mini-card-pin) #movie_player,
                            body.yp-tablet-mode:not(.yp-system-pip-only):not(.yp-mini-card-pin) .player-container {
                                max-height: 68vh !important;
                            }
                            body.yp-tablet-mode ytm-single-column-watch-next-results-renderer #contents,
                            body.yp-tablet-mode .watch-below-the-player ytm-item-section-renderer > #contents {
                                display: grid !important;
                                grid-template-columns: repeat(auto-fill, minmax(300px, 1fr)) !important;
                                gap: 12px !important;
                            }
                        }
                    `);
                }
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
                if (window.__ypConfig.blockAutoCaptions) {
                    cssChunks.push(`
                        .ytp-caption-window-container,
                        .caption-window,
                        .captions-text,
                        .ytm-caption-window-container {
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

                var communityStyle = document.getElementById('youplayer-community-css');
                if (!communityStyle) {
                    communityStyle = document.createElement('style');
                    communityStyle.id = 'youplayer-community-css';
                    head.appendChild(communityStyle);
                }
                if (window.__ypConfig.hideCommunityPosts) {
                    communityStyle.textContent = `
                        ytm-backstage-post-thread-renderer,
                        ytm-backstage-post-renderer,
                        ytm-post-multi-image-attachment-renderer,
                        ytm-poll-renderer,
                        ytm-shared-post-renderer,
                        ytm-rich-item-renderer:has(ytm-backstage-post-thread-renderer),
                        ytm-rich-item-renderer:has(ytm-backstage-post-renderer),
                        ytm-item-section-renderer:has(> ytm-backstage-post-thread-renderer) {
                            display: none !important;
                        }
                    `;
                } else {
                    communityStyle.textContent = '';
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
                        if (video && !video.paused && video.currentTime > 1.0) {
                            recordPlayedVideoId(extractVideoIdFromUrl(location.href));
                        }
                    }

                    var shouldKeepAlive = window.__ypInPipMode ||
                                          window.__ypInMiniCardMode ||
                                          window.__ypInBackground ||
                                          (Date.now() < window.__ypTransitioningModeUntil);

                    // 중요: window.__ypExplicitUserPause가 false(즉 원래 재생 중이던 상태)일 때만 자동 재개!
                    // 영상을 멈춘 상태에서 PiP나 백그라운드로 들어간 경우에는 절대 마음대로 자동 재생하지 않음!
                    if (video) {
                        var wantLoop = !!(window.__ypConfig && window.__ypConfig.loopSingleTrack);
                        if (video.loop !== wantLoop) {
                            video.loop = wantLoop;
                        }
                    }

                    if (shouldKeepAlive && video && video.paused && !video.ended && !window.__ypExplicitUserPause && video.readyState >= 2) {
                        try { video.play(); } catch (e) {}
                    }

                    // 백그라운드/음원만 모드에서 영상 종료 후 1.2초 이상 다음 곡 전환이 멈춰 있으면 자동 다음 곡 트리거 (한 곡 반복 OFF일 때만)
                    if (shouldKeepAlive && video && video.ended && !window.__ypExplicitUserPause && !(window.__ypConfig && window.__ypConfig.loopSingleTrack)) {
                        if (window.__ypEndedUrl !== location.href) {
                            window.__ypEndedUrl = location.href;
                            window.__ypEndedAt = Date.now();
                        } else if (Date.now() - (window.__ypEndedAt || 0) >= 1200 && window.__ypEndedAutoNextUrl !== location.href) {
                            window.__ypEndedAutoNextUrl = location.href;
                            if (window.__youPlayerNextVideo) {
                                window.__youPlayerNextVideo();
                            }
                        }
                    } else if (video && !video.ended) {
                        window.__ypEndedUrl = '';
                        window.__ypEndedAt = 0;
                    }

                    // [재생목록 다음 곡 12초 전 가벼운 사전 예열(Prefetch)]
                    // 현재 곡 버퍼가 안정화된 시점(종료 12초 이내)에 다음 곡 URL 연결만 미리 예열해 전환 지연 최소화
                    if (video && !video.paused && isFinite(video.duration) && video.duration > 20) {
                        var remainSec = video.duration - video.currentTime;
                        if (remainSec > 1 && remainSec <= 12) {
                            prefetchNextPlaylistTrackOnce();
                        }
                    }

                    updatePlayerLayoutClasses();

                    var isPlaying = !!(video && !video.paused && !video.ended);

                    // 영상이 실제로 정상 재생 중인데 재생/일시정지 위치에 무한 로딩 스피너가 겹쳐 남아있는 경우 즉시 정리
                    if (video && !video.paused && !video.ended && video.readyState >= 3) {
                        var mPlayer = document.querySelector('#movie_player');
                        if (mPlayer) {
                            mPlayer.classList.remove('buffering-mode', 'ytp-buffering');
                            try {
                                if (typeof mPlayer.getPlayerState === 'function' && mPlayer.getPlayerState() !== 1) {
                                    video.dispatchEvent(new Event('playing'));
                                }
                            } catch (e) {}
                        }
                        var spinners = document.querySelectorAll('.ytp-spinner, ytm-spinner, .player-controls-middle .spinner, .ytm-player-spinner');
                        for (var sp = 0; sp < spinners.length; sp++) {
                            if (spinners[sp].style.display !== 'none') {
                                spinners[sp].style.setProperty('display', 'none', 'important');
                            }
                        }
                    } else if (video && (video.paused || video.readyState < 3)) {
                        var hiddenSpinners = document.querySelectorAll('.ytp-spinner, ytm-spinner, .player-controls-middle .spinner, .ytm-player-spinner');
                        for (var hsp = 0; hsp < hiddenSpinners.length; hsp++) {
                            if (hiddenSpinners[hsp].style.getPropertyValue('display') === 'none') {
                                hiddenSpinners[hsp].style.removeProperty('display');
                            }
                        }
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

                    var rawTitle = titleEl ? (titleEl.textContent || '').trim() : '';
                    var rawChannel = channelEl ? (channelEl.textContent || '').trim() : '';
                    var curTime = (video && isFinite(video.currentTime)) ? video.currentTime : 0;
                    var durTime = (video && isFinite(video.duration)) ? video.duration : 0;

                    var stateSig = rawTitle + '|' + rawChannel + '|' + location.href + '|' + isPlaying;
                    var nowMs = Date.now();
                    var posRefreshNeeded = isPlaying && (nowMs - (window.__ypLastPosReportMs || 0) >= 2000);
                    if ((window.__ypLastReportedSig !== stateSig || posRefreshNeeded) && window.YouPlayerBridge && window.YouPlayerBridge.onPlaybackStateChanged) {
                        window.__ypLastReportedSig = stateSig;
                        window.__ypLastPosReportMs = nowMs;
                        window.YouPlayerBridge.onPlaybackStateChanged(
                            rawTitle,
                            rawChannel,
                            location.href,
                            isPlaying,
                            curTime,
                            durTime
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
                if (wasBrowse && window.__ypBrowseTick) window.__ypBrowseTick();
            };

            // [핵심 수정 v21] loadVideoById()만 호출하면 영상 스트림만 바뀌고 아래 제목/댓글/재생목록 패널이
            // 이전 영상 상태로 고정되어 전체화면·PiP까지 꼬이는 문제가 있으므로,
            // 다른 영상으로 전환할 때는 항상 깨끗한 새 /watch 페이지로 이동해 DOM과 플레이어 상태를 100% 일치시킵니다.
            window.__youPlayerOpenWatchSpa = function(targetUrl) {
                window.__ypExplicitUserPause = false;
                window.__ypTransitioningModeUntil = Date.now() + 2500;
                location.href = targetUrl;
                return false;
            };

            // 새 영상 로드 시에는 명시적 일시정지 플래그를 초기화하고 즉시 소리 켜고 재생
            window.__youPlayerPrepareNewVideo = function() {
                window.__ypExplicitUserPause = false;
                window.__ypTransitioningModeUntil = Date.now() + 2000;
            };

            // PiP 또는 미니화면에서 본 화면으로 복귀할 때 유튜브 컨트롤 UI를 깔끔하게 복원
            // (가짜 seeking/seeked 이벤트로 플레이어 상태 머신이 꼬이는 현상 제거)
            function wakeUpPlayerControlOverlay() {
                try {
                    window.__ypTransitioningModeUntil = 0;
                    var overlays = document.querySelectorAll('#player-control-overlay, .player-controls-content, .ytp-chrome-top, .ytp-chrome-bottom');
                    for (var i = 0; i < overlays.length; i++) {
                        overlays[i].style.removeProperty('display');
                        overlays[i].style.removeProperty('opacity');
                        overlays[i].style.removeProperty('pointer-events');
                    }
                    var player = document.querySelector('#movie_player');
                    if (player && typeof player.wakeUpControls === 'function') {
                        try { player.wakeUpControls(); } catch (e) {}
                    }
                    window.dispatchEvent(new Event('resize'));
                } catch (e) {}
            }

            // 미니 카드 모드로 축소/확대 시: (동일 상태 중복 호출 무시하여 스크롤 튕김 및 타이머 연장 방지)
            window.__youPlayerSetMiniCardMode = function(mini) {
                var targetMini = !!mini;
                var wasMini = !!window.__ypInMiniCardMode;
                var v = document.querySelector('video');
                if (targetMini && v && v.paused) {
                    window.__ypExplicitUserPause = true;
                }
                window.__ypInMiniCardMode = targetMini;
                if (targetMini) {
                    if (!wasMini) {
                        window.__ypTransitioningModeUntil = Date.now() + 900;
                        try { window.scrollTo(0, 0); } catch (e) {}
                    }
                } else {
                    window.__ypInBackground = false;
                    window.__ypTransitioningModeUntil = 0;
                }
                updatePlayerLayoutClasses();
                if (!targetMini) {
                    if (wasMini) {
                        try { window.scrollTo(0, 0); } catch (e) {}
                    }
                    wakeUpPlayerControlOverlay();
                    setTimeout(wakeUpPlayerControlOverlay, 100);
                } else if (v && !window.__ypExplicitUserPause) {
                    v.muted = false;
                    if (v.paused) {
                        try { v.play(); } catch (e) {}
                    }
                }
            };

            // 시스템 PiP 모드로 진입/해제 시:
            window.__youPlayerSetPipMode = function(enabled) {
                var wasInPip = !!window.__ypInPipMode;
                var v = document.querySelector('video');
                window.__ypInPipMode = !!enabled;
                if (enabled) {
                    window.__ypTransitioningModeUntil = Date.now() + 1500;
                } else {
                    window.__ypInBackground = false;
                    window.__ypTransitioningModeUntil = 0;
                }
                updatePlayerLayoutClasses();
                if (!enabled) {
                    wakeUpPlayerControlOverlay();
                    if (wasInPip) {
                        setTimeout(wakeUpPlayerControlOverlay, 180);
                    }
                } else if (v && !window.__ypExplicitUserPause && v.paused) {
                    try { v.play(); } catch (e) {}
                }
            };

            window.__youPlayerSetBackgroundState = function(inBg) {
                var v = document.querySelector('video');
                window.__ypInBackground = !!inBg;
                // 중요: 백그라운드 진입(true)일 때만 보호 타이머를 걸고, 본 화면 복귀(false) 시에는 즉시 0으로 해제해야 일시정지 버튼이 안 막힘!
                window.__ypTransitioningModeUntil = inBg ? (Date.now() + 1500) : 0;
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

            window.__ypPrefetchedUrl = '';
            function prefetchNextPlaylistTrackOnce() {
                try {
                    var playlistItems = document.querySelectorAll('ytm-playlist-panel-video-renderer');
                    if (!playlistItems || playlistItems.length === 0) return;
                    var curVid = (location.search.match(/[?&]v=([^&]+)/) || [])[1] || '';
                    var activeIdx = -1;
                    for (var p = 0; p < playlistItems.length; p++) {
                        if (playlistItems[p].hasAttribute('selected')) {
                            activeIdx = p;
                            break;
                        }
                        var linkInItem = playlistItems[p].querySelector('a[href*="/watch"]');
                        if (curVid && linkInItem && linkInItem.href.indexOf(curVid) !== -1) {
                            activeIdx = p;
                        }
                    }
                    if (activeIdx >= 0 && activeIdx + 1 < playlistItems.length) {
                        var nextAnchor = playlistItems[activeIdx + 1].querySelector('a[href*="/watch"]');
                        if (nextAnchor && nextAnchor.href && window.__ypPrefetchedUrl !== nextAnchor.href) {
                            window.__ypPrefetchedUrl = nextAnchor.href;
                            var oldLinks = document.querySelectorAll('link[data-yp-prefetch="1"]');
                            for (var ol = 0; ol < oldLinks.length; ol++) {
                                if (oldLinks[ol].parentNode) oldLinks[ol].parentNode.removeChild(oldLinks[ol]);
                            }
                            var link = document.createElement('link');
                            link.rel = 'prefetch';
                            link.setAttribute('data-yp-prefetch', '1');
                            link.href = nextAnchor.href;
                            (document.head || document.documentElement).appendChild(link);
                        }
                    }
                } catch (e) {}
            }

            // [미디어 출력 / 블루투스 이어폰 / PiP ⏭ 다음 영상 초고속 이동]
            // - 가짜 링크를 거치지 않고 실제 Polymer 요소(nextTrackAnchor.click())와 player.nextVideo()를 직접 호출해
            //   백그라운드/음원만 듣기 모드에서도 딜레이 없이 즉시 다음 곡을 재생합니다!
            window.__youPlayerNextVideo = function() {
                window.__ypExplicitUserPause = false;
                window.__ypTransitioningModeUntil = Date.now() + 2500;

                // 1) 재생목록 패널(ytm-playlist-panel-video-renderer)이 있으면 현재 곡([selected])의 바로 다음 곡 요소를 직접 click()!
                var playlistItems = document.querySelectorAll('ytm-playlist-panel-video-renderer');
                if (playlistItems && playlistItems.length > 0) {
                    var curVid = (location.search.match(/[?&]v=([^&]+)/) || [])[1] || '';
                    var activeIdx = -1;
                    for (var p = 0; p < playlistItems.length; p++) {
                        if (playlistItems[p].hasAttribute('selected')) {
                            activeIdx = p;
                            break;
                        }
                        var linkInItem = playlistItems[p].querySelector('a[href*="/watch"]');
                        if (curVid && linkInItem && linkInItem.href.indexOf(curVid) !== -1) {
                            activeIdx = p;
                        }
                    }
                    var targetIdx = (activeIdx >= 0 && activeIdx + 1 < playlistItems.length) ? (activeIdx + 1) : -1;
                    if (targetIdx !== -1) {
                        var nextTrackAnchor = playlistItems[targetIdx].querySelector('a[href*="/watch"]');
                        if (nextTrackAnchor) {
                            try {
                                nextTrackAnchor.click();
                                return;
                            } catch (e) {}
                        }
                    }
                }

                // 1-1) 재생목록이 아닌 단일 영상이고 '본 영상 건너뛰기'가 켜져 있으면, 안 본 추천 영상을 우선 선택
                if ((!playlistItems || playlistItems.length === 0) && window.__ypConfig && window.__ypConfig.skipWatchedAutoNext) {
                    if (clickOrNavigateNextRecommendedVideo()) {
                        return;
                    }
                }

                // 2) 화면의 실제 '다음 화살표(⏭)' 버튼이 활성 상태면 즉시 클릭
                var nextArrowBtn = document.querySelector(
                    '.player-controls-middle-core-buttons button[aria-label*="다음"], ' +
                    '.player-controls-middle-core-buttons button[aria-label*="Next"], ' +
                    'button[aria-label="다음 동영상"], ' +
                    'button[aria-label="Next video"], ' +
                    '.ytp-next-button'
                );
                if (nextArrowBtn && !nextArrowBtn.disabled && nextArrowBtn.getAttribute('aria-disabled') !== 'true') {
                    try { nextArrowBtn.click(); return; } catch (e) {}
                }

                // 3) 플레이어 내장 API nextVideo() 호출
                var player = document.querySelector('#movie_player');
                if (player && typeof player.nextVideo === 'function') {
                    var beforeVid = '';
                    try { beforeVid = (player.getVideoData && player.getVideoData().video_id) || ''; } catch (e) {}
                    var beforeUrl = location.href;
                    try { player.nextVideo(); } catch (e) {}
                    setTimeout(function() {
                        var afterVid = '';
                        try { afterVid = (player.getVideoData && player.getVideoData().video_id) || ''; } catch (e) {}
                        if (location.href === beforeUrl && (!afterVid || afterVid === beforeVid)) {
                            clickOrNavigateNextRecommendedVideo();
                        }
                    }, 450);
                    return;
                }

                clickOrNavigateNextRecommendedVideo();
            };

            function clickOrNavigateNextRecommendedVideo() {
                var nextAnchors = document.querySelectorAll(
                    'ytm-video-with-context-renderer a[href*="/watch"], ' +
                    'ytm-compact-video-renderer a[href*="/watch"], ' +
                    'a.compact-media-item-image[href*="/watch"]'
                );
                var curVideoId = extractVideoIdFromUrl(location.href);
                var playedIds = getPlayedVideoIds();
                var skipWatched = !!(window.__ypConfig && window.__ypConfig.skipWatchedAutoNext);

                if (skipWatched) {
                    for (var i = 0; i < nextAnchors.length; i++) {
                        var anchor = nextAnchors[i];
                        var href = anchor.href || '';
                        var candId = extractVideoIdFromUrl(href);
                        if (href.indexOf('/watch') !== -1 && candId && candId !== curVideoId && playedIds.indexOf(candId) === -1) {
                            try {
                                anchor.click();
                                return true;
                            } catch (e) {}
                            window.__youPlayerOpenWatchSpa(href);
                            return true;
                        }
                    }
                }

                for (var j = 0; j < nextAnchors.length; j++) {
                    var fallbackAnchor = nextAnchors[j];
                    var fallbackHref = fallbackAnchor.href || '';
                    if (fallbackHref.indexOf('/watch') !== -1 && (!curVideoId || fallbackHref.indexOf(curVideoId) === -1)) {
                        try {
                            fallbackAnchor.click();
                            return true;
                        } catch (e) {}
                        window.__youPlayerOpenWatchSpa(fallbackHref);
                        return true;
                    }
                }
                return false;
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

            window.__youPlayerSeekToMs = function(ms) {
                var v = document.querySelector('video');
                if (v && isFinite(ms)) {
                    v.currentTime = Math.max(0, ms / 1000.0);
                }
            };

            window.__ypSleepTimerMinutes = window.__ypSleepTimerMinutes || 0;
            function ensureWatchSleepTimerButton() {
                if (window.__ypConfig.isBrowseLayer) return;
                try {
                    var btn = document.getElementById('yp-watch-sleep-btn');
                    var hiddenByMode = !!(window.__ypInPipMode ||
                        window.__ypInMiniCardMode ||
                        window.__ypInBackground ||
                        document.fullscreenElement ||
                        document.webkitFullscreenElement ||
                        location.pathname.indexOf('/results') === 0);

                    var searchEl = document.querySelector('ytm-searchbox input, .searchbox-input-wrapper input, input#search');
                    var header = document.querySelector('ytm-mobile-topbar-renderer, header.mobile-topbar-header');
                    if (searchEl && (document.activeElement === searchEl || searchEl.offsetParent !== null)) {
                        hiddenByMode = true;
                    }
                    if (!hiddenByMode && header && header.getAttribute('mode') === 'searching') {
                        hiddenByMode = true;
                    }

                    if (!btn) {
                        var parentTarget = document.body || document.documentElement;
                        if (!parentTarget) return;
                        btn = document.createElement('button');
                        btn.id = 'yp-watch-sleep-btn';
                        btn.type = 'button';
                        btn.setAttribute('aria-label', '취침 예약');
                        btn.style.cssText = 'position:fixed;top:7px;left:118px;z-index:2147483645;height:34px;border-radius:999px;border:none;display:none;align-items:center;gap:4px;padding:0 8px;cursor:pointer;';
                        btn.appendChild(createSvgIcon('M12.34 2.02C6.59 1.82 2 6.42 2 12c0 5.52 4.48 10 10 10 3.71 0 6.93-2.02 8.66-5.02-7.51-.25-12.09-8.43-8.32-14.96z'));

                        var lbl = document.createElement('span');
                        lbl.id = 'yp-watch-sleep-label';
                        lbl.style.cssText = 'font-size:11.5px;font-weight:700;line-height:1;white-space:nowrap;';
                        btn.appendChild(lbl);

                        btn.onclick = function(e) {
                            e.preventDefault();
                            e.stopPropagation();
                            if (window.YouPlayerBridge && window.YouPlayerBridge.openSleepTimerPicker) {
                                window.YouPlayerBridge.openSleepTimerPicker();
                            }
                        };
                        parentTarget.appendChild(btn);
                    }

                    if (hiddenByMode || !header) {
                        btn.style.display = 'none';
                        return;
                    }

                    var hRect = header.getBoundingClientRect();
                    var homeLogo = header.querySelector('ytm-home-logo');
                    var hLogoRect = homeLogo ? homeLogo.getBoundingClientRect() : null;
                    var hasHomeLogo = !!(hLogoRect && hLogoRect.width > 10 && hLogoRect.right > 40 && hLogoRect.right < window.innerWidth - 110);
                    if (hRect.bottom <= 8 || hRect.height <= 0 || !hasHomeLogo) {
                        btn.style.display = 'none';
                        return;
                    }

                    btn.style.display = 'inline-flex';
                    btn.style.left = Math.round(hLogoRect.right + 6) + 'px';
                    btn.style.top = Math.max(4, Math.round(hLogoRect.top + (hLogoRect.height - 34) / 2)) + 'px';

                    var mins = Number(window.__ypSleepTimerMinutes || 0);
                    var labelEl = document.getElementById('yp-watch-sleep-label');
                    if (mins > 0) {
                        btn.style.color = '#10B981';
                        btn.style.background = 'rgba(16, 185, 129, 0.16)';
                        btn.style.padding = '0 10px';
                        if (labelEl) {
                            labelEl.textContent = mins + '분';
                            labelEl.style.display = 'inline';
                        }
                    } else {
                        btn.style.color = '#E2E8F0';
                        btn.style.background = 'transparent';
                        btn.style.padding = '0 6px';
                        if (labelEl) {
                            labelEl.textContent = '';
                            labelEl.style.display = 'none';
                        }
                    }
                } catch (e) {}
            }

            window.__youPlayerSetSleepTimerMinutes = function(mins) {
                window.__ypSleepTimerMinutes = mins || 0;
                ensureWatchSleepTimerButton();
            };

            ensureStyles();
            applyShortsDomFilter();

            if (window.__ypConfig.isBrowseLayer) {
                setInterval(function() {
                    applyShortsDomFilter();
                    if (window.__ypBrowseTick) window.__ypBrowseTick();
                }, 800);
            } else {
                var ypTickCount = 0;
                setInterval(function() {
                    ypTickCount++;
                    if (ypTickCount % 3 === 0) {
                        ensureStyles();
                        applyShortsDomFilter();
                        ensureWatchSleepTimerButton();
                    }
                    safeSkipResidualVideoAd();
                    ensureInstantUnmuteAndSmoothPlayback();
                    watchdogAndReportMetadata();
                }, 350);
            }
        })();
        """.trimIndent()
    }
}
