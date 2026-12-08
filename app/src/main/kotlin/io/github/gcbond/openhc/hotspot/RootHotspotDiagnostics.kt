package io.github.gcbond.openhc.hotspot

/** 业务状态不读守护进程输出；日志只收有限的、去除凭据的诊断行。 */
internal object RootHotspotDiagnostics {
    private const val PREFIX = "OHC_DIAG_"
    private val sensitive = Regex(
        """\b(?:ssid2?|passphrase|password|psk|wpa_passphrase|wpa_psk|hexdump)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val mac = Regex("""\b(?:[0-9a-f]{2}[:-]){5}[0-9a-f]{2}\b""", RegexOption.IGNORE_CASE)
    private val status = Regex("""OHC_[A-Z_]+""")

    fun split(text: String): Pair<List<String>, String> {
        val (diagnostics, commandOutput) = text.splitToSequence('\n').partition { it.startsWith(PREFIX) }
        return diagnostics.map { it.removePrefix(PREFIX) } to commandOutput.joinToString("\n")
    }

    fun code(result: RootShell.Result): String =
        result.output.lineSequence().map { it.trimEnd('\r') }.firstOrNull { status.matches(it) } ?: "无"

    /** A successful exit alone is insufficient; require the exact phase marker too. */
    fun confirms(result: RootShell.Result, expected: String): Boolean =
        result.ok && !result.timedOut && result.exitCode == 0 && code(result) == expected

    fun messages(result: RootShell.Result, config: RootHotspotConfig? = null): List<String> = buildList {
        for (line in result.diagnostics.take(16)) add(redact(line, config))
        // 只有启动日志文件本身未能打开时才附带 shell 的重定向错误，不转存任意 root 输出。
        if (result.diagnostics.any { it.startsWith("hostapd_exit=") && it.endsWith("log_opened=0") }) {
            result.output.lineSequence().filter { "hostapd.log" in it && !status.matches(it) }.take(2)
                .forEach { add(redact("shell: $it", config)) }
        }
    }

    private fun redact(line: String, config: RootHotspotConfig?): String {
        val clean = line.filterNot { it.isISOControl() }
        if (sensitive.containsMatchIn(clean)) return "hostapd: [含无线凭据字段，已隐去]"
        var result = mac.replace(clean, "[MAC]")
        if (config != null) {
            result = result.replace(config.password, "[密码]")
            result = result.replace(config.ssid, "[热点名称]", ignoreCase = true)
        }
        return result.take(420)
    }
}
