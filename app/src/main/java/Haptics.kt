package com.example.test1

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

class Haptics(context: Context) {

    private val vibrator: Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager)
                .defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }

    // Strong pattern for high-confidence hazards, shorter one otherwise
    fun hazardAlert(score: Float) {
        val v = vibrator ?: return
        if (!v.hasVibrator()) return

        val pattern = if (score >= 0.85f) {
            longArrayOf(0, 300, 100, 300, 100, 300)
        } else {
            longArrayOf(0, 200, 100, 200)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            v.vibrate(VibrationEffect.createWaveform(pattern, -1))
        } else {
            @Suppress("DEPRECATION")
            v.vibrate(pattern, -1)
        }
    }
}