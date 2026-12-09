# Software Requirements Specification

## Scope

Music Player Compose shall help users turn a shared song or playlist link into searchable track metadata, find a recording on YouTube, and build an offline library from available download sources. The reference workflow comes from the supplied static APK analysis. Its runtime behavior and server payloads are unverified.

## Functional requirements

| ID | Requirement | Acceptance criteria |
| --- | --- | --- |
| FR-01 | Import playlist metadata from supported Spotify, YouTube Music, and Deezer links. | A supported public playlist displays tracks in source order with available names, artists, durations, and artwork. Invalid or inaccessible links display an error. |
| FR-02 | Accept public song and playlist links in the same field without requiring a Spotify account. | A song link opens Explore with track metadata. A playlist opens its track list. A private or unreadable link surfaces an error. |
| FR-03 | Provide a **Find on YouTube** action on each imported playlist track and Explore result. | The action opens YouTube search using the track artist and title plus “official audio.” Unicode and punctuation are URL-encoded. If Android has no handler, show an error and keep the current screen open. The user selects the recording. |
| FR-04 | Resolve downloadable copies through the existing provider registry using available title, artist, and duration. | A candidate must pass the existing match threshold and be marked downloadable by its provider. If one query fails to find a match, the registry tries its title-only query. Availability reflects the resulting source. If an artist and title search yields no matching download, Explore can show other downloadable tracks from the artist search. |
| FR-05 | Preview tracks when a preview is available and offer quality selection when the download provider exposes multiple options. | Preview and download controls reflect source availability. The chosen quality is forwarded to the download queue. |
| FR-06 | Queue eligible tracks for offline playback through the existing download manager. | Transfers respect configured network and storage limits. Validated files appear in the local library. Duplicate and interrupted downloads use existing deduplication and recovery rules. |

## Privacy and source constraints

- Spotify metadata comes from public embed pages and oEmbed. Opening music links uses no account credentials.
- YouTube receives the artist and title when the user opens the search action. The in-app download manager checks Jamendo and Internet Archive first, then Wikimedia Commons. Commons matches require a recognized license URL and a supported audio file on Wikimedia’s media host.
- Playback continues to use the existing Android media player. The implementation has no dependency on SpotPremium's servers, embedded browser add-on, or packaged Python runtime.

## Reference features outside this implementation

The reference APK analysis also describes automatic YouTube candidate selection, direct stream resolution, extractor fallback, lyrics lookup, remote fallback, and update and telemetry endpoints. These are reference features only. This revision adds the user-selected YouTube search workflow, while the download path in FR-04 through FR-06 is the app's licensed-source workflow.

## Verification

- Import a public Spotify playlist and use **Find on YouTube** on a track.
- In Explore, search for a track with Unicode or punctuation in its title and verify the YouTube query retains those characters.
- Try launching YouTube on a device without an external HTTPS handler and verify that the current screen remains open with an error message.
- For a licensed match, verify that the download still enters the queue and appears in the local library after completion.

## On-device YouTube downloads

The Android app uses [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor) to read public YouTube playlist pages, look up songs, and resolve audio directly on the device. The phone needs internet access. The download worker uses the original M4A or WebM stream and keeps the existing Wi-Fi and storage preferences. WebM downloads use the Downloads folder on Android 10 and later when the default storage destination is selected.

