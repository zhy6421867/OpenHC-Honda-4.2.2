package io.github.gcbond.openhc.hotspot

import java.io.File

/** cacheDir 必须是应用私有缓存；即使 Root 读取失败，也不在缓存里留明文配置。 */
internal object RootHotspotConfigFile {
    fun <T> use(cacheDir: File, config: RootHotspotConfig, consume: (File) -> T): T {
        val bytes = config.hostapd().toByteArray(Charsets.UTF_8)
        val file = File.createTempFile("openhc-hotspot-", ".conf", cacheDir)
        try {
            file.outputStream().use { it.write(bytes) }
            return consume(file)
        } finally {
            bytes.fill(0)
            file.delete()
        }
    }
}
