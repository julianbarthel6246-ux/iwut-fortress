package dev.iwut.fortress.wlan

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.core.net.toUri
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.util.Arrays
import java.util.concurrent.TimeUnit

enum class WlanStatus { CONNECTED, ALREADY_ONLINE, NOT_ON_WIFI, AUTH_FAILED, NETWORK_ERROR }

data class WlanResult(val status: WlanStatus, val message: String? = null)

class WlanAuthenticator(context: Context) {
    private val cm = context.applicationContext
        .getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    /**
     * Authenticates against the campus WLAN portal over the physical non-VPN Wi-Fi interface.
     * Both [usernameBytes] and [passwordBytes] are unconditionally zeroed in `finally`.
     */
    fun login(usernameBytes: ByteArray, passwordBytes: ByteArray): WlanResult {
        try {
            val wifi = findWifiNetwork() ?: return WlanResult(WlanStatus.NOT_ON_WIFI)
            val client = OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
                .socketFactory(wifi.socketFactory)
                .dns(object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> =
                        wifi.getAllByName(hostname).toList()
                })
                .cookieJar(InMemoryJar())
                .followRedirects(false)
                .followSslRedirects(false)
                .build()

            val result = try {
                when (val probe = probePortal(client)) {
                    ProbeOutcome.AlreadyOnline -> WlanResult(WlanStatus.ALREADY_ONLINE)
                    is ProbeOutcome.Portal -> {
                        val csrf = fetchCsrf(client)
                        submitLogin(
                            client,
                            usernameBytes,
                            passwordBytes,
                            probe.nasId to probe.switchIp,
                            csrf,
                        )
                    }
                    is ProbeOutcome.NeedsFallbackCheck -> WlanResult(WlanStatus.NETWORK_ERROR, probe.detail)
                    is ProbeOutcome.Error -> WlanResult(WlanStatus.NETWORK_ERROR, probe.detail)
                }
            } catch (e: Exception) {
                WlanResult(WlanStatus.NETWORK_ERROR, e.message)
            } finally {
                client.dispatcher.executorService.shutdown()
                client.connectionPool.evictAll()
            }

            // Notify Android ConnectivityManager so the OS clears captive-portal state immediately
            val online = result.status == WlanStatus.CONNECTED || result.status == WlanStatus.ALREADY_ONLINE
            runCatching { cm.reportNetworkConnectivity(wifi, online) }
            return result
        } finally {
            Arrays.fill(usernameBytes, 0.toByte())
            Arrays.fill(passwordBytes, 0.toByte())
        }
    }

    private fun findWifiNetwork(): Network? {
        cm.activeNetwork?.let { active ->
            val caps = cm.getNetworkCapabilities(active)
            if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            ) {
                return active
            }
        }
        @Suppress("DEPRECATION")
        return cm.allNetworks.firstOrNull { net ->
            cm.getNetworkCapabilities(net)?.let { caps ->
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                    !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            } == true
        }
    }

    private fun probePortal(client: OkHttpClient): ProbeOutcome {
        val primaryOutcome = executeProbe(
            client = client,
            url = PRIMARY_PROBE_URL,
            hostHeader = FALLBACK_PROBE_HOST,
        )
        if (primaryOutcome !is ProbeOutcome.NeedsFallbackCheck) {
            return primaryOutcome
        }
        return try {
            when (
                val fallback = executeProbe(
                    client = client,
                    url = FALLBACK_PROBE_URL,
                    hostHeader = null,
                )
            ) {
                is ProbeOutcome.NeedsFallbackCheck -> ProbeOutcome.Error(fallback.detail)
                else -> fallback
            }
        } catch (_: Exception) {
            // Only treat a fallback DNS/network error as AlreadyOnline when the primary IP probe
            // specifically returned HTTP 404 from 223.5.5.5 (matching upstream tokenteam/iwut).
            // HTTP 200 non-WHUT HTML pages may come from a foreign/offline captive portal.
            if (primaryOutcome.fromHttp404) {
                ProbeOutcome.AlreadyOnline
            } else {
                ProbeOutcome.Error(primaryOutcome.detail)
            }
        }
    }

    private fun executeProbe(
        client: OkHttpClient,
        url: String,
        hostHeader: String?,
    ): ProbeOutcome {
        val builder = Request.Builder()
            .url(url)
            .header("Cache-Control", "no-cache")
        if (!hostHeader.isNullOrBlank()) {
            builder.header("Host", hostHeader)
        }
        client.newCall(builder.build()).execute().use { resp ->
            val location = resp.header("Location")
            val bodySnippet = if (resp.code == 200 && location.isNullOrBlank()) {
                runCatching { resp.peekBody(PROBE_BODY_PEEK_BYTES).string() }.getOrNull()
            } else {
                null
            }
            return classifyProbeResponse(resp.code, location, bodySnippet)
        }
    }

    private fun fetchCsrf(client: OkHttpClient): String {
        val req = Request.Builder().url("$GATEWAY/api/csrf-token").build()
        client.newCall(req).execute().use { resp ->
            check(resp.isSuccessful) { "CSRF HTTP ${resp.code}" }
            val bodyStr = resp.body?.string()?.takeIf { it.isNotBlank() }
                ?: error("Empty CSRF response")
            return JSONObject(bodyStr).getString("csrf_token")
        }
    }

    private fun submitLogin(
        client: OkHttpClient,
        usernameBytes: ByteArray,
        passwordBytes: ByteArray,
        portal: Pair<String, String>,
        csrf: String,
    ): WlanResult {
        val encodedBody = buildFormBodyBytes(
            usernameBytes = usernameBytes,
            passwordBytes = passwordBytes,
            nasId = portal.first,
            switchIp = portal.second,
        )
        val body = object : RequestBody() {
            override fun contentType() = FORM_MEDIA_TYPE
            override fun contentLength(): Long = encodedBody.size.toLong()
            override fun writeTo(sink: BufferedSink) {
                sink.write(encodedBody)
            }
        }
        return try {
            val req = Request.Builder()
                .url("$GATEWAY/api/account/login")
                .header("x-csrf-token", csrf)
                .post(body)
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return WlanResult(WlanStatus.NETWORK_ERROR, "HTTP ${resp.code}")
                }
                val bodyStr = resp.body?.string()?.takeIf { it.isNotBlank() }
                    ?: return WlanResult(WlanStatus.NETWORK_ERROR, "Empty login response")
                val json = JSONObject(bodyStr)
                val msg = json.optString("msg").takeIf { it.isNotBlank() }
                if (json.optInt("code", -1) == 0) {
                    WlanResult(WlanStatus.CONNECTED, msg)
                } else {
                    WlanResult(WlanStatus.AUTH_FAILED, msg)
                }
            }
        } finally {
            Arrays.fill(encodedBody, 0.toByte())
        }
    }

    private fun buildFormBodyBytes(
        usernameBytes: ByteArray,
        passwordBytes: ByteArray,
        nasId: String,
        switchIp: String,
    ): ByteArray {
        val nasBytes = nasId.toByteArray(Charsets.UTF_8)
        val switchBytes = switchIp.toByteArray(Charsets.UTF_8)
        val out = WipeableByteArrayOutputStream(
            (usernameBytes.size + passwordBytes.size + nasBytes.size + switchBytes.size) * 3 + 128,
        )
        fun appendField(name: String, rawValue: ByteArray, first: Boolean = false) {
            if (!first) out.write('&'.code)
            out.write(name.toByteArray(Charsets.US_ASCII))
            out.write('='.code)
            writePercentEncoded(out, rawValue)
        }
        val empty = ByteArray(0)
        try {
            appendField("username", usernameBytes, first = true)
            appendField("password", passwordBytes)
            appendField("nasId", nasBytes)
            appendField("switchip", switchBytes)
            appendField("userIpv4", empty)
            appendField("userMac", empty)
            appendField("captcha", empty)
            appendField("captchaId", empty)
            return out.toByteArray()
        } finally {
            Arrays.fill(nasBytes, 0.toByte())
            Arrays.fill(switchBytes, 0.toByte())
            out.wipe()
        }
    }

    private class WipeableByteArrayOutputStream(size: Int) : ByteArrayOutputStream(size) {
        fun wipe() {
            Arrays.fill(buf, 0.toByte())
            count = 0
        }
    }

    private fun writePercentEncoded(out: ByteArrayOutputStream, bytes: ByteArray) {
        for (raw in bytes) {
            val b = raw.toInt() and 0xFF
            val isUnreserved = (b in 'a'.code..'z'.code) ||
                (b in 'A'.code..'Z'.code) ||
                (b in '0'.code..'9'.code) ||
                b == '-'.code || b == '_'.code || b == '.'.code || b == '*'.code
            if (isUnreserved) {
                out.write(b)
            } else if (b == ' '.code) {
                out.write('+'.code)
            } else {
                out.write('%'.code)
                out.write(HEX_UPPER[b ushr 4].code)
                out.write(HEX_UPPER[b and 0x0F].code)
            }
        }
    }

    private class InMemoryJar : CookieJar {
        private val store = mutableListOf<Cookie>()
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            store.removeAll { old -> cookies.any { it.name == old.name } }
            store += cookies
        }
        override fun loadForRequest(url: HttpUrl): List<Cookie> = store.filter { it.matches(url) }
    }

    internal sealed interface ProbeOutcome {
        data object AlreadyOnline : ProbeOutcome
        data class Portal(val nasId: String, val switchIp: String) : ProbeOutcome
        data class NeedsFallbackCheck(val detail: String, val fromHttp404: Boolean) : ProbeOutcome
        data class Error(val detail: String) : ProbeOutcome
    }

    companion object {
        const val PROBE_URL = "http://223.5.5.5/generate_204"
        private const val PRIMARY_PROBE_URL = PROBE_URL
        private const val FALLBACK_PROBE_HOST = "connect.rom.miui.com"
        private const val FALLBACK_PROBE_URL = "http://$FALLBACK_PROBE_HOST/generate_204"
        private const val PROBE_BODY_PEEK_BYTES = 8192L
        const val GATEWAY_HOST = "172.30.21.100"
        private const val GATEWAY = "http://$GATEWAY_HOST"
        private val FORM_MEDIA_TYPE = "application/x-www-form-urlencoded; charset=UTF-8".toMediaType()
        private const val HEX_UPPER = "0123456789ABCDEF"
        private val HTML_PORTAL_URL_REGEX = Regex(
            """https?://172\.30\.21\.100[^\s"'<>\\)]*""",
            RegexOption.IGNORE_CASE,
        )

        internal fun classifyProbeResponse(
            code: Int,
            location: String?,
            bodySnippet: String? = null,
        ): ProbeOutcome {
            if (code == 204) {
                return ProbeOutcome.AlreadyOnline
            }
            if (code in 300..399 && !location.isNullOrBlank()) {
                return extractPortalFromUrl(location)
            }
            if (code == 200 && !bodySnippet.isNullOrBlank()) {
                val rawMatch = HTML_PORTAL_URL_REGEX.find(bodySnippet)?.value
                if (rawMatch != null) {
                    val unescaped = rawMatch.replace("&amp;", "&", ignoreCase = true)
                    return extractPortalFromUrl(unescaped)
                }
            }
            if (code == 404 || code == 200) {
                return ProbeOutcome.NeedsFallbackCheck(
                    detail = "探测响应异常（HTTP $code）",
                    fromHttp404 = code == 404,
                )
            }
            return ProbeOutcome.Error("探测响应异常（HTTP $code）")
        }

        internal fun extractPortalFromUrl(rawUrl: String): ProbeOutcome {
            val uri = rawUrl.toUri()
            if (uri.host != GATEWAY_HOST) {
                return ProbeOutcome.Error("非校园网认证门户：${uri.host ?: rawUrl}")
            }
            val fragmentQuery = uri.encodedFragment
                ?.substringAfter('?', missingDelimiterValue = "")
                ?.takeIf { it.isNotBlank() }
                ?.let { "http://$GATEWAY_HOST/?$it".toUri() }
            val pathFallback = uri.lastPathSegment
                ?.takeIf { it.isNotBlank() && !it.contains('.') }
            val nasId = uri.getQueryParameter("nasId")?.takeIf { it.isNotBlank() }
                ?: fragmentQuery?.getQueryParameter("nasId")?.takeIf { it.isNotBlank() }
                ?: pathFallback
                ?: return ProbeOutcome.Error("认证门户缺少 nasId 参数")
            val switchIp = uri.getQueryParameter("switchip")
                ?: fragmentQuery?.getQueryParameter("switchip")
                ?: ""
            return ProbeOutcome.Portal(nasId, switchIp)
        }
    }
}
