package io.github.gcbond.openhc.hotspot

/** 不使用 data class，避免自动生成的 toString 把无线凭据带入日志。 */
internal class RootHotspotConfig(
    val ssid: String,
    val password: String,
    val channel: Int = 6,
    val appleMarker: Boolean = false,
) {
    fun problem(): String? = when {
        ssid.isEmpty() || ssid.toByteArray(Charsets.UTF_8).size > 32 -> "热点名称必须为 1–32 个 UTF-8 字节"
        ssid.any { it.isISOControl() } -> "热点名称不能含控制字符"
        password.length !in 8..63 || password.any { it.code !in 33..126 } -> "密码须为 8–63 位可见 ASCII 字符，不能含空格"
        channel !in 1..13 -> "信道必须为 1–13"
        else -> null
    }

    fun hostapd(): String {
        require(problem() == null) { problem() ?: "热点参数错误" }
        // 附件在这台车机上使用老 hostapd 支持的 ssid=；上面的校验已拒绝换行和 NUL。
        return """
            interface=wlan0
            driver=nl80211
            ssid=$ssid
            hw_mode=g
            channel=$channel
            ieee80211n=1
            auth_algs=1
            wpa=2
            wpa_passphrase=$password
            wpa_key_mgmt=WPA-PSK
            rsn_pairwise=CCMP
            max_num_sta=8
        """.trimIndent() + "\n" + if (appleMarker) "vendor_elements=dd0800a0400000020022\n" else ""
    }

    override fun toString() = "RootHotspotConfig(channel=$channel, credentials=hidden)"
}

/** Root 命令只通过 stdin 交给 su；配置内容只经由应用私有文件，不进入 shell 文本或日志。 */
internal object RootHotspotScripts {
    const val WORK = "/data/local/tmp/openhc-civic"
    const val WIFI_DIR = "/data/misc/wifi"
    const val CONF = "$WIFI_DIR/openhc-civic.conf"
    fun quote(value: String): String = "'" + value.replace("'", "'\"'\"'") + "'"

    private val common = """
        case "`id 2>/dev/null`" in *uid=0*) ;; *) echo OHC_ROOT_DENIED; exit 10;; esac
        W='$WORK'
        CDIR='$WIFI_DIR'
        C='$CONF'
        OLD_C='$WORK/hostapd.conf'
        # Stage in the Wi-Fi directory itself so the new inode gets normal directory policy.
        # Rename only our own file, within the same directory.
        T="§C.new"
        findbin() {
            for p in /system/bin /system/xbin /vendor/bin /bin; do
                if [ -x "§p/§1" ]; then echo "§p/§1"; return 0; fi
            done
            return 1
        }
        owned_pid() {
            OPID="§2"
            case "§OPID" in ''|*[!0-9]*) return 1;; esac
            [ "§OPID" -gt 1 ] || return 1
            read procname < "/proc/§OPID/comm" 2>/dev/null || return 1
            [ "§procname" = "§1" ] || return 1
            if [ "§1" = hostapd ]; then
                grep -Fq -e "§C" -e "§OLD_C" "/proc/§OPID/cmdline" 2>/dev/null
            else
                grep -Fq -e "--pid-file=§W/dnsmasq.pid" "/proc/§OPID/cmdline" 2>/dev/null
            fi
        }
        owned() {
            for proc in /proc/[0-9]*/comm; do
                [ -r "§proc" ] || continue
                pp=§{proc%/comm}
                owned_pid "§1" "§{pp##*/}" && return 0
            done
            return 1
        }
        wait_owned() {
            for attempt in 1 2; do
                owned "§1" && return 0
                sleep 1
            done
            owned "§1"
        }
        no_other_daemons() {
            for f in /proc/[0-9]*/comm; do
                [ -r "§f" ] || continue
                read pname < "§f"
                case "§pname" in
                    hostapd|dnsmasq)
                        pdir=§{f%/comm}
                        pid=§{pdir##*/}
                        if owned_pid "§pname" "§pid"; then :; else
                            echo "OHC_DIAG_foreign_daemon=§pname"
                            echo OHC_OTHER_HOTSPOT; return 1
                        fi
                        ;;
                esac
            done
        }
        stop_owned() {
            n=0
            while owned "§1"; do
                [ "§n" -lt 4 ] || return 1
                n=§((n+1))
                stopped_pid=§OPID
                kill "§OPID" 2>/dev/null || return 1
                i=0
                while owned_pid "§1" "§stopped_pid"; do
                    [ "§i" -lt 3 ] || return 1
                    sleep 1
                    i=§((i+1))
                done
            done
            # PID 文件只是私有文件，不据此认领或停止进程。
            rm -f "§W/§1.pid"
        }
        config_metadata() {
            echo "OHC_DIAG_config_dir=`ls -ld "§CDIR" 2>/dev/null`"
            echo "OHC_DIAG_config_file=`ls -ld "§C" 2>/dev/null`"
        }
        H=`findbin hostapd`
        D=`findbin dnsmasq`
    """.trimIndent().replace('§', '$') + "\n"

