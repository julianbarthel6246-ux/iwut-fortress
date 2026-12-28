package dev.iwut.fortress.calendar

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import dev.iwut.fortress.data.CourseEntity
import dev.iwut.fortress.notification.CampusTime
import org.json.JSONArray
import org.json.JSONObject

data class WritableCalendar(
    val id: Long,
    val displayName: String,
    val accountName: String,
    val color: Int,
)

data class CalendarSyncResult(
    val success: Boolean,
    val permissionDenied: Boolean = false,
    val syncedCount: Int = 0,
    val failedCount: Int = 0,
    val resolvedCalendarIds: List<Long> = emptyList(),
    val error: String? = null,
)

/**
 * Pure Android `CalendarContract` synchronization manager.
 * All events are scheduled strictly in `Asia/Shanghai` (UTC+8) with `RRULE:FREQ=WEEKLY;COUNT=<weeks>`.
 */
object CalendarSyncManager {
    const val LOCAL_CALENDAR_ID = -1L
    const val LOCAL_CALENDAR_NAME = "iwut_fortress_schedule"
    const val LOCAL_ACCOUNT_NAME = "iwut.fortress.local"
    private const val LOCAL_DISPLAY_NAME = "iWUT Fortress 课表"
    private const val CALENDAR_COLOR = 0xFF007AFF.toInt()
    private const val SHANGHAI_TZ_ID = "Asia/Shanghai"

    private const val PREFS_NAME = "iwut_fortress_calendar_sync"
    private const val KEY_LOCAL_CALENDAR_IDS = "local_calendar_ids"
    private const val KEY_EXTERNAL_EVENTS = "external_event_ids"

    private val lock = Any()

