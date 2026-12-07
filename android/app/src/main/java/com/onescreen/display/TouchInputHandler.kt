package com.onescreen.display

import android.view.MotionEvent
import kotlin.math.abs

/**
 * Translates multi-touch gestures on the OnePlus 3T into desktop mouse events:
 * - 1-finger tap/drag: Absolute mouse move + left button down/up
 * - 2-finger tap: Right click at midpoint
 * - 2-finger drag: Vertical/horizontal scroll wheel
 * - 3-finger tap: Toggle the OneScreen quick HUD menu
 */
class TouchInputHandler(
    private val onInputEvent: (Protocol.InputEvent) -> Unit,
    private val onThreeFingerTap: () -> Unit
) {
    var enabled: Boolean = true

    private var activeGesture = GestureMode.NONE
    private var maxPointersInGesture = 0
    private var lastTwoFingerX = 0f
    private var lastTwoFingerY = 0f
    private var twoFingerMoved = false
    private var downX = 0f
    private var downY = 0f

    private enum class GestureMode {
        NONE,
        SINGLE_DRAG,
        TWO_FINGER,
        THREE_FINGER
    }

    fun onTouch(event: MotionEvent, viewWidth: Int, viewHeight: Int): Boolean {
        if (viewWidth <= 0 || viewHeight <= 0) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                maxPointersInGesture = 1
                activeGesture = GestureMode.SINGLE_DRAG
                twoFingerMoved = false
                downX = event.x
                downY = event.y

                if (enabled) {
                    val (nx, ny) = normalize(event.x, event.y, viewWidth, viewHeight)
                    onInputEvent(Protocol.InputEvent(Protocol.INPUT_MOUSE_MOVE, nx, ny))
                    onInputEvent(Protocol.InputEvent(Protocol.INPUT_LEFT_DOWN, nx, ny))
                }
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                val count = event.pointerCount
                if (count > maxPointersInGesture) {
                    maxPointersInGesture = count
                }
                if (count == 2) {
                    // Cancel active single-finger drag before entering 2-finger gesture
                    if (enabled && activeGesture == GestureMode.SINGLE_DRAG) {
                        val (nx, ny) = normalize(downX, downY, viewWidth, viewHeight)
                        onInputEvent(Protocol.InputEvent(Protocol.INPUT_LEFT_UP, nx, ny))
                    }
                    activeGesture = GestureMode.TWO_FINGER
                    lastTwoFingerX = midpointX(event)
                    lastTwoFingerY = midpointY(event)
                    twoFingerMoved = false
                } else if (count >= 3) {
                    activeGesture = GestureMode.THREE_FINGER
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (!enabled) return true
                when (activeGesture) {
                    GestureMode.SINGLE_DRAG -> {
                        val (nx, ny) = normalize(event.x, event.y, viewWidth, viewHeight)
                        onInputEvent(Protocol.InputEvent(Protocol.INPUT_MOUSE_MOVE, nx, ny))
                    }
                    GestureMode.TWO_FINGER -> {
                        if (event.pointerCount >= 2) {
                            val mx = midpointX(event)
                            val my = midpointY(event)
                            val dx = mx - lastTwoFingerX
                            val dy = my - lastTwoFingerY
                            if (abs(dx) > 4f || abs(dy) > 4f) {
                                twoFingerMoved = true
                                // Scale scroll delta to smooth desktop wheel ticks
                                val scrollX = dx / 40f
                                val scrollY = dy / 40f
                                onInputEvent(Protocol.InputEvent(Protocol.INPUT_SCROLL, scrollX, scrollY))
                                lastTwoFingerX = mx
                                lastTwoFingerY = my
                            }
                        }
                    }
                    else -> Unit
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                when (activeGesture) {
                    GestureMode.SINGLE_DRAG -> {
                        if (enabled) {
                            val (nx, ny) = normalize(event.x, event.y, viewWidth, viewHeight)
                            onInputEvent(Protocol.InputEvent(Protocol.INPUT_LEFT_UP, nx, ny))
                        }
                    }
                    GestureMode.TWO_FINGER -> {
                        if (enabled && !twoFingerMoved && maxPointersInGesture == 2) {
                            val (nx, ny) = normalize(lastTwoFingerX, lastTwoFingerY, viewWidth, viewHeight)
                            onInputEvent(Protocol.InputEvent(Protocol.INPUT_RIGHT_CLICK, nx, ny))
                        }
                    }
                    GestureMode.THREE_FINGER -> {
                        onThreeFingerTap()
                    }
                    else -> Unit
                }
                activeGesture = GestureMode.NONE
                maxPointersInGesture = 0
                twoFingerMoved = false
            }
        }
        return true
    }

    private fun midpointX(event: MotionEvent): Float = (event.getX(0) + event.getX(1)) * 0.5f
    private fun midpointY(event: MotionEvent): Float = (event.getY(0) + event.getY(1)) * 0.5f

    companion object {
        fun normalize(x: Float, y: Float, width: Int, height: Int): Pair<Float, Float> {
            val nx = (x / width.toFloat()).coerceIn(0f, 1f)
            val ny = (y / height.toFloat()).coerceIn(0f, 1f)
            return nx to ny
        }
    }
}