    fun probe(): String = common + """
        [ -n "§H" ] || { echo OHC_NO_HOSTAPD; exit 11; }
        [ -n "§D" ] || { echo OHC_NO_DNSMASQ; exit 12; }
        [ -d /sys/class/net/wlan0 ] || { echo OHC_NO_WLAN0; exit 13; }
        command -v ifconfig >/dev/null 2>&1 || { echo OHC_NO_IFCONFIG; exit 14; }
        for tool in grep chmod chown mkdir rm sleep cat mv ls; do
            command -v "§tool" >/dev/null 2>&1 || { echo OHC_MISSING_TOOL; exit 18; }
        done
        no_other_daemons || exit 16
        echo "OHC_DIAG_probe=ready, foreign_daemon=none, hostapd=§H, dnsmasq=§D"
        echo OHC_CHECK_OK
    """.trimIndent().replace('§', '$') + "\n"

    /** 准备文件不更改 Wi-Fi；调用方在成功后持久化恢复记录，然后才允许 start。 */
    fun prepare(sourcePath: String): String = probe().replace("echo OHC_CHECK_OK", ":") + """
        if owned hostapd || owned dnsmasq; then echo OHC_OWNED_RUNNING; exit 17; fi
        [ ! -L "§W" ] && [ -d "§CDIR" ] && [ ! -L "§CDIR" ] && [ ! -L "§C" ] && [ ! -d "§C" ] || { echo OHC_CONFIG_PATH; exit 21; }
        umask 077
        mkdir -p "§W" && chmod 700 "§W" || { echo OHC_CONFIG_PATH; exit 21; }
        SRC=OHC_SOURCE_PATH
        [ -f "§SRC" ] && [ -r "§SRC" ] && [ -s "§SRC" ] || { echo OHC_CONFIG_READ; exit 21; }
        [ ! -L "§T" ] || { echo OHC_CONFIG_PATH; exit 21; }
        rm -f "§T" || { echo OHC_CONFIG_PATH; exit 21; }
        (set -C; cat "§SRC" > "§T") && [ -s "§T" ] || { rm -f "§T"; echo OHC_CONFIG_WRITE; exit 21; }
        chmod 600 "§T" || { rm -f "§T"; echo OHC_CONFIG_MODE; exit 21; }
        # Match the legacy Wi-Fi service owner/group on this dedicated config only.
        # Never relax the parent directory or the system's own hostapd.conf.
        chown wifi:wifi "§T" && chmod 660 "§T" || { rm -f "§T"; echo OHC_CONFIG_MODE; exit 21; }
        mv "§T" "§C" || { rm -f "§T"; echo OHC_CONFIG_WRITE; exit 21; }
        config_metadata
        echo OHC_PREPARED
    """.trimIndent().replace('§', '$').replace("OHC_SOURCE_PATH", quote(sourcePath)) + "\n"

    /** 未启动时只清理 OpenHC 自己的配置，不碰网卡或热点进程。 */
    fun discardPrepared(): String = common + """
        if owned hostapd; then exit 17; fi
        [ ! -L "§W" ] && [ ! -L "§CDIR" ] && rm -f "§C" "§OLD_C" "§OLD_C.new" "§T"
    """.trimIndent().replace('§', '$') + "\n"

