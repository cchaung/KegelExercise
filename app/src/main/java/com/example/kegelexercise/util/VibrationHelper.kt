package com.example.kegelexercise.util

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class VibrationHelper @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val vibrator: Vibrator = run {
        val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
        vm.defaultVibrator
    }

    /**
     * Two short pulses to signal phase switch (tighten ↔ relax).
     * @param level 1–10 user-facing intensity. Controls both pulse duration and amplitude.
     */
    fun vibratePhaseChange(level: Int = VibrationLevel.DEFAULT) {
        val pulseDuration = VibrationLevel.pulseDurationMs(level)
        val amplitude = amplitudeFor(level)
        val effect = VibrationEffect.createWaveform(
            longArrayOf(0, pulseDuration, 60, pulseDuration),
            intArrayOf(0, amplitude, 0, amplitude),
            -1
        )
        vibrate(effect)
    }

    /**
     * Single long pulse to signal session completion.
     * @param level 1–10 user-facing intensity.
     */
    fun vibrateCompletion(level: Int = VibrationLevel.DEFAULT) {
        val effect = VibrationEffect.createOneShot(
            VibrationLevel.completionDurationMs(level),
            amplitudeFor(level)
        )
        vibrate(effect)
    }

    /**
     * Tags the vibration as an alarm. Vibrations without a usage (USAGE_UNKNOWN) are
     * dropped by the system once the screen is off / the app is no longer in the
     * foreground, even when issued from a foreground service.
     */
    private fun vibrate(effect: VibrationEffect) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            vibrator.vibrate(
                effect,
                VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM)
            )
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(
                effect,
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
        }
    }

    private fun amplitudeFor(level: Int): Int =
        if (vibrator.hasAmplitudeControl()) VibrationLevel.amplitude(level)
        else VibrationEffect.DEFAULT_AMPLITUDE
}
