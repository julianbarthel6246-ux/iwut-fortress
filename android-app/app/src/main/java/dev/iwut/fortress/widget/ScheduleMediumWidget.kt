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
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import dev.iwut.fortress.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Wide 4×2 Glance widget showing week/date/day-of-week header, up to 2 upcoming classes,
 * and today/tomorrow summary — or a privacy-masked card when locked/masked.
 */
class ScheduleMediumWidget : GlanceAppWidget() {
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
                        .padding(14.dp),
                ) {
                    Row(
                        modifier = GlanceModifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = snapshot.week?.let { "第${it}周" } ?: "Fortress",
                            style = TextStyle(
                                color = GlanceTheme.colors.primary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                        )
                        Spacer(modifier = GlanceModifier.width(8.dp))
                        Text(
                            text = "${snapshot.dateLabel} · ${snapshot.dayOfWeekLabel}",
                            style = TextStyle(
                                color = GlanceTheme.colors.onSurfaceVariant,
                                fontSize = 12.sp,
                            ),
                        )
                    }

                    Spacer(modifier = GlanceModifier.height(8.dp))

                    when {
                        snapshot.privacyMasked -> {
                            Text(
                                text = ScheduleWidgetData.formatMaskedMessage(snapshot),
                                style = TextStyle(
                                    color = GlanceTheme.colors.onSurface,
                                    fontSize = 14.sp,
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
                                    fontSize = 14.sp,
                                ),
                            )
                        }

                        snapshot.slots.isEmpty() -> {
                            Text(
                                text = "今日与明日课程已全部结束",
                                style = TextStyle(
                                    color = GlanceTheme.colors.onSurface,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                            )
                        }

                        else -> {
                            snapshot.slots.forEachIndexed { index, slot ->
                                if (index > 0) {
                                    Spacer(modifier = GlanceModifier.height(6.dp))
                                }
                                Row(
                                    modifier = GlanceModifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = if (slot.isToday) "今日" else "明日",
                                        style = TextStyle(
                                            color = GlanceTheme.colors.primary,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                        ),
                                    )
                                    Spacer(modifier = GlanceModifier.width(6.dp))
                                    Text(
                                        text = slot.name,
                                        style = TextStyle(
                                            color = GlanceTheme.colors.onSurface,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold,
                                        ),
                                        maxLines = 1,
                                        modifier = GlanceModifier.defaultWeight(),
                                    )
                                    Spacer(modifier = GlanceModifier.width(6.dp))
                                    Text(
                                        text = "${slot.startTime}-${slot.endTime}",
                                        style = TextStyle(
                                            color = GlanceTheme.colors.onSurfaceVariant,
                                            fontSize = 11.sp,
                                        ),
                                        maxLines = 1,
                                    )
                                }
                                if (slot.room.isNotBlank()) {
                                    Text(
                                        text = slot.room,
                                        style = TextStyle(
                                            color = GlanceTheme.colors.onSurfaceVariant,
                                            fontSize = 11.sp,
                                        ),
                                        maxLines = 1,
                                    )
                                }
                            }
                            Spacer(modifier = GlanceModifier.height(6.dp))
                            Text(
                                text = "今日余 ${snapshot.todayRemainingCount} 节 · 明日 ${snapshot.tomorrowCount} 节",
                                style = TextStyle(
                                    color = GlanceTheme.colors.onSurfaceVariant,
                                    fontSize = 11.sp,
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

class ScheduleMediumWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ScheduleMediumWidget()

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
