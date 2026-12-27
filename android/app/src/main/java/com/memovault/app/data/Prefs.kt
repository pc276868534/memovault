package com.memovault.app.data

import android.content.Context

/** 本地偏好：服务器地址、登录态、Cookie 持久化 */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("memovault", Context.MODE_PRIVATE)

    var baseUrl: String
        get() = sp.getString("base_url", "https://192.168.0.10:8443")!!
        set(v) = sp.edit().putString("base_url", v.trimEnd('/')).apply()

    var username: String
        get() = sp.getString("username", "")!!
        set(v) = sp.edit().putString("username", v).apply()

    var rememberUserName: Boolean
        get() = sp.getBoolean("remember_user_name", false)
        set(v) = sp.edit().putBoolean("remember_user_name", v).apply()

    var csrf: String
        get() = sp.getString("csrf", "")!!
        set(v) = sp.edit().putString("csrf", v).apply()

    /** 持久化 Cookie（session 值），登录后写入、登出清空 */
    var sessionCookie: String
        get() = sp.getString("session_cookie", "")!!
        set(v) = sp.edit().putString("session_cookie", v).apply()

    /** 多服务器配置：名称 -> 地址。以 JSON 数组 [{name,url}] 持久化 */
    var servers: List<Pair<String, String>>
        get() {
            val raw = sp.getString("servers", "") ?: ""
            if (raw.isBlank()) return emptyList()
            return try {
                val arr = org.json.JSONArray(raw)
                (0 until arr.length()).mapNotNull { i ->
                    val o = arr.optJSONObject(i) ?: return@mapNotNull null
                    val n = o.optString("name") ?: return@mapNotNull null
                    val u = o.optString("url") ?: return@mapNotNull null
                    if (n.isBlank() || u.isBlank()) null else n to u
                }
            } catch (e: Exception) {
                emptyList()
            }
        }
        set(v) {
            val arr = org.json.JSONArray()
            v.forEach { (n, u) ->
                arr.put(org.json.JSONObject().put("name", n).put("url", u))
            }
            sp.edit().putString("servers", arr.toString()).apply()
        }

    fun clearAuth() {
        sp.edit().remove("csrf").remove("session_cookie").apply()
    }
}
