package dev.iwut.fortress.sandbox

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import uniffi.iwut_core.IwutException
import uniffi.iwut_core.SharePayload
import uniffi.iwut_core.parseShareEnvelope

/**
 * Zero-permission isolated process (`android:isolatedProcess="true"`) that delegates ALL
 * share URL/JSON parsing to the single authoritative Rust `parseShareEnvelope` implementation.
 * Zero Kotlin JSON parser exists here — only typed Bundle marshaling across Binder IPC.
 */
class IsolatedShareParserService : Service() {
    private lateinit var workerThread: HandlerThread
    private lateinit var messenger: Messenger

    override fun onCreate() {
        super.onCreate()
        System.setProperty("jna.nounpack", "true")
        workerThread = HandlerThread("iwut-share-parser").apply { start() }
        val incomingHandler = object : Handler(workerThread.looper) {
            override fun handleMessage(msg: Message) {
                if (msg.what != MSG_PARSE_SHARE) return
                val raw = runCatching { msg.data?.getString(KEY_RAW_PAYLOAD).orEmpty() }.getOrDefault("")
                val reply = Message.obtain(null, MSG_PARSE_RESULT).apply {
                    data = parseToBundle(raw)
                }
                runCatching { msg.replyTo?.send(reply) }
            }
        }
        messenger = Messenger(incomingHandler)
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onDestroy() {
        if (::workerThread.isInitialized) {
            workerThread.quitSafely()
        }
        super.onDestroy()
    }

    internal fun parseToBundle(raw: String): Bundle {
        if (raw.isBlank()) {
            return errorBundle("分享内容为空")
        }
        if (raw.toByteArray(Charsets.UTF_8).size > MAX_RAW_BYTES) {
            return errorBundle("分享内容超过大小限制")
        }
        return try {
            when (val parsed = parseShareEnvelope(raw)) {
                is SharePayload.Course -> serializeCourse(parsed.data)
                is SharePayload.Palette -> serializePalette(parsed.data)
            }
        } catch (e: IwutException.Parse) {
            errorBundle(sanitizeError(e.detail))
        } catch (e: IwutException) {
            errorBundle(sanitizeError(e.message ?: "分享解析失败"))
        } catch (t: Throwable) {
            errorBundle(sanitizeError(t.message ?: "隔离解析内核异常"))
        }
    }

    private fun serializeCourse(data: uniffi.iwut_core.SharedCoursePayload): Bundle {
        val slotBundles = ArrayList<Bundle>(data.slots.size)
        for (slot in data.slots) {
            val sb = Bundle().apply {
                putString(SLOT_ROOM, slot.room)
                putInt(SLOT_DAY, slot.dayOfWeek.toInt())
                putInt(SLOT_SECTION_START, slot.sectionStart.toInt())
                putInt(SLOT_SECTION_END, slot.sectionEnd.toInt())
                putInt(SLOT_WEEK_START, slot.weekStart.toInt())
                putInt(SLOT_WEEK_END, slot.weekEnd.toInt())
                slot.startTime?.let { putString(SLOT_START_TIME, it) }
                slot.endTime?.let { putString(SLOT_END_TIME, it) }
                slot.timeMode?.let { putString(SLOT_TIME_MODE, it) }
                slot.note?.let { putString(SLOT_NOTE, it) }
                slot.seat?.let { putInt(SLOT_SEAT, it) }
            }
            slotBundles.add(sb)
        }
        return Bundle().apply {
            putBoolean(KEY_OK, true)
            putString(KEY_KIND, KIND_COURSE)
            putString(KEY_NAME, data.name)
            putString(KEY_TEACHER, data.teacher)
            putParcelableArrayList(KEY_SLOTS, slotBundles)
        }
    }

    private fun serializePalette(data: uniffi.iwut_core.SharedPalettePayload): Bundle {
        val overrideNames = ArrayList<String>(data.overrides.size)
        val overrideColors = ArrayList<String>(data.overrides.size)
        for (entry in data.overrides) {
            overrideNames.add(entry.courseName)
            overrideColors.add(entry.color)
        }
        return Bundle().apply {
            putBoolean(KEY_OK, true)
            putString(KEY_KIND, KIND_PALETTE)
            putString(KEY_NAME, data.name)
            putInt(KEY_VERSION, data.version.toInt())
            putStringArrayList(KEY_COLORS, ArrayList(data.colors))
            putStringArrayList(KEY_OVERRIDE_NAMES, overrideNames)
            putStringArrayList(KEY_OVERRIDE_COLORS, overrideColors)
        }
    }

    private fun errorBundle(reason: String): Bundle = Bundle().apply {
        putBoolean(KEY_OK, false)
        putString(KEY_ERROR, reason)
    }

    private fun sanitizeError(message: String): String =
        message.filter { !it.isISOControl() }.trim().take(MAX_ERROR_CHARS).ifEmpty { "无效的分享内容" }

    companion object {
        const val MSG_PARSE_SHARE = 1
        const val MSG_PARSE_RESULT = 2

        const val KEY_RAW_PAYLOAD = "raw"
        const val KEY_OK = "ok"
        const val KEY_ERROR = "error"
        const val KEY_KIND = "kind"
        const val KEY_NAME = "name"
        const val KEY_TEACHER = "teacher"
        const val KEY_SLOTS = "slots"
        const val KEY_VERSION = "version"
        const val KEY_COLORS = "colors"
        const val KEY_OVERRIDE_NAMES = "override_names"
        const val KEY_OVERRIDE_COLORS = "override_colors"

        const val KIND_COURSE = "course"
        const val KIND_PALETTE = "palette"

        const val SLOT_ROOM = "room"
        const val SLOT_DAY = "dayOfWeek"
        const val SLOT_SECTION_START = "sectionStart"
        const val SLOT_SECTION_END = "sectionEnd"
        const val SLOT_WEEK_START = "weekStart"
        const val SLOT_WEEK_END = "weekEnd"
        const val SLOT_START_TIME = "startTime"
        const val SLOT_END_TIME = "endTime"
        const val SLOT_TIME_MODE = "timeMode"
        const val SLOT_NOTE = "note"
        const val SLOT_SEAT = "seat"

        /** Matches Rust `share.rs::MAX_SCAN_TEXT_LENGTH`. */
        const val MAX_RAW_BYTES = 12_000
        private const val MAX_ERROR_CHARS = 200
    }
}
