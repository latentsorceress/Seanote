package org.seanotes.app

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.FormBody
import okhttp3.MultipartBody
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import okio.source
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.IOException
import java.util.concurrent.TimeUnit

@Serializable data class Repo(val id: String, val name: String, val permission: String = "rw", val encrypted: Boolean = false, val type: String = "repo")
@Serializable data class Dirent(val type: String, val name: String, val id: String = "", val mtime: Long = 0, val size: Long = 0, @kotlinx.serialization.SerialName("parent_dir") val parentDir: String = "")
@Serializable private data class TokenResp(val token: String)
@Serializable private data class UploadResp(val name: String = "", val id: String = "")

class ApiException(val code: Int, msg: String) : IOException(msg)

/** Minimal Seafile web API (v2) client. */
class SeafileApi(server: String, private val token: String = "") {
    private val base = server.trim().trimEnd('/')
    private val json = Json { ignoreUnknownKeys = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS).build()

    private fun req(url: String) = Request.Builder().url(url).header("Authorization", "Token $token")

    private fun exec(r: Request): String = http.newCall(r).execute().use {
        val body = it.body?.string().orEmpty()
        if (!it.isSuccessful) throw ApiException(it.code, "HTTP ${it.code}: ${body.take(200)}")
        body
    }

    private fun apiUrl(path: String, vararg q: Pair<String, String>) =
        "$base$path".toHttpUrl().newBuilder().apply { q.forEach { (k, v) -> addQueryParameter(k, v) } }.build().toString()

    fun login(user: String, pass: String, otp: String = ""): String {
        val form = FormBody.Builder().add("username", user).add("password", pass).build()
        val b = Request.Builder().url("$base/api2/auth-token/").post(form)
        if (otp.isNotBlank()) b.header("X-SEAFILE-OTP", otp.trim())
        return json.decodeFromString<TokenResp>(exec(b.build())).token
    }

    fun repos(): List<Repo> =
        json.decodeFromString<List<Repo>>(exec(req("$base/api2/repos/").build()))
            .filter { !it.encrypted && it.permission == "rw" && (it.type == "repo" || it.type == "srepo") }

    /** Returns null if the folder does not exist. */
    fun listDir(repo: String, dir: String): List<Dirent>? = try {
        json.decodeFromString(exec(req(apiUrl("/api2/repos/$repo/dir/", "p" to dir)).build()))
    } catch (e: ApiException) { if (e.code == 404) null else throw e }

    /** Immediate subfolders of [dir]. Null if it doesn't exist. */
    fun listFolders(repo: String, dir: String): List<Dirent>? = try {
        json.decodeFromString<List<Dirent>>(exec(req(apiUrl("/api2/repos/$repo/dir/", "p" to dir, "t" to "d")).build())).filter { it.type == "dir" }
    } catch (e: ApiException) { if (e.code == 404) null else throw e }

    /** All files under [dir] in ONE request (Seafile's recursive listing). Null if the folder doesn't exist. */
    fun listFilesRecursive(repo: String, dir: String): List<Dirent>? = try {
        json.decodeFromString(exec(req(apiUrl("/api2/repos/$repo/dir/", "p" to dir, "t" to "f", "recursive" to "1")).build()))
    } catch (e: ApiException) { if (e.code == 404) null else throw e }

    fun mkdir(repo: String, dir: String) {
        val body = FormBody.Builder().add("operation", "mkdir").build()
        try { exec(req(apiUrl("/api2/repos/$repo/dir/", "p" to dir)).post(body).build()) }
        catch (e: ApiException) { if (e.code != 400 && e.code != 409) throw e }   // already exists
    }

    fun download(repo: String, path: String): String {
        val link = exec(req(apiUrl("/api2/repos/$repo/file/", "p" to path)).build()).trim().trim('"')
        return exec(Request.Builder().url(link).header("Authorization", "Token $token").build())
    }

    private fun execBytes(r: Request): ByteArray = http.newCall(r).execute().use {
        if (!it.isSuccessful) throw ApiException(it.code, "HTTP ${it.code}")
        it.body?.bytes() ?: ByteArray(0)
    }

    /** Fetch a URL; the token is only sent when it points at the Seafile server itself. */
    fun fetchBytes(url: String): ByteArray {
        val b = Request.Builder().url(url)
        if (token.isNotEmpty() && url.toHttpUrl().host == base.toHttpUrl().host) b.header("Authorization", "Token $token")
        return execBytes(b.build())
    }

    fun downloadBytes(repo: String, path: String): ByteArray {
        val link = exec(req(apiUrl("/api2/repos/$repo/file/", "p" to path)).build()).trim().trim('"')
        return fetchBytes(link)
    }

    /** Uploads (replacing any existing file) and returns the new object id. */
    fun upload(repo: String, dir: String, name: String, text: String): String =
        uploadBytes(repo, dir, name, text.toByteArray(), "text/markdown")

    fun uploadBytes(repo: String, dir: String, name: String, bytes: ByteArray, mime: String): String {
        val link = exec(req(apiUrl("/api2/repos/$repo/upload-link/", "p" to dir)).build()).trim().trim('"')
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("parent_dir", dir)
            .addFormDataPart("replace", "1")
            .addFormDataPart("file", name, bytes.toRequestBody(mime.toMediaTypeOrNull()))
            .build()
        val out = exec(Request.Builder().url("$link?ret-json=1").header("Authorization", "Token $token").post(body).build())
        return json.decodeFromString<List<UploadResp>>(out).firstOrNull()?.id.orEmpty()
    }

    /** Streams a file of any size to Seafile without holding it in memory. [length] < 0 means unknown. */
    fun uploadStream(repo: String, dir: String, name: String, mime: String, length: Long, open: () -> java.io.InputStream): String {
        val link = exec(req(apiUrl("/api2/repos/$repo/upload-link/", "p" to dir)).build()).trim().trim('"')
        val part = object : RequestBody() {
            override fun contentType() = mime.toMediaTypeOrNull()
            override fun contentLength() = length
            override fun writeTo(sink: BufferedSink) { open().source().use { sink.writeAll(it) } }
        }
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("parent_dir", dir)
            .addFormDataPart("replace", "0")   // never overwrite an existing attachment
            .addFormDataPart("file", name, part)
            .build()
        val out = exec(Request.Builder().url("$link?ret-json=1").header("Authorization", "Token $token").post(body).build())
        return json.decodeFromString<List<UploadResp>>(out).firstOrNull()?.id.orEmpty()
    }

    /** Downloads a file straight to disk (via a temp file, so a failed download never leaves a partial file behind). */
    fun downloadTo(repo: String, path: String, dest: java.io.File) {
        val link = exec(req(apiUrl("/api2/repos/$repo/file/", "p" to path)).build()).trim().trim('"')
        val b = Request.Builder().url(link)
        if (token.isNotEmpty() && link.toHttpUrl().host == base.toHttpUrl().host) b.header("Authorization", "Token $token")
        val tmp = java.io.File(dest.parentFile, dest.name + ".part")
        http.newCall(b.build()).execute().use { r ->
            if (!r.isSuccessful) throw ApiException(r.code, "HTTP ${r.code}")
            r.body!!.byteStream().use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
        }
        if (!tmp.renameTo(dest)) throw IOException("Couldn't save the downloaded file")
    }

    fun delete(repo: String, path: String) {
        try { exec(req(apiUrl("/api2/repos/$repo/file/", "p" to path)).delete().build()) }
        catch (e: ApiException) { if (e.code != 404) throw e }
    }
}
