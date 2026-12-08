# Smart Music Discovery & Download Manager

Implementation notes for the Smart Music enhancement (SRS "Smart Music Discovery & Download Manager").
The existing library, playback engine and navigation are unchanged apart from the integration points
listed at the end.

## Download-source strategy (the key product decision)

Finding a song and being allowed to download it are different things, so providers are split in two:

| Provider | Role | Key needed | Downloads |
| --- | --- | --- | --- |
| Spotify Web API | Playlist & track metadata (taste source) | Client id (PKCE, no secret) | Never |
| Deezer | Related artists, top tracks, releases, popularity, 30 s previews | No | Never |
| iTunes Search | Search results, previews | No | Never |
| MusicBrainz | Artist genre tags when Spotify has none | No | Never |
| Jamendo | Creative Commons music; per-track `audiodownload_allowed` flag | Client id | Yes, only when allowed |
| Internet Archive | Creative Commons / public domain audio, with SHA-1 per file | No | Yes, licensed items only |

The app never extracts Spotify or YouTube audio, never bypasses DRM, and only downloads from providers whose
catalogue is explicitly licensed for download. Most commercial songs are therefore **preview-only**; the UI
says so ("Preview only" / "No authorized download") instead of pretending otherwise. Adding a legal source means
implementing `MusicProvider` and binding it `@IntoSet` in `ProviderModule`.

## Developer setup

Add to the untracked `local.properties` (or set the matching environment variables on CI):

```properties
# https://developer.spotify.com/dashboard — create an app, add the redirect URI below
spotify.clientId=<your Spotify client id>
# https://devportal.jamendo.com — free developer account
jamendo.clientId=<your Jamendo client id>
```

Spotify app settings: redirect URI `musicplayercompose://spotify-auth`, Web API enabled. Apps in Spotify's
development mode can only be used by accounts added to the app's user list, and cannot read Spotify-curated
playlists (e.g. "Today's Top Hits"); the import screen explains the resulting 403 to the user.

Both values are public client identifiers, not secrets. Without them the app still builds and runs: Spotify
import shows a "not set up in this build" card, Jamendo is listed as "not configured", and discovery, search,
previews and Internet Archive downloads keep working. Recommendations can also be learned from local listening
(plays and favourites) without any Spotify import.

## Architecture

All new code lives under `smart/` (domain + data) and `feature/smart/` (UI), following the existing
MVVM + repository layering with Hilt, Room, WorkManager, Retrofit/OkHttp, DataStore and Coil.

| SRS module | Code |
| --- | --- |
| Spotify Integration | `smart/spotify` — link parser (share text, `spotify:` URIs, short links), PKCE auth, Keystore-encrypted token store, paginated importer |
| Music Taste Engine | `smart/taste/TasteEngine` (pure), `TasteRepository` (persists weights, keeps user corrections) |
| Music Discovery | `smart/discovery/DiscoveryEngine`, `RecommendationScorer` (pure), `ArtistEnricher` (MusicBrainz) |
| Online Search | `smart/search/OnlineSearchRepository` (merges providers, links previews to downloadable copies) |
| Download Engine | `smart/download/DownloadEngine`, `HttpTransfer` (resumable, pure), `AudioFiles` (validation, ID3 tagging) |
| Download Scheduler | `DownloadWorker` / `DownloadScheduler` (WorkManager, Wi-Fi/battery constraints, foreground `dataSync`) |
| Smart Storage Manager | `smart/storage/StoragePlanner` (pure rules), `StorageManager`, `SmartDownloadManager` |
| Music Metadata | provider DTOs, `Id3Tagger`, MediaStore columns on insert |
| Local Music Integration | `LocalMusicWriter` — MediaStore `Music/Smart Downloads` (Android 10+), app music dir + media scan (7–9), or a SAF folder |

Room schema v2 adds the nine SRS entities (`imported_playlists`, `playlist_tracks`, `music_preferences`,
`favorite_artists`, `discovered_songs`, `download_tasks`, `downloaded_songs`, `storage_configuration`,
`download_history`) through an auto-migration from v1; library data is untouched.

### Key rules

- **Duplicates** are blocked at enqueue (normalised title + primary artist against the local library,
  existing downloads and the queue) and after download (SHA-256 of the file).
- **Storage**: smart downloads respect the total allocation, per-category quotas, a song limit and a minimum
  free-space reserve; manual downloads only need the free-space reserve. Queued downloads reserve their
  estimated size.
- **Priority** (configurable): Manual → Favourite artists → Imported playlists → Highly relevant → General.
  Replacement only evicts lower-priority, unprotected smart downloads, and only in automatic-cleanup mode;
  in manual mode songs wait as "Waiting for space" and resume when space frees up.
- **Protection**: manual, favourite and "kept" songs are never removed automatically (kept songs never, the
  others unless the user explicitly allows it). The user's own music is never touched.
- **Recoverable cleanup**: removals go to the system trash on Android 11+ (restorable for ~30 days); otherwise
  "Re-download" restores from the original provider. Removed songs are not auto-downloaded again.
- **Reliability**: HTTP Range resume, exponential-backoff retries, interrupted tasks re-queued after process
  death, partial files kept private until validated, DB/filesystem reconciliation on every refresh.
- **Security**: HTTPS only; every download URL and redirect must stay on the provider's hosts; Spotify
  tokens encrypted with an Android Keystore AES-GCM key and excluded from backups.

### Background work

- `smart-refresh` (on demand, debounced) and `smart-periodic` (every 12 h): reconcile files → recompute taste →
  enrich genres → refresh discovery (daily) → automatic cleanup → automatic downloads.
- `smart-download-queue`: the download queue; reschedules itself when network/battery settings change. With
  "Background downloads" off, downloads stop when the app leaves the foreground.

## Integration with the existing app

- Bottom navigation: new **Smart** tab (Discover / Explore / Downloads / Storage). Settings moved from the bar to
  a gear icon on Home and Smart to keep five destinations.
- Library search offers "Search online" for the same query.
- Settings has a Smart Music section (Spotify, taste, downloads & storage) and an updated privacy note.
- Finished downloads land in MediaStore, so the existing library sync picks them up automatically.
- The Share Sheet accepts Spotify playlist and song links ("Import to Smart Music").

## Known limitations

- Spotify development-mode restrictions (see setup). Spotify's recommendation/related-artist endpoints are
  not available to new apps, so similarity comes from Deezer.
- Deezer's advanced field search and genre charts currently ignore their parameters; the provider uses plain
  queries and the genre shelf is derived from the recommendation pool instead.
- Language is inferred heuristically (script, genre names, romanised words); users can correct it.
- Runtime behaviour was verified by unit tests, compile checks and live API probes, not on a device.

## Tests

- Unit (`app/src/test/.../smart`): link parsing & PKCE, text matching, language detection, taste engine,
  recommendation scoring, storage planner & duplicates, provider payload parsing, file validation & ID3,
  resumable transfer against MockWebServer.
- Instrumented (`app/src/androidTest/.../smart`): DAO behaviour (including that re-importing a playlist keeps
  its tracks) and the v1 → v2 migration.
