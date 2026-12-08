package io.github.gcbond.openhc.settings

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.widget.Toast
import androidx.core.content.FileProvider
import io.github.gcbond.openhc.R
import java.io.File
import java.io.IOException

/** 保留应用内诊断原件，按需把副本导出到车主选的存储卷。 */
object LogExport {
    fun saveToLegacyDir(context: Context): String = saveToPreferred(context)

    fun share(context: Context): Boolean {
        val snapshot = DiagnosticLog.snapshot()
        val text = exportText(snapshot)
        if (text.isBlank()) {
            Toast.makeText(context, sourceError(context, snapshot), Toast.LENGTH_LONG).show()
            return snapshot.problem == null
        }
        return try {
            val dir = File(context.cacheDir, "logs")
            val copy = writeExportFile(dir, DiagnosticLog.exportName(), text)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.logfiles", copy)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(send, context.getString(R.string.log_share))
            if (context !is Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(chooser)
            true
        } catch (_: Exception) {
            Toast.makeText(context, R.string.log_share_failed, Toast.LENGTH_LONG).show()
            false
        }
    }
    const val REQ_SAVE = 1004
    private const val LEGACY_DIR = "OpenHC"
    private const val VOLUME_PREFS = "openhc-log-export"
    private const val PREFERRED = "volume"
    private var pendingDocumentText: String? = null

    /** 「另存为」的 intent，[canSaveToChosenFolder] 和 [launchSave] 共用。 */
    private fun saveIntent(): Intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "text/plain"
        putExtra(Intent.EXTRA_TITLE, DiagnosticLog.exportName())
    }

    /**
     * 这个系统有没有系统的「另存为」界面。
     *
     * 光看版本号不够：不少车机 ROM（比如 GM-W 的阿里云 OS）系统明明是 4.4 以上，却把
     * `com.android.documentsui` 整个裁掉了，这时 `ACTION_CREATE_DOCUMENT` 没人接，拉起来只会失败。
     * 所以除了版本号，还要真的查一遍有没有应用能处理这个 intent。
     */
    fun canSaveToChosenFolder(context: Context? = null): Boolean {
        if (!systemHasDocumentPicker(Build.VERSION.SDK_INT)) return false
        val ctx = context ?: return true
        return ctx.packageManager.resolveActivity(saveIntent(), 0) != null
    }

    /**
     * 光看版本号那一半判断：安卓 4.4（API 19）起才有 `ACTION_CREATE_DOCUMENT`。
     *
     * 单独拆出来是为了能脱离安卓运行时测（[canSaveToChosenFolder] 还要查包管理器，JVM 单测里跑不了）。
     */
    internal fun systemHasDocumentPicker(sdkInt: Int): Boolean = sdkInt >= Build.VERSION_CODES.KITKAT

    /**
     * 先取一份非空快照，再让用户创建文档。成功拉起返回 null，否则返回给用户看的提示。
     */
    fun launchSave(activity: Activity): String? {
        val snapshot = DiagnosticLog.snapshot()
        if (snapshot.content.isBlank()) return sourceError(activity, snapshot)
        if (!canSaveToChosenFolder(activity)) return activity.getString(R.string.settings_log_save_as_unavailable)
        return try {
            activity.startActivityForResult(saveIntent(), REQ_SAVE)
            pendingDocumentText = exportText(snapshot)
            null
        } catch (e: ActivityNotFoundException) {
            activity.getString(R.string.settings_log_save_as_unavailable)
        } catch (e: SecurityException) {
            activity.getString(R.string.log_export_failed, e.message ?: e.javaClass.simpleName)
        }
    }


    data class Volume(val label: String, val root: File, val exportDir: File, val internal: Boolean)
    private data class Candidate(val root: File, val kind: LogMountTable.Kind?)

    fun preferredPath(context: Context): String? =
        context.getSharedPreferences(VOLUME_PREFS, Context.MODE_PRIVATE).getString(PREFERRED, null)

    fun setPreferred(context: Context, volume: Volume) {
        context.getSharedPreferences(VOLUME_PREFS, Context.MODE_PRIVATE).edit()
            .putString(PREFERRED, volume.root.path.takeUnless { volume.internal }).apply()
    }

    private fun canonical(dir: File): File = try {
        dir.canonicalFile
    } catch (_: IOException) {
        dir.absoluteFile
    }

    private fun mountCandidates(path: String, mountInfo: Boolean): List<Candidate> = try {
        File(path).bufferedReader().useLines {
            LogMountTable.parse(it, mountInfo).map { mount -> Candidate(File(mount.path), mount.kind) }
        }
    } catch (_: IOException) {
        emptyList()
    } catch (_: SecurityException) {
        emptyList()
    }

