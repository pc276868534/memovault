package com.memovault.app.ui

import android.content.Context
import android.view.LayoutInflater
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.memovault.app.api.Account
import com.memovault.app.api.ApiClient
import com.memovault.app.api.CredSaveBody
import com.memovault.app.api.Credential
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 新增/编辑密码本记录（支持多账号，每行 用户名/密码/公共 勾选） */
class CredEditDialog(
    private val ctx: Context,
    private val cred: Credential?,
    private val onSaved: () -> Unit
) {

    private val container = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(60, 24, 60, 8)
    }

    private val etName = edit("名称 *")
    private val etCat = edit("分类")
    private val etSite = edit("网站")
    private val etNote = edit("备注")
    private val accRows = mutableListOf<LinearLayout>()

    init {
        container.addView(etName)
        container.addView(etCat)
        container.addView(etSite)
        container.addView(etNote)
        container.addView(TextView(ctx).apply {
            text = "账号（每行一组，勾选=公共账号）"
            setPadding(0, 10, 0, 6)
            textSize = 12f
            setTextColor(0xFF475569.toInt())
        })

        // 初始账号行
        if (cred != null && cred.accounts.isNotEmpty()) {
            cred.accounts.forEach { addRow(it.u, it.p, it.isPublic == 1) }
        } else {
            addRow("", "", false)
        }

        etName.setText(cred?.name ?: "")
        etCat.setText(cred?.category ?: "")
        etSite.setText(cred?.website ?: "")
        etNote.setText(cred?.note ?: "")
    }

    /** 统一输入框样式：圆角浅底、14sp、紧凑美观 */
    private fun edit(hint: String) = EditText(ctx).apply {
        this.hint = hint
        textSize = 14f
        setPadding(16, 12, 16, 12)
        setSingleLine(true)
        background = android.graphics.drawable.GradientDrawable().apply {
            setColor(0xFFF1F5F9.toInt())
            cornerRadius = 10f
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = 10 }
    }

    private fun addRow(u: String, p: String, isPub: Boolean) {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 4, 0, 4)
        }
        val etU = EditText(ctx).apply {
            hint = "用户名"
            setText(u)
            textSize = 13f
            setPadding(10, 8, 10, 8)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFFF1F5F9.toInt())
                cornerRadius = 8f
            }
        }
        val etP = EditText(ctx).apply {
            hint = "密码"
            setText(p)
            textSize = 13f
            setPadding(10, 8, 10, 8)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFFF1F5F9.toInt())
                cornerRadius = 8f
            }
        }
        val cb = CheckBox(ctx).apply {
            text = "公共"
            textSize = 13f
            isChecked = isPub
        }
        val btnDel = TextView(ctx).apply {
            text = "✕"
            textSize = 18f
            setTextColor(0xFFDC2626.toInt())
            setPadding(16, 8, 4, 8)
            setOnClickListener {
                container.removeView(row)
                accRows.remove(row)
            }
        }
        val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        etU.layoutParams = lp
        etP.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        row.addView(etU); row.addView(etP); row.addView(cb); row.addView(btnDel)
        container.addView(row)
        accRows.add(row)
    }

    fun show() {
        val builder = AlertDialog.Builder(ctx)
            .setTitle(if (cred == null) "新建记录" else "编辑记录")
            .setView(container)
            .setPositiveButton("保存", null)
            .setNegativeButton("取消", null)
        if (cred != null) builder.setNeutralButton("删除记录", null)
        val dlg = builder.create()
        dlg.setOnShowListener {
            if (cred != null) {
                dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                    AlertDialog.Builder(ctx)
                        .setTitle("删除记录")
                        .setMessage("确定删除「${cred.name}」？此操作不可恢复。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("删除") { _, _ ->
                            dlg.dismiss()
                            CoroutineScope(Dispatchers.IO).launch {
                                val resp = runCatching { ApiClient.api().credDelete(ApiClient.csrf, cred.id) }.getOrNull()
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
                val name = etName.text.toString().trim()
                if (name.isEmpty()) { toast("名称不能为空"); return@setOnClickListener }
                val accs = mutableListOf<Account>()
                accRows.forEach { row ->
                    val u = (row.getChildAt(0) as EditText).text.toString().trim()
                    val p = (row.getChildAt(1) as EditText).text.toString().trim()
                    val pub = (row.getChildAt(2) as CheckBox).isChecked
                    if (u.isNotEmpty() || p.isNotEmpty()) {
                        accs.add(Account(u = u, p = p, isPublic = if (pub) 1 else 0))
                    }
                }
                if (accs.isEmpty()) { toast("至少填写一组用户名和密码"); return@setOnClickListener }
                val body = CredSaveBody(
                    name = name,
                    website = etSite.text.toString().trim(),
                    category = etCat.text.toString().trim(),
                    accounts = accs,
                    note = etNote.text.toString().trim()
                )
                dlg.dismiss()
                CoroutineScope(Dispatchers.IO).launch {
                    val resp = runCatching {
                        if (cred == null) ApiClient.api().credAdd(ApiClient.csrf, body)
                        else ApiClient.api().credUpdate(ApiClient.csrf, cred.id, body)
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
            // “添加账号”按钮
            val addBtn = TextView(ctx).apply {
                text = "+ 添加账号"
                setTextColor(0xFF0F766E.toInt())
                textSize = 13f
                setPadding(0, 10, 0, 0)
                setOnClickListener { addRow("", "", false) }
            }
            container.addView(addBtn)
        }
        dlg.show()
    }

    private fun toast(s: String) = Toast.makeText(ctx, s, Toast.LENGTH_SHORT).show()
}
