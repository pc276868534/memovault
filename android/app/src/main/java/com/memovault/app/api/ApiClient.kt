package com.memovault.app.api

import com.memovault.app.data.Prefs
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.net.URLEncoder
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

object ApiClient {

    lateinit var prefs: Prefs

    @Volatile
    var csrf: String = ""

    @Volatile
    var currentUsername: String = ""

    // Flask session cookie（持久化，重启 APP 后自动恢复登录态）
    @Volatile
    var sessionCookieValue: String = ""
        private set

    fun restoreSession() {
        csrf = prefs.csrf
        currentUsername = prefs.username
        sessionCookieValue = prefs.sessionCookie
    }

    fun setSession(setCookieHeader: String?, newCsrf: String, username: String) {
        val match = setCookieHeader?.substringBefore(";")?.trim()
        if (match != null && match.startsWith("session=")) {
            sessionCookieValue = match.removePrefix("session=")
        }
        csrf = newCsrf
        currentUsername = username
        prefs.sessionCookie = sessionCookieValue
        prefs.csrf = newCsrf
        prefs.username = username
    }

    fun clearSession() {
        csrf = ""
        sessionCookieValue = ""
        currentUsername = ""
        prefs.clearAuth()
    }

    private val trustAllManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
    }

    private val sslContext: SSLContext = SSLContext.getInstance("TLS").apply {
        init(null, arrayOf<TrustManager>(trustAllManager), SecureRandom())
    }

    /** 统一处理：附带 session cookie + 捕获响应中的新 session cookie */
    private val cookieInterceptor = Interceptor { chain ->
        val req = chain.request()
        val builder = req.newBuilder()
        if (sessionCookieValue.isNotEmpty()) {
            builder.header("Cookie", "session=" + sessionCookieValue)
        }
        val resp = chain.proceed(builder.build())
        val setCookie = resp.headers("Set-Cookie").firstOrNull { it.startsWith("session=") }
        if (setCookie != null) {
            val v = setCookie.removePrefix("session=").substringBefore(";").trim()
            if (v.isNotEmpty() && v != sessionCookieValue) {
                sessionCookieValue = v
                prefs.sessionCookie = v
            }
        }
        resp
    }

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .sslSocketFactory(sslContext.socketFactory, trustAllManager)
            .hostnameVerifier(HostnameVerifier { _, _ -> true })  // 自签证书，见 README 安全说明
            .addInterceptor(cookieInterceptor)
            .build()
    }

    private val baseUrl: String
        get() = prefs.baseUrl.trimEnd('/') + "/"

    /** 供登出等场景复用（已内置证书信任与 cookie 拦截器） */
    fun httpClient(): OkHttpClient = client

    fun api(): MemoVaultApi = Retrofit.Builder()
        .baseUrl(baseUrl)
        .client(client)
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(MemoVaultApi::class.java)

    /** 探测服务器是否可达（短超时，用于离线判定） */
    fun isReachable(timeoutMs: Long = 5000): Boolean {
        return try {
            val url = prefs.baseUrl.trimEnd('/') + "/login"
            val req = Request.Builder().url(url).head().build()
            val probe = client.newBuilder()
                .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .build()
            probe.newCall(req).execute().use { it.code in 200..499 }
        } catch (e: Exception) {
            false
        }
    }

    fun fetchLoginCsrf(): String? {
        val url = prefs.baseUrl.trimEnd('/') + "/login"
        client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            val html = resp.body?.string() ?: return null
            val m = Regex("""name="_csrf"[^>]*value="([^"]+)"""").find(html)
            return m?.groupValues?.get(1)
        }
    }

    fun fetchAppCsrf(): String? {
        val url = prefs.baseUrl.trimEnd('/') + "/app"
        client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            val html = resp.body?.string() ?: return null
            val m = Regex("""<meta name="csrf" content="([0-9a-f]+)"""").find(html)
            return m?.groupValues?.get(1)
        }
    }

    /** 登录：表单 POST；返回 (是否成功, 提示) */
    fun doLogin(username: String, password: String, remember: Boolean): Pair<Boolean, String> {
        val csrfToken = fetchLoginCsrf() ?: return false to "无法连接服务器或获取登录页"
        val body = StringBuilder()
            .append("username=").append(URLEncoder.encode(username, "UTF-8"))
            .append("&password=").append(URLEncoder.encode(password, "UTF-8"))
            .append("&_csrf=").append(URLEncoder.encode(csrfToken, "UTF-8"))
            .append("&remember=").append(if (remember) "1" else "0")
        val url = prefs.baseUrl.trimEnd('/') + "/login"
        val req = Request.Builder().url(url)
            .header("Content-Type", "application/x-www-form-urlencoded")
            .header("X-CSRF-Token", csrfToken)
            .post(body.toString().toRequestBody("application/x-www-form-urlencoded"))
            .build()
        client.newCall(req).execute().use { resp ->
            val text = resp.body?.string() ?: ""
            if (!resp.isSuccessful) {
                return false to (extractMsg(text) ?: "登录失败")
            }
            val setCookie = resp.headers("Set-Cookie").firstOrNull { it.startsWith("session=") }
            val newCsrf = fetchAppCsrf()
            setSession(setCookie, newCsrf ?: csrfToken, username)
            return true to (extractMsg(text) ?: "登录成功")
        }
    }

    private fun extractMsg(text: String): String? {
        if (text.isEmpty()) return null
        return try {
            val j = org.json.JSONObject(text)
            j.optString("msg")
        } catch (e: Exception) { null }
    }

    private fun String.toRequestBody(mediaType: String): RequestBody =
        RequestBody.create(mediaType.toMediaType(), this)
}
