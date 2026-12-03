/*
 * Copyright (C) 2026 LunarisOS
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.lineageos.device.DeviceSettings.dock

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.CornerPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import kotlin.math.roundToInt

/** Pure geometry & color helpers extracted so host JVM tests can verify layout bounds across DP sizes. */
internal data class RailGeometry(
    val railW: Float,
    val railLeft: Float,
    val railRight: Float,
    val railRadius: Float,
    val crownSlotH: Float,
    val gap: Float,
    val railTop: Float,
    val railH: Float,
)

internal object DockBatteryRailGeometry {
    fun compute(w: Float, h: Float, density: Float, crownProgress: Float): RailGeometry {
        val railW = minOf(7f * density, w * 0.64f).coerceAtLeast(3f * density)
        val railLeft = (w - railW) / 2f
        val railRight = railLeft + railW
        val railRadius = railW / 2f
        val crownSlotH = (w * 1.15f).coerceAtMost(h * 0.24f)
        val gap = (3f * density).coerceAtMost(h * 0.055f)
        val clampedProgress = crownProgress.coerceIn(0f, 1.12f)
        val railTop = ((crownSlotH + gap) * clampedProgress).coerceAtMost((h - railW).coerceAtLeast(0f))
        val railH = (h - railTop).coerceAtLeast(railW)
        return RailGeometry(
            railW = railW,
            railLeft = railLeft,
            railRight = railRight,
            railRadius = railRadius,
            crownSlotH = crownSlotH,
            gap = gap,
            railTop = railTop,
            railH = railH,
        )
    }

