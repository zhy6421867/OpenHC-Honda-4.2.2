package io.github.gcbond.openhc.settings

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse

class OssLogUploadTest {
    @Test
    fun historyPayloadAndMultilineKeyAreRemovedWithoutLosingDiagnostics() {
        val sample = """
            分帧识别成功：载荷 PCM，原始前 32 字节=abcdef0123456789，载荷前 32 字节=0123456789abcd
            PCM 头（第 1 包，序号 0）：00112233445566778899aabb
            UnrecognizedControlPayload(第 2 个，32 字节，开头 99887766554433221100)
            -----BEGIN ${"PRIVATE KEY"}-----
            synthetic-test-key-material
            -----END PRIVATE KEY-----
            wireless_stage stage=waiting_for_phone
            audio_received link=wired data_bytes=942480 data_packets=880 control_packets=0
        """.trimIndent()
        val redacted = OssLogUpload.redact(sample)
        listOf("abcdef0123456789", "0123456789abcd", "00112233445566778899aabb",
            "99887766554433221100", "synthetic-test-key-material").forEach {
            assertFalse(it in redacted)
        }
        assertContains(redacted, "载荷 PCM")
        assertContains(redacted, "stage=waiting_for_phone")
        assertContains(redacted, "data_packets=880")
    }
}
