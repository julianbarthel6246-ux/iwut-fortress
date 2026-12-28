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
        val req = Request.Builder()
            .url(PROBE_URL)
            .header("Host", "connect.rom.miui.com")
            .header("Cache-Control", "no-cache")
            .build()
        client.newCall(req).execute().use { resp ->
            return classifyProbeResponse(resp.code, resp.header("Location"))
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
        data class Error(val detail: String) : ProbeOutcome
    }

    companion object {
        const val PROBE_URL = "http://223.5.5.5/generate_204"
        const val GATEWAY_HOST = "172.30.21.100"
        private const val GATEWAY = "http://$GATEWAY_HOST"
        private val FORM_MEDIA_TYPE = "application/x-www-form-urlencoded; charset=UTF-8".toMediaType()
        private const val HEX_UPPER = "0123456789ABCDEF"

        internal fun classifyProbeResponse(code: Int, location: String?): ProbeOutcome {
            if (code == 204) {
                return ProbeOutcome.AlreadyOnline
            }
            if (code in 300..399 && !location.isNullOrBlank()) {
                val uri = location.toUri()
                if (uri.host != GATEWAY_HOST) {
                    return ProbeOutcome.Error("非校园网认证门户：${uri.host ?: location}")
                }
                val nasId = uri.getQueryParameter("nasId")
                    ?: uri.lastPathSegment?.takeIf { it.isNotBlank() }
                    ?: return ProbeOutcome.Error("认证门户缺少 nasId 参数")
                return ProbeOutcome.Portal(nasId, uri.getQueryParameter("switchip").orEmpty())
            }
            return ProbeOutcome.Error("探测响应异常（HTTP $code）")
        }
    }
}
