package de.archivegate.core.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * User-Agent nach der Wikimedia-User-Agent-Policy: Name/Version plus Kontakt-URL des Projekts.
 * Ohne Kontakt antwortet Wikimedia Apps mit HTTP 403 ("Too many requests").
 * Enthält keine Geräte- oder Personendaten.
 */
object UserAgent {
    fun build(version: String, contactUrl: String?): String =
        if (contactUrl.isNullOrBlank()) "ArchiveGate/$version" else "ArchiveGate/$version (+$contactUrl)"
}

/** Setzt den User-Agent für alle Requests eines Clients (sofern nicht explizit gesetzt). */
class UserAgentInterceptor(private val userAgent: String) : okhttp3.Interceptor {
    override fun intercept(chain: okhttp3.Interceptor.Chain): Response {
        val request = chain.request()
        return chain.proceed(
            if (request.header("User-Agent") != null) request
            else request.newBuilder().header("User-Agent", userAgent).build(),
        )
    }
}

/** Führt den Call aus und bricht ihn ab, wenn die Coroutine abgebrochen wird. */
suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { runCatching { cancel() } }
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) = cont.resume(response)
        override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
    })
}

class HttpStatusException(val code: Int, url: String, detail: String = "") :
    IOException("HTTP $code für $url" + if (detail.isNotBlank()) " – $detail" else "")

/** GET mit begrenzter Body-Größe; wirft bei Nicht-2xx. */
suspend fun OkHttpClient.getText(
    url: String,
    maxBytes: Long = 2L * 1024 * 1024,
    headers: Map<String, String> = emptyMap(),
): String {
    val request = Request.Builder().url(url).apply {
        headers.forEach { (k, v) -> header(k, v) }
    }.build()
    return newCall(request).await().use { response ->
        if (!response.isSuccessful) {
            val detail = withContext(Dispatchers.IO) { response.peekBody(16 * 1024).string() }
                .replace(Regex("(?is)<(style|script|head)[^>]*>.*?</\\1>"), " ")
                .replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
                .take(400)
            throw HttpStatusException(response.code, url, detail)
        }
        withContext(Dispatchers.IO) { response.peekBody(maxBytes).string() }
    }
}
