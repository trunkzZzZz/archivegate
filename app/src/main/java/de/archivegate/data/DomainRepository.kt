package de.archivegate.data

import android.util.Log
import de.archivegate.core.domain.DomainFinder
import de.archivegate.core.domain.FoundDomain
import de.archivegate.core.domain.TrustCarryOver
import de.archivegate.core.model.DomainStatus
import de.archivegate.core.model.SourceId
import de.archivegate.core.model.Trust
import de.archivegate.core.probe.StatusClassifier
import de.archivegate.core.source.SourceResult
import de.archivegate.data.db.DomainDao
import de.archivegate.data.db.DomainEntity
import de.archivegate.data.settings.SettingsRepository
import de.archivegate.net.NetworkClientsProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

sealed interface RefreshOutcome {
    data class Success(val checked: Int, val confirmed: Int, val failedSources: List<SourceId>) : RefreshOutcome
    data class Failure(val reason: String) : RefreshOutcome
}

@Singleton
class DomainRepository @Inject constructor(
    private val dao: DomainDao,
    private val finder: DomainFinder,
    private val clientsProvider: NetworkClientsProvider,
    private val settings: SettingsRepository,
) {
    private val refreshLock = Mutex()

    val domains: Flow<List<DomainEntity>> = dao.observeAll()

    suspend fun isEmpty(): Boolean = dao.count() == 0

    /** Worker und Pull-to-Refresh teilen sich den Lock – nie zwei Läufe parallel. */
    suspend fun refresh(now: () -> Long = System::currentTimeMillis): RefreshOutcome = refreshLock.withLock {
        try {
            val current = settings.settings.first()
            val report = finder.run(clientsProvider.current(), listOf(current.onionSeed).filter { it.isNotBlank() })
            if (report.allSourcesFailed) {
                // Offline o. Ä.: Bestand NICHT anfassen, sonst würden alle Domains zurückgestuft.
                val reason = report.sources.mapNotNull { it.error }.distinct().joinToString("; ")
                Log.w(TAG, "Alle Quellen fehlgeschlagen: $reason")
                return@withLock RefreshOutcome.Failure(reason)
            }

            val timestamp = now()
            val failed = failedSources(report.sources)
            report.sources.filter { it.error != null }.forEach { Log.i(TAG, "${it.source}: ${it.error}") }
            val existing = dao.getAll().associateBy { it.host }
            val updated = report.domains.map { toEntity(it, existing[it.candidate.host], failed, timestamp) }

            // Nicht mehr gelistete Hosts: nur zurückstufen, wenn alle Quellen geantwortet haben.
            val listed = updated.mapTo(HashSet()) { it.host }
            val vanished = if (failed.isEmpty()) {
                existing.values.filter { it.host !in listed && it.trust != Trust.FRAUDULENT }.map {
                    it.copy(trust = Trust.UNCONFIRMED, status = DomainStatus.UNCONFIRMED, sources = "", carriedSources = "")
                }
            } else emptyList()

            dao.upsertAll(updated + vanished)
            dao.deleteNotListedSince(timestamp - FORGET_AFTER_MS)
            settings.setLastRefresh(timestamp)
            updatePreferred(updated + vanished)

            RefreshOutcome.Success(
                checked = updated.size,
                confirmed = updated.count { it.trust == Trust.CONFIRMED },
                failedSources = failed.toList(),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Aktualisierung fehlgeschlagen", e)
            RefreshOutcome.Failure(e.message ?: e::class.simpleName.orEmpty())
        }
    }

    suspend fun selectPreferred(host: String) = settings.setPreferredHost(host, manual = true)

    /**
     * Automatische Wahl: schnellste bestätigte, erreichbare Domain. Eine manuelle Wahl
     * bleibt bestehen, außer die Domain wurde als Betrug gemeldet.
     */
    private suspend fun updatePreferred(domains: List<DomainEntity>) {
        val s = settings.settings.first()
        val byHost = domains.associateBy { it.host }
        val currentPick = s.preferredHost?.let { byHost[it] }
        val mustSwitch = currentPick == null || currentPick.trust == Trust.FRAUDULENT
        if (s.preferredIsManual && !mustSwitch) return

        val best = domains
            .filter { it.trust == Trust.CONFIRMED && it.status in setOf(DomainStatus.ONLINE, DomainStatus.SLOW) }
            .minByOrNull { it.latencyMs ?: Long.MAX_VALUE }
        if (best != null && best.host != s.preferredHost) {
            settings.setPreferredHost(best.host, manual = false)
        } else if (best == null && currentPick?.trust == Trust.FRAUDULENT) {
            settings.setPreferredHost(null, manual = false)
        }
    }

    private fun failedSources(results: List<SourceResult>): Set<SourceId> =
        results.filter { it.error != null }.mapTo(HashSet()) { it.source }

    private fun toEntity(found: FoundDomain, previous: DomainEntity?, failed: Set<SourceId>, now: Long): DomainEntity {
        val c = found.candidate
        val merged = TrustCarryOver.merge(c.sources, c.trust, previous?.sourceIds.orEmpty(), failed)
        val status = if (merged.trust != c.trust) StatusClassifier.classify(merged.trust, c.isOnion, found.probe) else found.status
        val p = found.probe
        val fp = p?.fingerprint
        return DomainEntity(
            host = c.host,
            url = c.url,
            trust = merged.trust,
            status = status,
            sources = DomainEntity.joinSources(merged.sources),
            sourceDetails = c.hits.joinToString("\n") { "${it.source.label}: ${it.detail.ifEmpty { it.url }}" },
            carriedSources = DomainEntity.joinSources(merged.carried),
            fraudReportedBy = c.fraudReport?.reportedBy,
            httpCode = p?.httpCode,
            latencyMs = p?.latencyMs,
            tlsValid = p?.tlsValid,
            fingerprintScore = fp?.score,
            fingerprintNotes = fp?.let { (it.matched + it.parkingSignals).joinToString(", ") },
            dnsBlock = p?.block?.dnsBlock?.name,
            pathBlock = p?.block?.pathBlock?.name,
            blockEvidence = p?.block?.evidence,
            failure = p?.failure?.let { "${it.name}: ${p.failureMessage.orEmpty()}" },
            lastCheckedAt = p?.checkedAt ?: previous?.lastCheckedAt,
            firstSeenAt = previous?.firstSeenAt ?: now,
            lastListedAt = if (c.sources.isNotEmpty()) now else previous?.lastListedAt,
        )
    }

    companion object {
        private const val TAG = "DomainRepository"
        private const val FORGET_AFTER_MS = 30L * 24 * 60 * 60 * 1000
    }
}
