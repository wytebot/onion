package com.dfox.onion.account

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Tiny blocking HTTP helper (call from Dispatchers.IO). */
object Http {
    class Reply(val code: Int, val body: String) {
        val ok get() = code in 200..299
        fun json(): JSONObject? = runCatching { JSONObject(body) }.getOrNull()
    }

    private fun call(url: String, method: String, body: String?, contentType: String?, bearer: String?): Reply {
        val c = URL(url).openConnection() as HttpURLConnection
        return try {
            c.requestMethod = method; c.connectTimeout = 15_000; c.readTimeout = 20_000
            c.setRequestProperty("Accept", "application/json")
            if (bearer != null) c.setRequestProperty("Authorization", "Bearer $bearer")
            if (body != null) { c.doOutput = true; c.setRequestProperty("Content-Type", contentType ?: "application/json"); c.outputStream.use { it.write(body.toByteArray()) } }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            Reply(code, text)
        } catch (t: Throwable) { Reply(-1, t.message ?: "network error") } finally { c.disconnect() }
    }

    fun get(url: String, bearer: String? = null) = call(url, "GET", null, null, bearer)
    fun postJson(url: String, json: JSONObject, bearer: String? = null) = call(url, "POST", json.toString(), "application/json", bearer)
    fun postForm(url: String, form: Map<String, String>) =
        call(url, "POST", form.entries.joinToString("&") { "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}" }, "application/x-www-form-urlencoded", null)
}
