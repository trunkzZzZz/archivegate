package de.archivegate.data

import de.archivegate.core.domain.DomainFinder
import de.archivegate.core.domain.FinderReport
import de.archivegate.core.domain.FoundDomain
import de.archivegate.core.model.DomainCandidate
import de.archivegate.core.model.DomainStatus
import de.archivegate.core.model.FraudReport
import de.archivegate.core.model.SourceHit
import de.archivegate.core.model.SourceId
import de.archivegate.core.model.Trust
import de.archivegate.core.source.SourceResult
import de.archivegate.data.db.DomainDao
import de.archivegate.data.db.DomainEntity
import de.archivegate.data.settings.AppSettings
import de.archivegate.data.settings.SettingsRepository
import de.archivegate.net.NetworkClientsProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DomainRepositoryTest {

    private class FakeDao : DomainDao {
        val rows = MutableStateFlow<Map<String, DomainEntity>>(emptyMap())
        override fun observeAll(): Flow<List<DomainEntity>> = MutableStateFlow(rows.value.values.toList())
        override suspend fun getAll() = rows.value.values.toList()
        override suspend fun count() = rows.value.size
        override suspend fun upsertAll(domains: List<DomainEntity>) { rows.value = rows.value + domains.associateBy { it.host } }
        override suspend fun deleteNotListedSince(before: Long) {
            rows.value = rows.value.filterValues { (it.lastListedAt ?: it.firstSeenAt) >= before }
        }
        override suspend fun clear() { rows.value = emptyMap() }
    }

    private val dao = FakeDao()
    private val finder = mockk<DomainFinder>()
    private val settingsFlow = MutableStateFlow(AppSettings())
    private val settings = mockk<SettingsRepository>(relaxed = true).also {
        every { it.settings } returns settingsFlow
        coEvery { it.setPreferredHost(any(), any()) } answers {
            settingsFlow.value = settingsFlow.value.copy(preferredHost = firstArg(), preferredIsManual = secondArg())
            mockk(relaxed = true)
        }
    }
    private val clients = mockk<NetworkClientsProvider> { coEvery { current() } returns mockk() }
    private val repo = DomainRepository(dao, finder, clients, settings)

    private fun found(host: String, trust: Trust, status: DomainStatus, vararg sources: SourceId, fraudBy: String? = null) =
        FoundDomain(
            DomainCandidate(
                host, "https://$host/", trust, sources.toSet(),
                sources.map { SourceHit(host, "https://$host/", it) },
                fraudBy?.let { FraudReport(host, it) },
            ),
            probe = null,
            status = status,
        )

    private fun report(domains: List<FoundDomain>, vararg failed: SourceId) = FinderReport(
        domains,
        SourceId.entries.filter { it != SourceId.ONION_SEED }.map { SourceResult(it, error = if (it in failed) "down" else null) },
    )

    @Test
    fun `Komplettausfall laesst den Bestand unveraendert`() = runTest {
        coEvery { finder.run(any(), any()) } returns report(
            listOf(found("a.example", Trust.CONFIRMED, DomainStatus.ONLINE, SourceId.WIKIDATA, SourceId.WIKIPEDIA)),
        )
        repo.refresh { 1_000 }
        val before = dao.rows.value

        coEvery { finder.run(any(), any()) } returns FinderReport(
            emptyList(),
            listOf(SourceResult(SourceId.WIKIDATA, error = "offline"), SourceResult(SourceId.WIKIPEDIA, error = "offline")),
        )
        val outcome = repo.refresh { 2_000 }

        assertTrue(outcome is RefreshOutcome.Failure)
        assertEquals(before, dao.rows.value)
    }

    @Test
    fun `ausgefallene Quelle stuft bestaetigte Domain nicht zurueck`() = runTest {
        coEvery { finder.run(any(), any()) } returns report(
            listOf(found("a.example", Trust.CONFIRMED, DomainStatus.ONLINE, SourceId.WIKIDATA, SourceId.WIKIPEDIA)),
        )
        repo.refresh { 1_000 }

        coEvery { finder.run(any(), any()) } returns report(
            listOf(found("a.example", Trust.UNCONFIRMED, DomainStatus.UNCONFIRMED, SourceId.WIKIDATA)),
            SourceId.WIKIPEDIA,
        )
        repo.refresh { 2_000 }

        val row = dao.rows.value.getValue("a.example")
        assertEquals(Trust.CONFIRMED, row.trust)
        assertEquals("WIKIPEDIA", row.carriedSources)
    }

    @Test
    fun `schnellste bestaetigte Domain wird automatisch bevorzugt`() = runTest {
        coEvery { finder.run(any(), any()) } returns report(
            listOf(
                found("a.example", Trust.CONFIRMED, DomainStatus.ONLINE, SourceId.WIKIDATA, SourceId.WIKIPEDIA),
                found("u.example", Trust.UNCONFIRMED, DomainStatus.UNCONFIRMED, SourceId.WIKIDATA),
            ),
        )
        repo.refresh { 1_000 }
        assertEquals("a.example", settingsFlow.value.preferredHost)
    }

    @Test
    fun `manuelle Wahl wird bei Betrugsmeldung verlassen`() = runTest {
        settingsFlow.value = AppSettings(preferredHost = "evil.example", preferredIsManual = true)
        coEvery { finder.run(any(), any()) } returns report(
            listOf(
                found("good.example", Trust.CONFIRMED, DomainStatus.ONLINE, SourceId.WIKIDATA, SourceId.MIRROR_LIST),
                found("evil.example", Trust.FRAUDULENT, DomainStatus.FRAUDULENT, SourceId.WIKIDATA, fraudBy = "good.example"),
            ),
        )
        repo.refresh { 1_000 }
        assertEquals("good.example", settingsFlow.value.preferredHost)
        coVerify { settings.setPreferredHost("good.example", false) }
    }
}
