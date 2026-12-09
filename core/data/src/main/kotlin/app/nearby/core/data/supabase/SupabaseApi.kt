package app.nearby.core.data.supabase

import okhttp3.RequestBody
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.*

/** Thin Retrofit surface over Supabase's REST endpoints. Bodies are raw so errors can be decoded uniformly. */
interface SupabaseApi {
    @POST("auth/v1/otp") suspend fun otp(@Body body: RequestBody): Response<ResponseBody>
    @POST("auth/v1/verify") suspend fun verify(@Body body: RequestBody): Response<ResponseBody>
    @POST("auth/v1/token") suspend fun token(@Query("grant_type") grantType: String, @Body body: RequestBody): Response<ResponseBody>
    @POST("auth/v1/logout") suspend fun logout(): Response<ResponseBody>

    @POST("rest/v1/rpc/{fn}") suspend fun rpc(@Path("fn") fn: String, @Body body: RequestBody): Response<ResponseBody>
    @GET("rest/v1/{table}") suspend fun select(@Path("table") table: String, @QueryMap query: Map<String, String>): Response<ResponseBody>
    @POST("rest/v1/{table}") suspend fun insert(
        @Path("table") table: String, @Body body: RequestBody,
        @Header("Prefer") prefer: String = "return=representation", @QueryMap query: Map<String, String> = emptyMap(),
    ): Response<ResponseBody>
    @PATCH("rest/v1/{table}") suspend fun update(
        @Path("table") table: String, @QueryMap filter: Map<String, String>, @Body body: RequestBody,
        @Header("Prefer") prefer: String = "return=minimal",
    ): Response<ResponseBody>
    @DELETE("rest/v1/{table}") suspend fun delete(@Path("table") table: String, @QueryMap filter: Map<String, String>): Response<ResponseBody>

    @PUT("storage/v1/object/{bucket}/{path}") suspend fun upload(
        @Path("bucket") bucket: String, @Path("path", encoded = true) path: String, @Body body: RequestBody,
        @Header("x-upsert") upsert: String = "true", @Header("cache-control") cache: String = "max-age=31536000",
    ): Response<ResponseBody>
    @POST("storage/v1/object/sign/{bucket}/{path}") suspend fun sign(
        @Path("bucket") bucket: String, @Path("path", encoded = true) path: String, @Body body: RequestBody,
    ): Response<ResponseBody>

    @POST("functions/v1/{name}") suspend fun function(@Path("name") name: String, @Body body: RequestBody): Response<ResponseBody>
}
