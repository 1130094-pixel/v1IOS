package com.aquosr9.homeindicator.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.aquosr9.homeindicator.data.IndicatorStateStore
import com.aquosr9.homeindicator.service.HomeIndicatorService

/**
 * 開機或更新完成後，若先前處於「已啟動」狀態且具備懸浮權限，自動以一般自適應模式恢復橫向監聽。
 */
class BootCompletedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            IndicatorStateStore.setLiveAdaptive(context, false)
            if (IndicatorStateStore.isEnabled(context) && Settings.canDrawOverlays(context)) {
                HomeIndicatorService.start(context)
            }
        }
    }
}
