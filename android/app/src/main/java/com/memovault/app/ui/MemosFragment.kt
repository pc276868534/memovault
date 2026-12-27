package com.memovault.app.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.memovault.app.api.ApiClient
import com.memovault.app.api.Folder
import com.memovault.app.api.Memo
import com.memovault.app.databinding.FragmentMemosBinding
import com.memovault.app.data.OfflineCache
import com.memovault.app.databinding.ItemMemoBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MemosFragment : Fragment() {

    private var _binding: FragmentMemosBinding? = null
    private val binding get() = _binding!!
    private lateinit var adapter: MemosAdapter
    private var folders: List<Folder> = emptyList()
    private var curFolder: Long? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentMemosBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        adapter = MemosAdapter(
            onEdit = { m -> openMemo(m) }
        )
        binding.recycler.layoutManager = LinearLayoutManager(requireContext())
        binding.recycler.adapter = adapter

        binding.fabAdd.setOnClickListener { MemoEditDialog(requireContext(), null, folders) { load() }.show() }
        binding.btnSearch.setOnClickListener { load() }
        binding.etSearch.setOnEditorActionListener { _, _, _ -> load(); true }
        binding.btnFolder.setOnClickListener { pickFolder() }
        binding.offlineBar.setOnClickListener { load() }

        refreshFabState()
        loadFolders()
        load()
    }

    private fun loadFolders() {
        lifecycleScope.launch {
            val resp = runCatching { ApiClient.api().folders() }.getOrElse { return@launch }
            folders = resp.folders
            withContext(Dispatchers.IO) {
                OfflineCache.update(requireContext(), ApiClient.currentUsername, folders = resp.folders)
            }
        }
    }

    /** 打开备忘：已加密的先弹密码框解锁 */
    private fun openMemo(m: Memo) {
        if (m.locked != 1) {
            MemoEditDialog(requireContext(), m, folders) { load() }.show()
            return
        }
        val et = android.widget.EditText(requireContext()).apply {
            hint = "输入备忘密码"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setPadding(60, 20, 60, 8)
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("「${m.title}」已加密")
            .setMessage("输入密码后才能查看内容")
            .setView(et)
            .setNegativeButton("取消", null)
            .setPositiveButton("查看") { _, _ ->
                val pw = et.text.toString()
                if (pw.isEmpty()) { toast("请输入密码"); return@setPositiveButton }
                lifecycleScope.launch {
                    val resp = runCatching {
                        ApiClient.api().memoUnlock(ApiClient.csrf, m.id, mapOf("password" to pw))
                    }.getOrElse { e -> toast("网络错误: ${e.message}"); return@launch }
                    if (!resp.ok || resp.memo == null) { toast(resp.msg ?: "密码错误"); return@launch }
                    MemoEditDialog(requireContext(), resp.memo, folders) { load() }.show()
                }
            }
            .show()
    }

    private fun load() {
        val kw = binding.etSearch.text.toString().trim()
        lifecycleScope.launch {
            val r = runCatching {
                ApiClient.api().memos(folder = curFolder, q = if (kw.isEmpty()) null else kw)
            }
            if (r.isSuccess && r.getOrThrow().ok) {
                val memos = r.getOrThrow().memos
                OfflineCache.isOffline = false
                binding.offlineBar.visibility = View.GONE
                withContext(Dispatchers.IO) {
                    OfflineCache.update(requireContext(), ApiClient.currentUsername, memos = memos)
                }
                adapter.submit(memos)
            } else {
                val e = r.exceptionOrNull()
                val cache = OfflineCache.load(requireContext())
                if (cache != null && cache.memos.isNotEmpty()) {
                    OfflineCache.isOffline = true
                    binding.offlineBar.visibility = View.VISIBLE
                    adapter.submit(cache.memos)
                } else {
                    OfflineCache.isOffline = false
                    binding.offlineBar.visibility = View.GONE
                    toast("网络错误: ${e?.message}（且无离线缓存）")
                }
            }
            refreshFabState()
        }
    }

    private fun refreshFabState() {
        val off = OfflineCache.isOffline
        binding.fabAdd.isEnabled = !off
        binding.fabAdd.alpha = if (off) 0.4f else 1f
    }

    private fun pickFolder() {
        val names = listOf("全部文件夹") + folders.map { it.name }
        val selected = if (curFolder == null) 0 else folders.indexOfFirst { it.id == curFolder } + 1
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("选择文件夹")
            .setSingleChoiceItems(names.toTypedArray(), selected.coerceAtLeast(0)) { d, w ->
                curFolder = if (w == 0) null else folders[w - 1].id
                binding.btnFolder.text = "文件夹：${names[w]}"
                d.dismiss()
                load()
            }
            .setNeutralButton("管理分类") { _, _ -> manageFolders() }
            .show()
    }

    private fun manageFolders() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("管理分类")
            .setItems(folders.map { it.name }.toTypedArray()) { _, w ->
                val f = folders[w]
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle("删除分类「${f.name}」？")
                    .setMessage("该分类下的备忘将移入未分类")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("删除") { _, _ ->
                        lifecycleScope.launch {
                            runCatching { ApiClient.api().folderDel(ApiClient.csrf, f.id) }
                            loadFolders()
                            load()
                        }
                    }
                    .show()
            }
            .setNegativeButton("新建分类") { _, _ ->
                val et = android.widget.EditText(requireContext()).apply {
                    hint = "分类名称"
                    setPadding(60, 20, 60, 8)
                }
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle("新建分类")
                    .setView(et)
                    .setNegativeButton("取消", null)
                    .setPositiveButton("创建") { _, _ ->
                        val name = et.text.toString().trim()
                        if (name.isEmpty()) { toast("名称不能为空"); return@setPositiveButton }
                        lifecycleScope.launch {
                            runCatching { ApiClient.api().folderAdd(ApiClient.csrf, mapOf("name" to name)) }
                            loadFolders()
                            load()
                        }
                    }
                    .show()
            }
            .setPositiveButton("关闭", null)
            .show()
    }

    private fun toast(s: String) = Toast.makeText(requireContext(), s, Toast.LENGTH_SHORT).show()

    class MemosAdapter(
        private val onEdit: (Memo) -> Unit
    ) : RecyclerView.Adapter<MemosAdapter.VH>() {

        private var data: List<Memo> = emptyList()
        fun submit(list: List<Memo>) { data = list; notifyDataSetChanged() }

        override fun getItemCount() = data.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val b = ItemMemoBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return VH(b)
        }
        override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(data[position])

        inner class VH(private val b: ItemMemoBinding) : RecyclerView.ViewHolder(b.root) {
            init {
                b.root.setOnClickListener { onEdit(data[adapterPosition]) }
            }
            fun bind(m: Memo) {
                b.tvTitle.text = m.title
                b.tvLock.visibility = if (m.locked == 1) View.VISIBLE else View.GONE
                b.tvContent.text = if (m.locked == 1) "🔒 内容已加密，点击输入密码查看"
                                   else m.content.ifEmpty { "（无内容）" }
                b.tvMeta.text = listOfNotNull(m.folderName, m.updatedAt).joinToString(" · ")
            }
        }
    }
}
