package com.memovault.app.ui

import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.memovault.app.R
import com.memovault.app.api.ApiClient
import com.memovault.app.api.User
import com.memovault.app.databinding.FragmentAdminBinding
import com.memovault.app.databinding.ItemUserBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AdminFragment : Fragment() {

    private var _binding: FragmentAdminBinding? = null
    private val binding get() = _binding!!
    private lateinit var adapter: UserAdapter

    private val saveZip = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) pendingZipUri = uri
    }
    private var pendingZipUri: Uri? = null
    private var pendingZipBytes: ByteArray? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentAdminBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        adapter = UserAdapter(
            onReset = { u -> resetPwd(u) },
            onDelete = { u -> delUser(u) }
        )
        binding.recycler.layoutManager = LinearLayoutManager(requireContext())
        binding.recycler.adapter = adapter

        binding.btnAddUser.setOnClickListener { addUser() }
        binding.btnExport.setOnClickListener { exportExcel() }

        load()
    }

    private fun load() {
        lifecycleScope.launch {
            val resp = runCatching { ApiClient.api().users() }.getOrElse { e ->
                toast("网络错误: ${e.message}"); return@launch
            }
            if (!resp.ok) { toast("加载失败"); return@launch }
            adapter.submit(resp.users)
        }
    }

    private fun addUser() {
        val v = layoutInflater.inflate(R.layout.dialog_add_user, null)
        val etU = v.findViewById<EditText>(R.id.etUname)
        val etP = v.findViewById<EditText>(R.id.etPwd)
        val cbAdmin = v.findViewById<android.widget.CheckBox>(R.id.cbAdmin)
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("新建用户")
            .setView(v)
            .setNegativeButton("取消", null)
            .setPositiveButton("创建") { _, _ ->
                val username = etU.text.toString().trim()
                val pwd = etP.text.toString()
                if (username.isEmpty() || pwd.length < 6) { toast("用户名必填，密码至少 6 位"); return@setPositiveButton }
                lifecycleScope.launch {
                    val resp = runCatching {
                        ApiClient.api().userAdd(ApiClient.csrf,
                            com.memovault.app.api.UserAddBody(username, pwd, if (cbAdmin.isChecked) 1 else 0))
                    }.getOrElse { e -> toast("网络错误: ${e.message}"); return@launch }
                    toast(resp.msg ?: "已创建")
                    load()
                }
            }
            .show()
    }

    private fun resetPwd(u: User) {
        val et = EditText(requireContext()).apply { hint = "新密码（至少 6 位）"; setPadding(60, 20, 60, 8) }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("重置「${u.username}」密码")
            .setView(et)
            .setNegativeButton("取消", null)
            .setPositiveButton("重置") { _, _ ->
                val pwd = et.text.toString()
                if (pwd.length < 6) { toast("密码至少 6 位"); return@setPositiveButton }
                lifecycleScope.launch {
                    val resp = runCatching {
                        ApiClient.api().userResetPwd(ApiClient.csrf, u.id,
                            com.memovault.app.api.ResetPwdBody(pwd))
                    }.getOrElse { e -> toast("网络错误: ${e.message}"); return@launch }
                    toast(resp.msg ?: "已重置")
                }
            }
            .show()
    }

    private fun delUser(u: User) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("删除用户")
            .setMessage("确定删除「${u.username}」？")
            .setNegativeButton("取消", null)
            .setPositiveButton("删除") { _, _ ->
                lifecycleScope.launch {
                    val resp = runCatching { ApiClient.api().userDel(ApiClient.csrf, u.id) }
                        .getOrElse { e -> toast("网络错误: ${e.message}"); return@launch }
                    toast(resp.msg ?: "已删除")
                    load()
                }
            }
            .show()
    }

    private fun exportExcel() {
        val et = EditText(requireContext()).apply { hint = "加密密码（至少 4 位，用于打开导出文件）"; setPadding(60, 20, 60, 8) }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("导出加密备份（Excel）")
            .setView(et)
            .setNegativeButton("取消", null)
            .setPositiveButton("导出") { _, _ ->
                val pwd = et.text.toString()
                if (pwd.length < 4) { toast("密码至少 4 位"); return@setPositiveButton }
                lifecycleScope.launch {
                    val (bytes, err) = withContext(Dispatchers.IO) {
                        runCatching {
                            val resp = ApiClient.api().exportExcel(ApiClient.csrf, mapOf("password" to pwd))
                            if (!resp.isSuccessful) return@runCatching null to "导出失败"
                            val b = resp.body()?.bytes() ?: return@runCatching null to "导出失败"
                            b to null
                        }.getOrElse { e -> null to ("网络错误: ${e.message}") }
                    }
                    if (bytes == null) { toast(err ?: "导出失败"); return@launch }
                    pendingZipBytes = bytes
                    saveZip.launch("memovault_export.zip")
                }
            }
            .show()
    }

    override fun onResume() {
        super.onResume()
        // 用户选择保存位置后写入
        val uri = pendingZipUri
        val bytes = pendingZipBytes
        if (uri != null && bytes != null) {
            pendingZipUri = null
            pendingZipBytes = null
            lifecycleScope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        requireContext().contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                        true
                    }.getOrDefault(false)
                }
                toast(if (ok) "已导出加密备份" else "保存失败，请重试")
            }
        }
    }

    private fun toast(s: String) = Toast.makeText(requireContext(), s, Toast.LENGTH_SHORT).show()

    class UserAdapter(
        private val onReset: (User) -> Unit,
        private val onDelete: (User) -> Unit
    ) : RecyclerView.Adapter<UserAdapter.VH>() {
        private var data: List<User> = emptyList()
        fun submit(list: List<User>) { data = list; notifyDataSetChanged() }
        override fun getItemCount() = data.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val b = ItemUserBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return VH(b)
        }
        override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(data[position])

        inner class VH(private val b: ItemUserBinding) : RecyclerView.ViewHolder(b.root) {
            init {
                b.btnReset.setOnClickListener { onReset(data[adapterPosition]) }
                b.btnDelete.setOnClickListener { onDelete(data[adapterPosition]) }
            }
            fun bind(u: User) {
                b.tvName.text = u.username + if (u.isAdmin == 1) "  (管理员)" else ""
                b.tvMeta.text = u.createdAt ?: ""
            }
        }
    }
}
