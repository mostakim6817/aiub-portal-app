package com.alphax.aiubportal.ui.components

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView

val LocalFeedbackHaptics = staticCompositionLocalOf { true }

@Suppress("DEPRECATION")
fun emitHapticPulse(context: Context, view: View? = null, style: String = "tick") {
    var handled = false
    val heavy = style == "click"
    val medium = style == "toggle"
    val millis = when {
        heavy -> 28L
        medium -> 22L
        else -> 18L
    }
    val strength = when {
        heavy -> 255
        medium -> 215
        else -> 185
    }

    runCatching {
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
        if (vibrator != null && vibrator.hasVibrator()) {
            val audioAttrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && (heavy || medium)) {
                val effectId = if (heavy) VibrationEffect.EFFECT_HEAVY_CLICK else VibrationEffect.EFFECT_CLICK
                if (vibrator.areAllEffectsSupported(effectId) == Vibrator.VIBRATION_EFFECT_SUPPORT_YES) {
                    vibrator.vibrate(VibrationEffect.createPredefined(effectId), audioAttrs)
                    handled = true
                }
            }
            if (!handled) {
                val amp = if (vibrator.hasAmplitudeControl()) strength else VibrationEffect.DEFAULT_AMPLITUDE
                vibrator.vibrate(VibrationEffect.createOneShot(millis, amp), audioAttrs)
                handled = true
            }
        }
    }

    if (!handled && view != null) {
        val flag = when {
            heavy -> HapticFeedbackConstants.CONTEXT_CLICK
            medium -> HapticFeedbackConstants.VIRTUAL_KEY
            else -> HapticFeedbackConstants.CLOCK_TICK
        }
        runCatching {
            view.performHapticFeedback(flag, HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING)
        }
    }
}

class HapticController internal constructor(
    private val context: Context,
    private val view: View,
    private val enabled: Boolean
) {
    fun tick() { if (enabled) emitHapticPulse(context, view, "tick") }
    fun click() { if (enabled) emitHapticPulse(context, view, "click") }
    fun toggle() { if (enabled) emitHapticPulse(context, view, "toggle") }
    fun testPulse() = emitHapticPulse(context, view, "toggle")
}

@Composable
fun rememberHapticController(): HapticController {
    val context = LocalContext.current
    val view = LocalView.current
    val enabled = LocalFeedbackHaptics.current
    return remember(context, view, enabled) { HapticController(context, view, enabled) }
}
