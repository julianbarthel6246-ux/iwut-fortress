package dev.iwut.fortress.dnd

import android.app.AlarmManager
import android.app.AutomaticZenRule
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.service.notification.Condition
import android.util.Log
import dev.iwut.fortress.notification.CampusTime
import dev.iwut.fortress.notification.TimeInterval
import org.json.JSONArray

/**
 * Owns only our `AutomaticZenRule` (`condition://<package>/course-dnd`);
 * never modifies the user's global interruption filter.
 */
object CourseDndScheduler {
    private const val PREFS = "iwut_fortress_course_dnd"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_INTERVALS = "intervals"
    private const val KEY_NAME = "name"
    private const val KEY_RULE_ID = "rule_id"
    private const val DEFAULT_RULE_NAME = "上课自动勿扰"
    private const val ACTION_BOUNDARY = "dev.iwut.fortress.dnd.COURSE_DND_BOUNDARY"
    private const val TAG = "CourseDnd"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun notificationManager(context: Context): NotificationManager? =
        context.applicationContext.getSystemService(NotificationManager::class.java)

    private fun alarmManager(context: Context): AlarmManager? =
        context.applicationContext.getSystemService(AlarmManager::class.java)

    private fun owner(context: Context) =
        ComponentName(context.applicationContext, CourseDndConditionProvider::class.java)

    fun conditionId(context: Context): Uri =
        Uri.parse("condition://${context.applicationContext.packageName}/course-dnd")

    fun hasExactAlarmAccess(context: Context): Boolean =
        Build.VERSION.SDK_INT < 31 || alarmManager(context)?.canScheduleExactAlarms() == true

    @Synchronized
    fun status(context: Context): Map<String, Boolean> {
        val nm = notificationManager(context)
        val policyAccess = nm?.isNotificationPolicyAccessGranted == true
        val rule = if (policyAccess) {
            prefs(context).getString(KEY_RULE_ID, null)?.let { nm?.getAutomaticZenRule(it) }
        } else {
            null
        }
        return mapOf(
            "policyAccess" to policyAccess,
            "exactAlarmAccess" to hasExactAlarmAccess(context),
            "ruleEnabled" to (rule?.isEnabled == true),
        )
    }

    @Synchronized
    fun sync(
        context: Context,
        enabled: Boolean,
        intervals: List<TimeInterval>,
        name: String = DEFAULT_RULE_NAME,
    ) {
        update(
            context = context,
            enabled = enabled,
            intervalsJson = CampusTime.encodeIntervalsJson(intervals),
            name = name,
        )
    }

    @Synchronized
    fun update(
        context: Context,
        enabled: Boolean,
        intervalsJson: String,
        name: String = DEFAULT_RULE_NAME,
    ) {
        val parsed = JSONArray(intervalsJson)
        for (i in 0 until parsed.length()) {
            val obj = parsed.getJSONObject(i)
            require(obj.getLong("end") > obj.getLong("start")) {
                "Course DND interval end must exceed start"
            }
        }

        val preferences = prefs(context)
        preferences.edit()
            .putBoolean(KEY_ENABLED, enabled)
            .putString(KEY_INTERVALS, intervalsJson)
            .putString(KEY_NAME, name)
            .commit()

        val nm = notificationManager(context)
        if (nm?.isNotificationPolicyAccessGranted == true) {
            ensureRuleMatchesStateLocked(context, nm, preferences)
        }

        refresh(context)
    }

