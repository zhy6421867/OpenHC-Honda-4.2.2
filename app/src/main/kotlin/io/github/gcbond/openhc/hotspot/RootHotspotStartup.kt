package io.github.gcbond.openhc.hotspot

/**
 * One root shell per stage. A missing success marker is never interpreted as success by itself.
 * In the known old-hostapd case we may independently verify the owned daemon, without restarting it.
 */
internal object RootHotspotStartup {
    enum class Stage(val label: String, val expected: String, val timeoutMillis: Long) {
        AP("hostapd 启动", "OHC_HOSTAPD_STARTED", 8_000),
        AP_VERIFY("hostapd 独立复查", "OHC_HOSTAPD_STARTED", 4_000),
        ADDRESS("网卡 IP 配置", "OHC_ADDRESS_READY", 4_000),
        DHCP("DHCP 启动", "OHC_DHCP_STARTED", 6_000),
        HEALTH("最终健康检查", "OHC_RUNNING", 4_000);

        fun script(): String = when (this) {
            AP -> RootHotspotScripts.launchAp()
            AP_VERIFY -> RootHotspotScripts.verifyAp()
            ADDRESS -> RootHotspotScripts.configureAddress()
            DHCP -> RootHotspotScripts.launchDhcp()
            HEALTH -> RootHotspotScripts.health(settle = true)
        }
    }

    val stages = listOf(Stage.AP, Stage.ADDRESS, Stage.DHCP, Stage.HEALTH)

    /** null means all four stages were confirmed. The caller owns the recovery journal and rollback. */
    fun run(
        stillNeeded: () -> Boolean,
        execute: (Stage) -> RootShell.Result,
        report: (Stage, RootShell.Result) -> Unit,
    ): String? {
        for (stage in stages) {
            if (!stillNeeded()) return "已取消热点启动"
            val result = execute(stage)
            report(stage, result)
            if (RootHotspotDiagnostics.confirms(result, stage.expected)) continue

            // v206 repeatedly observed hostapd enabling AP but the shell returning 0 without
            // a marker. Only a fresh, affirmative ownership check permits continuing.
            if (stage == Stage.AP && result.ok && result.exitCode == 0 &&
                !result.timedOut && RootHotspotDiagnostics.code(result) == "无") {
                if (!stillNeeded()) return "已取消热点启动"
                val verification = execute(Stage.AP_VERIFY)
                report(Stage.AP_VERIFY, verification)
                if (RootHotspotDiagnostics.confirms(verification, Stage.AP_VERIFY.expected)) continue
                return failure(Stage.AP_VERIFY, verification)
            }
            return failure(stage, result)
        }
        return if (stillNeeded()) null else "已取消热点启动"
    }

    fun failure(stage: Stage, result: RootShell.Result): String {
        val code = RootHotspotDiagnostics.code(result)
        val reason = when {
            result.timedOut -> "命令超时"
            code == "无" -> "未收到成功状态码（shell_exit=${result.exitCode ?: "无"}）"
            code == stage.expected -> "状态已返回，但命令未正常结束（shell_exit=${result.exitCode ?: "无"}）"
            else -> RootHotspotScripts.message(code)
        }
        return "${stage.label}：$reason"
    }
}
