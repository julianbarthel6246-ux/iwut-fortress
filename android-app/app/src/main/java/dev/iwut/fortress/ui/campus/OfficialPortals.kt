package dev.iwut.fortress.ui.campus

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.net.toUri
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

data class OfficialPortal(
    val id: String,
    val title: String,
    val subtitle: String,
    val url: String,
    val campusNetworkOnly: Boolean,
)

/**
 * Strict allowlisted launcher for official Wuhan University of Technology (`*.whut.edu.cn`)
 * portals. Opens exclusively in Android Custom Tabs or the system browser (zero in-app WebView,
 * zero third-party domains).
 */
object OfficialPortals {
    const val SUBTITLE = "外部浏览器打开官方校园服务"

    private val HOST_REGEX = Regex("^[a-z0-9.-]+$")
    private val ALLOWED_SCHEMES = setOf("https", "http")
    private const val WHUT_ROOT_HOST = "whut.edu.cn"
    private const val MAX_SERVICE_DEPTH = 2

    val CAMPUS_PORTALS: List<OfficialPortal> = listOf(
        OfficialPortal(
            id = "zhlgd",
            title = "智慧理工大",
            subtitle = "武汉理工大学统一信息门户",
            url = "https://zhlgd.whut.edu.cn/",
            campusNetworkOnly = false,
        ),
        OfficialPortal(
            id = "jwxt",
            title = "本科教务",
            subtitle = "本科教学综合服务平台",
            url = "https://jwxt.whut.edu.cn/",
            campusNetworkOnly = false,
        ),
        OfficialPortal(
            id = "yjsgl",
            title = "研究生院",
            subtitle = "研究生教育管理信息系统",
            url = "https://yjsgl.whut.edu.cn/",
            campusNetworkOnly = false,
        ),
        OfficialPortal(
            id = "syjx",
            title = "实验教学",
            subtitle = "实验教学管理系统",
            url = "https://syjx.whut.edu.cn/",
            campusNetworkOnly = false,
        ),
    )

    val ALL: List<OfficialPortal> = listOf(
        OfficialPortal(
            id = "ic_booking",
            title = "IC 空间预约",
            subtitle = "图书馆研讨间与座位预约（校园网内）",
            url = "https://zhlgd.whut.edu.cn/tpass/login?service=https%3A%2F%2Fzw.whut.edu.cn%2Frem%2Fstatic%2Fsso%2FwebOAuthRed",
            campusNetworkOnly = true,
        ),
        OfficialPortal(
            id = "dorm_electricity",
            title = "宿舍电费查询",
            subtitle = "水电在线服务大厅（统一认证直达）",
            url = "https://zhlgd.whut.edu.cn/tpass/login?service=http://nyyzf.whut.edu.cn/MobileWebOnlineHall/#/",
            campusNetworkOnly = false,
        ),
        OfficialPortal(
            id = "campus_net_pay",
            title = "校园网缴费",
            subtitle = "财务收费平台网费查询与缴纳",
            url = "https://zhlgd.whut.edu.cn/tpass/login?service=http://cwsf.whut.edu.cn/netdetails515N023",
            campusNetworkOnly = false,
        ),
        OfficialPortal(
            id = "whut_news",
            title = "理工大校园新闻",
            subtitle = "理工大综合信息门户（校园网内）",
            url = "http://i.whut.edu.cn",
            campusNetworkOnly = true,
        ),
    )

    fun isAllowedWhutPortalHost(rawHost: String?): Boolean {
        val normalized = rawHost?.trim()?.lowercase(Locale.ROOT) ?: return false
        if (normalized.isEmpty()) return false
        if (normalized.startsWith('.') || normalized.endsWith('.') || normalized.contains("..")) {
            return false
        }
        if (!HOST_REGEX.matches(normalized)) return false
        return normalized == WHUT_ROOT_HOST || normalized.endsWith(".$WHUT_ROOT_HOST")
    }

    fun isAllowedOfficialPortalUrl(rawUrl: String): Boolean =
        validateUriRecursive(rawUrl, depth = 0)

    fun openPortal(context: Context, rawUrl: String): Boolean =
        launchOfficialPortal(context, rawUrl)

    fun launchOfficialPortal(context: Context, rawUrl: String): Boolean {
        if (!isAllowedOfficialPortalUrl(rawUrl)) return false
        val uri = rawUrl.toUri()
        val customTabsLaunched = runCatching {
            val intent = CustomTabsIntent.Builder()
                .setShowTitle(true)
                .build()
            if (context !is Activity) {
                intent.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            intent.launchUrl(context, uri)
            true
        }.getOrDefault(false)
        if (customTabsLaunched) return true

        return runCatching {
            val fallback = Intent(Intent.ACTION_VIEW, uri).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(fallback)
            true
        }.getOrDefault(false)
    }

    private fun validateUriRecursive(rawUrl: String, depth: Int): Boolean {
        if (depth > MAX_SERVICE_DEPTH) return false
        if (rawUrl.isBlank()) return false
        if (rawUrl.any { it.isWhitespace() || it.isISOControl() || it == '\\' }) {
            return false
        }
        val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
        if (scheme !in ALLOWED_SCHEMES) return false
        if (uri.userInfo != null || uri.rawUserInfo != null) return false
        val rawAuthority = uri.rawAuthority ?: return false
        if (rawAuthority.contains('@')) return false
        if (!isAllowedWhutPortalHost(uri.host)) return false

        val rawQuery = uri.rawQuery ?: return true
        for (pair in rawQuery.split('&')) {
            if (pair.isEmpty()) continue
            val eqIdx = pair.indexOf('=')
            val rawKey = if (eqIdx >= 0) pair.substring(0, eqIdx) else pair
            val decodedKey = decodeQueryComponent(rawKey) ?: return false
            if (decodedKey.equals("service", ignoreCase = true)) {
                val rawValue = if (eqIdx >= 0) pair.substring(eqIdx + 1) else ""
                val decodedValue = decodeQueryComponent(rawValue) ?: return false
                if (!validateUriRecursive(decodedValue, depth + 1)) {
                    return false
                }
            }
        }
        return true
    }

    private fun decodeQueryComponent(raw: String): String? = runCatching {
        URLDecoder.decode(raw, StandardCharsets.UTF_8.name())
    }.getOrNull()
}
