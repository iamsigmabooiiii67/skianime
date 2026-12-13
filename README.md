<div align="center">

<img src="design/skianime-mark.svg" width="96" height="96" alt="skianime S/play logo">

# skianime

An Android app for finding anime, keeping a watchlist, and watching episodes.

[![status](https://img.shields.io/badge/status-early%20development-orange)](#roadmap)

</div>

## What it does

Browse the current season from AniList, search for a title, read the details, then play an episode. AniList and MyAnimeList accounts are optional and only needed for list tracking.

Episode playback and downloads first resolve sources through `https://api.banime.top`. After 1.2 seconds, built-in providers join a slow server lookup, with at most two providers active at once. The app checks direct media and its built-in relay to choose a working route. No network configuration is required.

## Features

- Seasonal charts from AniList, sorted by popularity
- Trending spotlight carousel with the top 5 shows, auto-advancing
- Full catalogue browser with genre, format and status filters, sort options, and endless scrolling
- Weekly airing calendar with a day picker, local airing times and per-episode reminders
- Search across AniList's catalogue, with saved history, quick suggestions, year/format/status filters and paged results
- Detail screen with cover, score, genres, synopsis, related seasons and recommendations
- Episode lists from built-in providers and AniList episode counts
- Source resolution through the server, with eight built-in providers as fallback
- Source picker loaded from the server's provider catalog, with resolution timing
- HLS and MP4 playback with ExoPlayer, including a subtitle picker
- Rounded player controls, animated transitions, a slim timeline and a landscape settings panel
- Built-in media relay for playlists, segments, and byte-range requests, with direct fallback
- Video quality selection when a stream provides multiple resolutions
- Double-tap five-second seeking and right-side press-and-hold 2x playback
- TV remote seeking in ten-second steps, play/pause, and focusable skip, subtitle and Settings controls
- Hardsub/Softsub labels and selection of embedded or external subtitle tracks
- Intro and outro ranges drawn on the playback timeline when AniSkip timings are available
- Sub and dub switching from the player or Settings
- Automatic fallback to the next source when playback errors or never starts
- Update checks against GitHub releases, with download and install from Settings
- Continue watching with progress, remaining time, direct resume and removal; saved playback speed, optional autoplay, sleep timer and screen lock
- Connect AniList or MyAnimeList through browser sign-in, then track a title on your own account
- New episode notifications for shows on your AniList watching list
- Material 3 UI with light, dark, and system theme modes, an optional glass interface style, and Material You dynamic color on Android 12+
- Artwork cards, a rose accent palette, and grouped Settings with optional account help
- S/play branding with adaptive launcher icons and Android 13+ themed icon support
- Player opens in landscape and hides system bars while it runs
- Subtitle picker with an off switch, defaulting to the English track
- Navigation rail on tablets and an Android TV launcher entry with remote-friendly focus
- Watch-data export and import, so a reinstall does not lose progress
- A download folder option for TVs without a system file picker
- Resumable MP4 and HLS downloads, episode batches, unmetered-only transfers, concurrency controls, a dedicated Downloads page with storage totals, and optional auto-download of new tracked episodes
- Local Library with favorites and Planning, Watching, Completed, Paused or Dropped status, independent of AniList and MAL accounts
- Shared playback cache with a configurable size limit
- Saved subtitle size, background, timing and language/off preferences for online and offline playback
- Approved, encrypted account pairing from a signed-in phone to another device
- Phone picture-in-picture with play/pause actions on supported devices

## Build

Requirements: JDK 17 or newer, Android SDK 36. The app runs on Android 7.1 (API 25) and up, and targets API 36. The build ships 32-bit (`armeabi-v7a`, `x86`) and 64-bit (`arm64-v8a`, `x86_64`) native libraries.

Release APKs are built and verified in GitHub Actions. The preview workflow on `player-ui-refresh` uploads the `skianime-universal-release` artifact and does not publish a release. Run the backend tests with:

```bash
npm --prefix source-server test
```

The SDK path is read from `local.properties` (not committed):

```
sdk.dir=/path/to/Android/Sdk
```

Builds use the committed key at `keystore/skianime.jks` so APKs from different CI runs share a signature and can update each other. The key is public and only meant to keep hobby builds installable; it is not a secret. Moving to a private signing key would require existing installs to uninstall once and reinstall, so that change needs an explicit migration release.

GitHub Actions builds the signed release APK and uploads it as the `skianime-universal-release` artifact. Published APKs are attached to GitHub releases for the in-app updater after release approval.

## Accounts

Both services are optional. In Settings, choose "Connect AniList" or "Connect MyAnimeList", sign into the service in your browser, and approve access. The browser returns to Skianime automatically. Users do not need to create an API application or copy tokens.

The Android application registrations use these public Client IDs and callbacks:

| Service | Client ID | Redirect URI |
| --- | --- | --- |
| AniList | `59042` | `com.skianime.app://oauth/anilist` |
| MyAnimeList | `8b0acabb56e33ac1c5c7490345939b0f` | `com.skianime.app://oauth/mal` |

AniList uses its mobile implicit flow with `client_id`, `response_type=token`, and a fresh `state`. The redirect comes from AniList's application registration; passing `redirect_uri` in the implicit authorization request can cause `unsupported_grant_type` after browser login. MAL uses an authorization code with an explicit redirect and a fresh PKCE verifier; MAL currently supports only the `plain` challenge method. Neither flow includes a client secret. Callbacks require the exact registered scheme, host, and path, plus matching single-use state from a request started within 15 minutes. Pending requests survive process restarts.

Account tokens and pending sign-in credentials are encrypted with AES-GCM using a device-bound Android Keystore key and saved outside Android backups. Existing manually entered tokens migrate from general settings and their plaintext copies are removed. Disconnect removes the saved account from the device; access can also be revoked in the service's account settings. A pending sign-in or refresh cannot restore a disconnected account.

AniList requires reconnecting when its token expires. MAL renews tokens automatically before expiry or after one unauthorized response and saves rotated refresh tokens. If renewal fails, reconnect in Settings. Public AniList browsing does not send an account token, so an expired connection does not block discovery.

Manual token entry remains under "Manual token entry / TV help" for devices without a browser. These tokens are verified before replacing an existing connection. A manually entered MAL access token has no refresh token and cannot renew automatically.

To use a signed-in phone with a TV, open Settings > Accounts on the receiving device and start pairing. Enter its code on the phone, compare the security numbers displayed on both devices, approve the sender on the TV, then confirm sending on the phone. Codes expire after three minutes. The devices encrypt complete account sessions before transfer, and the receiver validates every included account before saving them together. Disconnecting or starting a newer sign-in prevents an older transfer from overwriting it.

Tracking uses the service you pick in the "Add to list" dialog. AniList entries use the AniList id. MAL entries use the `idMal` field returned by AniList, so the title needs a MAL mapping. Changing list status preserves the service's watched progress. Selecting Completed sends the total episode count only when it is known.

## Playback

The app sends anime metadata, episode number, requested audio, quality, and excluded providers to `POST https://api.banime.top/api/v1/resolve`. Explicit automatic quality is sent as `null`; choices such as `720p` remain strings. Default AniLight playback requests 720p to reduce buffering. It maps the returned direct HLS or progressive media URL, provider page, and subtitles into ExoPlayer playback or the episode downloader. Requests use `User-Agent: ski-animeapp/1.1` without a bearer token, and returned audio must match the request.

The app reads `GET /api/v1/providers` and caches the catalog for one minute. Automatic lookup tries implemented providers for the requested audio, with two concurrent requests and a seven-second deadline per provider. Every resolve request sends an explicit `providerId`; failed server providers are sent as `excludeProviderIds`. The source picker uses the same catalog and can pin one provider. New server providers appear without an app update, and source checks run at most two at a time.

Built-in providers join automatic lookup after a 1.2-second server head start. The shared scheduler allows at most two active lookups and cancels losing requests. The eight built-in providers are AniZone, AniHQ, AniLight, Anikoto, AniCrush, KickAssAnime, ANV, and 123Anime. Ranking records resolution speed and playback success separately for Sub and Dub; repeated failures temporarily reduce a provider's priority. Manual selection still takes priority. Providers with an explicit audio mismatch are skipped. Browser-only sources are held back until direct streams have been tried and are disabled on Android TV.

`AniZoneProvider` searches AniZone by title, matches the best result, reads the show page, and pulls the HLS manifest and subtitle tracks out of the player payload. `AniHqProvider` uses the WordPress AJAX search, resolves the series post and episode list, verifies the requested audio variant, and extracts direct streams from its player sources before using a WebView. Its Sub/Dub matching and host-specific extraction were informed by [Anivexa-API](https://github.com/walterwhite-69/Anivexa-API). `AniLightProvider` matches on AniList ids, verifies a source session, and resolves MP4 streams plus VTT subtitles through signed tokens. `AnikotoProvider` searches by title, walks the episode and server AJAX endpoints, then decrypts the MegaPlay payload. `AniCrushProvider` looks the title up in AniCrush's catalogue API to get its MyAnimeList id and plays it through MegaPlay. `OneTwoThreeAnimeProvider` searches the title, requests the episode info, reads the embed page, and resolves the HLS source. `MegaPlayResolver` holds the MegaPlay decoding shared by Anikoto and AniCrush. `KickAssAnimeProvider` uses the KAA JSON API for search, episode lists and its HLS manifests. `AnvProvider` posts the AniList id to ANV and reads the sub or dub variants, including their subtitle tracks.

123Anime episode IDs come from the matching episode's `data-base` and `data-id` in `/ajax/film/sv`. Guessing a path such as `<slug>/1/2` returns episode 1 even when episode 2 was requested. A missing episode or failed episode list makes the provider fail so another source can be tried.

Streams play through ExoPlayer. Direct media gets a 250 ms head start before a relay probe, and the first validated response chooses the route. The app remembers that choice for three minutes and tries the alternate route after a playback failure. Relay URLs use `/api/proxy?url=<encoded stream.url>&referer=<encoded stream.pageUrl>`, preserving signed query parameters. Subtitles follow the chosen route. For native fallback sources, `EmbedResolver` can extract direct HLS or MP4 from player pages; unresolved browser pages can use an in-app WebView on non-TV devices.

The shared disk cache defaults to 256 MB. Settings > Playback storage can turn it off, choose 128, 256 or 512 MB, or clear it. Resizing and clearing wait until playback closes. Repeated buffering lowers automatic adaptive quality to 480p/1.2 Mbps; automatic AniLight MP4 playback reloads at 480p and retains the playback position. Manual quality choices remain available.

On TV, the player takes remote focus when it opens. Left/Right seek ten seconds while the video or timeline has focus, and OK toggles play/pause. Up/Down move between the timeline and buttons. The remote's rewind/fast-forward keys also seek, and Menu opens playback options. The skip button is available during an opening or ending; the remote's Next key also skips an active segment. Intro ranges are cyan and outro ranges are purple, independent of automatic skipping.

The Sub badge identifies Hardsub or Softsub using provider metadata and the stream's caption tracks. Embedded captions are selectable in the subtitle menu. Before a stream's tracks have loaded, an unknown type stays unreported. A Sub stream with no separate caption track after discovery is labelled Hardsub.

The download folder chooser on TV includes an app folder and an option to browse through the system picker. Devices without a working picker can save to the app folder. Its files remain available for offline playback and can be removed from Downloads; uninstalling Skianime removes that folder.

The audio preference is stored locally and can be changed from the player or Settings. When a source only has one audio track, the player keeps it and the button still lets you ask for the other, which triggers a reload with the fallback order for that audio.

If a stream returns a player error, reports no video track, or stalls, the app tries the alternate network route before resolving another provider. Supported phones can continue playback in picture-in-picture with play/pause actions. Closing the player or PiP releases playback resources.

The subtitle menu applies size, background, timing offset and saved language/off preferences to online and downloaded episodes. Returning from playback restores the selected episode and list position on TV.

Streams come from third-party sites. If their markup changes, episode resolution breaks until the provider is updated.

The built-in media relay is `https://api.banime.top/api/proxy`. Requests to it send `User-Agent: ski-animeapp/1.1` and require no token. Relay controls are hidden from Settings. For a separate Cloudflare Pages relay deployment, see [`cloudflare-proxy/README.md`](cloudflare-proxy/README.md).

## Downloads

Choose episodes or an episode range from the detail screen, then select the folder, Sub/Dub audio and quality. Settings includes an unmetered-only option and a global limit of one to three simultaneous downloads. Entries and notifications identify the show, episode, audio and quality.

Pause keeps partial files and stops that transfer. Resume or Retry continues from verified checkpoints; Cancel stops automatic work while retaining the partial files, and Remove deletes the saved episode files. An interrupted MP4 resumes only when its byte ranges and resource identity match. HLS downloads checkpoint their media resources and write local playlists after those resources complete. A changed resource restarts safely. Keep access to the selected folder so the app can resume and play the download.

## Notifications

The app schedules a WorkManager check every 6 hours. With an AniList token set, it reads your current and repeating list entries, compares the next airing episode with your progress, and posts a notification when exactly the next episode is out. Toggle this in Settings or run a check immediately with "Check now".

Notifications need the Android 13+ permission, which the app asks for on first launch.

## Project layout

```
app/src/main/java/com/skianime/app/
  data/
    AniListApi.kt        GraphQL queries, list mutations, viewer check, airing list
    MalApi.kt            MAL list updates and viewer check
    AniZoneProvider.kt   title match, episode scrape, HLS extraction
    AniHqProvider.kt     WordPress search, episode list, sub/dub embeds
    AniLightProvider.kt  AniList id match, signed MP4 sources and VTT tracks
    AnikotoProvider.kt   AJAX episode/server walk, MegaPlay decryption
    OneTwoThreeAnimeProvider.kt  embed page and HLS resolution
    AnimeRepository.kt   fallback ordering for episodes and sources
    SourceProxyApi.kt    server provider catalog and episode resolution
    MediaRelay.kt        relay URL encoding and original media URL recovery
    UpdateChecker.kt     GitHub release check, APK download, install intent
    SettingsStore.kt     token and notification storage
    LocalLibraryStore.kt local favorites and list status
    EpisodeNotifier.kt   new episode checks and notifications
  ui/
    HomeScreen.kt        spotlight, continue watching, seasonal grid
    CatalogScreen.kt     full catalogue with endless scrolling
    CalendarScreen.kt    weekly airing schedule
    SearchScreen.kt      search
    DetailScreen.kt      info, episodes, watched marks, tracking dialog
    PlayerScreen.kt      ExoPlayer, subtitles, speed, WebView fallback
    DownloadsScreen.kt   saved episodes and transfer controls
    LibraryScreen.kt     local favorites and list status
    SettingsScreen.kt    tokens, theme, notifications
```

## Roadmap

- [x] Android project and Material 3 shell
- [x] AniList browsing and search
- [x] AniZone episode and stream resolution
- [x] AniHQ fallback provider
- [x] AniLight, Anikoto, and 123Anime source providers
- [x] Sub and dub switching
- [x] Automatic source fallback during playback
- [x] In-app update checks and APK install
- [x] AniList and MAL list tracking
- [x] Trending spotlight carousel
- [x] New episode notifications
- [x] Catalogue and airing calendar
- [x] Continue watching and episode progress
- [x] Browser OAuth flows for AniList and MyAnimeList
- [x] AniCrush fallback
- [x] Tablet layout with navigation rail

## License

Original project material uses custom source-available terms. You may view it
and use official, unmodified releases. Written permission is required to
modify or reuse covered project material. Anime, provider sites, APIs, and
third-party components are not covered and remain subject to their own rights
and terms. See [LICENSE](LICENSE) for details.
