package dev.iwut.fortress.sandbox

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import androidx.core.os.BundleCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import uniffi.iwut_core.PaletteColorOverride
import uniffi.iwut_core.SharedCoursePayload
import uniffi.iwut_core.SharedCourseSlot
import uniffi.iwut_core.SharedPalettePayload

sealed interface IsolatedShareResult {
    data class Course(val payload: SharedCoursePayload) : IsolatedShareResult
    data class Palette(val payload: SharedPalettePayload) : IsolatedShareResult
    data class Error(val reason: String) : IsolatedShareResult
}

/**
 * IPC client that binds to [IsolatedShareParserService] (`android:isolatedProcess="true"`),
 * sends raw untrusted share text over `Messenger`, awaits a strictly typed sanitized `Bundle`,
 * and unconditionally unbinds the isolated process in `finally`.
 */
object IsolatedShareParserClient {
    suspend fun parse(
        context: Context,
        rawText: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): IsolatedShareResult {
        if (rawText.isBlank()) {
            return IsolatedShareResult.Error("分享内容为空")
        }
        val rawBytes = rawText.toByteArray(Charsets.UTF_8).size
        if (rawBytes > IsolatedShareParserService.MAX_RAW_BYTES) {
            return IsolatedShareResult.Error("分享内容超过大小限制")
        }

        val appContext = context.applicationContext
        val deferred = CompletableDeferred<IsolatedShareResult>()
        val replyHandler = object : Handler(Looper.getMainLooper()) {
            override fun handleMessage(msg: Message) {
                if (msg.what != IsolatedShareParserService.MSG_PARSE_RESULT) return
                deferred.complete(decodeBundle(msg.data))
            }
        }
        val replyMessenger = Messenger(replyHandler)

        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                if (service == null) {
                    deferred.complete(IsolatedShareResult.Error("隔离解析进程连接失败"))
                    return
                }
                val request = Message.obtain(null, IsolatedShareParserService.MSG_PARSE_SHARE).apply {
                    data = Bundle().apply {
                        putString(IsolatedShareParserService.KEY_RAW_PAYLOAD, rawText)
                    }
                    replyTo = replyMessenger
                }
                runCatching { Messenger(service).send(request) }
                    .onFailure { deferred.complete(IsolatedShareResult.Error("隔离解析请求发送失败")) }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                deferred.complete(IsolatedShareResult.Error("隔离解析进程已断开"))
            }

            override fun onBindingDied(name: ComponentName?) {
                deferred.complete(IsolatedShareResult.Error("隔离解析进程已终止"))
            }

