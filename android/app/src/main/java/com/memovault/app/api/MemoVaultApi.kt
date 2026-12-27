package com.memovault.app.api

import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Streaming

/** MemoVault API 定义（全部写请求需带 X-CSRF-Token） */
interface MemoVaultApi {

    @GET("api/credentials")
    suspend fun credentials(@Query("q") q: String? = null): CredListResp

    @POST("api/credentials")
    suspend fun credAdd(@Header("X-CSRF-Token") csrf: String, @Body body: CredSaveBody): BaseResp

    @PUT("api/credentials/{id}")
    suspend fun credUpdate(
        @Header("X-CSRF-Token") csrf: String,
        @Path("id") id: Long,
        @Body body: CredSaveBody
    ): BaseResp

    @DELETE("api/credentials/{id}")
    suspend fun credDelete(@Header("X-CSRF-Token") csrf: String, @Path("id") id: Long): BaseResp

    // ---------- 备忘 ----------
    @GET("api/memos")
    suspend fun memos(@Query("folder") folder: Long? = null, @Query("q") q: String? = null): MemoListResp

    @GET("api/folders")
    suspend fun folders(): FolderListResp

    @POST("api/folders")
    suspend fun folderAdd(@Header("X-CSRF-Token") csrf: String, @Body body: Map<String, String>): BaseResp

    @DELETE("api/folders/{id}")
    suspend fun folderDel(@Header("X-CSRF-Token") csrf: String, @Path("id") id: Long): BaseResp

    @POST("api/memos")
    suspend fun memoAdd(@Header("X-CSRF-Token") csrf: String, @Body body: MemoSaveBody): BaseResp

    @PUT("api/memos/{id}")
    suspend fun memoUpdate(
        @Header("X-CSRF-Token") csrf: String,
        @Path("id") id: Long,
        @Body body: MemoSaveBody
    ): BaseResp

    @DELETE("api/memos/{id}")
    suspend fun memoDelete(@Header("X-CSRF-Token") csrf: String, @Path("id") id: Long): BaseResp

    @POST("api/memos/{id}/unlock")
    suspend fun memoUnlock(
        @Header("X-CSRF-Token") csrf: String,
        @Path("id") id: Long,
        @Body body: Map<String, String>
    ): MemoUnlockResp

    // ---------- 用户管理 ----------
    @GET("api/users")
    suspend fun users(): UserListResp

    @POST("api/users")
    suspend fun userAdd(@Header("X-CSRF-Token") csrf: String, @Body body: UserAddBody): BaseResp

    @DELETE("api/users/{id}")
    suspend fun userDel(@Header("X-CSRF-Token") csrf: String, @Path("id") id: Long): BaseResp

    @POST("api/users/{id}/password")
    suspend fun userResetPwd(
        @Header("X-CSRF-Token") csrf: String,
        @Path("id") id: Long,
        @Body body: ResetPwdBody
    ): BaseResp

    // ---------- 管理后台导出（加密 zip） ----------
    @Streaming
    @POST("api/admin/export/excel")
    suspend fun exportExcel(
        @Header("X-CSRF-Token") csrf: String,
        @Body body: Map<String, String>
    ): Response<ResponseBody>

    // ---------- 版本检查（APP 更新推送） ----------
    @GET("api/app/version")
    suspend fun appVersion(): AppVersion
}
