package com.memovault.app.ui

import android.content.Context
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.memovault.app.api.ApiClient
import com.memovault.app.api.Folder
import com.memovault.app.api.Memo
import com.memovault.app.api.MemoSaveBody
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 新增/编辑备忘：标题 + 内容 + 分类选择 */
class MemoEditDialog(
    private val ctx: Context,
    private val memo: Memo?,
    private val folders: List<Folder>,
    private val onSaved: () -> Unit
) {

    private val etTitle = EditText(ctx).apply { hint = "标题 *"; setPadding(0, 12, 0, 12) }
    private val etContent = EditText(ctx).apply {
        hint = "内容"
        setPadding(0, 12, 0, 12)
        minLines = 4
        gravity = android.view.Gravity.TOP
    }
    private val etPassword = EditText(ctx).apply {
        hint = "加密密码（可选，查看时需输入）"
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        setPadding(0, 12, 0, 12)
    }
    private val cbClearPwd = android.widget.CheckBox(ctx).apply {
        text = "清除此备忘的加密密码"
        textSize = 13f
        visibility = if (memo?.locked == 1) android.view.View.VISIBLE else android.view.View.GONE
    }
    private var selectedFolderId: Long? = null

    init {
        etTitle.setText(memo?.title ?: "")
        etContent.setText(memo?.content ?: "")
        selectedFolderId = memo?.folderId
    }

    fun show() {
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(60, 24, 60, 8)
            addView(etTitle)
            addView(etContent)
            addView(etPassword)
            addView(cbClearPwd)
        }
        val tvFolder = TextView(ctx).apply {
            val name = folders.firstOrNull { it.id == selectedFolderId }?.name ?: "未分类"
            text = "分类：$name"
            setTextColor(0xFF0F766E.toInt())
            textSize = 14f
            setPadding(0, 16, 0, 0)
            setOnClickListener {
                val names = listOf("未分类") + folders.map { it.name }
                val sel = if (selectedFolderId == null) 0 else folders.indexOfFirst { it.id == selectedFolderId } + 1
                androidx.appcompat.app.AlertDialog.Builder(ctx)
                    .setTitle("选择分类")
                    .setSingleChoiceItems(names.toTypedArray(), sel.coerceAtLeast(0)) { d, w ->
                        selectedFolderId = if (w == 0) null else folders[w - 1].id
                        text = "分类：${names[w]}"
                        d.dismiss()
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        }
        container.addView(tvFolder)

        val builder = AlertDialog.Builder(ctx)
            .setTitle(if (memo == null) "新建备忘" else "编辑备忘")
            .setView(container)
            .setPositiveButton("保存", null)
            .setNegativeButton("取消", null)
        if (memo != null) builder.setNeutralButton("删除备忘", null)
        val dlg = builder.create()
        dlg.setOnShowListener {
            if (memo != null) {
                dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                    AlertDialog.Builder(ctx)
                        .setTitle("删除备忘")
                        .setMessage("确定删除「${memo.title}」？此操作不可恢复。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("删除") { _, _ ->
                            dlg.dismiss()
                            CoroutineScope(Dispatchers.IO).launch {
                                val resp = runCatching { ApiClient.api().memoDelete(ApiClient.csrf, memo.id) }.getOrNull()
                                withContext(Dispatchers.Main) {
                                    if (resp == null) toast("网络错误，删除失败")
                                    else { toast(resp.msg ?: "已删除"); onSaved() }
                                }
                            }
                        }
                        .show()
                }
            }
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val title = etTitle.text.toString().trim()
                if (title.isEmpty()) { toast("标题不能为空"); return@setOnClickListener }
                val clearPwd = cbClearPwd.isChecked
                val body = MemoSaveBody(
                    title = title,
                    content = etContent.text.toString().trim(),
                    folderId = selectedFolderId,
                    password = if (clearPwd) null else etPassword.text.toString().trim().ifEmpty { null },
                    clearPassword = clearPwd
                )
                dlg.dismiss()
                CoroutineScope(Dispatchers.IO).launch {
                    val resp = runCatching {
                        if (memo == null) ApiClient.api().memoAdd(ApiClient.csrf, body)
                        else ApiClient.api().memoUpdate(ApiClient.csrf, memo.id, body)
                    }.getOrNull()
                    withContext(Dispatchers.Main) {
                        if (resp == null) {
                            toast("网络错误，保存失败")
                        } else {
                            toast(resp.msg ?: "已保存")
                            onSaved()
                        }
                    }
                }
            }
        }
        dlg.show()
    }

    private fun toast(s: String) = Toast.makeText(ctx, s, Toast.LENGTH_SHORT).show()
}
