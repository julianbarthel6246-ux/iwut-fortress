package dev.iwut.fortress.widget

import android.content.Context
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import dev.iwut.fortress.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Compact 2×2 Glance widget showing the next upcoming class (today or tomorrow)
 * or a privacy-masked summary when `widgetPrivacyMask` or biometric lock is enabled.
 */
class ScheduleSmallWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val snapshot = ScheduleWidgetData.loadSnapshot(context)
        provideContent {
            GlanceTheme {
                Column(
                    modifier = GlanceModifier
                        .fillMaxSize()
                        .cornerRadius(16.dp)
                        .background(GlanceTheme.colors.surface)
                        .clickable(actionStartActivity<MainActivity>())
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = snapshot.week?.let { "第${it}周" } ?: "Fortress 课表",
                        style = TextStyle(
                            color = GlanceTheme.colors.onSurfaceVariant,
                            fontSize = 11.sp,
                        ),
                    )
                    Spacer(modifier = GlanceModifier.height(6.dp))

                    when {
                        snapshot.privacyMasked -> {
                            Text(
                                text = ScheduleWidgetData.formatMaskedMessage(snapshot),
                                style = TextStyle(
                                    color = GlanceTheme.colors.onSurface,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                                maxLines = 2,
                            )
                        }

                        !snapshot.hasScheduleData -> {
                            Text(
                                text = "打开应用以解锁硬件加密课表",
                                style = TextStyle(
                                    color = GlanceTheme.colors.onSurface,
                                    fontSize = 13.sp,
                                ),
                                maxLines = 2,
                            )
                        }

                        snapshot.slots.isEmpty() -> {
                            Text(
                                text = "今日与明日均无课程",
                                style = TextStyle(
                                    color = GlanceTheme.colors.onSurface,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                                maxLines = 2,
                            )
                        }

                        else -> {
                            val next = snapshot.slots.first()
                            val countText = if (next.isToday) {
                                "今日余 ${snapshot.todayRemainingCount} 节"
                            } else {
                                "明日 ${snapshot.tomorrowCount} 节"
                            }
                            Text(
                                text = if (next.isToday) "今日" else "明日",
                                style = TextStyle(
                                    color = GlanceTheme.colors.primary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                ),
                            )
                            Text(
                                text = next.name,
                                style = TextStyle(
                                    color = GlanceTheme.colors.onSurface,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                ),
                                maxLines = 2,
                            )
                            Text(
                                text = "${next.startTime}-${next.endTime}",
                                style = TextStyle(
                                    color = GlanceTheme.colors.onSurfaceVariant,
                                    fontSize = 11.sp,
                                ),
                                maxLines = 1,
                            )
                            if (next.room.isNotBlank()) {
                                Text(
                                    text = next.room,
                                    style = TextStyle(
                                        color = GlanceTheme.colors.onSurfaceVariant,
                                        fontSize = 11.sp,
                                    ),
                                    maxLines = 1,
                                )
                            }
                            Spacer(modifier = GlanceModifier.height(4.dp))
                            Text(
                                text = countText,
                                style = TextStyle(
                                    color = GlanceTheme.colors.onSurfaceVariant,
                                    fontSize = 10.sp,
                                ),
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

class ScheduleSmallWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ScheduleSmallWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        val appContext = context.applicationContext
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                WidgetAlarmReceiver.updateWidgetsAndSchedule(appContext)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
