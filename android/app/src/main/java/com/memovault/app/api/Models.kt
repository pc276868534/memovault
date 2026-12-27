package com.memovault.app.api

import com.google.gson.annotations.SerializedName

// ---------- 通用响应 ----------
data class BaseResp(
    @SerializedName("ok") val ok: Boolean = false,
    @SerializedName("msg") val msg: String? = null
)

// ---------- 账号 ----------
data class Account(
    @SerializedName("u") val u: String = "",
    @SerializedName("p") val p: String = "",
    @SerializedName("is_public") val isPublic: Int = 0,
    @SerializedName("user_id") val userId: Int = 0
)

data class Credential(
    @SerializedName("id") val id: Long = 0,
    @SerializedName("name") val name: String = "",
    @SerializedName("website") val website: String = "",
    @SerializedName("category") val category: String = "",
    @SerializedName("is_public") val isPublic: Int = 0,
    @SerializedName("accounts") val accounts: List<Account> = emptyList(),
    @SerializedName("note") val note: String = "",
    @SerializedName("created_at") val createdAt: String? = null,
    @SerializedName("updated_at") val updatedAt: String? = null
)

data class CredListResp(
    @SerializedName("ok") val ok: Boolean = false,
    @SerializedName("credentials") val credentials: List<Credential> = emptyList()
)

data class CredSaveBody(
    @SerializedName("name") val name: String,
    @SerializedName("website") val website: String,
    @SerializedName("category") val category: String,
    @SerializedName("accounts") val accounts: List<Account>,
    @SerializedName("note") val note: String
)

// ---------- 备忘 ----------
data class Memo(
    @SerializedName("id") val id: Long = 0,
    @SerializedName("title") val title: String = "",
    @SerializedName("content") val content: String = "",
    @SerializedName("folder_id") val folderId: Long? = null,
    @SerializedName("folder_name") val folderName: String? = null,
    @SerializedName("locked") val locked: Int = 0,
    @SerializedName("created_at") val createdAt: String? = null,
    @SerializedName("updated_at") val updatedAt: String? = null
)

data class MemoListResp(
    @SerializedName("ok") val ok: Boolean = false,
    @SerializedName("memos") val memos: List<Memo> = emptyList()
)

data class MemoSaveBody(
    @SerializedName("title") val title: String,
    @SerializedName("content") val content: String,
    @SerializedName("folder_id") val folderId: Long?,
    @SerializedName("password") val password: String? = null,
    @SerializedName("clear_password") val clearPassword: Boolean? = null
)

// ---------- 文件夹 ----------
data class MemoUnlockResp(
    @SerializedName("ok") val ok: Boolean = false,
    @SerializedName("memo") val memo: Memo? = null,
    @SerializedName("msg") val msg: String? = null
)

data class Folder(
    @SerializedName("id") val id: Long = 0,
    @SerializedName("name") val name: String = ""
)

data class FolderListResp(
    @SerializedName("ok") val ok: Boolean = false,
    @SerializedName("folders") val folders: List<Folder> = emptyList()
)

// ---------- 用户管理 ----------
data class User(
    @SerializedName("id") val id: Long = 0,
    @SerializedName("username") val username: String = "",
    @SerializedName("is_admin") val isAdmin: Int = 0,
    @SerializedName("created_at") val createdAt: String? = null
)

data class UserListResp(
    @SerializedName("ok") val ok: Boolean = false,
    @SerializedName("users") val users: List<User> = emptyList()
)

data class UserAddBody(
    @SerializedName("username") val username: String,
    @SerializedName("password") val password: String,
    @SerializedName("is_admin") val isAdmin: Int
)

data class ResetPwdBody(
    @SerializedName("password") val password: String
)

// ---------- APP 版本（更新推送） ----------
data class AppVersion(
    @SerializedName("ok") val ok: Boolean = false,
    @SerializedName("version_code") val versionCode: Int = 0,
    @SerializedName("version_name") val versionName: String = "",
    @SerializedName("url") val url: String = "",
    @SerializedName("msg") val msg: String = ""
)