            override fun onNullBinding(name: ComponentName?) {
                deferred.complete(IsolatedShareResult.Error("隔离解析进程拒绝绑定"))
            }
        }

        val intent = Intent(appContext, IsolatedShareParserService::class.java)
        var bound = false
        return try {
            bound = appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            if (!bound) {
                return IsolatedShareResult.Error("无法启动隔离解析进程")
            }
            withTimeout(timeoutMs) {
                deferred.await()
            }
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            IsolatedShareResult.Error("隔离解析超时")
        } catch (e: SecurityException) {
            IsolatedShareResult.Error(e.message ?: "隔离解析权限异常")
        } finally {
            replyHandler.removeCallbacksAndMessages(null)
            if (bound) {
                runCatching { appContext.unbindService(connection) }
            }
        }
    }

    internal fun decodeBundle(bundle: Bundle?): IsolatedShareResult {
        if (bundle == null) return IsolatedShareResult.Error("隔离解析返回空响应")
        bundle.classLoader = Bundle::class.java.classLoader
        if (!bundle.getBoolean(IsolatedShareParserService.KEY_OK, false)) {
            val reason = bundle.getString(IsolatedShareParserService.KEY_ERROR)
                ?.takeIf { it.isNotBlank() }
                ?: "不支持或无效的分享内容"
            return IsolatedShareResult.Error(reason)
        }

        return when (bundle.getString(IsolatedShareParserService.KEY_KIND)) {
            IsolatedShareParserService.KIND_COURSE -> {
                val name = bundle.getString(IsolatedShareParserService.KEY_NAME)
                    ?: return IsolatedShareResult.Error("课程名称缺失")
                val teacher = bundle.getString(IsolatedShareParserService.KEY_TEACHER).orEmpty()
                val slotBundles = BundleCompat.getParcelableArrayList(
                    bundle,
                    IsolatedShareParserService.KEY_SLOTS,
                    Bundle::class.java,
                ) ?: return IsolatedShareResult.Error("课程节次缺失")

                val slots = slotBundles.mapNotNull { sb ->
                    sb.classLoader = Bundle::class.java.classLoader
                    val day = sb.getInt(IsolatedShareParserService.SLOT_DAY, -1)
                    val sStart = sb.getInt(IsolatedShareParserService.SLOT_SECTION_START, -1)
                    val sEnd = sb.getInt(IsolatedShareParserService.SLOT_SECTION_END, -1)
                    val wStart = sb.getInt(IsolatedShareParserService.SLOT_WEEK_START, -1)
                    val wEnd = sb.getInt(IsolatedShareParserService.SLOT_WEEK_END, -1)
                    if (day !in 1..7 || sStart !in 1..16 || sEnd !in sStart..16 ||
                        wStart !in 1..25 || wEnd !in wStart..25
                    ) {
                        return@mapNotNull null
                    }
                    SharedCourseSlot(
                        room = sb.getString(IsolatedShareParserService.SLOT_ROOM).orEmpty(),
                        dayOfWeek = day.toUByte(),
                        sectionStart = sStart.toUByte(),
                        sectionEnd = sEnd.toUByte(),
                        weekStart = wStart.toUByte(),
                        weekEnd = wEnd.toUByte(),
                        startTime = sb.getString(IsolatedShareParserService.SLOT_START_TIME),
                        endTime = sb.getString(IsolatedShareParserService.SLOT_END_TIME),
                        timeMode = sb.getString(IsolatedShareParserService.SLOT_TIME_MODE),
                        note = sb.getString(IsolatedShareParserService.SLOT_NOTE),
                        seat = if (sb.containsKey(IsolatedShareParserService.SLOT_SEAT)) {
                            sb.getInt(IsolatedShareParserService.SLOT_SEAT)
                        } else {
                            null
                        },
                    )
                }
                if (slots.isEmpty()) {
                    return IsolatedShareResult.Error("课程节次无效")
                }
                IsolatedShareResult.Course(SharedCoursePayload(name = name, teacher = teacher, slots = slots))
            }

            IsolatedShareParserService.KIND_PALETTE -> {
                val name = bundle.getString(IsolatedShareParserService.KEY_NAME)
                    ?: return IsolatedShareResult.Error("配色方案名称缺失")
                val version = bundle.getInt(IsolatedShareParserService.KEY_VERSION, -1)
                if (version <= 0) return IsolatedShareResult.Error("配色方案版本无效")
                val colors = bundle.getStringArrayList(IsolatedShareParserService.KEY_COLORS)
                    ?.toList()
                    ?.takeIf { it.isNotEmpty() }
                    ?: return IsolatedShareResult.Error("配色列表为空")
                val overrideNames = bundle.getStringArrayList(IsolatedShareParserService.KEY_OVERRIDE_NAMES)
                    .orEmpty()
                val overrideColors = bundle.getStringArrayList(IsolatedShareParserService.KEY_OVERRIDE_COLORS)
                    .orEmpty()
                if (overrideNames.size != overrideColors.size) {
                    return IsolatedShareResult.Error("配色覆盖数据不完整")
                }
                val overrides = overrideNames.zip(overrideColors) { courseName, color ->
                    PaletteColorOverride(courseName = courseName, color = color)
                }
                IsolatedShareResult.Palette(
                    SharedPalettePayload(
                        name = name,
                        version = version.toUInt(),
                        colors = colors,
                        overrides = overrides,
                    ),
                )
            }

            else -> IsolatedShareResult.Error("未知的分享类型")
        }
    }

    private const val DEFAULT_TIMEOUT_MS = 3_000L
}
