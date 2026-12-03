/* Copyright (C) 2026 LunarisOS
 * SPDX-License-Identifier: Apache-2.0
 */
package org.lineageos.device.DeviceSettings.dock

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import com.android.internal.graphics.drawable.BackgroundBlurDrawable
import java.util.function.Consumer
import org.lineageos.device.DeviceSettings.R

/** Rounded background blur follows the panel's bounds, including move and resize animations. */
internal object DockPanelBackground {
    fun install(view: View, windows: WindowManager, enabled: Boolean, cornersDp: Int,
        revealDurationMs: Long = 0L,
        onBlurChanged: (Boolean) -> Unit = {}) {
        if (!enabled) {
            onBlurChanged(false)
            return
        }
        val density = view.resources.displayMetrics.density
        val corners = cornersDp * density
        var blur: BackgroundBlurDrawable? = null
        var blurAnimator: ValueAnimator? = null
        var attached = false
        var initialized = false
        var wasActive = false
        var lastBlurRadius = -1
        val fallback = view.background
        fun update(available: Boolean) {
            val active = enabled && available && attached && view.isAttachedToWindow && view.isHardwareAccelerated
            if (initialized && active == wasActive) return
            initialized = true
            if (active) {
                val background = blur ?: view.viewRootImpl.createBackgroundBlurDrawable().also { blur = it }
                val targetRadius = (32 * density).toInt()
                if (!wasActive && revealDurationMs > 0L && ValueAnimator.areAnimatorsEnabled()) {
                    blurAnimator?.cancel()
                    lastBlurRadius = 0
                    background.setBlurRadius(0)
                    blurAnimator = ValueAnimator.ofInt(0, targetRadius).apply {
                        duration = revealDurationMs
                        interpolator = DecelerateInterpolator()
                        addUpdateListener {
                            val value = it.animatedValue as Int
                            if (value != lastBlurRadius) {
                                lastBlurRadius = value
                                background.setBlurRadius(value)
                            }
                        }
                        addListener(object : AnimatorListenerAdapter() {
                            override fun onAnimationEnd(animation: Animator) {
                                if (blurAnimator === animation) blurAnimator = null
                            }
                        })
                        start()
                    }
                } else if (!wasActive || blurAnimator?.isRunning != true) {
                    if (lastBlurRadius != targetRadius) {
                        lastBlurRadius = targetRadius
                        background.setBlurRadius(targetRadius)
                    }
                }
                background.setCornerRadius(corners)
                background.setColor(Color.TRANSPARENT)
                background.setApplyRenderNodeAlpha(true)
                val glass = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    intArrayOf(view.context.getColor(R.color.dock_glass_highlight),
                        view.context.getColor(R.color.dock_glass_tint)))
                glass.cornerRadius = corners
                glass.setStroke(maxOf(1, density.toInt()), view.context.getColor(R.color.dock_glass_stroke))
                view.background = LayerDrawable(arrayOf(background, glass))
            } else {
                blurAnimator?.cancel()
                blurAnimator = null
                lastBlurRadius = -1
                blur?.setBlurRadius(0)
                view.background = fallback
            }
            wasActive = active
            onBlurChanged(active)
        }
        val listener = Consumer<Boolean> { available ->
            if (attached) update(available)
        }
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                attached = true
                initialized = false
                windows.addCrossWindowBlurEnabledListener(view.context.mainExecutor, listener)
                update(windows.isCrossWindowBlurEnabled)
            }
            override fun onViewDetachedFromWindow(v: View) {
                attached = false
                initialized = false
                windows.removeCrossWindowBlurEnabledListener(listener)
                blurAnimator?.cancel()
                blurAnimator = null
                lastBlurRadius = -1
                blur?.setBlurRadius(0)
                blur = null
                val hadBlur = wasActive
                wasActive = false
                if (hadBlur) onBlurChanged(false)
            }
        })
    }
}
