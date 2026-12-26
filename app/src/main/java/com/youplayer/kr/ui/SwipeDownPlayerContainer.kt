package com.youplayer.kr.ui

import android.content.Context
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs

/**
 * YouPlayer KR v6 무리사이즈(Zero-Reflow) 스와이프 다운 & 미니 플레이어 컨테이너:
 * - WebView의 LayoutParams(화면 해상도)를 절대 줄이지 않고(MATCH_PARENT 고정)
 *   상단 16:9 영상 영역만 하드웨어 Outline 클리핑 + GPU Scale/Translation으로 축소합니다.
 * - 따라서 미니화면 <-> 큰 화면 전환 시 유튜브 웹 페이지의 비율이 깨지거나 작은 화면으로 고정되는 버그가
 *   원리적으로 0%가 됩니다.
 * - 미니 모드(isMiniFloatingMode = true)일 때는 상단 16:9 비디오 영역(0..videoBoxHeight) 밖의 터치를
 *   즉시 하위 레이어(1계층 홈/검색 browseWebView)로 통과시켜 탐색과 시청이 완벽히 공존합니다.
 */
class SwipeDownPlayerContainer @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    var isSwipeDownEnabled: Boolean = false
    var isMiniFloatingMode: Boolean = false
    var capHeightForTablet: Boolean = false
    var onSwipeProgressChanged: ((progress: Float, dyPx: Float) -> Unit)? = null
    var onSwipeReleased: ((shouldMinimize: Boolean, currentProgress: Float) -> Unit)? = null
    var onSwipeUpToFullscreen: (() -> Unit)? = null

    private val touchSlop: Int = ViewConfiguration.get(context).scaledTouchSlop
    private var downX: Float = 0f
    private var downY: Float = 0f
    private var isDraggingDown: Boolean = false
    private var isDraggingUp: Boolean = false
    private var startedInTopVideoZone: Boolean = false
    private var velocityTracker: VelocityTracker? = null

    fun getTopVideoBoxHeightPx(): Int {
        val w = width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val h = height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val ratioH = (w * 9f / 16f).toInt()
        return if (capHeightForTablet) minOf(ratioH, (h * 0.68f).toInt()).coerceAtLeast(1) else ratioH
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        // 미니 플로팅 모드일 때: 클리핑되어 보이는 상단 16:9 영상 영역(0..videoBoxHeight) 바깥을 터치하면
        // 이 컨테이너가 소비하지 않고 즉시 false를 반환해 뒤쪽의 1계층 홈/검색 화면(browseWebView)이 터치되게 함!
        if (isMiniFloatingMode) {
            val videoH = getTopVideoBoxHeightPx()
            if (ev.x < 0f || ev.x > width || ev.y < 0f || ev.y > videoH) {
                return false
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (isMiniFloatingMode || !isSwipeDownEnabled) {
            return super.onInterceptTouchEvent(ev)
        }

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.rawX
                downY = ev.rawY
                isDraggingDown = false
                isDraggingUp = false

                // 상단 유튜브 헤더(48dp) 아래의 16:9 영상 플레이어 영역(높이 + 여유 24dp) 안에서 시작된 터치만 스와이프 대상
                val videoZoneBottom = dpToPx(48) + getTopVideoBoxHeightPx() + dpToPx(24)
                startedInTopVideoZone = ev.y in 0f..videoZoneBottom.toFloat()

                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain()
                velocityTracker?.addMovement(ev)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!startedInTopVideoZone) return false
                velocityTracker?.addMovement(ev)

                val dx = ev.rawX - downX
                val dy = ev.rawY - downY

                // 수직 아래 방향으로 확실하게 당겼을 때만 가로채어 실시간 축소 모핑 시작
                if (dy > touchSlop * 1.25f && dy > abs(dx) * 1.35f) {
                    isDraggingDown = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }

                // 수직 위 방향으로 스와이프하면 전체화면 전환 제스처로 가로챔 (약간의 대각선 스와이프도 허용)
                val upwardDy = -dy
                if (upwardDy > touchSlop * 0.95f && upwardDy > abs(dx) * 1.05f) {
                    isDraggingUp = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDraggingDown = false
                isDraggingUp = false
                startedInTopVideoZone = false
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (isMiniFloatingMode || !isSwipeDownEnabled || (!isDraggingDown && !isDraggingUp)) {
            return super.onTouchEvent(event)
        }

        velocityTracker?.addMovement(event)

        if (isDraggingUp) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> return true
                MotionEvent.ACTION_UP -> {
                    val upwardDy = downY - event.rawY
                    velocityTracker?.computeCurrentVelocity(1000)
                    val yVelocity = velocityTracker?.yVelocity ?: 0f
                    velocityTracker?.recycle()
                    velocityTracker = null

                    isDraggingUp = false
                    startedInTopVideoZone = false

                    if (upwardDy > dpToPx(22) || (yVelocity < -350f && upwardDy > dpToPx(10))) {
                        onSwipeUpToFullscreen?.invoke()
                    }
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    velocityTracker?.recycle()
                    velocityTracker = null
                    isDraggingUp = false
                    startedInTopVideoZone = false
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        val maxDragDist = (height * 0.58f).coerceAtLeast(dpToPx(240).toFloat())

        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val dy = (event.rawY - downY).coerceAtLeast(0f)
                val progress = (dy / maxDragDist).coerceIn(0f, 1f)
                onSwipeProgressChanged?.invoke(progress, dy)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val dy = (event.rawY - downY).coerceAtLeast(0f)
                val progress = (dy / maxDragDist).coerceIn(0f, 1f)

                velocityTracker?.computeCurrentVelocity(1000)
                val yVelocity = velocityTracker?.yVelocity ?: 0f
                velocityTracker?.recycle()
                velocityTracker = null

                isDraggingDown = false
                startedInTopVideoZone = false

                val shouldMinimize = (progress >= 0.18f) || (yVelocity > 700f && progress > 0.04f)
                onSwipeReleased?.invoke(shouldMinimize, progress)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun dpToPx(dp: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp.toFloat(),
            resources.displayMetrics
        ).toInt()
    }
}
