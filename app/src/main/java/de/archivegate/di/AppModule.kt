package de.archivegate.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room.Room
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import de.archivegate.core.block.BlockSignatures
import de.archivegate.core.source.SourceEndpoints
import de.archivegate.data.db.ArchiveGateDatabase
import de.archivegate.data.db.DomainDao
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Qualifier
import javax.inject.Singleton

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(produceFile = { context.preferencesDataStoreFile("settings") })

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): ArchiveGateDatabase =
        Room.databaseBuilder(context, ArchiveGateDatabase::class.java, "archivegate.db").build()

    @Provides
    fun provideDomainDao(db: ArchiveGateDatabase): DomainDao = db.domainDao()

    @Provides
    fun provideSourceEndpoints(): SourceEndpoints = SourceEndpoints()

    @Provides
    fun provideBlockSignatures(): BlockSignatures = BlockSignatures()

    @Provides
    @Singleton
    @ApplicationScope
    fun provideApplicationScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
}
