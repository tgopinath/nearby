package app.nearby.core.data.supabase

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.nearby.core.data.remote.AuthSession
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import app.nearby.core.model.NearbyJson
import java.security.KeyStore
import java.time.Instant
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

private val Context.sessionStore by preferencesDataStore("nearby_session")

/** Holds the auth session in memory and persists it AES-GCM encrypted with an Android Keystore key. */
@Singleton
class SessionStore @Inject constructor(@ApplicationContext private val context: Context) {
    private val key = stringPreferencesKey("session")
    private val _session = MutableStateFlow<AuthSession?>(null)
    val session: StateFlow<AuthSession?> = _session
    @Volatile private var loaded = false

    @Serializable private data class Stored(val u: String, val a: String, val r: String, val e: Long, val p: String? = null)

    suspend fun load(): AuthSession? {
        if (loaded) return _session.value
        val raw = context.sessionStore.data.first()[key]
        _session.value = raw?.let { runCatching { decrypt(it) }.getOrNull() }?.let { runCatching { NearbyJson.decodeFromString(Stored.serializer(), it) }.getOrNull() }
            ?.let { AuthSession(it.u, it.a, it.r, Instant.ofEpochSecond(it.e), it.p) }
        loaded = true
        return _session.value
    }

    suspend fun save(s: AuthSession?) {
        _session.value = s
        loaded = true
        context.sessionStore.edit { prefs ->
            if (s == null) prefs.remove(key)
            else prefs[key] = encrypt(NearbyJson.encodeToString(Stored.serializer(), Stored(s.userId, s.accessToken, s.refreshToken, s.expiresAt.epochSecond, s.phone)))
        }
    }

    // ---- Keystore crypto (falls back to plain storage only on devices without a keystore, e.g. Robolectric)
    private val alias = "nearby_session_key"
    private fun secretKey(): SecretKey? = runCatching {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }.getOrNull()

    private fun encrypt(plain: String): String {
        val k = secretKey() ?: return "p:" + plain
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, k) }
        val out = c.iv + c.doFinal(plain.toByteArray())
        return "k:" + Base64.encodeToString(out, Base64.NO_WRAP)
    }

    private fun decrypt(stored: String): String {
        if (stored.startsWith("p:")) return stored.drop(2)
        val bytes = Base64.decode(stored.drop(2), Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, bytes, 0, 12)) }
        return String(c.doFinal(bytes, 12, bytes.size - 12))
    }
}
