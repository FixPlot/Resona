package com.aidj.app

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View

object Haptics {
    @Volatile private var lastAtMs = 0L

    private fun vibrator(ctx: Context): Vibrator? = runCatching {
        if (Build.VERSION.SDK_INT >= 31) {
            (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }.getOrNull()

    fun tick(ctx: Context, view: View? = null) = pulse(ctx, view, durationMs = 12L, amplitude = 155)

    fun snap(ctx: Context, view: View? = null) = pulse(ctx, view, durationMs = 20L, amplitude = 225)

    private fun pulse(ctx: Context, view: View?, durationMs: Long, amplitude: Int) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastAtMs < 24L) return
        lastAtMs = now

        val vib = vibrator(ctx)
        if (vib != null && vib.hasVibrator()) {
            val amp = if (vib.hasAmplitudeControl()) amplitude.coerceIn(1, 255) else VibrationEffect.DEFAULT_AMPLITUDE
            val effect = VibrationEffect.createOneShot(durationMs, amp)
            if (runCatching { vib.vibrate(effect) }.isSuccess) return
        }
        @Suppress("DEPRECATION")
        view?.performHapticFeedback(
            HapticFeedbackConstants.VIRTUAL_KEY,
            HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING
        )
    }
}
