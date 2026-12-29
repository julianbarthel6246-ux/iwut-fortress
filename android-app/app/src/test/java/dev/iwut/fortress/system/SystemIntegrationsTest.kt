package dev.iwut.fortress.system

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import dev.iwut.fortress.FortressApp
import dev.iwut.fortress.data.CourseEntity
import dev.iwut.fortress.data.CourseSource
import dev.iwut.fortress.data.ExamEntity
import dev.iwut.fortress.notification.CampusTime
import dev.iwut.fortress.notification.ExamStatus
import dev.iwut.fortress.qr.QrCodec
import dev.iwut.fortress.widget.ScheduleWidgetData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import dev.iwut.fortress.ui.components.decodeSampledBitmap
import dev.iwut.fortress.ui.tools.parseCustomPaletteColorTokens
import dev.iwut.fortress.wlan.WlanAuthenticator
import dev.iwut.fortress.wlan.WlanLoginRunner
import dev.iwut.fortress.wlan.WlanResult
import dev.iwut.fortress.wlan.WlanStatus
import java.io.File
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SystemIntegrationsTest {

    private fun shanghaiMs(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int = 0): Long =
        ZonedDateTime.of(year, month, day, hour, minute, second, 0, ZoneId.of("Asia/Shanghai"))
            .toInstant()
            .toEpochMilli()

    private fun sampleCourse(
        name: String,
        room: String,
        dayOfWeek: Int,
        sectionStart: Int,
        sectionEnd: Int,
        weekStart: Int = 1,
        weekEnd: Int = 16,
        startTime: String? = null,
        endTime: String? = null,
    ): CourseEntity = CourseEntity(
        name = name,
        room = room,
        teacher = "周老师",
        dayOfWeek = dayOfWeek,
        sectionStart = sectionStart,
        sectionEnd = sectionEnd,
        weekStart = weekStart,
        weekEnd = weekEnd,
        startTime = startTime,
        endTime = endTime,
        timeMode = if (startTime != null && endTime != null) "time" else "sections",
        source = CourseSource.IMPORTED,
    )

    @Test
    fun test_dnd_interval_merger_merges_contiguous_classes_in_utc8_across_timezones() {
        val originalTz = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
        try {
            // Term starts Monday 2026-03-02 (Asia/Shanghai)
            val termStart = "2026-03-02"
            // Now is Monday 2026-03-02 07:00 CST (2026-03-01 15:00 PST)
            val nowMs = shanghaiMs(2026, 3, 2, 7, 0)

            val courses = listOf(
                // Section 12: 17:35 - 18:20
                sampleCourse("微机原理", "鉴主201", dayOfWeek = 1, sectionStart = 12, sectionEnd = 12),
                // Section 13: 18:20 - 19:00 (contiguous with section 12!)
                sampleCourse("编译原理", "鉴主202", dayOfWeek = 1, sectionStart = 13, sectionEnd = 13),
                // Section 14: 19:00 - 19:45 (contiguous with section 13!)
                sampleCourse("编译原理实验", "鉴主203", dayOfWeek = 1, sectionStart = 14, sectionEnd = 14),
                // Overlapping custom time slot: 18:45 - 20:00
                sampleCourse(
                    "算法研讨",
                    "西教101",
                    dayOfWeek = 1,
                    sectionStart = 13,
                    sectionEnd = 15,
                    startTime = "18:45",
                    endTime = "20:00",
                ),
                // Separate morning slot: 08:00 - 09:35 (sections 1..2)
                sampleCourse("高等数学", "东教301", dayOfWeek = 1, sectionStart = 1, sectionEnd = 2),
                // Past-week-only course (should be excluded)
                sampleCourse("已结束课程", "东教999", dayOfWeek = 2, sectionStart = 1, sectionEnd = 2, weekStart = 1, weekEnd = 0),
            )

            // Look only 1 day ahead (Monday 2026-03-02 CST)
            val intervals = CampusTime.buildCourseDndIntervals(
                courses = courses,
                termStart = termStart,
                nowMs = nowMs,
                daysAhead = 1,
            )

            assertEquals("Expected 2 merged intervals (morning + contiguous evening)", 2, intervals.size)
            assertEquals(shanghaiMs(2026, 3, 2, 8, 0), intervals[0].start)
            assertEquals(shanghaiMs(2026, 3, 2, 9, 35), intervals[0].end)
            assertEquals(shanghaiMs(2026, 3, 2, 17, 35), intervals[1].start)
            assertEquals(shanghaiMs(2026, 3, 2, 20, 0), intervals[1].end)

            // Verify UTC+8 invariant explicitly: 2026-03-02 08:00 CST == 2026-03-02 00:00 UTC
            assertEquals(Instant.parse("2026-03-02T00:00:00Z").toEpochMilli(), intervals[0].start)
        } finally {
            TimeZone.setDefault(originalTz)
        }
    }

    @Test
    fun test_exam_reminder_builder_generates_evening_22h_and_1h_before_in_utc8() {
        val originalTz = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
        try {
            // Now is 2026-06-14 12:00 CST
            val nowMs = shanghaiMs(2026, 6, 14, 12, 0)

            val upcoming = ExamEntity(
                id = "ex-1",
                courseName = "编译原理",
                courseCode = "CS301",
                sequence = "01",
                rawStatus = "0",
                date = "2026-06-16",
                startTime = "09:00",
                endTime = "11:00",
                startAt = "2026-06-16T09:00:00+08:00",
                endAt = "2026-06-16T11:00:00+08:00",
                location = "南湖博学北楼201",
                seat = "12",
                teacher = "周老师",
                description = "",
                arranged = true,
            )

            // Past evening reminder (2026-06-13 22:00 CST < now), future 1h reminder (2026-06-14 13:00 CST)
            val soonExam = upcoming.copy(
                id = "ex-2",
                courseName = "数据结构",
                date = "2026-06-14",
                startTime = "14:00",
                endTime = "16:00",
                startAt = "2026-06-14T14:00:00+08:00",
                endAt = "2026-06-14T16:00:00+08:00",
            )

            // Explicitly finished by rawStatus
            val finishedByStatus = upcoming.copy(
                id = "ex-3",
                courseName = "线性代数",
                rawStatus = "已结束",
            )

            // Finished by endAt <= nowMs
            val finishedByTime = upcoming.copy(
                id = "ex-4",
                courseName = "概率论",
                date = "2026-06-14",
                startTime = "08:00",
                endTime = "10:00",
                startAt = "2026-06-14T08:00:00+08:00",
                endAt = "2026-06-14T10:00:00+08:00",
            )

            assertEquals(ExamStatus.UPCOMING, CampusTime.examStatus(upcoming.rawStatus, upcoming.startAt, upcoming.endAt, nowMs))
            assertEquals(ExamStatus.FINISHED, CampusTime.examStatus(finishedByStatus.rawStatus, finishedByStatus.startAt, finishedByStatus.endAt, nowMs))
            assertEquals(ExamStatus.FINISHED, CampusTime.examStatus(finishedByTime.rawStatus, finishedByTime.startAt, finishedByTime.endAt, nowMs))

            val reminders = CampusTime.buildExamReminders(
                listOf(upcoming, soonExam, finishedByStatus, finishedByTime),
                nowMs,
            )

            assertEquals("Expected 2 reminders for ex-1 and 1 reminder for ex-2", 3, reminders.size)
            val byKey = reminders.associateBy { it.key }
            assertEquals(shanghaiMs(2026, 6, 15, 22, 0), byKey["exam|ex-1|evening"]?.triggerAtMs)
            assertEquals(shanghaiMs(2026, 6, 16, 8, 0), byKey["exam|ex-1|hour"]?.triggerAtMs)
            assertEquals(shanghaiMs(2026, 6, 14, 13, 0), byKey["exam|ex-2|hour"]?.triggerAtMs)
            assertFalse(byKey.containsKey("exam|ex-2|evening"))
            assertFalse(byKey.containsKey("exam|ex-3|evening"))
            assertFalse(byKey.containsKey("exam|ex-4|hour"))
            assertTrue(byKey["exam|ex-1|evening"]!!.body.contains("南湖博学北楼201"))
            assertTrue(byKey["exam|ex-1|evening"]!!.body.contains("12"))
        } finally {
            TimeZone.setDefault(originalTz)
        }
    }

    @Test
    fun test_widget_selector_picks_upcoming_today_then_tomorrow_and_respects_privacy_mask() {
        val originalTz = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
        try {
            val termStart = "2026-03-02" // Week 1 Monday CST
            val courses = listOf(
                sampleCourse("早八高数", "东教101", dayOfWeek = 1, sectionStart = 1, sectionEnd = 2), // 08:00-09:35
                sampleCourse("计算机网络", "鉴主302", dayOfWeek = 1, sectionStart = 8, sectionEnd = 9), // 14:00-15:35
                sampleCourse("操作系统", "南湖201", dayOfWeek = 2, sectionStart = 3, sectionEnd = 4), // Tue 09:55-11:30
            )

            // 1. Mid-day Monday 10:00 CST: early math finished, CN upcoming today, OS tomorrow
            val middayMs = shanghaiMs(2026, 3, 2, 10, 0)
            val midday = ScheduleWidgetData.selectWidgetSnapshot(courses, termStart, middayMs, privacyMasked = false)
            assertEquals(1, midday.week)
            assertEquals(1, midday.todayRemainingCount)
            assertEquals(1, midday.tomorrowCount)
            assertEquals(2, midday.slots.size)
            assertEquals("计算机网络", midday.slots[0].name)
            assertTrue(midday.slots[0].isToday)
            assertEquals("操作系统", midday.slots[1].name)
            assertFalse(midday.slots[1].isToday)
            assertEquals(shanghaiMs(2026, 3, 2, 15, 35), midday.nextRefreshEpochMs)

            // 2. Evening Monday 20:00 CST: today done -> falls back to tomorrow + refreshes at CST midnight 00:00:01
            val eveningMs = shanghaiMs(2026, 3, 2, 20, 0)
            val evening = ScheduleWidgetData.selectWidgetSnapshot(courses, termStart, eveningMs, privacyMasked = false)
            assertEquals(0, evening.todayRemainingCount)
            assertEquals(1, evening.tomorrowCount)
            assertEquals(1, evening.slots.size)
            assertEquals("操作系统", evening.slots[0].name)
            assertFalse(evening.slots[0].isToday)
            assertEquals(shanghaiMs(2026, 3, 3, 0, 0, 1), evening.nextRefreshEpochMs)

            // 3. Privacy masked mode hides course titles/rooms while preserving counts & refresh boundary
            val masked = ScheduleWidgetData.selectWidgetSnapshot(courses, termStart, middayMs, privacyMasked = true)
            assertTrue(masked.privacyMasked)
            assertEquals(1, masked.todayRemainingCount)
            assertEquals(1, masked.tomorrowCount)
            assertTrue("Privacy-masked snapshot must not expose course slots", masked.slots.isEmpty())
            assertEquals(shanghaiMs(2026, 3, 2, 15, 35), masked.nextRefreshEpochMs)
        } finally {
            TimeZone.setDefault(originalTz)
        }
    }

    @Test
    fun test_qr_codec_roundtrip_for_course_and_palette_share_urls() {
        val courseJson =
            """{"app":"iwut","version":1,"action":"import","type":"course.single","payload":{"name":"编译原理","teacher":"周老师","slots":[{"room":"鉴主302","day":1,"sectionStart":1,"sectionEnd":2,"weekStart":1,"weekEnd":16}]}}"""
        val courseUrl = "iwut://share?data=" + URLEncoder.encode(courseJson, StandardCharsets.UTF_8.name())

        val courseBitmap: Bitmap = QrCodec.generateQrBitmap(courseUrl, sizePx = 512)
        val decodedCourse = QrCodec.decodeQrFromBitmap(courseBitmap)
        assertNotNull("Expected QR bitmap decode to succeed for course URL", decodedCourse)
        assertEquals(courseUrl, decodedCourse)

        val paletteJson =
            """{"app":"iwut","version":1,"action":"import","type":"schedule.palette","payload":{"name":"森林","version":1,"colors":["#388E60","rgba(56,142,96,0.80)"],"overrides":{"编译原理":"#CC568E60"}}}"""
        val paletteUrl = "iwut://share?data=" + URLEncoder.encode(paletteJson, StandardCharsets.UTF_8.name())

        val paletteBitmap: Bitmap = QrCodec.generateQrBitmap(paletteUrl, sizePx = 512)
        val decodedPalette = QrCodec.decodeQrFromBitmap(paletteBitmap)
        assertNotNull("Expected QR bitmap decode to succeed for palette URL", decodedPalette)
        assertEquals(paletteUrl, decodedPalette)

        // Verify decodeSampledBitmap decodes a real PNG file URI (regression for inJustDecodeBounds=true null return)
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val qrFile = File(appContext.cacheDir, "test_qr_roundtrip.png")
        try {
            qrFile.outputStream().use { out ->
                assertTrue(paletteBitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
            }
            val sampled = decodeSampledBitmap(appContext, Uri.fromFile(qrFile), maxDim = 256)
            assertNotNull("decodeSampledBitmap must decode a readable PNG URI", sampled)
            assertTrue(sampled!!.width in 1..256)
            assertTrue(sampled.height in 1..256)
        } finally {
            qrFile.delete()
        }
    }

    @Test
    fun test_fortress_app_skips_session_lock_and_work_manager_in_isolated_and_secondary_processes() {
        var sessionLockAttached = false
        var workerScheduled = false

        // Isolated process (`android:isolatedProcess="true"`) must never touch vault/sessionLock/WorkManager
        val isolatedRan = FortressApp.initializeForProcess(
            isIsolated = true,
            processName = "dev.iwut.fortress",
            packageName = "dev.iwut.fortress",
            attachSessionLock = { sessionLockAttached = true },
            scheduleRefreshWorker = { workerScheduled = true },
        )
        assertFalse(isolatedRan)
        assertFalse("SessionLock must not attach in isolated process", sessionLockAttached)
        assertFalse("WorkManager must not schedule in isolated process", workerScheduled)

        // Secondary process (e.g., `:isolated_parser`) must also skip main-process init
        val secondaryRan = FortressApp.initializeForProcess(
            isIsolated = false,
            processName = "dev.iwut.fortress:parser",
            packageName = "dev.iwut.fortress",
            attachSessionLock = { sessionLockAttached = true },
            scheduleRefreshWorker = { workerScheduled = true },
        )
        assertFalse(secondaryRan)
        assertFalse(sessionLockAttached)
        assertFalse(workerScheduled)

        // Main non-isolated process runs both hooks
        val mainRan = FortressApp.initializeForProcess(
            isIsolated = false,
            processName = "dev.iwut.fortress",
            packageName = "dev.iwut.fortress",
            attachSessionLock = { sessionLockAttached = true },
            scheduleRefreshWorker = { workerScheduled = true },
        )
        assertTrue(mainRan)
        assertTrue(sessionLockAttached)
        assertTrue(workerScheduled)
    }

    @Test
    fun test_custom_palette_color_tokenizer_handles_rgba_and_expands_short_hex() {
        val input = "  rgba(91, 155, 213, 0.75), #abc ， #3B82F6\nrgb(10, 20, 30) #1234 invalid #A1B2C3DD "
        val tokens = parseCustomPaletteColorTokens(input)

        assertEquals(
            listOf(
                "rgba(91, 155, 213, 0.75)",
                "#aabbcc",
                "#3B82F6",
                "rgb(10, 20, 30)",
                "#A1B2C3DD",
            ),
            tokens,
        )
    }

    @Test
    fun test_wlan_probe_classifier_distinguishes_204_whut_redirect_and_non_whut_errors() {
        // 204 No Content -> genuinely online
        assertEquals(
            WlanAuthenticator.ProbeOutcome.AlreadyOnline,
            WlanAuthenticator.classifyProbeResponse(204, null),
        )

        // 302 redirect to WHUT campus gateway with nasId + switchip -> Portal
        val portal = WlanAuthenticator.classifyProbeResponse(
            302,
            "http://172.30.21.100/portal?nasId=whut_nas_1&switchip=10.1.2.3",
        )
        assertEquals(
            WlanAuthenticator.ProbeOutcome.Portal("whut_nas_1", "10.1.2.3"),
            portal,
        )

        // 302 redirect to WHUT campus gateway with SPA hash-fragment query params -> Portal
        val fragmentPortal = WlanAuthenticator.classifyProbeResponse(
            302,
            "http://172.30.21.100/#/login?nasId=whut_spa_2&switchip=10.2.3.4",
        )
        assertEquals(
            WlanAuthenticator.ProbeOutcome.Portal("whut_spa_2", "10.2.3.4"),
            fragmentPortal,
        )

        // 200 HTML/JS redirect pointing to WHUT gateway with HTML-escaped &amp; -> Portal
        val htmlPortal = WlanAuthenticator.classifyProbeResponse(
            200,
            null,
            """<meta http-equiv="refresh" content="0;url=http://172.30.21.100/portal?nasId=whut_js_3&amp;switchip=10.3.4.5">""",
        )
        assertEquals(
            WlanAuthenticator.ProbeOutcome.Portal("whut_js_3", "10.3.4.5"),
            htmlPortal,
        )

        // Missing nasId with file path (e.g. index.jsp) must return Error, not nasId="index.jsp"
        val missingNasId = WlanAuthenticator.classifyProbeResponse(
            302,
            "http://172.30.21.100/eportal/index.jsp",
        )
        assertTrue(
            "Expected Error for file path missing nasId, got $missingNasId",
            missingNasId is WlanAuthenticator.ProbeOutcome.Error,
        )

        // 302 redirect to non-WHUT captive portal -> Error (not AlreadyOnline!)
        val foreignRedirect = WlanAuthenticator.classifyProbeResponse(
            302,
            "http://captive.hotel.example/login?nasId=fake",
        )
        assertTrue(
            "Non-WHUT redirect must be classified as Error, got $foreignRedirect",
            foreignRedirect is WlanAuthenticator.ProbeOutcome.Error,
        )

        // HTTP 404 sets fromHttp404=true; plain HTTP 200 sets fromHttp404=false
        val fallback404 = WlanAuthenticator.classifyProbeResponse(404, null)
            as WlanAuthenticator.ProbeOutcome.NeedsFallbackCheck
        assertTrue(fallback404.fromHttp404)

        val fallback200 = WlanAuthenticator.classifyProbeResponse(200, null)
            as WlanAuthenticator.ProbeOutcome.NeedsFallbackCheck
        assertFalse(fallback200.fromHttp404)

        assertTrue(WlanAuthenticator.classifyProbeResponse(500, null) is WlanAuthenticator.ProbeOutcome.Error)

        // Localized toast resolution must never let raw gateway "ok" override Chinese success text
        assertEquals(
            "已连接校园网",
            WlanLoginRunner.resolveToastMessage(WlanResult(WlanStatus.CONNECTED, "ok")),
        )
        assertEquals(
            "密码错误",
            WlanLoginRunner.resolveToastMessage(WlanResult(WlanStatus.AUTH_FAILED, "密码错误")),
        )

        // Section 7 startMin invariant (13:15 == 795 min)
        assertEquals(795, CampusTime.sectionTime(7)?.startMin)
    }
}
