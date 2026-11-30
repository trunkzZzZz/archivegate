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

/** Generischer User-Agent ohne Geräte- oder Personendaten. */
const val APP_USER_AGENT = "ArchiveGate/0.1 (Android; open-source client)"

/** Führt den Call aus und bricht ihn ab, wenn die Coroutine abgebrochen wird. */
suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { runCatching { cancel() } }
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) = cont.resume(response)
        override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
    })
}

class HttpStatusException(val code: Int, url: String) : IOException("HTTP $code für $url")

/** GET mit begrenzter Body-Größe; wirft bei Nicht-2xx. */
suspend fun OkHttpClient.getText(
    url: String,
    maxBytes: Long = 2L * 1024 * 1024,
    headers: Map<String, String> = emptyMap(),
): String {
    val request = Request.Builder().url(url).apply {
        header("User-Agent", APP_USER_AGENT)
        headers.forEach { (k, v) -> header(k, v) }
    }.build()
    return newCall(request).await().use { response ->
        if (!response.isSuccessful) throw HttpStatusException(response.code, url)
        withContext(Dispatchers.IO) { response.peekBody(maxBytes).string() }
    }
}
