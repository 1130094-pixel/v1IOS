package com.aquosr9.homeindicator.data

import android.content.Context

/**
 * 極簡狀態存取：保存服務啟用狀態與是否處於即時背景取色模式。
 */
object IndicatorStateStore {

    private const val PREFS_NAME = "aquos_r9_home_indicator_state"
    private const val KEY_ENABLED = "service_enabled"
    private const val KEY_LIVE_ADAPTIVE = "live_adaptive_active"

    fun isEnabled(context: Context): Boolean {
        return context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, false)
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
    }

    fun isLiveAdaptive(context: Context): Boolean {
        return context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_LIVE_ADAPTIVE, false)
    }

    fun setLiveAdaptive(context: Context, active: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_LIVE_ADAPTIVE, active)
            .apply()
    }
}
