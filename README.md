# YouPlayer KR (개인용 안드로이드 유튜브 플레이어 상위호환 한국어 버전)

기존 광고 없는 유튜브 우회 앱(YouPlayer)의 3가지 고질적인 문제를 네이티브 Android(Kotlin) 아키텍처로 완벽하게 해결한 트루 블랙(`#000000`) 다크 미니멀 플레이어입니다.

## 핵심 해결 과제 및 주요 기능

1. **구글(유튜브) 로그인 영구 유지 (`403 disallowed_useragent` 완벽 해결)**
   - Android WebView 기본 User-Agent의 `; wv` 및 `Version/4.0` 식별 토큰을 정교하게 제거한 표준 Chrome Mobile User-Agent(`YouPlayerWebView.buildStandardChromeUserAgent`)를 적용하여 Google OAuth 로그인 차단을 원천 방지합니다.
   - `CookieManager.getInstance().flush()`를 페이지 완료·히스토리 변경·백그라운드 전환 시마다 즉시 동기화하여 앱을 껐다 켜거나 기기를 재부팅해도 구글 로그인과 내 구독·알고리즘이 풀리지 않습니다.

2. **자연스러운 뒤로가기(Back) 동작 보정 (영상 끊김 및 앱 튕김 방지)**
   - `OnBackPressedCallback` 커스텀 핸들러를 통해 **전체화면 시청 중 뒤로가기**를 누르면 전체화면만 부드럽게 해제됩니다.
   - **일반 영상 시청(`/watch`) 중 뒤로가기**를 누르면 영상이 끊기거나 앱이 종료되지 않고, SPA 라우터의 강제 일시정지를 방어(`__youPlayerPrepareBackgroundBack`)하며 **하단 미니바 & 백그라운드 오디오를 유지한 채 직전 탐색 목록(`WebView.goBack()`)**으로 자연스럽게 복귀합니다.

3. **네이티브 PiP(Picture-in-Picture) 모드 & 백그라운드(화면 꺼짐) 재생**
   - `AndroidManifest.xml`의 `android:supportsPictureInPicture="true"` 및 `onUserLeaveHint()` 연동으로 영상 재생 중 홈 버튼을 누르면 **16:9 비율의 네이티브 PiP 팝업창**(재생/일시정지, ±10초 컨트롤 포함)으로 자동 진입합니다.
   - `YouPlayerWebView.onWindowVisibilityChanged` 오버라이드 + Page Visibility API 우회 스크립트 + `PlaybackForegroundService`(미디어 알림바 컨트롤러 & WakeLock) 연동으로 화면을 꺼도 재생이 멈추지 않습니다.

4. **광고 0초 완벽 제거 & 쇼츠(Shorts) 실시간 ON/OFF 토글**
   - `AdBlockEngine`(`shouldInterceptRequest`) 네트워크 차단과 CSS/JS 초고속 스킵 엔진을 결합해 영상 시작 전/중간 광고를 0초에 즉시 제거하고 피드 내 스폰서 배너를 숨깁니다.
   - 상단 바의 `쇼츠숨김 ON/OFF` 칩 또는 설정 바텀시트 스위치 하나로 하단 `Shorts` 탭과 피드 중간의 쇼츠 선반(Shelf) 전체를 즉시 삭제(`display: none !important`)하거나 다시 켤 수 있습니다.