    /** 只在 Android 4.x 补查系统 vold 的卷列表，兼容未使用标准路径的车机 ROM。 */
    private fun legacyVolumes(context: Context): List<Candidate> {
        if (Build.VERSION.SDK_INT > Build.VERSION_CODES.KITKAT) return emptyList()
        val storage = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager ?: return emptyList()
        return try {
            val getState = storage.javaClass.getMethod("getVolumeState", String::class.java)
            val volumes = storage.javaClass.getMethod("getVolumeList").invoke(storage) as? Array<*> ?: return emptyList()
            volumes.filterNotNull().mapNotNull { volume ->
                try {
                    val path = volume.javaClass.getMethod("getPath").invoke(volume) as? String ?: return@mapNotNull null
                    if (!path.startsWith("/") || getState.invoke(storage, path) != Environment.MEDIA_MOUNTED) return@mapNotNull null
                    val kind = LogMountTable.classify(path) ?: if (volume.javaClass.getMethod("isRemovable").invoke(volume) == true) {
                        LogMountTable.Kind.REMOVABLE
                    } else return@mapNotNull null
                    Candidate(File(path), kind)
                } catch (_: Exception) {
                    null
                }
            }
        } catch (_: Exception) {
            emptyList()
        } catch (_: LinkageError) {
            emptyList()
        }
    }

