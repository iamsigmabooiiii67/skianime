<div align="center">

<img src="design/skianime-mark.svg" width="96" height="96" alt="skianime S/play logo">

# skianime

An Android app for finding anime, keeping a watchlist, and watching episodes.

[![status](https://img.shields.io/badge/status-early%20development-orange)](#roadmap)

</div>

## What it does

Browse the current season from AniList, search for a title, read the details, then play an episode. AniList and MyAnimeList accounts are optional and only needed for list tracking.

Skianime plays an existing download when the show, episode and audio match. For online playback and downloads it asks `https://api.banime.top` for a stream. Built-in providers join a slow lookup after 1.2 seconds. The app checks direct and relayed playback and uses the first working route.

## Current development status

`main` contains the v0.9.29 preview. See [GitHub Releases](https://github.com/iamsigmabooiiii67/skianime/releases/latest) for the published APK and [Actions](https://github.com/iamsigmabooiiii67/skianime/actions/workflows/android-preview.yml) for preview checks. The December v0.9.28 assessment in [plan.md](plan.md) is historical.

## Features

- Seasonal charts from AniList, sorted by popularity
- Trending spotlight carousel with the top 5 shows, auto-advancing
- Full catalogue browser with genre, format and status filters, sort options, and endless scrolling
- Weekly airing calendar with a day picker, local airing times and per-episode reminders
- Search across AniList's catalogue, with saved history, quick suggestions, a year picker from 1900 through next year, format/status filters and paged results
- Detail screen with cover, score, genres, synopsis, related seasons and recommendations
- Episode lists from built-in providers and AniList episode counts
- Server source resolution with on-device fallback
- Source picker loaded from the server's provider catalog, with resolution timing
- HLS and MP4 playback with ExoPlayer, including a subtitle picker
- Rounded player controls, animated transitions, a slim timeline and a landscape settings panel
- Built-in media relay for playlists, segments, and byte-range requests, with direct fallback
- Video quality selection when a stream provides multiple resolutions
- Configurable touch gestures, seek intervals and right-side press-and-hold 2x playback
- TV remote seeking, play/pause, and focusable skip, subtitle and Settings controls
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

Android builds and tests run exclusively in GitHub Actions. The preview workflow on `main` and `player-ui-refresh` uploads the `skianime-universal-release` artifact and does not publish a release. Run deterministic backend tests locally with:

```bash
npm --prefix source-server test
node --experimental-strip-types --test cloudflare-proxy/test/*.test.mjs
python3 -m unittest discover -s scripts -p 'test_*.py' -v
```

Use Node 22 for the relay suites. Live provider probes are excluded from standard regression runs. The separate manual `Provider live probes (opt-in)` workflow requires confirmation before contacting provider sites.

The SDK path is read from `local.properties` (not committed):

```
sdk.dir=/path/to/Android/Sdk
```

Builds use the committed key at `keystore/skianime.jks` so APKs from different CI runs share a signature and can update each other. The key is public and only meant to keep hobby builds installable; it is not a secret. Moving to a private signing key would require existing installs to uninstall once and reinstall, so that change needs an explicit migration release.

GitHub Actions builds the signed release APK and uploads it as the `skianime-universal-release` artifact. Published APKs are attached to GitHub releases for the in-app updater after release approval.

Tag pushes build artifacts without publishing. To publish an approved candidate, manually dispatch the release workflow on its existing version tag, enable `publish_release`, repeat the tag in `confirm_tag` and provide an HTTPS link to phone/TV results for that commit. The `release` environment must have required reviewers and self-review prevention configured in GitHub Settings. Reviewers must verify the device evidence and artifact identity; the workflow cannot establish that hardware checks occurred.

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

The app sends anime metadata, episode number, audio, quality and excluded providers to `POST https://api.banime.top/api/v1/resolve`. Automatic quality is `null`. Choices such as `720p` remain strings. The app checks that the returned audio matches the request and passes the HLS or progressive media URL, provider page and subtitles to ExoPlayer or the downloader.

The source picker caches `GET /api/v1/providers` for one minute. It lists the server's registered choices for the requested audio and lets you pin a provider. With managed or per-device access, automatic lookup sends one request with `providerId` set to `null`. The server tries up to two providers at a time, gives each seven seconds and stops after 15 seconds. Repeated server failures move on-device providers to the front of the queue for that audio mode.

The [deployment guide](source-server/docs/deployment.md) covers bearer authentication, provider probes and Android managed configuration. The checked-in registry, last checked on 2026-12-14, enables AniZone Sub and AniLight Sub and Dub. That is historical verification, not a current availability claim. Each deployment must check coverage on its own host. AnimeOnsen has fixture tests and needs credentials and live checks before registration. AniHQ is disabled. The 123Anime adapter has exact-episode tests, but its hostname failed those staging checks.

On-device lookups rank sources by resolution time and playback history separately for Sub and Dub. When a server reports a registry at least seven days old, built-in sources start alongside the server instead of waiting. Manual selection takes priority. Android TV skips browser-only sources. The app rejects explicit audio mismatches on all devices.

123Anime episode IDs come from the matching episode's `data-base` and `data-id` in `/ajax/film/sv`. Guessing a path such as `<slug>/1/2` returns episode 1 even when episode 2 was requested. A missing episode or failed episode list makes the provider fail so another source can be tried.

Streams play through ExoPlayer. Direct media gets a 250 ms head start before a relay probe, and the first validated response chooses the route. The app remembers that choice for three minutes and tries the alternate route after a playback failure. Relay URLs use `/api/proxy?url=<encoded stream.url>&referer=<encoded stream.pageUrl>`, preserving signed query parameters. Subtitles follow the chosen route. Provider implementations can return browser-only playback for an in-app WebView on non-TV devices. The retained `AniHqProvider` and `EmbedResolver` are not part of the active repository provider list.

The shared disk cache defaults to 256 MB. Settings > Playback storage can turn it off, choose 128, 256 or 512 MB, or clear it. Resizing and clearing wait until playback closes. Repeated buffering lowers automatic adaptive quality to 480p/1.2 Mbps; automatic AniLight MP4 playback reloads at 480p and retains the playback position. Manual quality choices remain available.

On TV, the player takes remote focus when it opens. Left/Right seek ten seconds while the video or timeline has focus, and OK toggles play/pause. Up/Down move between the timeline and buttons. The remote's rewind/fast-forward keys also seek, and Menu opens playback options. The skip button is available during an opening or ending; the remote's Next key also skips an active segment. Intro ranges are cyan and outro ranges are purple, independent of automatic skipping.

The Sub badge identifies Hardsub or Softsub using provider metadata and the stream's caption tracks. Embedded captions are selectable in the subtitle menu. Unknown subtitle types stay unknown after discovery; missing separate caption tracks do not establish that a stream is hardsubbed.

The download folder chooser on TV includes an app folder and an option to browse through the system picker. Devices without a working picker can save to the app folder. Its files remain available for offline playback and can be removed from Downloads; uninstalling Skianime removes that folder.

The audio preference is stored locally and can be changed from the player or Settings. When a source only has one audio track, the player keeps it and the button still lets you ask for the other, which triggers a reload with the fallback order for that audio.

If a stream returns a player error, reports no video track, or stalls, the app tries the alternate network route before resolving another provider. Supported phones can continue playback in picture-in-picture with play/pause actions. Closing the player or PiP releases playback resources.

The subtitle menu applies size, background, timing offset and saved language/off preferences to online and downloaded episodes. Returning from playback restores the selected episode and list position on TV.

The player preloads during the final 20 seconds (or final fifth of short media). A prefetch stays eligible for up to one minute to cover the full autoplay countdown. Navigation holds it for at most 30 seconds and respects the original expiry, audio, quality and route settings. If a fresh stream fails its route check, the player retries with another provider. On TV the end prompt has its own focus window: press OK to advance, or move right for Replay and Cancel autoplay. Back exits playback.

Streams come from third-party sites. If their markup changes, episode resolution breaks until the provider is updated.

The bundled server requires authenticated requests. Managed installations use `source_api_token`; other phones and TVs can enter an operator-issued device key under **Settings → Source access**. The app verifies it before saving it in encrypted device storage. Direct media requests omit the key. Without a key, the app stays compatible with legacy public services and on-device providers. A server rejecting access is skipped for one minute. See [deployment](source-server/docs/deployment.md) for setup and revocation.

## Downloads

Choose episodes or an episode range from the detail screen, then select the folder, Sub/Dub audio and quality. Settings includes an unmetered-only option and a global limit of one to three simultaneous downloads. Entries and notifications identify the show, episode, audio and quality.

Pause and Cancel keep partial files. Resume or Retry continues from verified checkpoints. An interrupted MP4 resumes only when its byte ranges and resource identity match. HLS downloads checkpoint their media resources and write local playlists after those resources complete. Keep access to the selected folder so the app can resume and play the download.

Bulk cleanup covers failed and cancelled entries in the current filter. To delete completed episodes in bulk, open Completed. Review the episode names and sizes before confirming. Offline autoplay requires the immediately following episode with the same audio and prefers the current quality. Use the episode picker to jump over a gap. The sleep timer keeps its original deadline across episodes.

Running download counters update immediately on screen and are saved at most every five seconds while they change. Pause, completion and other state changes trigger an immediate save. Skianime saves the request before scheduling a download. If the app closes between those steps, the download appears as **Paused** after restart. Select **Resume** to continue from its checkpoint.

## Watch-data backups

Watch history, local library membership and download records migrate to Room on a background thread. The app keeps a compatible preference copy for rollback and merges edits made while Room is unavailable when it reopens. Removing a favorite keeps its library status if it has one. Playback marks an episode watched locally and queues connected-account sync at 90% or at playback end, while retaining the exact resume point until the episode ends.

Settings exports the existing version-1 JSON format. Import accepts UTF-8 files up to 2 MiB and validates the complete backup before changing saved data. Unsupported versions, invalid IDs/progress and duplicate entries are rejected. Continue Watching is limited to 24 entries. Imported keys replace their matching saved values; keys absent from the backup are preserved. Account credentials are not included.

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
    AniHqProvider.kt     retained, inactive provider implementation
    AniLightProvider.kt  AniList id match, signed MP4 sources and VTT tracks
    AnikotoProvider.kt   AJAX episode/server walk, MegaPlay decryption
    OneTwoThreeAnimeProvider.kt  embed page and HLS resolution
    AnimeRepository.kt   fallback ordering for episodes and sources
    SourceProxyApi.kt    server provider catalog and episode resolution
    MediaRelay.kt        relay URL encoding and original media URL recovery
    UpdateChecker.kt     GitHub release check, APK download, install intent
    SettingsStore.kt     app preferences and managed source configuration
    AccountStore.kt      encrypted account sessions and sign-in state
    LocalLibraryStore.kt local favorites and list status
    EpisodeNotifier.kt   new episode checks and notifications
  ui/
    HomeScreen.kt        spotlight, continue watching, seasonal grid
    CatalogScreen.kt     full catalogue with endless scrolling
    CalendarScreen.kt    weekly airing schedule
    SearchScreen.kt      search
    DetailScreen.kt      info, episodes, watched marks, tracking dialog
    PlayerScreen.kt      online source selection and playback
    OfflinePlayerScreen.kt downloaded episodes and file availability
    VideoPlayer.kt       Media3 player and native controls
    EpisodeSwitch.kt     episode route validation and retries
    EpisodeProgress.kt   shared local and remote completion policy
    EpisodeEndOverlay.kt end prompt and autoplay countdown
    DownloadsScreen.kt   saved episodes and transfer controls
    LibraryScreen.kt     local favorites and list status
    SettingsScreen.kt    tokens, theme, notifications
```

## Roadmap

The current stabilization work and preserved v1.0 product roadmap are in [plan.md](plan.md). Release records and physical-device evidence are in [TASKS.md](TASKS.md); old specifications retain historical results.

- [x] Android project and Material 3 shell
- [x] AniList browsing and search
- [x] AniZone episode and stream resolution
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
