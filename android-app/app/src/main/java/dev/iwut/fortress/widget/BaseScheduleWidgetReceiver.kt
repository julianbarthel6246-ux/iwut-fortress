package dev.iwut.fortress.widget

import android.content.Context
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import dev.iwut.fortress.util.runCatchingCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

abstract class BaseScheduleWidgetReceiver : GlanceAppWidgetReceiver() {
    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        val appContext = context.applicationContext
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                runCatchingCancellable {
                    WidgetAlarmReceiver.updateWidgetsAndSchedule(appContext)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        val appContext = context.applicationContext
        if (!WidgetAlarmReceiver.hasAnyActiveWidgets(appContext)) {
            WidgetAlarmReceiver.cancelAlarm(appContext)
        }
    }
}
