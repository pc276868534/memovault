package com.memovault.app.ui

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.lifecycle.lifecycleScope
import com.memovault.app.api.ApiClient
import com.memovault.app.data.OfflineCache
import com.memovault.app.data.Prefs
import com.memovault.app.databinding.ActivityLoginBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LoginActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLoginBinding
    private lateinit var prefs: Prefs

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = Prefs(this)
        ApiClient.prefs = prefs
        // 密码本安全策略：每次启动必须重新登录，清掉上次会话
        ApiClient.clearSession()

        binding.etServer.setText(prefs.baseUrl)
        binding.etUsername.setText(prefs.username)
        binding.cbRememberUserName.isChecked = prefs.rememberUserName

        binding.btnLogin.setOnClickListener {
            doLogin(binding.etUsername.text.toString().trim(), binding.etPassword.text.toString())
        }
        binding.serverLayout.setEndIconOnClickListener { showServerPicker() }
        checkServer()
    }

    /** 服务器下拉选择：从已配置列表中选择，自动填入地址 */
    private fun showServerPicker() {
        val servers = prefs.servers
        if (servers.isEmpty()) {
            toast("尚未配置服务器，登录后可在右上角「服务器设置」中添加")
            return
        }
        val names = servers.map { (n, u) -> if (n.isBlank() || n == u) u else "$n（$u）" }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle("选择服务器")
            .setItems(names) { _, w -> binding.etServer.setText(servers[w].second) }
            .show()
    }

    /** 探测服务器；不可达且有离线缓存时显示"查看离线缓存"入口 */
    private fun checkServer() {
        lifecycleScope.launch {
            val reachable = withContext(Dispatchers.IO) {
                runCatching { ApiClient.isReachable() }.getOrDefault(false)
            }
            if (!reachable && OfflineCache.hasCache(this@LoginActivity)) {
                binding.offlineBox.visibility = android.view.View.VISIBLE
            }
        }
    }

    /** 密码登录（remember 固定 false：不做免登录）。服务器不可达时，走本地离线密码验证 */
    private fun doLogin(username: String, password: String) {
        val server = binding.etServer.text.toString().trim()
        if (server.isEmpty() || username.isEmpty() || password.isEmpty()) {
            toast("请填写服务器地址、用户名和密码")
            return
        }
        if (!server.startsWith("https://") && !server.startsWith("http://")) {
            toast("服务器地址需以 https:// 或 http:// 开头")
            return
        }
        prefs.baseUrl = server
        OfflineCache.currentServer = server
        prefs.rememberUserName = binding.cbRememberUserName.isChecked
        if (binding.cbRememberUserName.isChecked) {
            prefs.username = username
        }
        binding.btnLogin.isEnabled = false
        binding.btnLogin.text = "登录中…"

        lifecycleScope.launch {
            var netErr: Throwable? = null
            val (ok, msg) = withContext(Dispatchers.IO) {
                runCatching {
                    ApiClient.doLogin(username, password, remember = false)
                }.getOrElse { e ->
                    netErr = e
                    false to ("网络错误: ${e.toString()}")
                }
            }
            binding.btnLogin.isEnabled = true
            binding.btnLogin.text = "登 录"
            if (ok) {
                // 记录离线验证哈希 + 自动把本次登录的服务器加入列表
                withContext(Dispatchers.IO) {
                    OfflineCache.setPwdHash(this@LoginActivity, username, password)
                    val s = prefs.servers.toMutableList()
                    if (s.none { it.second == prefs.baseUrl }) {
                        s.add(prefs.baseUrl to prefs.baseUrl)
                        prefs.servers = s
                    }
                }
                toast("登录成功")
                goHome()
            } else if (netErr != null) {
                // 服务器不可达：只能用正确密码通过离线验证进入
                val offlineOk = withContext(Dispatchers.IO) {
                    OfflineCache.verifyOffline(this@LoginActivity, username, password)
                }
                if (offlineOk) {
                    OfflineCache.isOffline = true
                    toast("已离线登录（服务器不可达）")
                    goHome()
                } else {
                    toast("无法连接服务器，离线验证未通过或没有离线缓存")
                }
            } else {
                toast(msg.ifEmpty { "登录失败" })
            }
        }
    }

    private fun goHome() {
        startActivity(Intent(this, HomeActivity::class.java))
        finish()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
