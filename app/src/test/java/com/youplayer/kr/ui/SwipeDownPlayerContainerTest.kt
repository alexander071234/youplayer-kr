package com.youplayer.kr.ui

import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.youplayer.kr.engine.YouPlayerInjectScripts
import com.youplayer.kr.update.AppUpdateManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SwipeDownPlayerContainerTest {

    private lateinit var context: Context
    private lateinit var container: SwipeDownPlayerContainer

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        container = SwipeDownPlayerContainer(context).apply {
            isSwipeDownEnabled = true
            isMiniFloatingMode = false
        }
        // 1080x1920 화면 기준 레이아웃 강제 지정 (상단 16:9 영상 높이 = 607px)
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY)
        container.measure(widthSpec, heightSpec)
        container.layout(0, 0, 1080, 1920)
    }

    @Test
    fun swipeDownInTopVideoZone_triggersMinimize() {
        var progressCalled = false
        var releasedMinimize: Boolean? = null

        container.onSwipeProgressChanged = { progress, _ ->
            if (progress > 0f) progressCalled = true
        }
        container.onSwipeReleased = { shouldMinimize, _ ->
            releasedMinimize = shouldMinimize
        }

        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, 540f, 200f, 0)
        assertFalse(container.onInterceptTouchEvent(down))

        val move = MotionEvent.obtain(downTime, downTime + 40, MotionEvent.ACTION_MOVE, 540f, 460f, 0)
        assertTrue(container.onInterceptTouchEvent(move))
        assertTrue(container.onTouchEvent(move))

        val up = MotionEvent.obtain(downTime, downTime + 80, MotionEvent.ACTION_UP, 540f, 650f, 0)
        assertTrue(container.onTouchEvent(up))

        assertTrue("스와이프 다운 진행 콜백이 호출되어야 함", progressCalled)
        assertTrue("충분히 내렸을 때 내부 PiP 축소가 호출되어야 함", releasedMinimize == true)
    }

    @Test
    fun swipeUpInTopVideoZone_triggersFullscreen() {
        var fullscreenTriggered = false
        var minimizeTriggered = false

        container.onSwipeUpToFullscreen = { fullscreenTriggered = true }
        container.onSwipeReleased = { _, _ -> minimizeTriggered = true }

        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, 540f, 350f, 0)
        assertFalse(container.onInterceptTouchEvent(down))

        val move = MotionEvent.obtain(downTime, downTime + 40, MotionEvent.ACTION_MOVE, 540f, 240f, 0)
        assertTrue(container.onInterceptTouchEvent(move))
        assertTrue(container.onTouchEvent(move))

        val up = MotionEvent.obtain(downTime, downTime + 80, MotionEvent.ACTION_UP, 540f, 180f, 0)
        assertTrue(container.onTouchEvent(up))

        assertTrue("위로 스와이프 시 전체화면 전환이 호출되어야 함", fullscreenTriggered)
        assertFalse("위로 스와이프 시 내부 PiP 축소가 호출되면 안 됨", minimizeTriggered)
    }

    @Test
    fun swipeDownInPlaylistPanelArea_isNotIntercepted() {
        val downTime = SystemClock.uptimeMillis()
        // 재생목록/믹스 패널 영역(y = 950px, 상단 영상 영역 607px+28dp 바깥)에서 시작
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, 540f, 950f, 0)
        assertFalse(container.onInterceptTouchEvent(down))

        val move = MotionEvent.obtain(downTime, downTime + 40, MotionEvent.ACTION_MOVE, 540f, 1250f, 0)
        assertFalse("재생목록 패널 영역 스와이프는 가로채지 않아야 함", container.onInterceptTouchEvent(move))
    }

    @Test
    fun swipeDownWhenDisabled_isBlocked() {
        container.isSwipeDownEnabled = false

        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, 540f, 200f, 0)
        assertFalse(container.onInterceptTouchEvent(down))

        val move = MotionEvent.obtain(downTime, downTime + 40, MotionEvent.ACTION_MOVE, 540f, 500f, 0)
        assertFalse("isSwipeDownEnabled=false 상태에서는 내부 PiP 스와이프가 막힘", container.onInterceptTouchEvent(move))
    }

    @Test
    fun browseLayerScript_blocksPreviewPlayback_whilePlayerLayerAllowsIt() {
        val browseScript = YouPlayerInjectScripts.buildMasterInjectionScript(
            isBrowseLayer = true,
            adBlockEnabled = true,
            hideShortsEnabled = true,
            backgroundPlayEnabled = true
        )
        assertTrue(browseScript.contains("isBrowseLayer: true"))
        assertTrue(browseScript.contains("__ypBrowsePlayBlocked"))
        assertTrue(browseScript.contains("ytm-inline-player"))

        val playerScript = YouPlayerInjectScripts.buildMasterInjectionScript(
            isBrowseLayer = false,
            adBlockEnabled = true,
            hideShortsEnabled = true,
            backgroundPlayEnabled = true,
            musicModeEnabled = true
        )
        assertTrue(playerScript.contains("isBrowseLayer: false"))
        assertTrue(playerScript.contains("musicMode: true"))
    }

    @Test
    fun appUpdateManager_parsesVersionCodeAndSemVerCorrectly() {
        assertEquals(29L, AppUpdateManager.extractVersionCode("[versionCode:29]\n변경사항"))
        assertEquals(30L, AppUpdateManager.extractVersionCode("versionCode=30"))
        assertTrue(AppUpdateManager.compareSemVer("1.0.28", "1.0.27") > 0)
        assertEquals(0, AppUpdateManager.compareSemVer("1.0.28", "1.0.28"))
        assertTrue(AppUpdateManager.compareSemVer("1.0.27", "1.0.28") < 0)
    }
}
