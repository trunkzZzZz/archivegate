package de.archivegate.core.probe

import de.archivegate.core.block.BlockAssessment
import de.archivegate.core.domain.HostNormalizer
import de.archivegate.core.block.BlockDetector
import de.archivegate.core.block.DnsAnswer
import de.archivegate.core.block.HttpFailure
import de.archivegate.core.block.HttpObservation
import de.archivegate.core.net.NetworkClients
import de.archivegate.core.net.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import javax.inject.Inject
import javax.net.ssl.SSLException

data class ProbeResult(
    val host: String,
    val checkedAt: Long,
    val httpCode: Int?,
    val latencyMs: Long?,
    val tlsValid: Boolean?,
    val fingerprint: FingerprintResult?,
    val failure: HttpFailure?,
    val failureMessage: String?,
    val block: BlockAssessment,
)

/**
 * Erreichbarkeitsprüfung pro Domain:
 *  1. System-DNS und sicherer DNS parallel (für die Sperrerkennung)
 *  2. HTTPS-GET über den aktiven Pfad: Status, Zeit bis zu den Headern, TLS
 *  3. Fingerprint der Seite + Sperrbewertung
 */
class DomainProber @Inject constructor(
    private val fingerprint: SiteFingerprint,
    private val blockDetector: BlockDetector,
) {

    suspend fun probe(host: String, clients: NetworkClients): ProbeResult =
        probe(HostNormalizer.canonicalUrl(host).toHttpUrl(), clients)

    suspend fun probe(url: HttpUrl, clients: NetworkClients, now: () -> Long = System::currentTimeMillis): ProbeResult =
        coroutineScope {
            val host = url.host
            val (system, secure) = if (clients.resolvesLocally) {
                val systemDeferred = async { resolve(clients.systemDns, host) }
                val secureDeferred = async { resolve(clients.secureDns, host) }
                systemDeferred.await() to secureDeferred.await()
            } else {
                NOT_RESOLVED_LOCALLY to NOT_RESOLVED_LOCALLY
            }

            val request = Request.Builder().url(url)
                .header("Accept-Language", "en")
                .build()

            val started = System.nanoTime()
            var code: Int? = null
            var latency: Long? = null
            var tlsValid: Boolean? = null
            var body: String? = null
            var failure: HttpFailure? = null
            var failureMessage: String? = null
            val redirectHosts = mutableListOf<String>()
            var finalHost: String? = null

            try {
                clients.http.newCall(request).await().use { response ->
                    latency = (System.nanoTime() - started) / 1_000_000
                    code = response.code
                    tlsValid = if (response.request.url.isHttps) response.handshake != null else null
                    redirectHosts += priorHosts(response)
                    finalHost = response.request.url.host
                    body = runInterruptible(Dispatchers.IO) { response.peekBody(MAX_BODY).string() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                failure = classify(e)
                failureMessage = e.message ?: e::class.simpleName
                if (failure == HttpFailure.TLS) tlsValid = false
            }

            val fp = body?.let { fingerprint.evaluate(it) }
            val block = blockDetector.assess(
                system, secure,
                HttpObservation(redirectHosts, finalHost, body?.take(BLOCK_SAMPLE), failure),
            )
            ProbeResult(host, now(), code, latency, tlsValid, fp, failure, failureMessage, block)
        }

    private suspend fun resolve(dns: Dns, host: String): DnsAnswer =
        withTimeoutOrNull(DNS_TIMEOUT_MS) {
            try {
                runInterruptible(Dispatchers.IO) { DnsAnswer.Resolved(dns.lookup(host)) }
            } catch (e: UnknownHostException) {
                DnsAnswer.NotFound
            } catch (e: IOException) {
                DnsAnswer.Failed(e.message ?: e::class.simpleName.orEmpty())
            }
        } ?: DnsAnswer.Timeout

    private fun priorHosts(response: Response): List<String> {
        // Die Kette der Vorgänger-Antworten enthält jede besuchte Station der Weiterleitung.
        return generateSequence(response.priorResponse) { it.priorResponse }
            .map { it.request.url.host }
            .toList()
            .distinct()
    }

    private fun classify(e: IOException): HttpFailure = when (e) {
        is UnknownHostException -> HttpFailure.DNS
        is SSLException -> HttpFailure.TLS
        is ConnectException -> HttpFailure.CONNECTION_REFUSED
        is InterruptedIOException -> HttpFailure.TIMEOUT // inkl. SocketTimeoutException
        is SocketException -> HttpFailure.CONNECTION_RESET
        else -> if (e.cause is CertificateException) HttpFailure.TLS else HttpFailure.OTHER
    }

    companion object {
        private val NOT_RESOLVED_LOCALLY = DnsAnswer.Failed("über Proxy aufgelöst")
        private const val MAX_BODY = 512L * 1024
        private const val BLOCK_SAMPLE = 64 * 1024
        private const val DNS_TIMEOUT_MS = 6_000L
    }
}
