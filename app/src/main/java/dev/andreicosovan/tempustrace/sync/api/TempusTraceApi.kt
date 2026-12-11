package dev.andreicosovan.tempustrace.sync.api

import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Query

interface TempusTraceApi {
    @POST("auth/google")
    suspend fun signInWithGoogle(@Body body: GoogleAuthRequest): AuthResponse

    @POST("auth/logout")
    suspend fun logout(@Body body: LogoutRequest): Response<ResponseBody>

    @DELETE("account")
    suspend fun deleteAccount(): Response<ResponseBody>

    @GET("sync")
    suspend fun pull(
        @Query("since") since: Long,
        @Query("limit") limit: Int
    ): SyncPullResponse

    @POST("sync")
    suspend fun push(@Body body: SyncPushRequest): Response<SyncPushResponse>
}
