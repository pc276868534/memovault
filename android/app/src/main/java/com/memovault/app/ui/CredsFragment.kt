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
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.memovault.app.api.Account
import com.memovault.app.api.ApiClient
import com.memovault.app.api.Credential
import com.memovault.app.databinding.FragmentCredsBinding
import com.memovault.app.data.OfflineCache
import com.memovault.app.databinding.ItemCredBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class CredsFragment : Fragment() {

    private var _binding: FragmentCredsBinding? = null
    private val binding get() = _binding!!
    private lateinit var adapter: CredsAdapter
    private var items: List<Any> = emptyList()   // 分类头字符串 或 Credential
    private var allCreds: List<Credential> = emptyList()  // 全量数据，客户端过滤

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentCredsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        adapter = CredsAdapter(
            onEdit = { c -> CredEditDialog(requireContext(), c) { load() }.show() }
        )
        binding.recycler.layoutManager = LinearLayoutManager(requireContext())
        binding.recycler.adapter = adapter

        binding.fabAdd.setOnClickListener { CredEditDialog(requireContext(), null) { load() }.show() }
        binding.etSearch.setOnEditorActionListener { _, _, _ -> applyFilter(); true }
        binding.btnSearch.setOnClickListener { applyFilter() }
        binding.offlineBar.setOnClickListener { load() }
        binding.spCat.adapter = android.widget.ArrayAdapter(
            requireContext(),
            android.R.layout.simple_spinner_dropdown_item,
            listOf("全部分类")
        )
        binding.spCat.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                applyFilter()
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }

        refreshFabState()
        load()
    }

    private fun load() {
        lifecycleScope.launch {
            val r = runCatching { ApiClient.api().credentials(null) }
            if (r.isSuccess && r.getOrThrow().ok) {
                val creds = r.getOrThrow().credentials
                OfflineCache.isOffline = false
                binding.offlineBar.visibility = View.GONE
                withContext(Dispatchers.IO) {
                    OfflineCache.update(requireContext(), ApiClient.currentUsername, creds = creds)
                }
                allCreds = creds
                updateCategories(creds)
                applyFilter()
            } else {
                val e = r.exceptionOrNull()
                val cache = OfflineCache.load(requireContext())
                if (cache != null && cache.creds.isNotEmpty()) {
                    OfflineCache.isOffline = true
                    binding.offlineBar.visibility = View.VISIBLE
                    allCreds = cache.creds
                    updateCategories(cache.creds)
                    applyFilter()
                } else {
                    OfflineCache.isOffline = false
                    binding.offlineBar.visibility = View.GONE
                    toast("网络错误: ${e?.message}（且无离线缓存）")
                }
            }
            refreshFabState()
        }
    }

    /** 更新分类下拉选项（保留当前选择） */
    private fun updateCategories(creds: List<Credential>) {
        val cats = creds.map { it.category.ifEmpty { "未分类" } }.distinct().sorted()
        val list = listOf("全部分类") + cats
        val cur = binding.spCat.selectedItem?.toString()
        val sel = if (cur != null && cur in list) list.indexOf(cur) else 0
        binding.spCat.adapter = android.widget.ArrayAdapter(
            requireContext(),
            android.R.layout.simple_spinner_dropdown_item,
            list
        )
        binding.spCat.setSelection(sel)
    }

    /** 客户端过滤：分类 + 关键词，即时生效 */
    private fun applyFilter() {
        val kw = binding.etSearch.text.toString().trim().lowercase()
        val cat = binding.spCat.selectedItem?.toString() ?: "全部分类"
        val filtered = allCreds.filter { c ->
            val matchCat = cat == "全部分类" || c.category.ifEmpty { "未分类" } == cat
            val matchKw = kw.isEmpty() ||
                    c.name.lowercase().contains(kw) ||
                    c.website.lowercase().contains(kw) ||
                    c.accounts.any { it.u.lowercase().contains(kw) }
            matchCat && matchKw
        }
        render(filtered)
    }

    private fun render(creds: List<Credential>) {
        val list = mutableListOf<Any>()
        var lastCat: String? = null
        creds.forEach { c ->
            val cat = c.category.ifEmpty { "未分类" }
            if (cat != lastCat) {
                list.add(cat)
                lastCat = cat
            }
            list.add(c)
        }
        items = list
        adapter.submit(list)
    }

    private fun refreshFabState() {
        val off = OfflineCache.isOffline
        binding.fabAdd.isEnabled = !off
        binding.fabAdd.alpha = if (off) 0.4f else 1f
    }

    private fun toast(s: String) = Toast.makeText(requireContext(), s, Toast.LENGTH_SHORT).show()

    class CredsAdapter(
        private val onEdit: (Credential) -> Unit
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        private var data: List<Any> = emptyList()
        private val shownPw = mutableSetOf<String>()

        fun submit(list: List<Any>) {
            data = list
            shownPw.clear()
            notifyDataSetChanged()
        }

        override fun getItemCount() = data.size
        override fun getItemViewType(position: Int) = if (data[position] is String) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return if (viewType == 0) {
                val tv = TextView(parent.context).apply {
                    setPadding(48, 18, 48, 10)
                    textSize = 14f
                    setTextColor(0xFF0F766E.toInt())
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                }
                object : RecyclerView.ViewHolder(tv) {}
            } else {
                val b = ItemCredBinding.inflate(inflater, parent, false)
                object : RecyclerView.ViewHolder(b.root) {
                    init {
                        b.root.setOnClickListener { onEdit(data[adapterPosition] as Credential) }
                        b.btnEye.setOnClickListener {
                            val c = data[adapterPosition] as Credential
                            val key = c.id.toString()
                            if (shownPw.contains(key)) shownPw.remove(key) else shownPw.add(key)
                            bind(b, c)
                        }
                    }
                }
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            if (holder.itemView is TextView) {
                (holder.itemView as TextView).text = data[position] as String
                return
            }
            val b = ItemCredBinding.bind(holder.itemView)
            bind(b, data[position] as Credential)
        }

        private fun bind(b: ItemCredBinding, c: Credential) {
            b.tvName.text = c.name
            b.tvSite.text = c.website
            b.tvNote.text = c.note
            val key = c.id.toString()
            val show = shownPw.contains(key)
            b.btnEye.text = if (show) "🙈" else "👁"
            b.btnEye.contentDescription = if (show) "隐藏密码" else "显示密码"
            // 公共账号以 [公共] 文字标注，个人账号不标注（默认）
            val accText = if (c.accounts.isEmpty()) "（无账号）" else
                c.accounts.joinToString("\n") { a ->
                    val tag = if (a.isPublic == 1) "[公共] " else ""
                    "$tag${a.u}  ${if (show) a.p else "••••••••"}"
                }
            b.tvAccounts.text = accText
        }
    }
}