    fun hasCalendarPermissions(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED

    fun getWritableCalendars(context: Context): List<WritableCalendar> {
        val appContext = context.applicationContext
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.READ_CALENDAR) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return emptyList()
        }

        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.CALENDAR_COLOR,
            CalendarContract.Calendars.NAME,
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
        )
        val out = mutableListOf<WritableCalendar>()
        runCatching {
            appContext.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                projection,
                null,
                null,
                null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(0)
                    val displayName = cursor.getString(1).orEmpty().ifBlank { "—" }
                    val accountName = cursor.getString(2).orEmpty()
                    val color = cursor.getInt(3)
                    val name = cursor.getString(4).orEmpty()
                    val access = cursor.getInt(5)
                    val isOurs = name == LOCAL_CALENDAR_NAME || accountName == LOCAL_ACCOUNT_NAME
                    if (!isOurs && access >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR) {
                        out += WritableCalendar(
                            id = id,
                            displayName = displayName,
                            accountName = accountName,
                            color = color,
                        )
                    }
                }
            }
        }
        return out
    }

    fun syncCourses(
        context: Context,
        courses: List<CourseEntity>,
        termStart: String,
        targetCalendarIds: List<Long>,
        reminderMinutes: Int,
    ): CalendarSyncResult = synchronized(lock) {
        val appContext = context.applicationContext
        if (termStart.isBlank() || courses.isEmpty()) {
            return CalendarSyncResult(success = false, error = "没有可同步的课程数据")
        }
        if (!hasCalendarPermissions(appContext)) {
            return CalendarSyncResult(
                success = false,
                permissionDenied = true,
                error = "未授予日历读写权限",
            )
        }

        val eventSpecs = courses.mapNotNull { buildEventSpec(it, termStart) }
        if (eventSpecs.isEmpty()) {
            return CalendarSyncResult(success = false, error = "课程时间解析失败，无法生成日历事件")
        }

        val requestedExternalIds = targetCalendarIds.filter { it != LOCAL_CALENDAR_ID }.toSet()
        val useLocal = targetCalendarIds.isEmpty() || targetCalendarIds.contains(LOCAL_CALENDAR_ID)

        val staleLocalIds = findAppCalendarIds(appContext) + loadLocalCalendarIds(appContext)
        val oldExternalEvents = loadExternalEventMap(appContext)

        val availableExternal = getWritableCalendars(appContext)
            .filter { it.id in requestedExternalIds }
            .map { it.id }
        var unresolvedTargets = requestedExternalIds.size - availableExternal.size

        var newLocalCalendarId: Long? = null
        if (useLocal) {
            newLocalCalendarId = createLocalCalendar(appContext)
            if (newLocalCalendarId == null) {
                unresolvedTargets += 1
            }
        }

        val targets = buildList {
            addAll(availableExternal)
            if (newLocalCalendarId != null) add(newLocalCalendarId)
        }
        if (targets.isEmpty()) {
            return CalendarSyncResult(
                success = false,
                failedCount = unresolvedTargets * eventSpecs.size,
                error = "无法创建或访问目标日历",
            )
        }

        var syncedCount = 0
        var failedCount = unresolvedTargets * eventSpecs.size
        val nextExternalEvents = mutableMapOf<Long, List<Long>>()
        val resolvedIds = mutableListOf<Long>()
        var localWriteComplete = false
        val safeReminderMin = reminderMinutes.coerceAtLeast(0)

        for (calendarId in targets) {
            val isNewLocal = calendarId == newLocalCalendarId
            val createdEventIds = writeEventsToCalendar(appContext, calendarId, eventSpecs, safeReminderMin)
            val complete = createdEventIds.size == eventSpecs.size
            if (complete) {
                syncedCount += createdEventIds.size
                resolvedIds += if (isNewLocal) LOCAL_CALENDAR_ID else calendarId
                if (isNewLocal) {
                    localWriteComplete = true
                } else {
                    val oldIds = oldExternalEvents[calendarId].orEmpty()
                    val undeleted = deleteEventIds(appContext, oldIds)
                    nextExternalEvents[calendarId] = undeleted + createdEventIds
                }
            } else {
                failedCount += eventSpecs.size
                if (isNewLocal) {
                    deleteLocalCalendar(appContext, calendarId)
                } else {
                    val rollbackRemaining = deleteEventIds(appContext, createdEventIds)
                    val oldIds = oldExternalEvents[calendarId].orEmpty()
                    if (oldIds.isNotEmpty() || rollbackRemaining.isNotEmpty()) {
                        nextExternalEvents[calendarId] = (oldIds + rollbackRemaining).distinct()
                    }
                }
            }
        }

        // Remove stale events from external calendars no longer selected if at least one sync succeeded.
        if (syncedCount > 0) {
            for ((calendarId, oldIds) in oldExternalEvents) {
                if (calendarId in availableExternal) continue
                val remaining = deleteEventIds(appContext, oldIds)
                if (remaining.isNotEmpty()) {
                    nextExternalEvents[calendarId] = remaining
                }
            }
        } else {
            for ((calendarId, oldIds) in oldExternalEvents) {
                if (calendarId !in nextExternalEvents) {
                    nextExternalEvents[calendarId] = oldIds
                }
            }
        }
        saveExternalEventMap(appContext, nextExternalEvents)

        val nextLocalIds = mutableSetOf<Long>()
        when {
            localWriteComplete && newLocalCalendarId != null -> {
                nextLocalIds += newLocalCalendarId
                for (staleId in staleLocalIds.distinct()) {
                    if (staleId != newLocalCalendarId && !deleteLocalCalendar(appContext, staleId)) {
                        nextLocalIds += staleId
                    }
                }
            }
            !useLocal && syncedCount > 0 -> {
                for (staleId in staleLocalIds.distinct()) {
                    if (!deleteLocalCalendar(appContext, staleId)) {
                        nextLocalIds += staleId
                    }
                }
            }
            else -> {
                nextLocalIds += staleLocalIds
            }
        }
        saveLocalCalendarIds(appContext, nextLocalIds)

        return if (syncedCount == 0) {
            CalendarSyncResult(
                success = false,
                failedCount = failedCount,
                error = "日历事件写入失败",
            )
        } else {
            CalendarSyncResult(
                success = true,
                syncedCount = syncedCount,
                failedCount = failedCount,
                resolvedCalendarIds = resolvedIds.distinct(),
            )
        }
    }

    fun clearSynced(context: Context): Boolean = synchronized(lock) {
        val appContext = context.applicationContext
        if (!hasCalendarPermissions(appContext)) return false

        val localIds = (findAppCalendarIds(appContext) + loadLocalCalendarIds(appContext)).distinct()
        val failedLocal = localIds.filter { !deleteLocalCalendar(appContext, it) }.toSet()
        saveLocalCalendarIds(appContext, failedLocal)

        val remainingExternal = mutableMapOf<Long, List<Long>>()
        for ((calendarId, eventIds) in loadExternalEventMap(appContext)) {
            val left = deleteEventIds(appContext, eventIds)
            if (left.isNotEmpty()) {
                remainingExternal[calendarId] = left
            }
        }
        saveExternalEventMap(appContext, remainingExternal)

        failedLocal.isEmpty() && remainingExternal.isEmpty()
    }

    fun clearPreferencesOnly(context: Context) = synchronized(lock) {
        prefs(context.applicationContext).edit(commit = true) { clear() }
    }

    private data class EventSpec(
        val title: String,
        val location: String?,
        val description: String?,
        val startMs: Long,
        val endMs: Long,
        val occurrences: Int,
    )

    private fun buildEventSpec(course: CourseEntity, termStart: String): EventSpec? {
        val (startStr, endStr) = CampusTime.resolveCourseTimes(course) ?: return null
        val startMs = CampusTime.termClassTimeMs(termStart, course.weekStart, course.dayOfWeek, startStr)
            ?: return null
        val endMs = CampusTime.termClassTimeMs(termStart, course.weekStart, course.dayOfWeek, endStr)
            ?: return null
        if (endMs <= startMs) return null
        val occurrences = course.weekEnd - course.weekStart + 1
        if (occurrences < 1) return null

        val location = course.room.trim().takeIf { it.isNotEmpty() }?.let { room ->
            if (room.startsWith("马区") || room.startsWith("南湖") || room.startsWith("余区")) {
                "武理-$room"
            } else {
                room
            }
        }
        val description = course.teacher.trim().takeIf { it.isNotEmpty() }?.let { "教师：$it" }

        return EventSpec(
            title = course.name,
            location = location,
            description = description,
            startMs = startMs,
            endMs = endMs,
            occurrences = occurrences,
        )
    }

    private fun writeEventsToCalendar(
        context: Context,
        calendarId: Long,
        specs: List<EventSpec>,
        reminderMinutes: Int,
    ): List<Long> {
        val created = mutableListOf<Long>()
        val resolver = context.contentResolver
        for (spec in specs) {
            val values = ContentValues().apply {
                put(CalendarContract.Events.CALENDAR_ID, calendarId)
                put(CalendarContract.Events.TITLE, spec.title)
                put(CalendarContract.Events.DTSTART, spec.startMs)
                put(CalendarContract.Events.EVENT_TIMEZONE, SHANGHAI_TZ_ID)
                spec.location?.let { put(CalendarContract.Events.EVENT_LOCATION, it) }
                spec.description?.let { put(CalendarContract.Events.DESCRIPTION, it) }
                if (spec.occurrences > 1) {
                    val durationMinutes = ((spec.endMs - spec.startMs) / 60_000L).coerceAtLeast(1L)
                    put(CalendarContract.Events.DURATION, "PT${durationMinutes}M")
                    put(CalendarContract.Events.RRULE, "FREQ=WEEKLY;COUNT=${spec.occurrences}")
                } else {
                    put(CalendarContract.Events.DTEND, spec.endMs)
                }
            }
            val eventUri = runCatching {
                resolver.insert(CalendarContract.Events.CONTENT_URI, values)
            }.getOrNull() ?: return created // caller sees incomplete size and rolls back
            val eventId = runCatching { ContentUris.parseId(eventUri) }.getOrNull() ?: return created
            created += eventId

            val reminderValues = ContentValues().apply {
                put(CalendarContract.Reminders.EVENT_ID, eventId)
                put(CalendarContract.Reminders.MINUTES, reminderMinutes)
                put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
            }
            runCatching { resolver.insert(CalendarContract.Reminders.CONTENT_URI, reminderValues) }
        }
        return created
    }

    private fun localSyncAdapterUri(base: Uri): Uri = base.buildUpon()
        .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
        .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_NAME, LOCAL_ACCOUNT_NAME)
        .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
        .build()

    private fun createLocalCalendar(context: Context): Long? {
        val values = ContentValues().apply {
            put(CalendarContract.Calendars.ACCOUNT_NAME, LOCAL_ACCOUNT_NAME)
            put(CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
            put(CalendarContract.Calendars.NAME, LOCAL_CALENDAR_NAME)
            put(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, LOCAL_DISPLAY_NAME)
            put(CalendarContract.Calendars.CALENDAR_COLOR, CALENDAR_COLOR)
            put(
                CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
                CalendarContract.Calendars.CAL_ACCESS_OWNER,
            )
            put(CalendarContract.Calendars.OWNER_ACCOUNT, LOCAL_ACCOUNT_NAME)
            put(CalendarContract.Calendars.CALENDAR_TIME_ZONE, SHANGHAI_TZ_ID)
            put(CalendarContract.Calendars.SYNC_EVENTS, 1)
            put(CalendarContract.Calendars.VISIBLE, 1)
        }
        val uri = localSyncAdapterUri(CalendarContract.Calendars.CONTENT_URI)
        val inserted = runCatching { context.contentResolver.insert(uri, values) }.getOrNull()
            ?: return null
        return runCatching { ContentUris.parseId(inserted) }.getOrNull()
    }

    private fun deleteLocalCalendar(context: Context, calendarId: Long): Boolean {
        val uri = localSyncAdapterUri(
            ContentUris.withAppendedId(CalendarContract.Calendars.CONTENT_URI, calendarId),
        )
        return runCatching { context.contentResolver.delete(uri, null, null) >= 0 }.getOrDefault(false)
    }

    private fun findAppCalendarIds(context: Context): List<Long> {
        val ids = mutableListOf<Long>()
        val projection = arrayOf(CalendarContract.Calendars._ID)
        val selection = "${CalendarContract.Calendars.NAME} = ? OR ${CalendarContract.Calendars.ACCOUNT_NAME} = ?"
        val args = arrayOf(LOCAL_CALENDAR_NAME, LOCAL_ACCOUNT_NAME)
        runCatching {
            context.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                projection,
                selection,
                args,
                null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    ids += cursor.getLong(0)
                }
            }
        }
        return ids
    }

    private fun deleteEventIds(context: Context, eventIds: List<Long>): List<Long> {
        val failed = mutableListOf<Long>()
        for (eventId in eventIds.distinct()) {
            val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
            val deleted = runCatching { context.contentResolver.delete(uri, null, null) }
            if (deleted.isFailure) {
                failed += eventId
            }
        }
        return failed
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun parseSyncedCalendarIds(json: String?): Set<Long> {
        if (json.isNullOrBlank()) return emptySet()
        return runCatching {
            val arr = JSONArray(json)
            buildSet {
                for (i in 0 until arr.length()) {
                    add(arr.getLong(i))
                }
            }
        }.getOrDefault(emptySet())
    }

    private fun loadLocalCalendarIds(context: Context): Set<Long> =
        parseSyncedCalendarIds(prefs(context).getString(KEY_LOCAL_CALENDAR_IDS, null))

    private fun saveLocalCalendarIds(context: Context, ids: Set<Long>) {
        prefs(context).edit(commit = true) {
            if (ids.isEmpty()) {
                remove(KEY_LOCAL_CALENDAR_IDS)
            } else {
                val arr = JSONArray().apply { ids.sorted().forEach { put(it) } }
                putString(KEY_LOCAL_CALENDAR_IDS, arr.toString())
            }
        }
    }

    private fun loadExternalEventMap(context: Context): Map<Long, List<Long>> {
        val raw = prefs(context).getString(KEY_EXTERNAL_EVENTS, null) ?: return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            buildMap {
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val calId = key.toLongOrNull() ?: continue
                    val arr = obj.optJSONArray(key) ?: continue
                    val list = buildList {
                        for (i in 0 until arr.length()) {
                            add(arr.getLong(i))
                        }
                    }
                    if (list.isNotEmpty()) put(calId, list)
                }
            }
        }.getOrDefault(emptyMap())
    }

    private fun saveExternalEventMap(context: Context, map: Map<Long, List<Long>>) {
        val nonEmpty = map.filterValues { it.isNotEmpty() }
        prefs(context).edit(commit = true) {
            if (nonEmpty.isEmpty()) {
                remove(KEY_EXTERNAL_EVENTS)
            } else {
                val obj = JSONObject()
                for ((calId, ids) in nonEmpty) {
                    obj.put(calId.toString(), JSONArray().apply { ids.distinct().forEach { put(it) } })
                }
                putString(KEY_EXTERNAL_EVENTS, obj.toString())
            }
        }
    }
}
