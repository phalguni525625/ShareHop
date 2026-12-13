package app.sharehop.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.sharehop.core.util.SortField
import app.sharehop.core.util.SortOptions
import app.sharehop.transfer.ConflictPolicy
import app.sharehop.transfer.TransferSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.store: DataStore<Preferences> by preferencesDataStore("settings")

enum class ThemeMode { SYSTEM, LIGHT, DARK }

data class AppSettings(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    val concurrency: Int = 2,
    val bufferKiB: Int = 256,
    val verifyChecksum: Boolean = false,
    val defaultPolicy: ConflictPolicy = ConflictPolicy.ASK,
    val showHidden: Boolean = false,
    val gridView: Boolean = false,
    val sort: SortOptions = SortOptions(),
)

@Singleton
class SettingsRepository @Inject constructor(@ApplicationContext private val ctx: Context) {
    private object K {
        val theme = stringPreferencesKey("theme"); val dynamic = booleanPreferencesKey("dynamic")
        val conc = intPreferencesKey("concurrency"); val buf = intPreferencesKey("bufferKiB")
        val verify = booleanPreferencesKey("verify"); val policy = stringPreferencesKey("policy")
        val hidden = booleanPreferencesKey("hidden"); val grid = booleanPreferencesKey("grid")
        val sortField = stringPreferencesKey("sortField"); val sortAsc = booleanPreferencesKey("sortAsc")
    }

    private inline fun <reified E : Enum<E>> String?.toEnum(default: E): E = runCatching { enumValueOf<E>(this ?: "") }.getOrDefault(default)

    val settings: Flow<AppSettings> = ctx.store.data.map { p ->
        AppSettings(
            theme = p[K.theme].toEnum(ThemeMode.SYSTEM), dynamicColor = p[K.dynamic] ?: true,
            concurrency = (p[K.conc] ?: 2).coerceIn(1, 4), bufferKiB = (p[K.buf] ?: 256).coerceIn(32, 4096),
            verifyChecksum = p[K.verify] ?: false, defaultPolicy = p[K.policy].toEnum(ConflictPolicy.ASK),
            showHidden = p[K.hidden] ?: false, gridView = p[K.grid] ?: false,
            sort = SortOptions(p[K.sortField].toEnum(SortField.NAME), p[K.sortAsc] ?: true),
        )
    }

    suspend fun transferSettings(): TransferSettings = settings.first().let { TransferSettings(it.concurrency, it.bufferKiB * 1024, it.verifyChecksum) }

    suspend fun update(block: (AppSettings) -> AppSettings) {
        val n = block(settings.first())
        ctx.store.edit { p ->
            p[K.theme] = n.theme.name; p[K.dynamic] = n.dynamicColor; p[K.conc] = n.concurrency; p[K.buf] = n.bufferKiB
            p[K.verify] = n.verifyChecksum; p[K.policy] = n.defaultPolicy.name; p[K.hidden] = n.showHidden; p[K.grid] = n.gridView
            p[K.sortField] = n.sort.field.name; p[K.sortAsc] = n.sort.ascending
        }
    }
}
