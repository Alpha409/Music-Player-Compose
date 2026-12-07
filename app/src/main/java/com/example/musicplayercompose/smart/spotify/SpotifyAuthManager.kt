package com.example.musicplayercompose.smart.spotify

import android.net.Uri
import com.example.musicplayercompose.BuildConfig
import com.example.musicplayercompose.smart.di.ApplicationScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import retrofit2.HttpException
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

sealed interface SpotifyAuthState {
    /** No client id in local.properties: playlist import can't work until the developer adds one. */
    data object NotConfigured : SpotifyAuthState
    data object SignedOut : SpotifyAuthState
    data object Authorizing : SpotifyAuthState
    data class SignedIn(val displayName: String?) : SpotifyAuthState
    data class Failed(val message: String) : SpotifyAuthState
}

/** PKCE helpers (RFC 7636). Pure Kotlin so they can be unit-tested on the JVM. */
object Pkce {
    private val random = SecureRandom()

    fun newVerifier(): String = base64Url(ByteArray(64).also(random::nextBytes))

    fun newState(): String = base64Url(ByteArray(16).also(random::nextBytes))

    fun challenge(verifier: String): String =
        base64Url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

    /** Unpadded base64url; implemented here because java.util.Base64 needs API 26 and android.util.Base64 isn't on the JVM. */
    fun base64Url(bytes: ByteArray): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        val out = StringBuilder((bytes.size * 4 + 2) / 3)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xFF else -1
            val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xFF else -1
            out.append(alphabet[b0 shr 2])
            out.append(alphabet[((b0 and 0x03) shl 4) or (if (b1 >= 0) b1 shr 4 else 0)])
            if (b1 >= 0) out.append(alphabet[((b1 and 0x0F) shl 2) or (if (b2 >= 0) b2 shr 6 else 0)])
            if (b2 >= 0) out.append(alphabet[b2 and 0x3F])
            i += 3
        }
        return out.toString()
    }
}

/**
 * Spotify sign-in with Authorization Code + PKCE: the app holds only a public client id, never a client secret
 * (SRS 8: API credentials must not be exposed). Tokens are refreshed transparently and kept in [SecureTokenStore].
 */
@Singleton
class SpotifyAuthManager @Inject constructor(
    private val store: SecureTokenStore,
    private val accounts: SpotifyAccountsApi,
    private val api: SpotifyApi,
    @ApplicationScope private val scope: CoroutineScope
) {
    val clientId: String = BuildConfig.SPOTIFY_CLIENT_ID
    val redirectUri: String = BuildConfig.SPOTIFY_REDIRECT_URI
    val isConfigured: Boolean get() = clientId.isNotBlank()

    private val _state = MutableStateFlow<SpotifyAuthState>(if (isConfigured) SpotifyAuthState.SignedOut else SpotifyAuthState.NotConfigured)
    val state: StateFlow<SpotifyAuthState> = _state.asStateFlow()

    private val tokenMutex = Mutex()

    init {
        if (isConfigured) scope.launch {
            store.loadTokens()?.let { _state.value = SpotifyAuthState.SignedIn(it.displayName) }
        }
    }

    /** Builds the consent URL. The verifier is persisted because the process may die while the browser is open. */
    suspend fun createAuthorizationUri(): Uri {
        check(isConfigured) { "Spotify client id missing" }
        val verifier = Pkce.newVerifier()
        val stateParam = Pkce.newState()
        store.savePending(PendingAuth(verifier, stateParam, System.currentTimeMillis()))
        _state.value = SpotifyAuthState.Authorizing
        return Uri.parse(AUTHORIZE_URL).buildUpon()
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", redirectUri)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("code_challenge", Pkce.challenge(verifier))
            .appendQueryParameter("state", stateParam)
            .appendQueryParameter("scope", SCOPES)
            .build()
    }

    fun isRedirect(uri: Uri?): Boolean =
        uri != null && redirectUri.startsWith("${uri.scheme}://${uri.host}")

    suspend fun handleRedirect(uri: Uri): Result<Unit> {
        val pending = store.loadPending()
        store.clearPending()
        val failure: String? = when {
            pending == null -> "Sign-in expired. Please try again."
            uri.getQueryParameter("error") != null ->
                if (uri.getQueryParameter("error") == "access_denied") "Spotify access was not granted" else "Spotify sign-in failed"
            uri.getQueryParameter("state") != pending.state -> "Sign-in could not be verified. Please try again."
            System.currentTimeMillis() - pending.createdAtMs > PENDING_TTL_MS -> "Sign-in took too long. Please try again."
            uri.getQueryParameter("code").isNullOrBlank() -> "Spotify did not return an authorization code"
            else -> null
        }
        if (failure != null) {
            _state.value = SpotifyAuthState.Failed(failure)
            return Result.failure(IllegalStateException(failure))
        }
        return try {
            val token = accounts.exchangeCode(
                code = uri.getQueryParameter("code")!!,
                redirectUri = redirectUri,
                clientId = clientId,
                codeVerifier = pending!!.verifier
            )
            val displayName = runCatching { api.me("Bearer ${token.accessToken}").displayName }.getOrNull()
            store.saveTokens(
                SpotifyTokens(token.accessToken, token.refreshToken, expiry(token.expiresIn), displayName)
            )
            _state.value = SpotifyAuthState.SignedIn(displayName)
            Result.success(Unit)
        } catch (e: Exception) {
            val message = if (e is IOException) "No internet connection" else "Couldn't complete Spotify sign-in"
            _state.value = SpotifyAuthState.Failed(message)
            Result.failure(e)
        }
    }

    /** "Bearer …" for API calls, refreshing the access token when it is about to expire; null when signed out. */
    suspend fun authorizationHeader(forceRefresh: Boolean = false): String? = tokenMutex.withLock {
        val tokens = store.loadTokens() ?: return@withLock null
        if (!forceRefresh && tokens.expiresAtMs - EXPIRY_SKEW_MS > System.currentTimeMillis()) {
            return@withLock "Bearer ${tokens.accessToken}"
        }
        val refreshToken = tokens.refreshToken ?: run { signOutLocked(); return@withLock null }
        try {
            val fresh = accounts.refresh(refreshToken = refreshToken, clientId = clientId)
            val updated = tokens.copy(
                accessToken = fresh.accessToken,
                refreshToken = fresh.refreshToken ?: refreshToken,
                expiresAtMs = expiry(fresh.expiresIn)
            )
            store.saveTokens(updated)
            "Bearer ${updated.accessToken}"
        } catch (e: HttpException) {
            // 400 invalid_grant: the user revoked access or the refresh token expired.
            if (e.code() == 400 || e.code() == 401) signOutLocked()
            null
        }
    }

    suspend fun signOut() = tokenMutex.withLock { signOutLocked() }

    private suspend fun signOutLocked() {
        store.clear()
        _state.value = if (isConfigured) SpotifyAuthState.SignedOut else SpotifyAuthState.NotConfigured
    }

    private fun expiry(expiresInSec: Long) = System.currentTimeMillis() + expiresInSec * 1000

    private companion object {
        const val AUTHORIZE_URL = "https://accounts.spotify.com/authorize"
        const val SCOPES = "playlist-read-private playlist-read-collaborative"
        const val EXPIRY_SKEW_MS = 60_000L
        const val PENDING_TTL_MS = 15 * 60_000L
    }
}
