package app.sharehop.di

import android.content.Context
import androidx.room.Room
import app.sharehop.core.fs.FileSystemProvider
import app.sharehop.core.secret.SecretCipher
import app.sharehop.data.db.AppDatabase
import app.sharehop.data.db.RoomTransferStore
import app.sharehop.data.fs.AppFileSystemProvider
import app.sharehop.data.security.KeystoreSecretCipher
import app.sharehop.data.settings.SettingsRepository
import app.sharehop.data.transfer.ConflictCoordinator
import app.sharehop.transfer.TransferEngine
import app.sharehop.transfer.TransferStore
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Qualifier
import javax.inject.Singleton

@Qualifier @Retention(AnnotationRetention.BINARY) annotation class ApplicationScope

@Module
@InstallIn(SingletonComponent::class)
abstract class BindingsModule {
    @Binds abstract fun secretCipher(impl: KeystoreSecretCipher): SecretCipher
    @Binds abstract fun fsProvider(impl: AppFileSystemProvider): FileSystemProvider
    @Binds abstract fun transferStore(impl: RoomTransferStore): TransferStore
}

@Module
@InstallIn(SingletonComponent::class)
object ProvidersModule {
    @Provides @Singleton @ApplicationScope
    fun appScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Provides @Singleton
    fun database(@ApplicationContext ctx: Context): AppDatabase =
        Room.databaseBuilder(ctx, AppDatabase::class.java, "sharehop.db").build()

    @Provides fun serverDao(db: AppDatabase) = db.serverDao()
    @Provides fun transferDao(db: AppDatabase) = db.transferDao()
    @Provides fun favoriteDao(db: AppDatabase) = db.favoriteDao()

    @Provides @Singleton
    fun engine(store: TransferStore, fs: FileSystemProvider, settings: SettingsRepository, conflicts: ConflictCoordinator): TransferEngine =
        TransferEngine(store, fs, { settings.transferSettings() }, conflicts)
}
