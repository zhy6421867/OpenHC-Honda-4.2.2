package io.github.gcbond.openhc.settings

/** 只接收真实的存储挂载记录，避免把拔掉 U 盘后留下的空目录当成 U 盘。 */
internal object LogMountTable {
    enum class Kind { USB, SD, REMOVABLE }
    data class Mount(val path: String, val kind: Kind)

    private val filesystems = setOf(
        "vfat", "msdos", "exfat", "texfat", "tfat", "ntfs", "tntfs", "ufsd", "fuseblk", "fuse", "sdcardfs", "esdfs", "ext2", "ext3", "ext4",
    )
    private val usbLabel = Regex("usb|udisk|u_disk|otg|umass")
    private val sdLabel = Regex("sdcard[1-9]|ext[_-]?sd|external[_-]?sd|sd[_-]?card|mmc|microsd")
    private val uuid = Regex("[a-f0-9]{4}-[a-f0-9]{4}|[a-f0-9]{8}(?:-[a-f0-9]+){1,4}")
    private val scsi = Regex("(?:^|/|:)sd[a-z]+[0-9]*$|(?:^|/)8[:,][0-9]+$")
    private val escaped = Regex("""\\([0-7]{3})""")

    private val whitespace = Regex("\\s+")

    fun parse(lines: Sequence<String>, mountInfo: Boolean): List<Mount> = lines.mapNotNull { line ->
        val fields = line.trim().split(whitespace)
        val split = if (mountInfo) fields.indexOf("-") else -1
        if (mountInfo && (split < 6 || fields.size <= split + 2)) return@mapNotNull null
        if (!mountInfo && fields.size < 3) return@mapNotNull null
        val fsType = fields[if (mountInfo) split + 1 else 2]
        if (fsType !in filesystems) return@mapNotNull null
        val path = escaped.replace(fields[if (mountInfo) 4 else 1]) {
            it.groupValues[1].toInt(8).toChar().toString()
        }
        val source = fields[if (mountInfo) split + 2 else 0]
        val fromUsb = scsi.containsMatchIn(source) || (mountInfo && fields[2].startsWith("8:"))
        val kind = classify(path, fromUsb) ?: return@mapNotNull null
        Mount(path, kind)
    }.distinct().toList()

    fun classify(path: String, fromUsb: Boolean = false): Kind? {
        val parts = path.lowercase(java.util.Locale.ROOT).split('/').filter(String::isNotEmpty)
        if (!path.startsWith("/") || parts.isEmpty()) return null
        if (parts.any { it in setOf("asec", "obb", "secure", "runtime", "emulated", "self", "android") }) return null
        val first = parts.first()
        val candidateRoot = first in setOf("mnt", "storage", "media", "removable") ||
            (parts.size == 1 && (usbLabel.containsMatchIn(first) || sdLabel.containsMatchIn(first)))
        if (!candidateRoot) return null
        if (fromUsb || parts.any(usbLabel::containsMatchIn)) return Kind.USB
        if (parts.any { it != "sdcard" && sdLabel.containsMatchIn(it) }) return Kind.SD
        if (parts.last().matches(uuid)) return Kind.REMOVABLE
        return null
    }
}
