package dev.iwut.fortress.sandbox

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import org.json.JSONObject

class IsolatedShareParserService : Service() {
    private val incomingHandler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            if (msg.what != MSG_PARSE_SHARE) return
            val raw = runCatching { msg.data.getString(KEY_RAW_PAYLOAD).orEmpty() }.getOrDefault("")
            val reply = Message.obtain(null, MSG_PARSE_RESULT).apply {
                data = parseSafely(raw)
            }
            runCatching { msg.replyTo?.send(reply) }
        }
    }

    private val messenger = Messenger(incomingHandler)

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    private fun parseSafely(raw: String): Bundle {
        val out = Bundle()
        if (raw.isBlank() || raw.length > MAX_PAYLOAD_BYTES || exceedsNestingLimit(raw)) {
            return out.apply { putBoolean(KEY_OK, false) }
        }
        return runCatching {
            val json = JSONObject(raw)
            val name = sanitizeText(json.optString("name"), 64)
            val room = sanitizeText(json.optString("room"), 48)
            val teacher = sanitizeText(json.optString("teacher"), 48)
            val day = json.optInt("day", -1)
            val sStart = json.optInt("sectionStart", -1)
            val sEnd = json.optInt("sectionEnd", -1)
            val wStart = json.optInt("weekStart", -1)
            val wEnd = json.optInt("weekEnd", -1)

            require(name.isNotEmpty())
            require(day in 1..7)
            require(sStart in 1..16 && sEnd in sStart..16)
            require(wStart in 1..25 && wEnd in wStart..25)

            out.apply {
                putBoolean(KEY_OK, true)
                putString("name", name)
                putString("room", room)
                putString("teacher", teacher)
                putInt("day", day)
                putInt("sectionStart", sStart)
                putInt("sectionEnd", sEnd)
                putInt("weekStart", wStart)
                putInt("weekEnd", wEnd)
            }
        }.getOrElse {
            Bundle().apply { putBoolean(KEY_OK, false) }
        }
    }

    private fun sanitizeText(value: String, maxLen: Int): String =
        value.filter { !it.isISOControl() }.trim().take(maxLen)

    private fun exceedsNestingLimit(raw: String): Boolean {
        var depth = 0
        for (ch in raw) {
            if (ch == '{' || ch == '[') {
                depth += 1
                if (depth > MAX_JSON_DEPTH) return true
            } else if (ch == '}' || ch == ']') {
                depth = (depth - 1).coerceAtLeast(0)
            }
        }
        return false
    }

    companion object {
        const val MSG_PARSE_SHARE = 1
        const val MSG_PARSE_RESULT = 2
        const val KEY_RAW_PAYLOAD = "raw"
        const val KEY_OK = "ok"
        private const val MAX_PAYLOAD_BYTES = 4096
        private const val MAX_JSON_DEPTH = 4
    }
}
