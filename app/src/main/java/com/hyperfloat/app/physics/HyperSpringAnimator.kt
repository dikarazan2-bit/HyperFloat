package com.hyperfloat.app.physics

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.hyperfloat.app.model.SpringPreset

/**
 * Replicates Xiaomi HyperOS "Folme" spring physics engine for WindowManager bounds.
 * Supports synchronized 4-axis (x, y, width, height) spring transitions with initial fling velocity.
 */
class WindowBoundsSpring(
    private val onBoundsUpdate: (x: Int, y: Int, width: Int, height: Int) -> Unit,
    private val onEnd: (() -> Unit)? = null
) {
    private var animX: SpringAnimation? = null
    private var animY: SpringAnimation? = null
    private var animW: SpringAnimation? = null
    private var animH: SpringAnimation? = null

    private var curX = 0f
    private var curY = 0f
    private var curW = 0f
    private var curH = 0f

    private var activeCount = 0

    fun cancel() {
        animX?.cancel()
        animY?.cancel()
        animW?.cancel()
        animH?.cancel()
        animX = null
        animY = null
        animW = null
        animH = null
        activeCount = 0
    }

    fun animateTo(
        fromX: Int,
        fromY: Int,
        fromW: Int,
        fromH: Int,
        toX: Int,
        toY: Int,
        toW: Int,
        toH: Int,
        velocityX: Float = 0f,
        velocityY: Float = 0f,
        preset: SpringPreset = SpringPreset.SNAPPY,
        onComplete: (() -> Unit)? = null
    ) {
        cancel()
        curX = fromX.toFloat()
        curY = fromY.toFloat()
        curW = fromW.toFloat()
        curH = fromH.toFloat()

        activeCount = 4
        var completed = false

        val checkEnd: () -> Unit = {
            activeCount--
            if (activeCount <= 0 && !completed) {
                completed = true
                onBoundsUpdate(toX, toY, toW, toH)
                onComplete?.invoke()
                onEnd?.invoke()
            }
        }

        val dispatch = {
            onBoundsUpdate(curX.toInt(), curY.toInt(), curW.toInt(), curH.toInt())
        }

        animX = createAxisSpring(curX, toX.toFloat(), velocityX, preset, { curX = it; dispatch() }, checkEnd)
        animY = createAxisSpring(curY, toY.toFloat(), velocityY, preset, { curY = it; dispatch() }, checkEnd)
        animW = createAxisSpring(curW, toW.toFloat(), 0f, preset, { curW = it; dispatch() }, checkEnd)
        animH = createAxisSpring(curH, toH.toFloat(), 0f, preset, { curH = it; dispatch() }, checkEnd)

        animX?.start()
        animY?.start()
        animW?.start()
        animH?.start()
    }

    private fun createAxisSpring(
        start: Float,
        end: Float,
        velocity: Float,
        preset: SpringPreset,
        onUpdate: (Float) -> Unit,
        onDone: () -> Unit
    ): SpringAnimation {
        return SpringAnimation(FloatValueHolder(start)).apply {
            spring = SpringForce(end).apply {
                stiffness = preset.stiffness
                dampingRatio = preset.dampingRatio
            }
            setStartVelocity(velocity)
            minimumVisibleChange = 0.5f
            addUpdateListener { _, value, _ -> onUpdate(value) }
            addEndListener { _, _, _, _ -> onDone() }
        }
    }
}

object HyperHaptics {
    enum class Type {
        LIGHT_TICK,
        SNAP_CONFIRM,
        THRESHOLD_CROSS,
        DISMISS
    }

    fun trigger(context: Context, enabled: Boolean, type: Type) {
        if (!enabled) return
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        } ?: return

        if (!vibrator.hasVibrator()) return

        val effect = when (type) {
            Type.LIGHT_TICK -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
            Type.SNAP_CONFIRM -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
            Type.THRESHOLD_CROSS -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
            Type.DISMISS -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_DOUBLE_CLICK)
        }
        runCatching { vibrator.vibrate(effect) }
    }
}
