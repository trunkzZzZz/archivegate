package de.archivegate.browser

import kotlinx.coroutines.suspendCancellableCoroutine
import org.mozilla.geckoview.GeckoResult
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Wartet auf ein GeckoResult (Ergebnis kommt auf dem Thread, der es abgeschlossen hat). */
suspend fun <T> GeckoResult<T>.await(): T? = suspendCancellableCoroutine { cont ->
    accept(
        { value -> if (cont.isActive) cont.resume(value) },
        { error -> if (cont.isActive) cont.resumeWithException(error ?: IllegalStateException("GeckoResult fehlgeschlagen")) },
    )
}
