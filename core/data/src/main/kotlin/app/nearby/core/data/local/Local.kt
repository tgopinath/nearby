package app.nearby.core.data.local

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.*
import app.nearby.core.model.*
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

// ================================================================== Room: offline cache
/** Generic JSON cache for feeds/details (key → payload). Keeps the UI useful offline and renders instantly. */
@Entity(tableName = "cache")
data class CacheEntity(@PrimaryKey val key: String, val json: String, val updatedAt: Long)

@Entity(tableName = "messages", indices = [Index("conversationId", "createdAt")])
data class MessageEntity(
    @PrimaryKey val clientId: String,          // stable across optimistic → confirmed
    val serverId: String?,
    val conversationId: String,
    val senderId: String,
    val content: String?,
    val mediaUrl: String?,
    val createdAt: Long,
    val readAt: Long?,
    val state: String,                          // SENDING / SENT / FAILED
)

@Entity(tableName = "recent_searches")
data class RecentSearchEntity(@PrimaryKey val query: String, val at: Long)

@Dao
interface CacheDao {
    @Query("SELECT * FROM cache WHERE `key` = :key") suspend fun get(key: String): CacheEntity?
    @Upsert suspend fun put(e: CacheEntity)
    @Query("DELETE FROM cache WHERE updatedAt < :before") suspend fun prune(before: Long)
    @Query("DELETE FROM cache") suspend fun clear()
}

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE conversationId = :cid ORDER BY createdAt DESC LIMIT :limit")
    fun observe(cid: String, limit: Int): Flow<List<MessageEntity>>
    @Upsert suspend fun upsert(list: List<MessageEntity>)
    @Query("SELECT * FROM messages WHERE serverId = :serverId LIMIT 1") suspend fun byServerId(serverId: String): MessageEntity?
    @Query("SELECT * FROM messages WHERE state = 'FAILED' OR state = 'SENDING'") suspend fun pending(): List<MessageEntity>
    @Query("UPDATE messages SET state = :state WHERE clientId = :clientId") suspend fun setState(clientId: String, state: String)
    @Query("DELETE FROM messages WHERE clientId = :clientId") suspend fun delete(clientId: String)
    @Query("DELETE FROM messages") suspend fun clear()
}

@Dao
interface SearchDao {
    @Query("SELECT * FROM recent_searches ORDER BY at DESC LIMIT 8") fun recent(): Flow<List<RecentSearchEntity>>
    @Upsert suspend fun add(e: RecentSearchEntity)
    @Query("DELETE FROM recent_searches") suspend fun clear()
}

@Database(entities = [CacheEntity::class, MessageEntity::class, RecentSearchEntity::class], version = 1, exportSchema = true)
abstract class NearbyDatabase : RoomDatabase() {
    abstract fun cache(): CacheDao
    abstract fun messages(): MessageDao
    abstract fun searches(): SearchDao
}

@Singleton
class JsonCache @Inject constructor(private val dao: CacheDao) {
    suspend fun <T> get(key: String, s: kotlinx.serialization.KSerializer<T>): T? =
        dao.get(key)?.let { runCatching { NearbyJson.decodeFromString(s, it.json) }.getOrNull() }
    suspend fun <T> put(key: String, s: kotlinx.serialization.KSerializer<T>, value: T) =
        dao.put(CacheEntity(key, NearbyJson.encodeToString(s, value), System.currentTimeMillis()))
    suspend fun clear() = dao.clear()
}

// ================================================================== DataStore: device preferences
private val Context.appPrefs by preferencesDataStore("nearby_prefs")

data class LocalSettings(
    val onboardingDone: Boolean = false,
    val location: BrowseLocation? = null,
    val radiusKm: Int = 10,
    val interests: List<String> = emptyList(),
    val theme: String = "dark",
    val locationAsked: Boolean = false,
    val referralCode: String? = null,
)

@Singleton
class SettingsStore @Inject constructor(@ApplicationContext private val context: Context) {
    private object K {
        val onboarding = booleanPreferencesKey("onboarding_done")
        val location = stringPreferencesKey("location")
        val radius = intPreferencesKey("radius")
        val interests = stringPreferencesKey("interests")
        val theme = stringPreferencesKey("theme")
        val asked = booleanPreferencesKey("location_asked")
        val referral = stringPreferencesKey("referral")
    }

    val settings: Flow<LocalSettings> = context.appPrefs.data.map { p ->
        LocalSettings(
            onboardingDone = p[K.onboarding] ?: false,
            location = p[K.location]?.let { runCatching { NearbyJson.decodeFromString(BrowseLocation.serializer(), it) }.getOrNull() },
            radiusKm = p[K.radius] ?: 10,
            interests = p[K.interests]?.split(",")?.filter { it.isNotBlank() } ?: emptyList(),
            theme = p[K.theme] ?: "dark",
            locationAsked = p[K.asked] ?: false,
            referralCode = p[K.referral],
        )
    }

    suspend fun current() = settings.first()
    suspend fun setOnboardingDone(done: Boolean) = context.appPrefs.edit { it[K.onboarding] = done }
    suspend fun setLocation(l: BrowseLocation) = context.appPrefs.edit { it[K.location] = NearbyJson.encodeToString(BrowseLocation.serializer(), l) }
    suspend fun setRadius(km: Int) = context.appPrefs.edit { it[K.radius] = km }
    suspend fun setInterests(list: List<String>) = context.appPrefs.edit { it[K.interests] = list.joinToString(",") }
    suspend fun setTheme(t: String) = context.appPrefs.edit { it[K.theme] = t }
    suspend fun setLocationAsked() = context.appPrefs.edit { it[K.asked] = true }
    suspend fun setReferral(code: String?) = context.appPrefs.edit { if (code == null) it.remove(K.referral) else it[K.referral] = code }
    suspend fun clearAccountData() = context.appPrefs.edit { it.remove(K.interests); it.remove(K.referral) }
}