    fun blendColor(from: Int, to: Int, fraction: Float): Int {
        val f = fraction.coerceIn(0f, 1f)
        val fa = (from ushr 24) and 0xFF
        val fr = (from ushr 16) and 0xFF
        val fg = (from ushr 8) and 0xFF
        val fb = from and 0xFF
        val ta = (to ushr 24) and 0xFF
        val tr = (to ushr 16) and 0xFF
        val tg = (to ushr 8) and 0xFF
        val tb = to and 0xFF
        val a = (fa + (ta - fa) * f).roundToInt().coerceIn(0, 255)
        val r = (fr + (tr - fr) * f).roundToInt().coerceIn(0, 255)
        val g = (fg + (tg - fg) * f).roundToInt().coerceIn(0, 255)
        val b = (fb + (tb - fb) * f).roundToInt().coerceIn(0, 255)
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    fun withAlpha(color: Int, alpha: Int): Int =
        (alpha.coerceIn(0, 255) shl 24) or (color and 0x00FFFFFF)
}

/**
 * The handle's grip, drawn as a sculpted Material 3 Expressive battery rail:
 * - Fill height springs smoothly to the level and cross-fades across level bands.
 * - While charging or paused, an integrated glyph crown springs open *above* the rail directly on
 *   the dark frosted handle (no opaque sticker box), using a glowing Material Symbols Rounded bolt
 *   or twin pause capsules paired with a meniscus stop-cap on the fill.
 * - Strictly 0 FPS at rest: finite transitions run only on state change, plug-in, and +1% ticks.
 */
class DockBatteryRailView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val density = resources.displayMetrics.density

    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x38FFFFFF }
    private val plain = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x99FFFFFF.toInt() }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sheen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val auraPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val boltPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        pathEffect = CornerPathEffect(0.9f * density)
    }
    private val pausePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val capPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val clip = Path()
    private val bolt = Path()
    private val railRect = RectF()
    private val barRect = RectF()
    private val capRect = RectF()

    private var shownLevel = 0f
    private var targetLevel = 0
    private var shownColor = DockQuickControls.batteryColor(0)
    private var charging = false
    private var chargingPaused = false
    private var crownProgress = 0f
    private var lastCrownPaused = false
    private var sweep = 0f
    private var sweepActive = false
    private var lastSweepInvalidateMs = 0L
    private var enabledRail = true

    private var levelAnimator: ValueAnimator? = null
    private var colorAnimator: ValueAnimator? = null
    private var crownAnimator: ValueAnimator? = null
    private var sweepAnimator: ValueAnimator? = null

    // Cached fill shader state so steady-state draws allocate nothing.
    private var cachedFillTop = Float.NaN
    private var cachedFillBottom = Float.NaN
    private var cachedFillColor = 0
    private var cachedFillCharging = false
    private var cachedFillShader: LinearGradient? = null

    // Cached radial aura shader state.
    private var cachedAuraCx = Float.NaN
    private var cachedAuraCy = Float.NaN
    private var cachedAuraRadius = Float.NaN
    private var cachedAuraColor = 0
    private var cachedAuraShader: RadialGradient? = null

    /** Off = back to the plain white grip. */
    fun setRailEnabled(enabled: Boolean) {
        if (enabledRail == enabled) return
        enabledRail = enabled
        if (!enabled) {
            cancelAndSnapAnimators()
            crownProgress = 0f
        }
        invalidate()
    }

    fun setBattery(
        level: Int,
        isCharging: Boolean,
        isChargingPaused: Boolean = false,
        animate: Boolean = true,
    ) {
        val clamped = level.coerceIn(0, 100)
        val nextPaused = !isCharging && isChargingPaused
        val prevLevel = targetLevel
        val wasCharging = charging
        val wasPaused = chargingPaused
        val hadCrown = wasCharging || wasPaused
        val newColor = colorFor(clamped)
        val wantCrown = isCharging || nextPaused
        val targetCrown = if (wantCrown) 1f else 0f
        val levelChanged =
            clamped != prevLevel || (levelAnimator?.isRunning != true && shownLevel != clamped.toFloat()) ||
                (!animate && levelAnimator?.isRunning == true)
        val colorChanged =
            newColor != colorFor(prevLevel) || (colorAnimator?.isRunning != true && shownColor != newColor) ||
                (!animate && colorAnimator?.isRunning == true)
        val crownChanged =
            hadCrown != wantCrown || (wantCrown && wasPaused != nextPaused) ||
                (crownAnimator?.isRunning != true && crownProgress != targetCrown) ||
                (!animate && crownAnimator?.isRunning == true)
        val chargingChanged = wasCharging != isCharging || wasPaused != nextPaused
        if (!levelChanged && !colorChanged && !crownChanged && !chargingChanged) {
            return
        }
        val canAnimate = animate && isAttachedToWindow && windowVisibility == VISIBLE && ValueAnimator.areAnimatorsEnabled()
        val from = shownLevel
        targetLevel = clamped
        charging = isCharging
        chargingPaused = nextPaused

        if (wantCrown) {
            lastCrownPaused = chargingPaused
        }
        if (crownChanged) {
            animateCrown(targetCrown, opening = wantCrown, animate = canAnimate)
        }

        if (levelChanged) {
            levelAnimator?.cancel()
            levelAnimator = null
            if (canAnimate && from != clamped.toFloat()) {
                levelAnimator = ValueAnimator.ofFloat(from, clamped.toFloat()).apply {
                    duration = 520
                    interpolator = OvershootInterpolator(0.7f)
                    addUpdateListener {
                        shownLevel = (it.animatedValue as Float).coerceIn(0f, 100f)
                        invalidate()
                    }
                    addListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            if (levelAnimator === animation) {
                                levelAnimator = null
                                shownLevel = targetLevel.toFloat()
                                invalidate()
                            }
                        }
                    })
                    start()
                }
            } else {
                shownLevel = clamped.toFloat()
            }
        }
        if (colorChanged) {
            colorAnimator?.cancel()
            colorAnimator = null
            if (canAnimate && shownColor != newColor) {
                val start = shownColor
                colorAnimator = ValueAnimator.ofObject(ArgbEvaluator(), start, newColor).apply {
                    duration = 420
                    addUpdateListener {
                        shownColor = it.animatedValue as Int
                        invalidate()
                    }
                    addListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            if (colorAnimator === animation) {
                                colorAnimator = null
                                shownColor = colorFor(targetLevel)
                                invalidate()
                            }
                        }
                    })
                    start()
                }
            } else {
                shownColor = newColor
            }
        }
        if (!charging || !enabledRail) {
            stopSweep()
        } else if (canAnimate && !wasCharging) {
            triggerSweep(PLUG_IN_SWEEPS)
        } else if (canAnimate && clamped > prevLevel) {
            triggerSweep(STEP_SWEEPS)
        }
        invalidate()
    }

    private fun animateCrown(target: Float, opening: Boolean, animate: Boolean) {
        cancelCrownAnimator()
        if (!animate || !isAttachedToWindow || windowVisibility != VISIBLE || !ValueAnimator.areAnimatorsEnabled()) {
            crownProgress = target
            return
        }
        val start = crownProgress
        if (start == target) return
        crownAnimator = ValueAnimator.ofFloat(start, target).apply {
            duration = CROWN_ANIM_MS
            interpolator = if (opening) OvershootInterpolator(0.85f) else DecelerateInterpolator()
            addUpdateListener {
                crownProgress = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (crownAnimator === animation) {
                        crownAnimator = null
                        crownProgress = target
                        invalidate()
                    }
                }
            })
            start()
        }
    }

    private fun cancelCrownAnimator() {
        val anim = crownAnimator
        crownAnimator = null
        anim?.cancel()
    }

    private fun triggerSweep(sweeps: Int) {
        if (!charging || !enabledRail || !isAttachedToWindow || windowVisibility != VISIBLE) {
            stopSweep()
            return
        }
        if (!ValueAnimator.areAnimatorsEnabled() || sweeps <= 0) {
            stopSweep()
            return
        }
        stopSweep()
        sweepActive = true
        lastSweepInvalidateMs = 0L
        sweepAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = SWEEP_DURATION_MS
            repeatCount = (sweeps - 1).coerceAtLeast(0)
            interpolator = LinearInterpolator()
            addUpdateListener {
                sweep = it.animatedValue as Float
                val now = SystemClock.uptimeMillis()
                if (now - lastSweepInvalidateMs >= SWEEP_FRAME_INTERVAL_MS) {
                    lastSweepInvalidateMs = now
                    invalidate()
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (sweepAnimator === animation) {
                        sweepAnimator = null
                        sweepActive = false
                        invalidate()
                    }
                }
            })
            start()
        }
    }

    private fun stopSweep() {
        val anim = sweepAnimator
        sweepAnimator = null
        sweepActive = false
        sheen.shader = null
        anim?.cancel()
    }

    private fun cancelAndSnapAnimators() {
        val levelAnim = levelAnimator
        levelAnimator = null
        levelAnim?.cancel()
        val colorAnim = colorAnimator
        colorAnimator = null
        colorAnim?.cancel()
        cancelCrownAnimator()
        shownLevel = targetLevel.toFloat()
        shownColor = colorFor(targetLevel)
        crownProgress = if (charging || chargingPaused) 1f else 0f
        stopSweep()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) {
            cancelAndSnapAnimators()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        crownProgress = if (charging || chargingPaused) 1f else 0f
    }

    override fun onDetachedFromWindow() {
        cancelAndSnapAnimators()
        cachedFillShader = null
        cachedFillTop = Float.NaN
        cachedFillBottom = Float.NaN
        cachedAuraShader = null
        cachedAuraCx = Float.NaN
        cachedAuraCy = Float.NaN
        cachedAuraRadius = Float.NaN
        fill.shader = null
        auraPaint.shader = null
        sheen.shader = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val showCrownSpace = (crownProgress > 0.01f) && h >= 24f * density
        val g = DockBatteryRailGeometry.compute(
            w = w,
            h = h,
            density = density,
            crownProgress = if (enabledRail && showCrownSpace) crownProgress else 0f,
        )

        if (!enabledRail) {
            railRect.set(g.railLeft, 0f, g.railRight, h)
            canvas.drawRoundRect(railRect, g.railRadius, g.railRadius, plain)
            return
        }

        railRect.set(g.railLeft, g.railTop, g.railRight, h)
        canvas.drawRoundRect(railRect, g.railRadius, g.railRadius, track)

        val fillHeight = g.railH * shownLevel / 100f
        if (fillHeight > 0.5f) {
            val fillTop = (h - fillHeight).coerceAtLeast(g.railTop)
            clip.reset()
            clip.addRoundRect(railRect, g.railRadius, g.railRadius, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(clip)

            val activeCharging = charging && !chargingPaused
            val baseColor = if (chargingPaused) {
                DockBatteryRailGeometry.blendColor(shownColor, 0xFF8E95A0.toInt(), 0.30f)
            } else {
                shownColor
            }

            if (activeCharging) {
                fill.shader = obtainFillShader(fillTop, h, baseColor)
            } else {
                fill.shader = null
                fill.color = baseColor
            }
            canvas.drawRect(g.railLeft, fillTop, g.railRight, h, fill)

            if (activeCharging && sweepActive) {
                // Brief highlight band travelling bottom -> top on plug-in and +1% charge ticks.
                val band = g.railH * 0.45f
                val y = h - fillHeight * sweep + band / 2f
                sheen.shader = LinearGradient(
                    0f, y - band, 0f, y,
                    SHEEN_COLORS, null, Shader.TileMode.CLAMP,
                )
                canvas.drawRect(g.railLeft, fillTop, g.railRight, h, sheen)
            }

            if (chargingPaused) {
                val capH = (2f * density).coerceAtMost(g.railH * 0.25f)
                val capTop = fillTop.coerceIn(g.railTop, h - capH)
                capPaint.color = 0xEBFFFFFF.toInt()
                capRect.set(g.railLeft, capTop, g.railRight, capTop + capH)
                canvas.drawRoundRect(capRect, capH / 2f, capH / 2f, capPaint)
            } else if (!activeCharging && fillHeight > 2f * density) {
                val hlH = (1f * density).coerceAtMost(fillHeight)
                capPaint.color = 0x33FFFFFF
                canvas.drawRect(g.railLeft, fillTop, g.railRight, fillTop + hlH, capPaint)
            }
            canvas.restore()
        }

        if (showCrownSpace && crownProgress > 0.01f) {
            drawCrown(canvas, w, g)
        }
    }

    private fun obtainFillShader(top: Float, bottom: Float, baseColor: Int): LinearGradient {
        val current = cachedFillShader
        if (current != null &&
            cachedFillTop == top &&
            cachedFillBottom == bottom &&
            cachedFillColor == baseColor &&
            cachedFillCharging
        ) {
            return current
        }
        val meniscusColor = DockBatteryRailGeometry.blendColor(baseColor, Color.WHITE, 0.24f)
        val shader = LinearGradient(
            0f, bottom, 0f, top,
            baseColor, meniscusColor, Shader.TileMode.CLAMP,
        )
        cachedFillTop = top
        cachedFillBottom = bottom
        cachedFillColor = baseColor
        cachedFillCharging = true
        cachedFillShader = shader
        return shader
    }

    private fun obtainAuraShader(cx: Float, cy: Float, radius: Float, baseColor: Int): RadialGradient {
        val current = cachedAuraShader
        if (current != null &&
            cachedAuraCx == cx &&
            cachedAuraCy == cy &&
            cachedAuraRadius == radius &&
            cachedAuraColor == baseColor
        ) {
            return current
        }
        val centerColor = DockBatteryRailGeometry.withAlpha(
            DockBatteryRailGeometry.blendColor(baseColor, Color.WHITE, 0.35f),
            0x48,
        )
        val edgeColor = DockBatteryRailGeometry.withAlpha(centerColor, 0x00)
        val shader = RadialGradient(cx, cy, radius, centerColor, edgeColor, Shader.TileMode.CLAMP)
        cachedAuraCx = cx
        cachedAuraCy = cy
        cachedAuraRadius = radius
        cachedAuraColor = baseColor
        cachedAuraShader = shader
        return shader
    }

    private fun drawCrown(canvas: Canvas, w: Float, g: RailGeometry) {
        val alphaFactor = crownProgress.coerceIn(0f, 1f)
        val scale = 0.65f + 0.35f * crownProgress.coerceIn(0f, 1.12f)
        val cx = w / 2f
        val cy = g.crownSlotH / 2f
        val alpha = (242 * alphaFactor).roundToInt().coerceIn(0, 255)

        canvas.save()
        canvas.scale(scale, scale, cx, cy)

        if (!lastCrownPaused) {
            val auraR = (g.crownSlotH * 0.62f).coerceAtLeast(3f * density)
            auraPaint.shader = obtainAuraShader(cx, cy, auraR, shownColor)
            auraPaint.alpha = (255 * alphaFactor).roundToInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, auraR, auraPaint)

            val tint = DockBatteryRailGeometry.blendColor(shownColor, Color.WHITE, 0.48f)
            boltPaint.color = DockBatteryRailGeometry.withAlpha(tint, alpha)
            val bw = minOf(g.crownSlotH * 0.62f, w * 0.72f)
            val bh = g.crownSlotH * 0.78f
            bolt.reset()
            bolt.moveTo(cx + bw * 0.14f, cy - bh * 0.48f)
            bolt.lineTo(cx - bw * 0.44f, cy + bh * 0.05f)
            bolt.lineTo(cx - bw * 0.02f, cy + bh * 0.05f)
            bolt.lineTo(cx - bw * 0.14f, cy + bh * 0.48f)
            bolt.lineTo(cx + bw * 0.44f, cy - bh * 0.05f)
            bolt.lineTo(cx + bw * 0.02f, cy - bh * 0.05f)
            bolt.close()
            canvas.drawPath(bolt, boltPaint)
        } else {
            val tint = DockBatteryRailGeometry.blendColor(shownColor, 0xFFF5E6C4.toInt(), 0.68f)
            pausePaint.color = DockBatteryRailGeometry.withAlpha(tint, alpha)
            val barW = minOf(2.2f * density, w * 0.20f).coerceAtLeast(1.4f * density)
            val gapW = minOf(2.2f * density, w * 0.18f).coerceAtLeast(1.4f * density)
            val barH = (g.crownSlotH * 0.66f).coerceAtLeast(4f * density)
            val r = barW / 2f
            val leftX = cx - gapW / 2f - barW
            val rightX = cx + gapW / 2f
            barRect.set(leftX, cy - barH / 2f, leftX + barW, cy + barH / 2f)
            canvas.drawRoundRect(barRect, r, r, pausePaint)
            barRect.set(rightX, cy - barH / 2f, rightX + barW, cy + barH / 2f)
            canvas.drawRoundRect(barRect, r, r, pausePaint)
        }

        canvas.restore()
    }

    companion object {
        private const val PLUG_IN_SWEEPS = 2
        private const val STEP_SWEEPS = 1
        private const val SWEEP_DURATION_MS = 1200L
        private const val SWEEP_FRAME_INTERVAL_MS = 66L // ~15 FPS while pulsing
        private const val CROWN_ANIM_MS = 320L
        private val SHEEN_COLORS = intArrayOf(0x00FFFFFF, 0x99FFFFFF.toInt(), 0x00FFFFFF)

        /** 1-30 red, 31-60 yellow, 61-80 green, above blue (shared with the quick controls). */
        @JvmStatic
        fun colorFor(level: Int): Int = DockQuickControls.batteryColor(level)
    }
}
