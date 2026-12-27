package com.memovault.app.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.google.gson.Gson
import com.memovault.app.api.Credential
import com.memovault.app.api.Folder
import com.memovault.app.api.Memo
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 离线缓存：登录/加载成功后把密码本、备忘录加密保存在本机。
 * 服务器不可达时，输入正确密码通过本地哈希校验后，可离线查看（小字提示）。
 * 数据用 Android Keystore 的 AES-GCM 加密，密码只存不可逆哈希，明文不落盘。
 */
object OfflineCache {

    private const val ALIAS = "memovault_offline_key"

    /** 当前是否处于离线模式（全局） */
    @Volatile
    var isOffline = false

    /** 当前服务器地址（缓存按服务器隔离，互不覆盖） */
    @Volatile
    var currentServer: String = ""

    /** 按当前服务器 URL 哈希生成独立的缓存文件名 */
    private fun fileName(): String {
        val h = MessageDigest.getInstance("SHA-256")
            .digest(currentServer.toByteArray(Charsets.UTF_8))
            .take(8)
            .joinToString("") { "%02x".format(it) }
        return "memovault_${h}.bin"
    }

    data class CacheData(
        val user: String = "",
        val pwdHash: String = "",
        val ts: Long = 0L,
        val creds: List<Credential> = emptyList(),
        val memos: List<Memo> = emptyList(),
        val folders: List<Folder> = emptyList()
    )

    private fun pwdHashOf(user: String, pwd: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(("memovault::$user::$pwd").toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun getKey(context: Context): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (ks.containsAlias(ALIAS)) {
            return ks.getKey(ALIAS, null) as SecretKey
        }
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        kg.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return kg.generateKey()
    }

    fun save(context: Context, data: CacheData) {
        try {
            val key = getKey(context)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val payload = cipher.doFinal(Gson().toJson(data).toByteArray(Charsets.UTF_8))
            File(context.filesDir, fileName()).outputStream().use { out ->
                out.write(iv.size)
                out.write(iv)
                out.write(payload)
            }
        } catch (e: Exception) {
            // 缓存写入失败不影响主流程
        }
    }

    fun load(context: Context): CacheData? {
        return try {
            val file = File(context.filesDir, fileName())
            if (!file.exists()) return null
            val bytes = file.readBytes()
            if (bytes.size < 13) return null
            val ivLen = bytes[0].toInt()
            val iv = bytes.copyOfRange(1, 1 + ivLen)
            val ciphertext = bytes.copyOfRange(1 + ivLen, bytes.size)
            val key = getKey(context)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            val json = String(cipher.doFinal(ciphertext), Charsets.UTF_8)
            Gson().fromJson(json, CacheData::class.java)
        } catch (e: Exception) {
            null
        }
    }

    fun hasCache(context: Context): Boolean =
        try { File(context.filesDir, fileName()).exists() } catch (e: Exception) { false }

    fun clear(context: Context) {
        try { File(context.filesDir, fileName()).delete() } catch (e: Exception) {}
    }

    /** 登录成功后记录离线验证哈希（覆盖式更新，保留已有数据） */
    fun setPwdHash(context: Context, user: String, pwd: String) {
        val old = load(context)
        save(
            context,
            CacheData(
                user = user,
                pwdHash = pwdHashOf(user, pwd),
                ts = System.currentTimeMillis(),
                creds = old?.creds ?: emptyList(),
                memos = old?.memos ?: emptyList(),
                folders = old?.folders ?: emptyList()
            )
        )
    }

    /** 离线验证：用户名与缓存一致且密码哈希匹配（防时序攻击比较） */
    fun verifyOffline(context: Context, user: String, pwd: String): Boolean {
        val c = load(context) ?: return false
        if (c.user != user) return false
        if (c.pwdHash.isEmpty()) return false
        return MessageDigest.isEqual(
            c.pwdHash.toByteArray(Charsets.UTF_8),
            pwdHashOf(user, pwd).toByteArray(Charsets.UTF_8)
        )
    }

    /** 在线成功时增量更新缓存（只覆盖传入的非空部分） */
    fun update(
        context: Context,
        user: String,
        creds: List<Credential>? = null,
        memos: List<Memo>? = null,
        folders: List<Folder>? = null
    ) {
        val old = load(context)
        save(
            context,
            CacheData(
                user = user,
                pwdHash = old?.pwdHash ?: "",
                ts = System.currentTimeMillis(),
                creds = creds ?: old?.creds ?: emptyList(),
                memos = memos ?: old?.memos ?: emptyList(),
                folders = folders ?: old?.folders ?: emptyList()
            )
        )
    }
}