    @Synchronized
    fun refresh(context: Context) {
        val appContext = context.applicationContext
        val am = alarmManager(appContext)
        val pending = boundaryPendingIntent(appContext)
        am?.cancel(pending)

        val preferences = prefs(appContext)
        val nm = notificationManager(appContext)
        val access = nm?.isNotificationPolicyAccessGranted == true
        val enabled = preferences.getBoolean(KEY_ENABLED, false)
        val ruleEnabled = enabled && access && hasExactAlarmAccess(appContext)
        if (ruleEnabled) {
            ensureRuleMatchesStateLocked(appContext, nm, preferences)
        }
        val now = System.currentTimeMillis()
        var active = false
        var nextBoundary: Long? = null

        if (ruleEnabled) {
            val intervals = runCatching {
                JSONArray(preferences.getString(KEY_INTERVALS, "[]"))
            }.getOrDefault(JSONArray())
            for (i in 0 until intervals.length()) {
                val interval = intervals.getJSONObject(i)
                val start = interval.getLong("start")
                val end = interval.getLong("end")
                if (start <= now && now < end) active = true
                if (start > now && (nextBoundary == null || start < nextBoundary)) nextBoundary = start
                if (end > now && (nextBoundary == null || end < nextBoundary)) nextBoundary = end
            }
        }

        val summary = preferences.getString(KEY_NAME, DEFAULT_RULE_NAME) ?: DEFAULT_RULE_NAME
        val ruleId = preferences.getString(KEY_RULE_ID, null)
        val condition = Condition(
            conditionId(appContext),
            summary,
            if (active) Condition.STATE_TRUE else Condition.STATE_FALSE,
        )
        publishCondition(appContext, nm, access, ruleId, condition)

        if (nextBoundary != null && am != null) {
            try {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextBoundary, pending)
            } catch (error: SecurityException) {
                // Exact alarm access revoked between check and schedule: release rule cleanly.
                val released = Condition(conditionId(appContext), summary, Condition.STATE_FALSE)
                publishCondition(appContext, nm, access, ruleId, released)
                Log.w(TAG, "Exact alarm permission revoked; released course DND rule", error)
            }
        }
    }

    @Synchronized
    fun clearAll(context: Context) {
        val appContext = context.applicationContext
        val am = alarmManager(appContext)
        am?.cancel(boundaryPendingIntent(appContext))

        val preferences = prefs(appContext)
        val nm = notificationManager(appContext)
        val access = nm?.isNotificationPolicyAccessGranted == true
        val ruleId = preferences.getString(KEY_RULE_ID, null)
        if (access && ruleId != null) {
            val released = Condition(conditionId(appContext), DEFAULT_RULE_NAME, Condition.STATE_FALSE)
            runCatching { nm?.setAutomaticZenRuleState(ruleId, released) }
            runCatching { nm?.removeAutomaticZenRule(ruleId) }
        }
        preferences.edit().clear().commit()
    }

    private fun ensureRuleMatchesStateLocked(
        context: Context,
        nm: NotificationManager,
        preferences: SharedPreferences,
    ) {
        val enabled = preferences.getBoolean(KEY_ENABLED, false)
        val name = preferences.getString(KEY_NAME, DEFAULT_RULE_NAME) ?: DEFAULT_RULE_NAME
        val existingId = preferences.getString(KEY_RULE_ID, null)
        val existingRule = existingId?.let { nm.getAutomaticZenRule(it) }
        if (!enabled) {
            if (existingRule != null) {
                nm.removeAutomaticZenRule(existingId)
            }
            if (existingId != null) {
                preferences.edit().remove(KEY_RULE_ID).commit()
            }
        } else if (hasExactAlarmAccess(context)) {
            if (existingRule == null) {
                @Suppress("DEPRECATION")
                val rule = AutomaticZenRule(
                    name,
                    owner(context),
                    conditionId(context),
                    NotificationManager.INTERRUPTION_FILTER_PRIORITY,
                    true,
                )
                val newId = nm.addAutomaticZenRule(rule)
                preferences.edit().putString(KEY_RULE_ID, newId).commit()
            } else if (existingRule.name != name) {
                existingRule.name = name
                nm.updateAutomaticZenRule(existingId, existingRule)
            }
        }
    }

    private fun publishCondition(
        context: Context,
        nm: NotificationManager?,
        access: Boolean,
        ruleId: String?,
        condition: Condition,
    ) {
        if (ruleId == null) return
        if (access && nm != null) {
            runCatching { nm.setAutomaticZenRuleState(ruleId, condition) }
        } else {
            runCatching { CourseDndConditionProvider.publish(context, condition) }
        }
    }

    private fun boundaryPendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        0,
        Intent(context, CourseDndReceiver::class.java).setAction(ACTION_BOUNDARY),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}
