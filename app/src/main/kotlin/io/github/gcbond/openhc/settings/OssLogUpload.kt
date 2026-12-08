package io.github.gcbond.openhc.settings

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.net.wifi.WifiManager
import io.github.gcbond.openhc.BuildConfig
import io.github.gcbond.openhc.hotspot.RootHotspotPreferences
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.URL
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import java.net.Socket

/** Foreground-only upload. No bearer URL, code, or OSS error response is written to diagnostics. */
internal object OssLogUpload {
    const val HOST = "civic-openhc.oss-cn-beijing.aliyuncs.com"
    const val LIMIT = 5 * 1024 * 1024
    private val names = Regex("/diagnostics/[A-Za-z0-9/_-]+[.]zip")
    private val receiptFormat = Regex("[A-Za-z0-9_-]{1,80}")
    private val fields = setOf("key", "policy", "x-oss-signature-version", "x-oss-credential",
        "x-oss-date", "x-oss-signature", "x-oss-security-token", "x-oss-forbid-overwrite",
        "success_action_status", "x-oss-content-type")

    class Failure(message: String) : IOException(message)
    data class Report(val bytes: ByteArray, val preview: String, val files: List<String>)
    data class Selection(
        val current: Boolean,
        val history: List<History>,
        val system: Boolean,
        val recovery: Boolean,
    )
    data class History(val file: File, val directory: File, val length: Long, val modifiedAt: Long)

    val configuredIssuer: String get() = BuildConfig.OSS_GRANT_URL
    val configuredIssuerRequiresCode: Boolean get() = BuildConfig.OSS_REQUIRE_CODE
    private const val SOURCE_LIMIT = 2 * 1024 * 1024
    private const val TOTAL_SOURCE_LIMIT = 8 * 1024 * 1024
    private val historyName = Regex("openhc-(?:diagnostic|vehicle)-[0-9]{8}-[0-9]{6}-[0-9]{3}[.](?:log|txt)",
        RegexOption.IGNORE_CASE)

    fun history(context: Context): List<History> = LogExport.internalLogDirectories(context)
        .flatMap { directory ->
            directory.listFiles().orEmpty().mapNotNull { file -> historyItem(directory, file) }
        }.sortedByDescending { it.modifiedAt }.take(40)

    private fun historyItem(directory: File, file: File): History? = runCatching {
        if (!historyName.matches(file.name)) return@runCatching null
        val canonical = file.canonicalFile
        val length = file.length()
        if (canonical != file.absoluteFile || canonical.parentFile != directory ||
            !file.isFile || !file.canRead() || length !in 1..SOURCE_LIMIT.toLong()) return@runCatching null
        History(canonical, directory, length, file.lastModified())
    }.getOrNull()

