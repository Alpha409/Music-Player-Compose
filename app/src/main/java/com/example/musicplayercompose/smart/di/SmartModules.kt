package com.example.musicplayercompose.smart.di

import com.example.musicplayercompose.data.local.database.AppDatabase
import com.example.musicplayercompose.smart.data.DiscoveryDao
import com.example.musicplayercompose.smart.data.DownloadDao
import com.example.musicplayercompose.smart.data.LibraryLinkDao
import com.example.musicplayercompose.smart.data.PlaylistImportDao
import com.example.musicplayercompose.smart.data.StorageConfigDao
import com.example.musicplayercompose.smart.data.TasteDao
import com.example.musicplayercompose.smart.discovery.DeezerApi
import com.example.musicplayercompose.smart.discovery.ITunesApi
import com.example.musicplayercompose.smart.discovery.MusicBrainzApi
import com.example.musicplayercompose.smart.download.HttpTransfer
import com.example.musicplayercompose.smart.importing.YouTubeOEmbedApi
import com.example.musicplayercompose.smart.network.RateLimiter
import com.example.musicplayercompose.smart.network.SMART_USER_AGENT
import com.example.musicplayercompose.smart.network.SmartJson
import com.example.musicplayercompose.smart.providers.DeezerProvider
import com.example.musicplayercompose.smart.providers.ITunesProvider
import com.example.musicplayercompose.smart.providers.InternetArchiveApi
import com.example.musicplayercompose.smart.providers.InternetArchiveProvider
import com.example.musicplayercompose.smart.providers.JamendoApi
import com.example.musicplayercompose.smart.providers.JamendoProvider
import com.example.musicplayercompose.smart.providers.MusicProvider
import com.example.musicplayercompose.smart.providers.WikimediaCommonsApi
import com.example.musicplayercompose.smart.providers.WikimediaCommonsProvider
import com.example.musicplayercompose.smart.spotify.SpotifyAccountsApi
import com.example.musicplayercompose.smart.spotify.SpotifyApi
import com.example.musicplayercompose.smart.spotify.SpotifyOEmbedApi
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.TimeUnit
import javax.inject.Named
import javax.inject.Qualifier
import javax.inject.Singleton

/** Process-wide scope for work that must outlive a screen (playlist imports, auth callbacks). */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope

/** OkHttp client with long read timeouts and no call timeout, used only for audio file transfers. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class DownloadClient

@Module
@InstallIn(SingletonComponent::class)
object SmartCoreModule {
    @Provides
    @Singleton
    @ApplicationScope
    fun applicationScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Provides fun playlistImportDao(db: AppDatabase): PlaylistImportDao = db.playlistImportDao()
    @Provides fun tasteDao(db: AppDatabase): TasteDao = db.tasteDao()
    @Provides fun discoveryDao(db: AppDatabase): DiscoveryDao = db.discoveryDao()
    @Provides fun downloadDao(db: AppDatabase): DownloadDao = db.downloadDao()
    @Provides fun storageConfigDao(db: AppDatabase): StorageConfigDao = db.storageConfigDao()
    @Provides fun libraryLinkDao(db: AppDatabase): LibraryLinkDao = db.libraryLinkDao()
}

@Module
@InstallIn(SingletonComponent::class)
object SmartNetworkModule {

    @Provides
    @Singleton
    fun okHttp(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val request = chain.request()
            // HTTPS only (SRS 8). Retrofit base URLs are all https; this guards dynamic @Url calls too.
            // Must be an IOException: anything else thrown here crashes OkHttp's async dispatcher thread.
            if (!request.url.isHttps) throw java.io.IOException("Blocked non-HTTPS request")
            // Public web pages (Spotify embed, YouTube) are fetched with a browser User-Agent set per request.
            if (request.header("User-Agent") != null) chain.proceed(request)
            else chain.proceed(request.newBuilder().header("User-Agent", SMART_USER_AGENT).build())
        }
        .build()

    @Provides
    @Singleton
    @DownloadClient
    fun downloadOkHttp(base: OkHttpClient): OkHttpClient = base.newBuilder()
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.SECONDS)
        .build()

    @Provides
    @Singleton
    fun httpTransfer(@DownloadClient client: OkHttpClient): HttpTransfer = HttpTransfer(client)

    private fun retrofit(client: OkHttpClient, baseUrl: String): Retrofit = Retrofit.Builder()
        .baseUrl(baseUrl)
        .client(client)
        .addConverterFactory(SmartJson.asConverterFactory("application/json".toMediaType()))
        .build()

    @Provides @Singleton
    fun spotifyApi(client: OkHttpClient): SpotifyApi = retrofit(client, "https://api.spotify.com/").create(SpotifyApi::class.java)

    @Provides @Singleton
    fun spotifyAccounts(client: OkHttpClient): SpotifyAccountsApi =
        retrofit(client, "https://accounts.spotify.com/").create(SpotifyAccountsApi::class.java)

    @Provides @Singleton
    fun spotifyOEmbed(client: OkHttpClient): SpotifyOEmbedApi =
        retrofit(client, "https://open.spotify.com/").create(SpotifyOEmbedApi::class.java)

    @Provides @Singleton
    fun youtubeOEmbed(client: OkHttpClient): YouTubeOEmbedApi =
        retrofit(client, "https://www.youtube.com/").create(YouTubeOEmbedApi::class.java)

    @Provides @Singleton
    fun deezer(client: OkHttpClient): DeezerApi = retrofit(client, "https://api.deezer.com/").create(DeezerApi::class.java)

    @Provides @Singleton
    fun itunes(client: OkHttpClient): ITunesApi = retrofit(client, "https://itunes.apple.com/").create(ITunesApi::class.java)

    @Provides @Singleton
    fun musicBrainz(client: OkHttpClient): MusicBrainzApi =
        retrofit(client, "https://musicbrainz.org/").create(MusicBrainzApi::class.java)

    @Provides @Singleton
    fun jamendo(client: OkHttpClient): JamendoApi = retrofit(client, "https://api.jamendo.com/").create(JamendoApi::class.java)

    @Provides @Singleton
    fun internetArchive(client: OkHttpClient): InternetArchiveApi =
        retrofit(client, "https://archive.org/").create(InternetArchiveApi::class.java)

    @Provides @Singleton
    fun wikimediaCommons(client: OkHttpClient): WikimediaCommonsApi =
        retrofit(client, "https://commons.wikimedia.org/").create(WikimediaCommonsApi::class.java)

    /** Deezer allows 50 requests / 5 s. */
    @Provides @Singleton @Named("deezer")
    fun deezerLimiter(): RateLimiter = RateLimiter(110)

    /** MusicBrainz allows 1 request / s. */
    @Provides @Singleton @Named("musicbrainz")
    fun musicBrainzLimiter(): RateLimiter = RateLimiter(1_100)
}

/** Registers every [MusicProvider]. Add a new legal source by binding it here. */
@Module
@InstallIn(SingletonComponent::class)
abstract class ProviderModule {
    @Binds @IntoSet abstract fun jamendo(p: JamendoProvider): MusicProvider
    @Binds @IntoSet abstract fun internetArchive(p: InternetArchiveProvider): MusicProvider
    @Binds @IntoSet abstract fun wikimediaCommons(p: WikimediaCommonsProvider): MusicProvider
    @Binds @IntoSet abstract fun deezer(p: DeezerProvider): MusicProvider
    @Binds @IntoSet abstract fun itunes(p: ITunesProvider): MusicProvider
}
