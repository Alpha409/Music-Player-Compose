package com.example.musicplayercompose.smart.spotify

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import com.example.musicplayercompose.smart.network.SmartJson
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

private val Context.spotifyAuthStore by preferencesDataStore("spotify_auth")

@Serializable
data class SpotifyTokens(
    val accessToken: String,
    val refreshToken: String?,
    val expiresAtMs: Long,
    val displayName: String? = null
)

@Serializable
data class PendingAuth(val verifier: String, val state: String, val createdAtMs: Long)

/**
 * Stores Spotify tokens encrypted with an AES-256-GCM key held in the Android Keystore (SRS 8: tokens must be
 * stored securely). The key never leaves the Keystore; the DataStore file only holds ciphertext and is excluded
 * from backups, since the key could not be restored on another device anyway.
 */
@Singleton
class SecureTokenStore @Inject constructor(@ApplicationContext private val context: Context) {

    suspend fun loadTokens(): SpotifyTokens? = read(TOKENS)?.let { runCatching { SmartJson.decodeFromString<SpotifyTokens>(it) }.getOrNull() }

    suspend fun saveTokens(tokens: SpotifyTokens) = write(TOKENS, SmartJson.encodeToString(tokens))

    suspend fun loadPending(): PendingAuth? = read(PENDING)?.let { runCatching { SmartJson.decodeFromString<PendingAuth>(it) }.getOrNull() }

    suspend fun savePending(pending: PendingAuth) = write(PENDING, SmartJson.encodeToString(pending))

    suspend fun clearPending() {
        context.spotifyAuthStore.edit { it.remove(PENDING) }
    }

    suspend fun clear() {
        context.spotifyAuthStore.edit { it.clear() }
    }

    private suspend fun read(key: androidx.datastore.preferences.core.Preferences.Key<String>): String? {
        val cipherText = context.spotifyAuthStore.data.first()[key] ?: return null
        return runCatching { decrypt(cipherText) }.getOrElse {
            // Key was reset (e.g. restored backup, lock-screen change on some devices): the data is unusable.
            context.spotifyAuthStore.edit { prefs -> prefs.remove(key) }
            null
        }
    }

    private suspend fun write(key: androidx.datastore.preferences.core.Preferences.Key<String>, plain: String) {
        val encrypted = encrypt(plain)
        context.spotifyAuthStore.edit { it[key] = encrypted }
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val iv = cipher.iv
        val body = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(byteArrayOf(iv.size.toByte()) + iv + body, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): String {
        val bytes = Base64.decode(encoded, Base64.NO_WRAP)
        val ivLength = bytes[0].toInt()
        val iv = bytes.copyOfRange(1, 1 + ivLength)
        val body = bytes.copyOfRange(1 + ivLength, bytes.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(body), Charsets.UTF_8)
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "smart_music_spotify_tokens"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        val TOKENS = stringPreferencesKey("tokens")
        val PENDING = stringPreferencesKey("pending")
    }
}
