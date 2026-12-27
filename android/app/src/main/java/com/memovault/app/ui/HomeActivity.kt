package com.memovault.app.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.memovault.app.R
import com.memovault.app.api.ApiClient
import com.memovault.app.data.OfflineCache
import com.memovault.app.data.Prefs
import com.memovault.app.databinding.ActivityHomeBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import java.io.File

class HomeActivity : AppCompatActivity() {

    private lateinit var binding: ActivityHomeBinding
    private lateinit var prefs: Prefs
    private val credsFragment = CredsFragment()
    private val memosFragment = MemosFragment()
    private val adminFragment = AdminFragment()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityHomeBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = Prefs(this)
        ApiClient.prefs = prefs

        // 离线模式进入时，展示缓存数据所属用户名（缓存按服务器隔离）
        OfflineCache.currentServer = prefs.baseUrl
        if (ApiClient.currentUsername.isEmpty()) {
            OfflineCache.load(this)?.let { ApiClient.currentUsername = it.user }
        }

        binding.toolbar.title = "MemoVault"
        binding.toolbar.subtitle = ApiClient.currentUsername.ifEmpty { "未登录" }
        binding.toolbar.inflateMenu(R.menu.menu_toolbar)
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_admin -> { switchTo(adminFragment, "管理后台"); true }
                R.id.action_update -> { checkUpdate(silent = false); true }
                R.id.action_settings -> { showSettingsDialog(); true }
                R.id.action_about -> { showAboutDialog(); true }
                R.id.action_logout -> { logout(); true }
                else -> false
            }
        }

        binding.bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_creds -> switchTo(credsFragment, "密码本")
                R.id.nav_memos -> switchTo(memosFragment, "备忘录")
            }
            true
        }
        binding.bottomNav.selectedItemId = R.id.nav_creds

        // 启动时静默检查一次更新（服务器有新版本则自动提示推送）
        checkUpdate(silent = true)
    }

    private fun switchTo(f: Fragment, title: String) {
        binding.toolbar.title = "MemoVault · $title"
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragContainer, f)
            .commit()
    }

    private fun logout() {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                runCatching {
                    val body = "{}".toByteArray().let {
                        okhttp3.RequestBody.create("application/json".toMediaType(), it)
                    }
                    val req = okhttp3.Request.Builder()
                        .url(ApiClient.prefs.baseUrl.trimEnd('/') + "/logout")
                        .header("X-CSRF-Token", ApiClient.csrf)
                        .post(body)
                        .build()
                    ApiClient.httpClient().newCall(req).execute().close()
                }
            }
        }
        ApiClient.clearSession()
        OfflineCache.isOffline = false
        OfflineCache.currentServer = prefs.baseUrl
        OfflineCache.clear(this)
        startActivity(Intent(this, LoginActivity::class.java))
        finish()
    }

    private fun showSettingsDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_settings, null)
        val listBox = view.findViewById<android.widget.LinearLayout>(R.id.srvList)
        val etName = view.findViewById<TextInputEditText>(R.id.etSrvName)
        val etUrl = view.findViewById<TextInputEditText>(R.id.etSrvUrl)
        val btnAdd = view.findViewById<android.widget.Button>(R.id.btnAddSrv)

        fun render() {
            listBox.removeAllViews()
            val servers = prefs.servers
            if (servers.isEmpty()) {
                listBox.addView(android.widget.TextView(this).apply {
                    text = "（暂无服务器，请在下方添加）"
                    textSize = 13f
                    setTextColor(0xFF6B7280.toInt())
                    setPadding(0, 8, 0, 8)
                })
            }
            servers.forEachIndexed { idx, (name, url) ->
                val row = android.widget.LinearLayout(this).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(10, 8, 10, 8)
                    background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(0xFFF1F5F9.toInt())
                        cornerRadius = 14f
                    }
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                        android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { setMargins(0, 4, 0, 4) }
                    // 点击条目 → 弹出编辑界面（含删除）
                    setOnClickListener { editServer(idx) }
                }
                val rb = android.widget.RadioButton(this).apply {
                    isChecked = (url == prefs.baseUrl)
                    setOnClickListener {
                        prefs.baseUrl = url
                        OfflineCache.currentServer = url
                        ApiClient.clearSession()
                        OfflineCache.isOffline = false
                        OfflineCache.clear(this@HomeActivity)
                        toast("已切换默认服务器，请重新登录")
                        startActivity(Intent(this@HomeActivity, LoginActivity::class.java))
                        finish()
                    }
                }
                val txt = android.widget.LinearLayout(this).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        0,
                        android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                        1f
                    )
                }
                txt.addView(android.widget.TextView(this).apply {
                    text = name
                    textSize = 14f
                    setTextColor(0xFF111827.toInt())
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
                txt.addView(android.widget.TextView(this).apply {
                    text = url
                    textSize = 11f
                    setTextColor(0xFF6B7280.toInt())
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                })
                row.addView(rb)
                row.addView(txt)
                listBox.addView(row)
            }
        }

        btnAdd.setOnClickListener {
            val n = etName.text.toString().trim()
            val u = etUrl.text.toString().trim()
            if (n.isEmpty() || u.isEmpty()) { toast("请填写名称和地址"); return@setOnClickListener }
            if (!u.startsWith("https://") && !u.startsWith("http://")) { toast("地址需以 https:// 或 http:// 开头"); return@setOnClickListener }
            val s = prefs.servers.toMutableList()
            s.removeAll { it.first == n }
            s.add(n to u.trimEnd('/'))
            prefs.servers = s
            etName.text = null
            etUrl.text = null
            render()
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("服务器设置")
            .setView(view)
            .setPositiveButton("关闭", null)
            .show()
        render()
    }

    /** 编辑指定序号的服务器（编辑界面内含删除） */
    private fun editServer(idx: Int) {
        val servers = prefs.servers
        if (idx !in servers.indices) return
        val (on, ou) = servers[idx]
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(24, 20, 24, 0)
        }
        val etN = android.widget.EditText(this).apply {
            hint = "名称（如 家里AidLux）"
            setText(on)
        }
        val etU = android.widget.EditText(this).apply {
            hint = "地址（https://ip:8443）"
            setText(ou)
            inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI
        }
        val del = android.widget.TextView(this).apply {
            text = "删除此服务器"
            textSize = 14f
            gravity = android.view.Gravity.CENTER
            setTextColor(0xFFDC2626.toInt())
            setPadding(0, 24, 0, 8)
            setOnClickListener {
                val ss = prefs.servers.toMutableList()
                if (idx in ss.indices) ss.removeAt(idx)
                prefs.servers = ss
                showSettingsDialog()
            }
        }
        box.addView(etN)
        box.addView(etU)
        box.addView(del)
        MaterialAlertDialogBuilder(this)
            .setTitle("编辑服务器")
            .setView(box)
            .setPositiveButton("保存") { _, _ ->
                val n = etN.text.toString().trim()
                val u = etU.text.toString().trim()
                if (n.isEmpty() || u.isEmpty()) { toast("名称和地址不能为空"); return@setPositiveButton }
                if (!u.startsWith("https://") && !u.startsWith("http://")) { toast("地址需以 https:// 或 http:// 开头"); return@setPositiveButton }
                val ss = prefs.servers.toMutableList()
                if (idx !in ss.indices) return@setPositiveButton
                ss[idx] = n to u.trimEnd('/')
                prefs.servers = ss
                showSettingsDialog()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showAboutDialog() {
        val v = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "" }
        MaterialAlertDialogBuilder(this)
            .setTitle("关于 MemoVault")
            .setMessage("MemoVault 密码本 & 备忘录\n版本 v$v\n\n©️ Jason Liang\n联系电话：18816703105")
            .setPositiveButton("确定", null)
            .show()
    }

    // ---------------- 检查更新（服务器推送） ----------------

    private fun currentVersionCode(): Int = try {
        packageManager.getPackageInfo(packageName, 0).versionCode
    } catch (e: Exception) {
        1
    }

    /** @param silent 静默检查：有新版本才提示，无新版不打扰 */
    private fun checkUpdate(silent: Boolean) {
        lifecycleScope.launch {
            val info = withContext(Dispatchers.IO) {
                runCatching { ApiClient.api().appVersion() }.getOrNull()
            }
            if (info == null || !info.ok) {
                if (!silent) toast("检查更新失败，请确认服务器可达")
                return@launch
            }
            if (info.versionCode <= currentVersionCode()) {
                if (!silent) toast("已是最新版本 v${info.versionName.ifEmpty { "1.2.0" }}")
                return@launch
            }
            MaterialAlertDialogBuilder(this@HomeActivity)
                .setTitle("发现新版本 v${info.versionName}")
                .setMessage(
                    info.msg.ifEmpty { "服务器已发布新版本，建议更新。" } +
                            "\n\n点「立即更新」会自动下载，完成后弹出系统安装器确认安装。" +
                            "\n若未弹出安装界面，请到手机「下载」文件夹点击 MemoVault_更新包.apk 手动安装。"
                )
                .setPositiveButton("立即更新") { _, _ -> downloadAndInstall(info.url) }
                .setNegativeButton("以后再说", null)
                .show()
        }
    }

    private fun downloadAndInstall(url: String) {
        val dlg = MaterialAlertDialogBuilder(this)
            .setTitle("正在下载更新")
            .setMessage("请稍候，正在从服务器下载新版本…")
            .setCancelable(false)
            .show()
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val full = ApiClient.prefs.baseUrl.trimEnd('/') + url
                    val req = okhttp3.Request.Builder().url(full).build()
                    val resp = ApiClient.httpClient().newCall(req).execute()
                    if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                    val total = resp.body?.contentLength() ?: -1L
                    val apk = File(cacheDir, "memovault_update.apk")
                    resp.body?.byteStream()?.use { ins ->
                        apk.outputStream().use { outs -> ins.copyTo(outs) }
                    }
                    Triple(apk, total, if (apk.exists()) apk.length() else 0L)
                }.getOrNull()
            }
            dlg.dismiss()
            if (result == null) { toast("下载失败，请检查网络后重试"); return@launch }
            val (file, total, size) = result
            if (!file.exists() || size <= 0 || (total > 0 && size != total)) {
                toast("下载不完整（${size}/$total 字节），请重试")
                return@launch
            }
            toast("下载完成，准备安装…")
            installApk(file)
        }
    }

    private fun installApk(file: File) {
        // Android 8+ 要求"允许安装未知应用"权限，未授权时系统会静默拦截安装
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            MaterialAlertDialogBuilder(this)
                .setTitle("需要安装权限")
                .setMessage("系统要求先允许「安装未知应用」，才能安装 MemoVault 更新。是否现在去开启？")
                .setPositiveButton("去开启") { _, _ ->
                    runCatching {
                        startActivity(
                            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
                        )
                    }
                }
                .setNegativeButton("取消", null)
                .show()
            return
        }
        // 先存一份到公共「下载」目录（Android 10+），供系统安装器/手动兜底使用
        val publicUri = saveApkToDownloads(file)
        // 主通道：直接拉起系统安装器，用户确认即完成安装（绝大多数机型最可靠）
        val primary = publicUri ?: FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        if (openApkFile(primary)) {
            toast("已打开系统安装器，请确认安装")
            return
        }
        // 备选通道：系统安装会话（无 UI，部分 ROM 支持）
        installViaPackageInstaller(file, publicUri)
    }

    /** 备选安装通道：PackageInstaller 无界面会话 + 超时/失败兜底 */
    private fun installViaPackageInstaller(file: File, publicUri: Uri?) {
        var done = false
        var timeout: kotlinx.coroutines.Job? = null
        try {
            val installer = packageManager.packageInstaller
            val params = android.content.pm.PackageInstaller.SessionParams(
                android.content.pm.PackageInstaller.SessionParams.MODE_FULL_INSTALL
            )
            val sessionId = installer.createSession(params)
            val session = installer.openSession(sessionId)

            val dlg = MaterialAlertDialogBuilder(this)
                .setTitle("正在安装更新")
                .setMessage("正在写入安装包…")
                .setCancelable(false)
                .show()

            val cb = object : android.content.pm.PackageInstaller.SessionCallback() {
                override fun onCreated(sid: Int) {}
                override fun onBadgingChanged(sid: Int) {}
                override fun onActiveChanged(sid: Int, active: Boolean) {}
                override fun onProgressChanged(sid: Int, progress: Float) {
                    runOnUiThread {
                        dlg.setMessage("正在安装… ${progress.toInt()}%")
                    }
                }
                override fun onFinished(sid: Int, success: Boolean) {
                    runOnUiThread {
                        if (done) return@runOnUiThread
                        done = true
                        timeout?.cancel()
                        if (dlg.isShowing) dlg.dismiss()
                        installer.unregisterSessionCallback(this)
                        if (success) {
                            toast("安装成功，新版已就绪")
                        } else {
                            showManualInstall(publicUri, file, "系统未能自动安装，可能被系统安全机制拦截")
                        }
                    }
                }
            }
            installer.registerSessionCallback(cb)

            timeout = lifecycleScope.launch {
                kotlinx.coroutines.delay(8000)
                runOnUiThread {
                    if (done) return@runOnUiThread
                    done = true
                    if (dlg.isShowing) dlg.dismiss()
                    installer.unregisterSessionCallback(cb)
                    showManualInstall(publicUri, file, "自动安装长时间无响应，可能被系统安全机制拦截")
                }
            }

            lifecycleScope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        val out = session.openWrite("base.apk", 0, file.length())
                        file.inputStream().use { ins -> ins.copyTo(out) }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) session.fsync(out)
                        out.close()
                        val si = android.app.PendingIntent.getBroadcast(
                            this@HomeActivity, 1,
                            Intent("com.memovault.app.INSTALL_DONE"),
                            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
                        ).intentSender
                        session.commit(si)
                        true
                    }.getOrElse {
                        runOnUiThread {
                            if (dlg.isShowing) dlg.dismiss()
                            installer.unregisterSessionCallback(cb)
                        }
                        false
                    }
                }
                if (!ok) {
                    if (!done) {
                        done = true
                        timeout?.cancel()
                        showManualInstall(publicUri, file, "安装包写入失败")
                    }
                }
            }
        } catch (e: Exception) {
            if (!done) {
                done = true
                timeout?.cancel()
                showManualInstall(publicUri, file, "启动安装失败：" + e.message)
            }
        }
    }

    /** 把 APK 存到公共「下载」目录（Android 10+ 用 MediaStore），失败返回 null */
    private fun saveApkToDownloads(file: File): Uri? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Downloads.DISPLAY_NAME, "MemoVault_更新包.apk")
                    put(android.provider.MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive")
                    put(android.provider.MediaStore.Downloads.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS)
                }
                val u = contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return null
                contentResolver.openOutputStream(u)?.use { o ->
                    file.inputStream().use { ins -> ins.copyTo(o) }
                } ?: return null
                u
            } else null
        } catch (e: Exception) {
            null
        }
    }

    /** 自动安装失败/无响应时，引导用户手动安装 */
    private fun showManualInstall(uri: Uri?, file: File, reason: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle("自动安装未完成")
            .setMessage("$reason\n\n更新包已下载。点击下方按钮用系统安装器安装；也可到手机「下载」目录找到 MemoVault_更新包.apk 手动点击安装。")
            .setPositiveButton("打开安装包") { _, _ ->
                if (!openApkFile(uri)) {
                    openApkFile(FileProvider.getUriForFile(this, "$packageName.fileprovider", file))
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun openApkFile(uri: Uri?): Boolean {
        if (uri == null) return false
        return try {
            startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