    private fun readHistory(source: History): String {
        if (historyItem(source.directory, source.file) != source) throw Failure("所选历史日志已变化，请重新选择。")
        val buffer = ByteArray(8192)
        val bytes = ByteArrayOutputStream()
        source.file.inputStream().use { input ->
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (bytes.size() + count > SOURCE_LIMIT) throw Failure("所选历史日志过大。")
                bytes.write(buffer, 0, count)
            }
        }
        if (historyItem(source.directory, source.file) != source || bytes.size().toLong() != source.length)
            throw Failure("所选历史日志已变化，请重新选择。")
        return bytes.toString("UTF-8")
    }

    @Suppress("DEPRECATION")
    fun onWifi(context: Context): Boolean {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        // Require Wi-Fi to be the active route. This works on the Android 4.2 target and cannot
        // accidentally select the cellular default when Wi-Fi is merely associated.
        val activeWifi = manager?.activeNetworkInfo?.let { it.isConnected && it.type == ConnectivityManager.TYPE_WIFI } == true
        if (!activeWifi || Build.VERSION.SDK_INT >= 21) return activeWifi
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        return (wifi?.connectionInfo?.ipAddress ?: 0) != 0
    }

    fun prepare(context: Context, selection: Selection): Report {
        if (selection.history.sumOf { it.length } > TOTAL_SOURCE_LIMIT)
            throw Failure("所选历史日志过大，请减少文件数量。")
        val hotspot = runCatching { RootHotspotPreferences(context).config() }.getOrNull()
        val known = listOfNotNull(hotspot?.ssid, hotspot?.password)
        val sources = linkedMapOf<String, String>()
        if (selection.current) {
            val snapshot = DiagnosticLog.snapshot()
            if (snapshot.content.isNotBlank()) sources["openhc-diagnostic-current.log"] = redact(snapshot.content, known)
            else if (snapshot.problem != null) throw Failure(snapshot.problem)
        }
        selection.history.forEachIndexed { index, source ->
            val name = if (source.file.name in sources) "${index + 1}-${source.file.name}" else source.file.name
            sources[name] = redact(readHistory(source), known)
        }
        if (selection.system || selection.recovery) {
            val text = VehicleLogExport.collect(context, selection.system, selection.recovery)
            sources["openhc-vehicle-current.log"] = redact(text, known)
        }
        if (sources.isEmpty()) throw Failure("没有可上传的日志，请选择历史日志或先重现故障。")
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { archive ->
            sources.forEach { (name, log) ->
                archive.putNextEntry(ZipEntry(name))
                archive.write(log.toByteArray(Charsets.UTF_8))
                archive.closeEntry()
            }
        }
        if (bytes.size() > LIMIT) throw Failure("日志压缩后超过 5 MB，请减少选项。")
        val preview = sources.entries.joinToString("\n\n") { (name, log) ->
            name + "\n" + log.takeLast(2600)
        }
        return Report(bytes.toByteArray(), preview, sources.keys.toList())
    }

    fun redact(text: String, known: List<String> = emptyList()): String {
        var out = text
            .replace(Regex("""(?is)-----BEGIN [^-\r\n]*PRIVATE KEY-----.*?(?:-----END [^-\r\n]*PRIVATE KEY-----|\z)"""),
                "[密钥已隐藏]")
            .replace(Regex("""(?i)((?:原始前|载荷前)\s*\d+\s*字节\s*=\s*)[0-9a-f]+"""),
                "$1[音频片段已隐藏]")
            .replace(Regex("""(?im)(PCM 头[^\r\n]*?[:：]\s*)[0-9a-f]{12,}\b"""),
                "$1[音频头已隐藏]")
            .replace(Regex("""(?i)(UnrecognizedControlPayload\([^\r\n]*?开头\s+)[0-9a-f]+"""),
                "$1[协议片段已隐藏]")
        for (secret in known.filter { it.length >= 4 }.distinct().sortedByDescending { it.length }) {
            out = out.replace(secret, "[已隐藏]")
        }
        out = out.replace(Regex("(?i)(?:https?|rtsp)://[^\\s'\"<>]+"), "[地址已隐藏]")
        out = out.replace(Regex("(?i)\\b(?:[0-9a-f]{2}:){5}[0-9a-f]{2}\\b"), "[MAC 已隐藏]")
        out = out.replace(Regex("\\b(?:[0-9]{1,3}\\.){3}[0-9]{1,3}\\b"), "[IP 已隐藏]")
        out = out.replace(Regex("(?i)(\\b(?:ssid|psk|bssid|passphrase|password|passwd|authorization|token|secret|pin(?:code)?|serial(?:number)?|device[_ ]?name|phone[_ ]?name)\\b\\s*[=:：]\\s*)(?:\"[^\"]*\"|'[^']*'|[^\\s,;]+)"), "$1[已隐藏]")
        out = out.replace(Regex("(?i)\\b(?:AKID[A-Za-z0-9]{12,}|LTAI[A-Za-z0-9]{12,})\\b"), "[凭证已隐藏]")
        out = out.replace(Regex("(?m)^.*(?:OpenHC-Marker|BEGIN.*PRIVATE KEY).*$"), "[备注或密钥已隐藏]")
        return out
    }

    fun validBroker(value: String): Boolean = runCatching {
        val url = URL(value)
        checkHttps(url)
        url.query == null && url.host != HOST
    }.getOrDefault(false)

    private fun signedPut(value: String): URL {
        val url = URL(value)
        checkOss(url)
        val query = url.query.orEmpty().split('&').map { it.substringBefore('=') }.toSet()
        if (!names.matches(url.path) ||
            !("x-oss-signature" in query || ("Signature" in query && "Expires" in query))) {
            throw Failure("请输入 diagnostics/ 下 .zip 对象的 OSS 临时 PUT 链接。")
        }
        return url
    }

    fun upload(context: Context, report: Report, broker: String, code: String, direct: String): String {
        if (!onWifi(context)) throw Failure("请先连接有外网的 Wi‑Fi，再上传日志。")
        if (direct.isNotBlank()) {
            val url = signedPut(direct)
            val conn = open(url, "PUT")
            try {
                conn.setRequestProperty("Content-Type", "application/zip")
                conn.setFixedLengthStreamingMode(report.bytes.size)
                conn.outputStream.use { it.write(report.bytes) }
                requireSuccess(conn.responseCode, "OSS")
                return url.path.substringAfterLast('/').removeSuffix(".zip")
            } finally { conn.disconnect() }
        }
        if (!validBroker(broker)) throw Failure("上传服务尚未配置。你仍可将日志导出到车机。")
        if ((broker != configuredIssuer || configuredIssuerRequiresCode) && code.isBlank()) {
            throw Failure("请输入维护者提供的上传码。")
        }
        val grant = requestGrant(URL(broker), code, report.bytes.size)
        if (!onWifi(context)) throw Failure("Wi‑Fi 已断开，请重新连接后重试。")
        val endpoint = URL(grant.getString("endpoint"))
        checkOss(endpoint)
        if (endpoint.path !in setOf("", "/") || endpoint.query != null) throw Failure("上传授权地址无效。")
        val receipt = grant.getString("receipt")
        if (!receiptFormat.matches(receipt)) throw Failure("上传编号无效。")
        val form = grant.getJSONObject("fields")
        val keys = form.keys().asSequence().toSet()
        if (!fields.containsAll(keys) || !names.matches("/" + form.getString("key")) ||
            form.getString("key").substringAfterLast('/') != "$receipt.zip" ||
            form.optString("x-oss-forbid-overwrite") != "true") throw Failure("上传授权格式无效。")
        val boundary = "OpenHC-" + UUID.randomUUID().toString()
        val header = buildString {
            for (key in keys) {
                val value = form.getString(key)
                if (value.length > 16_384 || '\r' in value || '\n' in value) throw Failure("上传授权字段无效。")
                append("--$boundary\r\nContent-Disposition: form-data; name=\"$key\"\r\n\r\n$value\r\n")
            }
            append("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"openhc-log.zip\"\r\n")
            append("Content-Type: application/zip\r\n\r\n")
        }.toByteArray(Charsets.UTF_8)
        val footer = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
        val conn = open(endpoint, "POST")
        try {
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            conn.setFixedLengthStreamingMode(header.size + report.bytes.size + footer.size)
            conn.outputStream.use {
                it.write(header)
                it.write(report.bytes)
                it.write(footer)
            }
            requireSuccess(conn.responseCode, "OSS")
            return receipt
        } finally { conn.disconnect() }
    }

    private fun requestGrant(url: URL, code: String, bytes: Int): JSONObject {
        val conn = open(url, "POST")
        try {
            val request = JSONObject().put("code", code).put("bytes", bytes).toString().toByteArray(Charsets.UTF_8)
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setFixedLengthStreamingMode(request.size)
            conn.outputStream.use { it.write(request) }
            requireSuccess(conn.responseCode, "上传授权")
            return JSONObject(conn.inputStream.use { readBounded(it) })
        } finally { conn.disconnect() }
    }

    private fun readBounded(stream: InputStream): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            val read = stream.read(buffer)
            if (read == -1) return output.toString("UTF-8")
            if (output.size() + read > 32_768) throw Failure("上传授权响应过大。")
            output.write(buffer, 0, read)
        }
    }

    private fun checkHttps(url: URL) {
        if (url.protocol != "https" || url.host.isBlank() || url.userInfo != null || url.ref != null ||
            (url.port != -1 && url.port != 443)) throw Failure("上传地址必须使用 HTTPS。")
    }

    private fun checkOss(url: URL) {
        checkHttps(url)
        if (url.host != HOST) throw Failure("上传只能发送到 civic-openhc 的北京 OSS 地址。")
    }

    private fun open(url: URL, method: String): HttpsURLConnection {
        checkHttps(url)
        return (url.openConnection() as HttpsURLConnection).apply {
            requestMethod = method
            connectTimeout = 10_000
            readTimeout = 20_000
            useCaches = false
            instanceFollowRedirects = false
            doOutput = true
            if (Build.VERSION.SDK_INT < 21) sslSocketFactory = Tls12Factory(sslSocketFactory)
        }
    }

    private fun requireSuccess(code: Int, stage: String) {
        if (code in 200..299) return
        val detail = when (code) {
            401, 403 -> "上传码或授权无效、已过期，或权限不足"
            409 -> "此上传链接已使用"
            429 -> "上传太频繁，请稍后再试"
            else -> "服务未接受请求"
        }
        throw Failure("$stage：$detail（HTTP $code）。")
    }

    fun describe(error: Exception): String = when (error) {
        is Failure -> error.message.orEmpty()
        is SSLHandshakeException -> "HTTPS 握手失败，请检查车机日期和证书，或先导出日志。"
        is java.net.MalformedURLException -> "上传链接格式无效。"
        is java.net.UnknownHostException -> "Wi‑Fi 无法访问外网或解析上传地址。"
        is java.net.SocketTimeoutException -> "上传超时，请检查 Wi‑Fi 后重试。"
        else -> "上传未完成（${error.javaClass.simpleName}），可以先导出日志。"
    }

    /** Enable TLS 1.2 on old Android, leaving certificate and hostname verification to Android. */
    private class Tls12Factory(private val delegate: SSLSocketFactory) : SSLSocketFactory() {
        private fun tls(socket: Socket): Socket = socket.apply {
            if (this is SSLSocket && "TLSv1.2" in supportedProtocols) enabledProtocols = arrayOf("TLSv1.2")
        }
        override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites
        override fun createSocket(): Socket = tls(delegate.createSocket())
        override fun createSocket(s: Socket, host: String, port: Int, close: Boolean): Socket =
            tls(delegate.createSocket(s, host, port, close))
        override fun createSocket(host: String, port: Int): Socket = tls(delegate.createSocket(host, port))
        override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket =
            tls(delegate.createSocket(host, port, local, localPort))
        override fun createSocket(host: InetAddress, port: Int): Socket = tls(delegate.createSocket(host, port))
        override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket =
            tls(delegate.createSocket(host, port, local, localPort))
    }
}
