package io.github.gcbond.openhc.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import io.github.gcbond.openhc.settings.OssLogUpload
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/** Keeps one prepared, sanitized snapshot available for retry. */
internal object OssUploadDialog {
    private val busy = AtomicBoolean()
    private val main = Handler(Looper.getMainLooper())

    private data class Authorization(val issuer: String, val code: String = "", val put: String = "")

    fun show(context: Context) {
        val app = context.applicationContext
        run(context, "正在读取车机日志…", { OssLogUpload.history(app) }) { history ->
            val format = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())
            val choices = listOf("当前 OpenHC 诊断日志", "采集车机系统日志", "采集 Recovery 日志") +
                history.map { item ->
                    val kib = (item.length + 1023) / 1024
                    "${item.file.name}\n${format.format(Date(item.modifiedAt))} · $kib KB"
                }
            val checked = BooleanArray(choices.size) { index -> index == 0 }
            val dialog = AlertDialog.Builder(context)
                .setTitle("选择车机日志")
                .setMultiChoiceItems(choices.toTypedArray(), checked) { _, index, selected ->
                    checked[index] = selected
                }
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton("预览", null)
                .create()
            dialog.setOnShowListener {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val selection = OssLogUpload.Selection(checked[0],
                        history.filterIndexed { index, _ -> checked[index + 3] }, checked[1], checked[2])
                    if (!checked.any { it }) {
                        Toast.makeText(context, "请至少选择一项日志。", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
                    if (!run(context, "正在准备日志…", {
                        OssLogUpload.prepare(app, selection)
                    }, onFailure = {
                        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = true
                        showError(context, it)
                    }) { report ->
                        if (dialog.isShowing) {
                            dialog.dismiss()
                            preview(context, report)
                        }
                    }) dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = true
                }
            }
            dialog.show()
        }
    }

    private fun preview(context: Context, report: OssLogUpload.Report) {
        val prefs = context.getSharedPreferences("openhc-oss", Context.MODE_PRIVATE)
        val configured = OssLogUpload.configuredIssuer
        val issuer = configured.ifBlank { prefs.getString("broker", "").orEmpty() }
        val configuredForUpload = OssLogUpload.validBroker(configured)
        AlertDialog.Builder(context)
            .setTitle("确认上传到 civic-openhc")
            .setMessage("${report.files.joinToString("\n")}\n\n${report.bytes.size} 字节。以下为脱敏后的末尾预览。\n\n${report.preview}")
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(
                when {
                    !configuredForUpload -> "继续上传"
                    OssLogUpload.configuredIssuerRequiresCode -> "填写上传码"
                    else -> "上传"
                },
            ) { _, _ ->
                when {
                    !configuredForUpload -> enterAuthorization(context, report, issuer)
                    OssLogUpload.configuredIssuerRequiresCode -> enterUploadCode(context, report)
                    else -> upload(context, report, Authorization(issuer))
                }
            }
            .show()
    }

    private fun enterUploadCode(context: Context, report: OssLogUpload.Report) {
        val input = EditText(context).apply {
            hint = "维护者提供的上传码"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
        }
        val dialog = AlertDialog.Builder(context)
            .setTitle("输入日志上传码")
            .setView(input)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton("上传", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val code = input.text.toString().trim()
                if (code.isBlank()) {
                    input.error = "请输入上传码"
                    return@setOnClickListener
                }
                dialog.dismiss()
                upload(context, report, Authorization(OssLogUpload.configuredIssuer, code))
            }
        }
        dialog.show()
    }

    /** Manual authorization is used by installations without a built-in HTTPS endpoint. */
    private fun enterAuthorization(context: Context, report: OssLogUpload.Report, savedIssuer: String) {
        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val padding = (18 * resources.displayMetrics.density).toInt()
            setPadding(padding, 0, padding, 0)
        }
        fun input(label: String, type: Int) = EditText(context).apply {
            hint = label
            inputType = type
            setSingleLine(true)
            layout.addView(this)
        }
        val broker = input("维护者提供的 HTTPS 地址", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        broker.setText(savedIssuer)
        val code = input("上传码", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val direct = input("或粘贴临时 OSS 链接", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val dialog = AlertDialog.Builder(context)
            .setTitle("上传服务授权")
            .setView(layout)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton("上传", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val authorization = Authorization(broker.text.toString().trim(), code.text.toString().trim(),
                    direct.text.toString().trim())
                if (authorization.put.isBlank() &&
                    (!OssLogUpload.validBroker(authorization.issuer) || authorization.code.isBlank())) {
                    Toast.makeText(context, "请填写授权地址和上传码，或粘贴临时 OSS 链接。", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                if (authorization.put.isBlank()) context.getSharedPreferences("openhc-oss", Context.MODE_PRIVATE)
                    .edit().putString("broker", authorization.issuer).apply()
                dialog.dismiss()
                upload(context, report, authorization)
            }
        }
        dialog.show()
    }

    private fun upload(context: Context, report: OssLogUpload.Report, authorization: Authorization) {
        run(context, "正在通过 Wi‑Fi 上传…", {
            OssLogUpload.upload(context.applicationContext, report, authorization.issuer, authorization.code,
                authorization.put)
        }, onFailure = { error ->
            val dialog = AlertDialog.Builder(context).setTitle("日志上传未完成").setMessage(error)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton("重试") { _, _ -> upload(context, report, authorization) }
            when {
                OssLogUpload.configuredIssuerRequiresCode ->
                    dialog.setNeutralButton("重填上传码") { _, _ -> enterUploadCode(context, report) }
                OssLogUpload.configuredIssuer.isBlank() ->
                    dialog.setNeutralButton("换授权") { _, _ -> enterAuthorization(context, report, authorization.issuer) }
            }
            dialog.show()
        }) { receipt ->
            AlertDialog.Builder(context).setTitle("日志已上传").setMessage("反馈编号  $receipt")
                .setNeutralButton("复制编号") { _, _ ->
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    clipboard?.setPrimaryClip(ClipData.newPlainText("OpenHC 反馈编号", receipt))
                }
                .setPositiveButton(android.R.string.ok, null).show()
        }
    }

    private fun showError(context: Context, message: String) {
        AlertDialog.Builder(context).setTitle("无法读取日志").setMessage(message)
            .setPositiveButton(android.R.string.ok, null).show()
    }

    private fun <T> run(
        context: Context,
        message: String,
        work: () -> T,
        onFailure: (String) -> Unit = { showError(context, it) },
        success: (T) -> Unit,
    ): Boolean {
        if (!busy.compareAndSet(false, true)) {
            Toast.makeText(context, "已有日志任务进行中。", Toast.LENGTH_SHORT).show()
            return false
        }
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        Thread({
            val result = try { Result.success(work()) } catch (error: Exception) { Result.failure(error) }
            main.post {
                busy.set(false)
                val activity = context as? Activity
                if (activity?.isFinishing == true || (Build.VERSION.SDK_INT >= 17 && activity?.isDestroyed == true)) return@post
                result.fold(success) { onFailure(OssLogUpload.describe(it as Exception)) }
            }
        }, "OpenHC-OssLogUpload").start()
        return true
    }
}