    /** 每次打开选择器重新读挂载表并试写；USB 手机或仍在的空挂载目录不会变成可选存储。 */
    @Suppress("DEPRECATION")
    fun writableVolumes(context: Context): List<Volume> {
        val primary = canonical(Environment.getExternalStorageDirectory())
        val appDirs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
            try {
                context.getExternalFilesDirs(null).filterNotNull().mapNotNull { dir ->
                    val root = dir.parentFile?.parentFile?.parentFile?.parentFile ?: return@mapNotNull null
                    val state = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                        Environment.getExternalStorageState(dir)
                    } else {
                        Environment.getStorageState(dir)
                    }
                    if (state == Environment.MEDIA_MOUNTED) canonical(root) to dir else null
                }.toMap()
            } catch (_: Exception) {
                emptyMap()
            }
        } else emptyMap()

        val candidates = mutableListOf(Candidate(primary, null))
        candidates += (mountCandidates("/proc/self/mountinfo", true) + mountCandidates("/proc/mounts", false))
            .sortedBy { !it.root.path.startsWith("/storage/") }
        candidates += legacyVolumes(context)
        candidates += appDirs.keys.filter { it != primary }.map {
            Candidate(it, LogMountTable.classify(it.path) ?: LogMountTable.Kind.REMOVABLE)
        }
        val seen = mutableSetOf<File>()
        return candidates.mapNotNull { item ->
            val root = canonical(item.root)
            if (!seen.add(root)) return@mapNotNull null
            val label = context.getString(when (item.kind) {
                null -> R.string.settings_log_volume_internal
                LogMountTable.Kind.USB -> R.string.settings_log_volume_usb
                LogMountTable.Kind.SD -> R.string.settings_log_volume_sdcard
                LogMountTable.Kind.REMOVABLE -> R.string.settings_log_volume_removable
            })
            val export = File(root, LEGACY_DIR)
            val appDir = appDirs[root]
            val writableDir = when {
                canWrite(if (export.isDirectory) export else root) -> export
                appDir != null && canWrite(appDir) -> File(appDir, LEGACY_DIR)
                else -> return@mapNotNull null
            }
            Volume(label, root, writableDir, item.kind == null)
        }
    }

    /** Internal storage only. Reading log candidates must not require a writable volume or USB. */
    internal fun internalLogDirectories(context: Context): List<File> = buildList {
        add(File(Environment.getExternalStorageDirectory(), LEGACY_DIR))
        context.getExternalFilesDir(null)?.let { add(File(it, LEGACY_DIR)) }
    }.map(::canonical).distinct()

    /** 用独立探针试写，避免覆盖原有文件或在扫描时留下 OpenHC 目录。 */
    private fun canWrite(dir: File): Boolean {
        if (!dir.isDirectory) return false
        var probe: File? = null
        return try {
            probe = File.createTempFile(".openhc-", ".tmp", dir)
            probe.outputStream().use { it.write(1) }
            true
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        } finally {
            try {
                probe?.delete()
            } catch (_: SecurityException) {
                // 车机可能在探测期间拔盘。
            }
        }
    }

    fun saveToVolume(context: Context, volume: Volume): String =
        saveByPath(context, volume.root.path, fallbackToInternal = false)

    fun saveToPreferred(context: Context): String =
        saveByPath(context, preferredPath(context), fallbackToInternal = true)

    private fun saveByPath(context: Context, rootPath: String?, fallbackToInternal: Boolean): String {
        val snapshot = DiagnosticLog.snapshot()
        if (snapshot.content.isBlank()) return sourceError(context, snapshot)
        return saveTextByPath(context, rootPath, fallbackToInternal, DiagnosticLog.exportName(), exportText(snapshot))
    }

    internal fun saveVehicleReport(context: Context, text: String): String =
        saveTextByPath(context, preferredPath(context), fallbackToInternal = true,
            name = DiagnosticLog.exportName().replace("openhc-diagnostic-", "openhc-vehicle-"), text = text)

    private fun saveTextByPath(context: Context, rootPath: String?, fallbackToInternal: Boolean,
                               name: String, text: String): String {
        val volumes = writableVolumes(context)
        val current = volumes.firstOrNull {
            if (rootPath == null) it.internal else it.root.path == rootPath
        }
        var reason = context.getString(R.string.settings_log_volume_missing)
        if (current != null) {
            try {
                val target = writeExportFile(current.exportDir, name, text)
                return context.getString(R.string.log_export_done, target.absolutePath)
            } catch (e: IOException) {
                reason = e.message ?: e.javaClass.simpleName
            } catch (e: SecurityException) {
                reason = e.message ?: e.javaClass.simpleName
            }
        }
        if (fallbackToInternal && rootPath != null && current?.internal != true) {
            val internal = volumes.firstOrNull { it.internal }
            if (internal != null) {
                try {
                    val target = writeExportFile(internal.exportDir, name, text)
                    return context.getString(R.string.log_export_fallback, target.absolutePath)
                } catch (e: IOException) {
                    reason += "；" + (e.message ?: e.javaClass.simpleName)
                } catch (e: SecurityException) {
                    reason += "；" + (e.message ?: e.javaClass.simpleName)
                }
            }
        }
        return context.getString(R.string.log_export_write_failed, reason)
    }

    internal fun writeExportFile(dir: File, name: String, text: String): File {
        require(text.isNotBlank())
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) {
            throw IOException("无法创建目录 " + dir.absolutePath)
        }
        val stem = name.removeSuffix(".log")
        var target = File(dir, name)
        var attempt = 0
        while (!target.createNewFile()) {
            attempt++
            target = File(dir, "$stem-$attempt.log")
        }
        var saved = false
        try {
            target.outputStream().use { out -> out.write(text.toByteArray(Charsets.UTF_8)) }
            saved = true
            return target
        } finally {
            if (!saved) {
                try {
                    target.delete()
                } catch (_: SecurityException) {
                    // The volume may have been unplugged during export.
                }
            }
        }
    }

    /** 收到「另存为」的结果后把日志写进去；返回给用户看的一句话。 */
    fun finishSave(context: Context, uri: Uri?): String {
        val pending = pendingDocumentText
        pendingDocumentText = null
        if (uri == null) return context.getString(R.string.log_export_cancelled)
        val text = pending ?: DiagnosticLog.snapshot().let { snapshot ->
            if (snapshot.content.isBlank()) return sourceError(context, snapshot)
            exportText(snapshot)
        }
        return try {
            val stream = context.contentResolver.openOutputStream(uri, "wt")
                ?: throw IOException("无法打开所选文件")
            stream.use { it.write(text.toByteArray(Charsets.UTF_8)) }
            context.getString(R.string.log_export_done, friendlyName(uri))
        } catch (e: IOException) {
            context.getString(R.string.log_export_write_failed, e.message ?: e.javaClass.simpleName)
        } catch (e: SecurityException) {
            context.getString(R.string.log_export_write_failed, e.message ?: e.javaClass.simpleName)
        } catch (e: IllegalArgumentException) {
            context.getString(R.string.log_export_write_failed, e.message ?: e.javaClass.simpleName)
        }
    }

    private fun sourceError(context: Context, snapshot: DiagnosticLogStore.Snapshot): String =
        snapshot.problem?.let { context.getString(R.string.log_source_failed, it) }
            ?: context.getString(R.string.log_export_empty)

    private fun exportText(snapshot: DiagnosticLogStore.Snapshot): String =
        snapshot.problem?.let { "OpenHC-Diag/$it\n${snapshot.content}" } ?: snapshot.content

    /** 从 uri 里取个短名字给提示用。 */
    private fun friendlyName(uri: Uri): String {
        val path = uri.lastPathSegment ?: return uri.toString()
        val decoded = Uri.decode(path)
        return decoded.substringAfterLast('/').ifEmpty { decoded }
    }
}
