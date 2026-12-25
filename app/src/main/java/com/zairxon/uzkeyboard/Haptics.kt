package com.zairxon.uzkeyboard

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator

/** Короткая вибрация при нажатии клавиши (включается в настройках). */
object Haptics {
    private const val PREFS = "zairkey_prefs"
    private const val KEY = "vibrate"
    private const val MS = 18L

    fun isEnabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, true)

    fun setEnabled(ctx: Context, on: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
    }

    @Suppress("DEPRECATION")
    fun tick(ctx: Context) {
        if (!isEnabled(ctx)) return
        val v = ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
        if (!v.hasVibrator()) return
        if (Build.VERSION.SDK_INT >= 26)
            v.vibrate(VibrationEffect.createOneShot(MS, VibrationEffect.DEFAULT_AMPLITUDE))
        else v.vibrate(MS)
    }
}
