package de.archivegate.data.db

import androidx.room.AutoMigration
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Upsert
import de.archivegate.core.model.DomainStatus
import de.archivegate.core.model.SourceId
import de.archivegate.core.model.Trust
import kotlinx.coroutines.flow.Flow

/**
 * Cache des Domain-Finders. Quellen werden als kommagetrennte Enum-Namen gespeichert –
 * eine eigene Tabelle lohnt sich für max. 4 Werte nicht.
 */
@Entity(tableName = "domains")
data class DomainEntity(
    @PrimaryKey val host: String,
    val url: String,
    val trust: Trust,
    val status: DomainStatus,
    val sources: String,
    val sourceDetails: String,
    val carriedSources: String,
    val fraudReportedBy: String?,
    val httpCode: Int?,
    val latencyMs: Long?,
    val tlsValid: Boolean?,
    val fingerprintScore: Int?,
    val fingerprintNotes: String?,
    val dnsBlock: String?,
    val pathBlock: String?,
    val blockEvidence: String?,
    val failure: String?,
    val lastCheckedAt: Long?,
    val firstSeenAt: Long,
    val lastListedAt: Long?,
) {
    val sourceIds: Set<SourceId> get() = parseSources(sources)
    val isOnion: Boolean get() = host.endsWith(".onion")

    companion object {
        fun parseSources(csv: String): Set<SourceId> =
            csv.split(',').mapNotNull { runCatching { SourceId.valueOf(it.trim()) }.getOrNull() }.toSet()

        fun joinSources(ids: Collection<SourceId>): String = ids.sortedBy { it.ordinal }.joinToString(",") { it.name }
    }
}

@Dao
interface DomainDao {
    @Query("SELECT * FROM domains")
    fun observeAll(): Flow<List<DomainEntity>>

    @Query("SELECT * FROM domains")
    suspend fun getAll(): List<DomainEntity>

    @Query("SELECT COUNT(*) FROM domains")
    suspend fun count(): Int

    @Upsert
    suspend fun upsertAll(domains: List<DomainEntity>)

    /** Hosts, die seit [before] in keiner Quelle mehr auftauchen, endgültig vergessen. */
    @Query("DELETE FROM domains WHERE COALESCE(lastListedAt, firstSeenAt) < :before")
    suspend fun deleteNotListedSince(before: Long)

    @Query("DELETE FROM domains")
    suspend fun clear()
}

@Database(
    entities = [DomainEntity::class, BookmarkEntity::class, HistoryEntity::class, DownloadEntity::class],
    version = 2,
    exportSchema = true,
    autoMigrations = [AutoMigration(from = 1, to = 2)],
)
abstract class ArchiveGateDatabase : RoomDatabase() {
    abstract fun domainDao(): DomainDao
    abstract fun bookmarkDao(): BookmarkDao
    abstract fun historyDao(): HistoryDao
    abstract fun downloadDao(): DownloadDao
}