    // 用老车机已知可识别的 -B，不传 -P；进程所有权仍以配置路径判断。
    // 只有本次确实打开了日志时才尝试读取，避免上报旧报错。
    val startHostapd = """
        h_log="§W/hostapd.log"
        h_log_open=0
        { h_log_open=1; "§H" -B "§C" </dev/null; } > "§h_log" 2>&1 || {
            h_rc=§?
            echo OHC_HOSTAPD_FAILED
            echo "OHC_DIAG_hostapd_exit=§h_rc, log_opened=§h_log_open"
            if [ "§h_log_open" = 1 ]; then
                if [ ! -L "§h_log" ] && [ -f "§h_log" ] && [ -r "§h_log" ]; then
                    if [ -s "§h_log" ]; then
                        n=0
                        while IFS= read -r h_line || [ -n "§h_line" ]; do
                            if [ "§{#h_line}" -gt 300 ]; then
                                echo 'OHC_DIAG_hostapd: [long line omitted]'
                            elif command -v printf >/dev/null 2>&1; then
                                printf 'OHC_DIAG_hostapd: %s\n' "§h_line"
                            else
                                case "§h_line" in
                                    *'\'*) echo 'OHC_DIAG_hostapd: [escaped line omitted]' ;;
                                    *) echo "OHC_DIAG_hostapd: §h_line" ;;
                                esac
                            fi
                            n=§((n+1))
                            [ "§n" -lt 12 ] || break
                        done < "§h_log"
                    else
                        echo OHC_DIAG_hostapd_log=empty
                    fi
                else
                    echo OHC_DIAG_hostapd_log=unreadable
                fi
            fi
            exit 23
        }
    """.trimIndent().replace('§', '$') + "\n"

    private fun startupGuard(): String = probe().replace("echo OHC_CHECK_OK", ":") + """
        [ ! -L "§W" ] && [ -d "§W" ] && [ ! -L "§CDIR" ] && [ ! -L "§C" ] && [ -f "§C" ] && [ -s "§C" ] || { echo OHC_CONFIG_PATH; exit 21; }
        umask 077
    """.trimIndent().replace('§', '$') + "\n"

    /** Each phase is executed in a separate root shell; daemon input is never the script pipe. */
    fun launchAp(): String = startupGuard() + """
        if owned hostapd || owned dnsmasq; then echo OHC_OWNED_RUNNING; exit 17; fi
        config_metadata
        [ ! -L "§W/hostapd.log" ] && [ ! -d "§W/hostapd.log" ] || { echo OHC_CONFIG_PATH; exit 21; }
        ifconfig wlan0 down </dev/null || { echo OHC_IP_FAILED; exit 24; }
        echo OHC_DIAG_interface_down=ok
    """.trimIndent().replace('§', '$') + "\n" + startHostapd + """
        echo OHC_DIAG_hostapd_exit=0
        wait_owned hostapd || { echo OHC_AP_NOT_RUNNING; exit 27; }
        no_other_daemons || exit 16
        echo OHC_HOSTAPD_STARTED
    """.trimIndent().replace('§', '$') + "\n"

    // A legacy shell may return 0 without delivering the final marker. Only independent
    // read-only observation of our own daemon can recover that particular AP-start result.
    fun verifyAp(): String = startupGuard() + """
        wait_owned hostapd || { echo OHC_AP_NOT_RUNNING; exit 27; }
        if owned dnsmasq; then echo OHC_OWNED_RUNNING; exit 17; fi
        no_other_daemons || exit 16
        echo OHC_HOSTAPD_STARTED
    """.trimIndent().replace('§', '$') + "\n"

    fun configureAddress(): String = startupGuard() + """
        owned hostapd || { echo OHC_AP_NOT_RUNNING; exit 27; }
        if owned dnsmasq; then echo OHC_OWNED_RUNNING; exit 17; fi
        ifconfig wlan0 192.168.42.1 netmask 255.255.255.0 up </dev/null || { echo OHC_IP_FAILED; exit 24; }
        ifconfig wlan0 </dev/null | grep -Fq '192.168.42.1' || { echo OHC_IP_FAILED; exit 24; }
        echo OHC_ADDRESS_READY
    """.trimIndent().replace('§', '$') + "\n"

