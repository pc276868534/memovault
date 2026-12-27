package com.memovault.app.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 指纹登录凭据加密存储：
 * 登录凭据（服务器地址/用户名/密码）用 Android Keystore 的 AES/GCM 密钥加密，
 * 密钥绑定指纹（userAuthenticationRequired），解锁/验证指纹后才能解密。
 */
object BiometricHelper {

    private const val KEY_ALIAS = "memovault_biometric_key"
    private const val PREFS = "memovault_biometric"
    private const val TAG = "BiometricHelper"

    /** 是否已保存指纹凭据（决定登录页是否显示"指纹登录"按钮） */
    fun hasCredential(context: Context): Boolean {
        val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return sp.getString("ct", null) != null
    }

    /** 密码登录成功后保存凭据（仅在用户勾选"记住我"时调用） */
    fun saveCredential(context: Context, json: String): Boolean {
        return try {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (!ks.containsAlias(KEY_ALIAS)) {
                val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
                kg.init(
                    KeyGenParameterSpec.Builder(
                        KEY_ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                    )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setUserAuthenticationRequired(true)
                        .setInvalidatedByBiometricEnrollment(true)
                        .build()
                )
                kg.generateKey()
            }
            val key = ks.getKey(KEY_ALIAS, null) as SecretKey
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val ct = cipher.doFinal(json.toByteArray(Charsets.UTF_8))
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("iv", Base64.encodeToString(iv, Base64.NO_WRAP))
                .putString("ct", Base64.encodeToString(ct, Base64.NO_WRAP))
                .apply()
            true
        } catch (e: Exception) {
            android.util.Log.e(TAG, "saveCredential failed", e)
            false
        }
    }

    /** 指纹验证成功后读取凭据（JSON 字符串），无凭据或解密失败返回 null */
    fun loadCredential(context: Context): String? {
        return try {
            val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val ivB64 = sp.getString("iv", null) ?: return null
            val ctB64 = sp.getString("ct", null) ?: return null
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (!ks.containsAlias(KEY_ALIAS)) return null
            val key = ks.getKey(KEY_ALIAS, null) as SecretKey
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE, key,
                GCMParameterSpec(128, Base64.decode(ivB64, Base64.NO_WRAP))
            )
            val pt = cipher.doFinal(Base64.decode(ctB64, Base64.NO_WRAP))
            String(pt, Charsets.UTF_8)
        } catch (e: Exception) {
            // 指纹登记变更/密钥失效等都会导致解密失败
            android.util.Log.e(TAG, "loadCredential failed", e)
            null
        }
    }

    /** 清除保存的凭据与密钥（登出或用户关闭指纹登录时） */
    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
        try {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (ks.containsAlias(KEY_ALIAS)) ks.deleteEntry(KEY_ALIAS)
        } catch (e: Exception) {
            android.util.Log.e(TAG, "clear failed", e)
        }
    }
}
