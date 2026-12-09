package app.nearby.core.data

import android.content.Context
import androidx.room.Room
import app.nearby.core.data.demo.DemoRemote
import app.nearby.core.data.local.*
import app.nearby.core.data.remote.RemoteDataSource
import app.nearby.core.data.supabase.*
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** Supplied by the app module from BuildConfig. Blank URL ⇒ demo mode. */
data class BackendConfig(val supabaseUrl: String, val supabaseAnonKey: String, val debug: Boolean) {
    val isConfigured get() = supabaseUrl.startsWith("https://") && supabaseAnonKey.isNotBlank()
}

@Module
@InstallIn(SingletonComponent::class)
object DataModule {
    @Provides @Singleton
    fun database(@ApplicationContext context: Context): NearbyDatabase =
        Room.databaseBuilder(context, NearbyDatabase::class.java, "nearby.db").fallbackToDestructiveMigration(dropAllTables = true).build()

    @Provides fun cacheDao(db: NearbyDatabase) = db.cache()
    @Provides fun messageDao(db: NearbyDatabase) = db.messages()
    @Provides fun searchDao(db: NearbyDatabase) = db.searches()

    @Provides @Singleton
    fun remote(config: BackendConfig, sessions: SessionStore): RemoteDataSource {
        if (!config.isConfigured) return DemoRemote()
        val sc = SupabaseConfig(config.supabaseUrl.trimEnd('/'), config.supabaseAnonKey)
        val (http, api) = buildSupabaseClient(sc, sessions, config.debug)
        return SupabaseRemote(sc, api, sessions, RealtimeClient(sc, http))
    }
}