    val startDnsmasq = """
        for f in "§W/dnsmasq.pid" "§W/dnsmasq.leases" "§W/dnsmasq.log"; do
            [ ! -L "§f" ] && [ ! -d "§f" ] || { echo OHC_CONFIG_PATH; exit 21; }
        done
        d_log="§W/dnsmasq.log"
        d_log_open=0
        { d_log_open=1; "§D" --pid-file="§W/dnsmasq.pid" --no-resolv --no-hosts --no-poll --port=0 --bind-interfaces \
            --dhcp-lease-max=16 --dhcp-leasefile="§W/dnsmasq.leases" --interface=wlan0 \
            --dhcp-range=192.168.42.10,192.168.42.50,255.255.255.0,12h \
            --dhcp-option=3,192.168.42.1 --dhcp-option=6,192.168.42.1 \
            </dev/null; } > "§d_log" 2>&1 || {
                d_rc=§?
                echo OHC_DHCP_FAILED
                echo "OHC_DIAG_dnsmasq_exit=§d_rc, log_opened=§d_log_open"
                # Export only fixed startup-error categories, never raw DHCP client data.
                if [ "§d_log_open" = 1 ] && [ ! -L "§d_log" ] && [ -f "§d_log" ] && [ -r "§d_log" ]; then
                    n=0
                    while IFS= read -r d_line || [ -n "§d_line" ]; do
                        case "§d_line" in
                            *'bad command line'*|*'unknown option'*|*'bad option'*|*'unsupported option'*)
                                echo OHC_DIAG_dnsmasq_problem=invalid_option;;
                            *'Address already in use'*|*'address already in use'*)
                                echo OHC_DIAG_dnsmasq_problem=address_in_use;;
                            *'Permission denied'*|*'permission denied'*)
                                echo OHC_DIAG_dnsmasq_problem=permission_denied;;
                            *'unknown interface'*|*'No such device'*|*'no such device'*)
                                echo OHC_DIAG_dnsmasq_problem=interface_unavailable;;
                            *'failed to bind'*|*'failed to create listening socket'*)
                                echo OHC_DIAG_dnsmasq_problem=bind_failed;;
                        esac
                        n=§((n+1))
                        [ "§n" -lt 8 ] || break
                    done < "§d_log"
                    if [ ! -s "§d_log" ]; then echo OHC_DIAG_dnsmasq_log=empty; fi
                fi
                exit 25
            }
        echo OHC_DIAG_dnsmasq_exit=0
    """.trimIndent().replace('§', '$') + "\n"

    fun launchDhcp(): String = startupGuard() + """
        owned hostapd || { echo OHC_AP_NOT_RUNNING; exit 27; }
        if owned dnsmasq; then echo OHC_OWNED_RUNNING; exit 17; fi
        ifconfig wlan0 </dev/null | grep -Fq '192.168.42.1' || { echo OHC_IP_FAILED; exit 24; }
    """.trimIndent().replace('§', '$') + "\n" + startDnsmasq + """
        wait_owned dnsmasq || { echo OHC_DHCP_NOT_RUNNING; exit 28; }
        no_other_daemons || exit 16
        echo OHC_DHCP_STARTED
    """.trimIndent().replace('§', '$') + "\n"

    // 仅健康检查，不会启动、重配或停止任何进程。
    fun health(settle: Boolean = false): String = common + (if (settle) "sleep 1 </dev/null\n" else "") + """
        no_other_daemons || exit 16
        owned hostapd || { echo OHC_AP_NOT_RUNNING; exit 27; }
        owned dnsmasq || { echo OHC_DHCP_NOT_RUNNING; exit 28; }
        ifconfig wlan0 </dev/null | grep -Fq '192.168.42.1' || { echo OHC_HEALTH_FAILED; exit 26; }
        echo OHC_RUNNING
    """.trimIndent().replace('§', '$') + "\n"

