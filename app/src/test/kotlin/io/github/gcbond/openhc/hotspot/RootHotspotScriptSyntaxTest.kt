package io.github.gcbond.openhc.hotspot

import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 只用桌面 shell 的 -n 检查语法，绝不在电脑执行 root/网卡命令。 */
class RootHotspotScriptSyntaxTest {
    @Test fun quotingPreservesShellMetacharactersLiterally() {
        val shell = System.getenv("OPENHC_TEST_SHELL") ?: "/bin/sh"
        val payload = "x'; printf INJECTED; #\$HOME \$(printf ignored) `printf ignored` \\"
        // 与 RootShell 一样通过 stdin 输入；避免 Windows 把 -c 的含引号参数再次拆分。
        val process = ProcessBuilder(shell).redirectErrorStream(true).start()
        process.outputStream.use { it.write("printf '%s' ${RootHotspotScripts.quote(payload)}\n".toByteArray(Charsets.UTF_8)) }
        assertTrue(process.waitFor(5, TimeUnit.SECONDS))
        assertEquals(payload, process.inputStream.bufferedReader().readText())
        assertEquals(0, process.exitValue())
    }
    @Test fun everyRootScriptPassesShellSyntaxCheck() {
        val shell = System.getenv("OPENHC_TEST_SHELL") ?: "/bin/sh"
        assertTrue(File(shell).isFile, "配置 OPENHC_TEST_SHELL 或使用本地 build.ps1")
        val scripts = listOf(
            RootHotspotScripts.probe(), RootHotspotScripts.prepare("/cache/Honda ' 测试 #.conf"),
            RootHotspotScripts.discardPrepared(),
            RootHotspotScripts.health(),
            RootHotspotScripts.stop(true), RootHotspotScripts.stop(false), RootHotspotScripts.checkNoHotspot(),
        ) + RootHotspotStartup.Stage.values().map { it.script() }
        for ((index, script) in scripts.withIndex()) {
            val process = ProcessBuilder(shell, "-n").redirectErrorStream(true).start()
            process.outputStream.use { it.write(script.toByteArray(Charsets.UTF_8)) }
            assertTrue(process.waitFor(5, TimeUnit.SECONDS), "脚本 $index 语法检查超时")
            val output = process.inputStream.bufferedReader().readText()
            assertEquals(0, process.exitValue(), "脚本 $index: $output")
        }
    }
}
