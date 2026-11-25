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
 * 공식 유튜브 앱 스타일의 '상단 영상 아래로 끌어내려(Swipe-Down) 미니화면 축소' 네이티브 제스처 컨테이너.
 * - 세로 전체 시청 모드(isSwipeDownEnabled = true)에서 상단 16:9 비디오 영역을 잡고 아래로 당기면
 *   터치 이벤트를 가로채어 손가락 이동 비율(0.0f ~ 1.0f)을 매 프레임 실시간으로 전달합니다.
 * - 하단 댓글/추천 목록 스크롤이나 플레이어 가로 탐색바 조작, 길게 눌러 2배속 제스처와는 충돌하지 않습니다.
 */
class SwipeDownPlayerContainer @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    var isSwipeDownEnabled: Boolean = false
    var onSwipeProgressChanged: ((progress: Float, dyPx: Float) -> Unit)? = null
    var onSwipeReleased: ((shouldMinimize: Boolean, currentProgress: Float) -> Unit)? = null

    private val touchSlop: Int = ViewConfiguration.get(context).scaledTouchSlop
    private var downX: Float = 0f
    private var downY: Float = 0f
    private var isDraggingDown: Boolean = false
    private var startedInTopVideoZone: Boolean = false
    private var velocityTracker: VelocityTracker? = null

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!isSwipeDownEnabled) {
            return super.onInterceptTouchEvent(ev)
        }

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.rawX
                downY = ev.rawY
                isDraggingDown = false

                // 상단 16:9 영상 플레이어 영역(화면 가로 * 9/16 + 여유 36dp) 안에서 시작된 터치만 스와이프 축소 대상
                val videoZoneBottom = (width * 9f / 16f) + dpToPx(36)
                startedInTopVideoZone = ev.y in 0f..videoZoneBottom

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
                if (dy > touchSlop * 1.3f && dy > abs(dx) * 1.35f) {
                    isDraggingDown = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDraggingDown = false
                startedInTopVideoZone = false
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isSwipeDownEnabled || !isDraggingDown) {
            return super.onTouchEvent(event)
        }

        velocityTracker?.addMovement(event)
        val maxDragDist = (height * 0.62f).coerceAtLeast(dpToPx(260).toFloat())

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

                // 18% 이상 당겼거나 아래로 빠르게 플링(750px/s 이상)한 경우 미니 화면으로 축소 확정
                val shouldMinimize = (progress >= 0.18f) || (yVelocity > 750f && progress > 0.05f)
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