    fun stop(resetInterface: Boolean, requireOwned: Boolean = false): String = common + """
        had_owned=0
        ${if (requireOwned) "no_other_daemons || exit 16" else ""}
        if owned hostapd || owned dnsmasq; then had_owned=1; fi
        ${if (requireOwned) """[ "§had_owned" = 1 ] || { echo OHC_NO_OWNED_DAEMON; exit 31; }""" else ""}
        stop_owned dnsmasq && stop_owned hostapd || { echo OHC_STOP_FAILED; exit 30; }
        # 存在其他系统热点时不改网卡、不恢复 Wi-Fi，保留待恢复记录交给用户处理。
        no_other_daemons || exit 16
        ${if (resetInterface) """
        if [ "§had_owned" = 1 ] || ifconfig wlan0 2>/dev/null | grep -Fq '192.168.42.1'; then
            ifconfig wlan0 0.0.0.0 down || { echo OHC_IP_FAILED; exit 24; }
        fi
        """.trimIndent() else """
        if [ "§had_owned" = 1 ]; then
            ifconfig wlan0 0.0.0.0 down || { echo OHC_IP_FAILED; exit 24; }
        fi
        """.trimIndent()}
        [ ! -L "§W" ] && [ ! -L "§CDIR" ] || { echo OHC_CONFIG_PATH; exit 21; }
        rm -f "§C" "§OLD_C" "§OLD_C.new" "§T" "§W/dnsmasq.leases" || { echo OHC_CONFIG_PATH; exit 21; }
        echo OHC_STOPPED
    """.trimIndent().replace('§', '$') + "\n"

    // 只读检查。手动恢复前先确认没有任何热点占用；不接管第三方守护进程。
    fun checkNoHotspot(): String = common + """
        no_other_daemons || exit 16
        if owned hostapd || owned dnsmasq; then echo OHC_OWNED_RUNNING; exit 17; fi
        echo OHC_CHECK_OK
    """.trimIndent().replace('§', '$') + "\n"

    fun message(output: String): String = when {
        "OHC_OTHER_HOTSPOT" in output -> "检测到其他热点进程；请先关闭系统或其他应用的热点"
        "OHC_OWNED_RUNNING" in output -> "存在 OpenHC 遗留热点；请到设置 → Wi-Fi 修复，清理内置热点残留"
        "OHC_NO_OWNED_DAEMON" in output -> "未确认是 OpenHC 的热点残留，未更改 Wi-Fi"
        "OHC_NO_HOSTAPD" in output -> "系统缺少 hostapd"
        "OHC_NO_DNSMASQ" in output -> "系统缺少 dnsmasq"
        "OHC_NO_WLAN0" in output -> "未找到 wlan0 网卡"
        "OHC_NO_IFCONFIG" in output -> "系统缺少 ifconfig"
        "OHC_MISSING_TOOL" in output -> "系统缺少热点管理需要的 shell 工具（如 grep），尚未更改 Wi-Fi"
        "OHC_CONFIG_PATH" in output -> "热点私有配置目录不可用"
        "OHC_CONFIG_READ" in output -> "Root 无法读取 OpenHC 生成的私有热点配置"
        "OHC_CONFIG_WRITE" in output -> "Root 无法复制热点配置到热点工作目录"
        "OHC_CONFIG_MODE" in output -> "热点配置文件权限设置失败"
        "OHC_HOSTAPD_FAILED" in output -> "hostapd 启动失败，可能是驱动或配置不兼容"
        "OHC_AP_NOT_RUNNING" in output -> "未确认本应用的 hostapd 进程存活"
        "OHC_DHCP_FAILED" in output -> "DHCP 服务启动失败"
        "OHC_DHCP_NOT_RUNNING" in output -> "未确认本应用的 DHCP 进程存活"
        "OHC_IP_FAILED" in output -> "热点网卡地址设置失败"
        "OHC_STOP_FAILED" in output -> "本应用热点未完全关闭，未恢复 Wi-Fi，请重试"
        "OHC_RESTORE_FAILED" in output -> "原 Wi-Fi 状态恢复失败，请重试"
        "OHC_WIFI_FAILED" in output -> "Wi-Fi 控制助手执行失败"
        "OHC_HEALTH_FAILED" in output -> "未检测到 wlan0 的热点地址 192.168.42.1"
        "OHC_ROOT_DENIED" in output -> "未取得 root 权限，请在 root 管理器中授权"
        else -> "Root 命令失败或超时；请检查 root 授权和系统环境"
    }
}
