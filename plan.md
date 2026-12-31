# Skianime development plan

## Current preview: v0.9.29

The current branch includes the published v0.9.28 player, TV remote and offline playback improvements, per-device source access and the Room migration. See [TASKS.md](TASKS.md) for current verification work. The following dated audit and its constraints describe the earlier stabilization pass.

## Historical assessment and stabilization

Assessment date: 2026-12-22. The audit covered `/home/besi/skianime`, including the existing uncommitted v0.9.28 player work. The sibling website was outside scope. The product roadmap below is preserved; future feature phases are not part of this stabilization pass.

The audit found release-blocking playback defects and relay security/correctness problems. v0.9.28 must remain unreleased until the fixes pass Actions and the required physical-device checks. Implementation and verification are tracked separately: adding a test is not evidence that it passed.

### Baseline and preservation rules

| Item | Audit baseline |
|---|---|
| Branch | `player-ui-refresh` |
| HEAD | `1244b1f`, Prepare v0.9.27 release |
| Working version | v0.9.28, version code 37 |
| Existing changes | 15 modified tracked files and 9 untracked files, including this plan |
| Project size | 234 non-generated files; Android production Kotlin: 84 files / 18,218 lines |
| Android tests | 28 unit-test files / 130 declarations; 2 UI-test files / 8 declarations |
| Backend | 26 production JavaScript files / 2,650 lines; 8 test files / 48 tests |

- Preserve all existing player work, accounts, downloads, progress, preferences, signing compatibility, ARMv7 and Android TV support.
- Keep `api.banime.top` as the server address, with optional relay routing and direct fallback.
- Keep `prompt.md` local and untracked; add it to `.gitignore`.
- Do not commit, push, deploy, publish, trigger paid services, or install an APK during this implementation pass without separate authorization.
- Authorization update: the user approved committing/pushing `player-ui-refresh`, running preview/regression Actions, and verifying the resulting preview on the connected phone. Release publication and backend deployment remain unauthorized.
- Build Android only through GitHub Actions. Do not run Gradle Android compilation or tests locally.
- Use local synthetic fixtures for backend and relay checks. Do not contact production or live providers for regression tests.
- A pre-edit snapshot of tracked and untracked files was saved at `/tmp/opencode/skianime-audit-baseline` for integration review. That temporary snapshot and the earlier phone screenshots/APK are no longer present in the resumed environment; the committed assessment records their original results.

### Architecture and implemented functionality

| Path | Responsibility |
|---|---|
| `app/` | Single-activity Android app, Compose UI, Media3 playback, resources and tests |
| `baselineprofile/` | Startup/Settings profile generation and benchmarks |
| `source-server/` | Node source resolution, authenticated media relay, pairing and provider checks |
| `cloudflare-proxy/` | Optional alternate relay |
| `.github/workflows/` | Regression, preview and release pipelines |
| `scripts/` | UI screenshots and performance checks |
| `design/`, `specs/` | Branding assets and historical requirements/verification |
| `keystore/` | Deliberately public, documented APK signing key |

The app uses manual dependency construction in `SkianimeApp.kt` / `AppContainer`. `MainActivity` opens the navigation graph; screens call `AnimeRepository`, AniList/MAL services and the source server or native provider fallback. `MediaRoutes` chooses direct/relayed access; Media3 plays the result, and WorkManager downloads local media. JSON in SharedPreferences stores most application state. Metadata, artwork, download checkpoints and media bytes also use disk caches/files. Room is not implemented.

Existing functionality includes discovery/search/catalogue/calendar/details, favorites and local lists, Continue Watching, AniList/MAL account sync, provider fallback, subtitle and skip controls, PiP, TV navigation, resumable/batch downloads, offline playback, device account pairing and GitHub APK updates.

Dependency baseline: Kotlin 2.4.21, AGP 8.13.2, Gradle 8.14.3, Compose BOM 2026.06.01, Media3 1.5.1, OkHttp 4.12.0, coroutines 1.9.0; minSdk 25 and target/compileSdk 36. The Node service uses native fetch and standard-library APIs with no declared npm runtime dependencies. CI/deployment use Node 22.

Eight backend adapters exist, but the checked-in registry, last checked 2026-12-14, enables AniZone Sub and AniLight Sub/Dub only. Fixture success does not establish live availability.

### Findings and acceptance criteria

Line references below describe the audit baseline and may move as code is extracted.

| ID | Priority | Finding and evidence | Required result |
|---|---|---|---|
| A01 | Blocker | `PlayerScreen.kt:1719,1753,1924`: `activeMediaId` remains null, while Media3's default item ID is an empty string. Guards discard track, first-frame, completion and error callbacks. The stall monitor can replace healthy playback. | Match event identity to each prepared item before preparation; test first frame, tracks, errors, completion and stale events. |
| A02 | Blocker | `PlayerScreen.kt:2065`: touch lock sets `PlayerView.player` to null. Media3 clears its video surface and subtitle cues. | Keep the player attached while disabling controls, gestures and remote actions; test locking/unlocking. |
| A03 | High | `PlayerScreen.kt:1713,1811` and animated navigation in `App.kt`: overlapping players create MediaSessions with the same default ID. Media3 throws on duplicate active IDs. This lifecycle path was not reproduced on a device. | Give playback resources explicit ownership and safe release; test overlapping sessions/recreation, audio focus and disposal. |
| A04 | High | `AniZoneProvider.kt:24,49` and `AnimeRepository.kt:343`: the native provider labels a returned stream with the requested audio and is included in Dub fallback, despite being Sub-only. | Reject unsupported audio before requests; remove AniZone from Dub choices; test actual capability parity. |
| A05 | High | `cloudflare-proxy/functions/api/proxy.ts:208,231`: unapproved HLS child URLs are left intact. `PlayerScreen.kt:1897` supplies relay authorization as a default for all requests. A local fixture reproduced passthrough; credentials can follow the resulting external request. | Reject unsafe playlist children and scope authorization to the exact configured relay origin, including redirects, playback, subtitles and preloading. |
| A06 | High | `source-server/src/relay.js:12,180` / `server.js:263`: native fetch decompresses bytes but the relay preserves compressed Content-Length without Content-Encoding. A local gzip fixture produced 5,200 actual bytes with length 100. | Forward consistent response headers/bytes; test compressed subtitles/media and real HTTP proxy routing, ranges, aborts and errors. |
| A07 | Medium | `OfflineEpisodeAvailability.kt:59` misses `#EXT-X-MAP:URI=...`, which `EpisodeMediaSaver.kt:187` writes. Missing initialization files can pass validation. | Validate every local HLS resource, initialization maps and nested playlists, with read/depth/resource limits and cancellation tests. |
| A08 | Medium | `PlayerScreen.kt:1181`: every download-list emission restarts scans of all offline candidates; worker progress arrives roughly every 500 ms. | Key scans to meaningful completed-resource changes, reuse validation results, and revalidate selected media before switching. |
| A09 | Medium | `AnimeRepository.kt:95`: five sequential episode providers have no overall discovery deadline before known-count fallback. | Return usable known episode numbers promptly; bound enrichment/discovery and propagate cancellation. |
| A10 | Medium | `SourceRace.kt:53`, repository/player call sites and backend `config.js:95`: client attempts can stop at 7/12 seconds while server resolution allows 15 seconds, inside an ineffective 18-second wrapper. | Use explicit compatible per-attempt/overall budgets; test timeout and cancellation behavior. |
| A11 | Medium | Light Glass secondary text in `ui/theme/Theme.kt:145` has calculated contrast around 4.22:1 / 4.05:1 / 3.63:1 on its supported surfaces. | Reach at least 4.5:1 for normal secondary text on actual composed light surfaces; add calculated contrast regression checks. |
| A12 | Medium | `SettingsScreen.kt:122` and `WatchStore.kt:139`: backup input is unbounded, version is ignored, stored IDs/progress are weakly validated and Continue Watching is not bounded on import. | Limit input before full allocation, validate schema/version/ranges before mutation, keep compatible exports/imports, and test rejection atomicity. |
| A13 | Medium | Prefetch resolves/caches one source, but episode switching resolves again; AniLight bypasses the general source cache and signed URLs can differ. | Reuse a fresh, correctly keyed prepared next episode through handoff; revalidate route availability and reject stale/mismatched entries. |
| A14 | Medium | The new gestures, handoff, offline validator, preloader and title preferences lack dedicated regression coverage; UI panel tests do not exercise real playback event wiring. | Add deterministic happy/error/cancellation tests and playback lifecycle instrumentation suitable for Actions. |
| A15 | Medium | `DownloadStore.persist()` serializes every download on each progress update; broad list observation amplifies work. | Reduce redundant serialization/write work while preserving immediate lifecycle-state persistence, restart compatibility and thread safety. Keep Room migration separately planned. |
| A16 | Medium | CI has no explicit Android lint/static gate or separate live-provider lane; `check-performance.py` can silently skip missing frame P95. | Fail closed for required metrics, add regression tests for the gate, separate live checks, and include backend/Cloudflare checks plus Android lint in Actions. |
| A17 | Operational | Authenticated server routes require managed `source_api_token`; unprovisioned clients lose catalogue/relay/pairing access. | Keep provisioning migration explicit and test it on staging before release; do not weaken server authentication. |
| A18 | Operational | Release YAML can publish tag pushes without an in-file user-approval gate. Phone/TV tests are documented but cannot be established by this local assessment. | Require explicit publishing approval and document external environment protection and device evidence requirements. No release in this pass. |
| A19 | Maintenance | Documentation disagrees about Phase 2 completion; README describes stale hardsub/provider behavior; disabled AniHQ/EmbedResolver code adds maintenance surface. | Correct current documentation without erasing historical specifications or deleting unexplained existing code. |
| A20 | Maintenance | No configured dependency locking/verification or automated update tooling was found. No vulnerability-database audit was run. | Add appropriate low-risk CI/update checks where justified; leave dependency upgrades/verification generation pending until a verified Actions build. |
| A21 | Medium | Each player destination independently saves/restores Activity orientation and system bars. Animated player-to-player navigation can let the outgoing destination restore window state while its replacement is active. | Own playback window state once at the navigation root across online/offline episode transitions and restore it only when leaving playback. |
| A22 | Medium | Connected-phone inspection found a cached-process low-memory exit displayed as "Last crash". Dismissing a system exit did not persist its dismissal and could recreate the card on the next Settings visit. | Ignore routine cached-process reclamation, label actual reports accurately, persist dismissal of the specific exit, and keep later failures visible. |

### Architecture, security and performance follow-up

- `PlayerScreen.kt` is 2,576 lines at baseline and owns resolution, recovery, session/player lifecycle, progress, PiP, episode handoff and panels. Extract independently testable playback ownership/state, not just visual components. Most screens hold state in composables; Search has the only screen ViewModel identified.
- Downloads are the first Room migration candidate. Any migration needs legacy fixtures, transactional import, rollback/restart tests and upgrade-device verification. Do not risk existing data to complete a broad refactor in this pass.
- Existing defenses include encrypted account storage outside backups, checked single-use OAuth state, account-version race protection, fail-closed Node bearer auth, exact HTTPS host/redirect checks, redirect-disabled sensitive clients, a non-root systemd service and scoped update FileProvider paths.
- The signing key/passwords are intentionally public and documented, not an accidental secret. Preserve update compatibility. Signer checks cannot establish exclusive publisher authenticity with a public keypair; changing that requires an approved migration.
- The updater checks size and signer compatibility but does not consume published SHA256SUMS/provenance. Track stronger distribution verification separately; do not claim current provenance verification.
- The optional Cloudflare relay has weaker limits and lacked dedicated tests/type checks at baseline. Keep both relay implementations fail-closed.
- Historical emulator startup/Settings results are not current physical phone/TV measurements. Add playback/handoff benchmark scenarios after deterministic functional coverage exists.
- The project uses a custom source-available license, not an OSI open-source license.

### Verification baseline and remaining gates

| Check | Result before implementation |
|---|---|
| Node backend, v22.14.0 | 48 passed; zero failed/skipped |
| Source-only backend coverage | 82.83% lines, 69.38% branches, 79.48% functions |
| `server.js` coverage | 56.97% lines; successful HTTP relay and pairing routing under-tested |
| JavaScript syntax | 39 files passed |
| XML syntax | 36 files passed |
| `git diff --check` | Passed |
| Local synthetic fixtures | Reproduced Node gzip-length mismatch and Cloudflare unsafe-child passthrough |
| Android compilation/unit/UI/runtime tests | Not executed during the audit |
| Production deployment/live providers/phone/TV | Not verified |

The source-only coverage report is `/tmp/opencode/skianime-backend-coverage.txt`. Aggregate coverage that includes test files must not be presented as production coverage. Actual DNS resolution checks and several HTTP boundary paths need additional coverage.

### Ten-agent implementation register

All ten agents work in the existing tree with non-overlapping file ownership. Each must preserve pre-existing edits, add focused regression coverage and report exactly what ran. The coordinating session owns integration, this plan, documentation reconciliation and light-theme contrast.

| Agent | Workstream | Scope | Status |
|---|---|---|---|
| 1 | Playback ownership and event wiring | A01-A03; `PlayerScreen.kt`, extracted lifecycle helpers and tests | Implemented/reviewed; 29 unit and 5 instrumentation tests await Actions |
| 2 | Android origin-scoped media credentials | A05/A14; HTTP factory, route/preloader integration and tests | Implemented/reviewed; 35 added Android tests await Actions |
| 3 | Node relay correctness and HTTP coverage | A06; Node relay/server boundary and synthetic tests | Implemented/reviewed; combined suite 92 tests passed |
| 4 | Cloudflare relay hardening | A05/A14; Cloudflare implementation, limits and local tests | Implemented/reviewed; 94 local tests and strict TypeScript passed |
| 5 | Offline verification and stable scan inputs | A07-A08; validator/helpers/tests; coordinator integrates screen call sites | Implemented/integrated; 28 Android tests await Actions |
| 6 | Provider capabilities and lookup budgets | A04/A09-A10; repository/source race/provider tests | Implemented/integrated; 3 Node contract tests passed; Android tests await Actions |
| 7 | Advanced-player state and handoff tests | A13-A14; gestures, handoff and title-preference tests; coordinator integrates prefetch reuse | Implemented/integrated; 57 added Android tests await Actions |
| 8 | Safe backup import | A12; WatchStore, Settings import and tests | Implemented/reviewed; 35 added Android tests await Actions |
| 9 | CI and release gates | A16/A18/A20; workflows, performance scripts/tests and live-test isolation | Implemented; 31 local Python tests passed; Actions pending |
| 10 | Download persistence cost | A15; DownloadStore/worker changes and compatibility/concurrency tests | Implemented/reviewed; 15 added Android tests await Actions |

### Coordinator checklist

- [x] Preserve the existing roadmap and record the full assessment in this file.
- [x] Save pre-edit working-tree snapshots outside the repository.
- [x] Launch exactly ten implementation subagents with separate ownership and integration contracts.
- [x] Review all changes against the pre-edit snapshot, including untracked files.
- [x] Integrate origin-scoped playback HTTP access, stable offline scans, shared lookup budgets and fresh prefetch handoff.
- [x] Fix light Glass secondary-text contrast and add regression coverage (Kotlin tests await Actions).
- [x] Reconcile README/TASKS/current release documentation and ignore local `prompt.md`.
- [x] Run deterministic backend and Cloudflare suites, script regression tests, syntax/XML/workflow checks and whitespace checks.
- [x] Record implemented-but-not-executed Android tests honestly; require Actions compilation/unit/lint/UI results before release readiness.
- [x] Obtain authorization for any commit/push/Actions preview needed to validate the new uncommitted tree.
- [ ] After a verified Actions APK exists, record authorized Galaxy S24+ and Android TV checks.
- [ ] Obtain explicit release approval before any tag/release/deployment action.

### Implementation results

All ten implementation agents completed their assigned work. Local integration checks passed. Android compilation/runtime verification remains the next gate and must run through Actions.

- Coordinator: preserved the roadmap, ignored local `prompt.md`, reconciled current/historical documentation, fixed light Glass secondary text and added contrast tests. Local color calculations show a minimum 6.11:1 for light Glass secondary text across its configured surfaces. Android contrast tests await Actions.
- Coordinator: moved playback window-state ownership to the navigation root, added route classification tests, and blocked locked header controls during visibility transitions. Added deterministic next-episode prefetch timing tests. These Android tests await Actions.
- Agent 9: required performance metrics now fail closed; 31 synthetic Python tests passed. Regression/preview/release workflows include fixture checks and Android lint. Live provider probes require explicit opt-in. Tag pushes build but cannot publish; manual publishing requires exact-tag confirmation, a device-evidence link and the `release` environment. Required reviewers/prevention of self-review must still be configured in GitHub Settings. Monthly Actions update proposals are configured; no dependency upgrades or verification metadata were generated.
- Agent 10: download mutations skip unchanged snapshots, reuse serialized unchanged entries, and coalesce running counters into five-second snapshots. Structural/lifecycle changes flush immediately. Legacy preferences/JSON and file checkpoints are unchanged; a crash may lose up to five seconds of displayed counters, not checkpointed media. Fifteen added Android tests cover persistence, failures, concurrency and restart compatibility; they await Actions.
- Agent 2: Media3 uses the pinned 1.5.1 OkHttp data-source adapter. A network interceptor removes incoming bearer headers on each HTTP hop, then authorizes only the configured relay's exact scheme/host/effective port. Playback, preloading, route probes and downloads share that policy; cross-protocol redirects remain disabled. Thirty-five added Android tests await Actions.
- Agent 3: Node relay response metadata now matches decoded content. Unsupported/encoded partial responses fail closed; HLS ranges/HEAD and stalled/disconnected streams are handled explicitly. Eighty-nine Node tests passed in the agent's run. Production-only coverage was 88.31% lines / 74.20% branches / 82.90% functions; `server.js` reached 86.53% line coverage. The final combined run is still pending.
- Agent 7/coordinator: fresh prefetched sources are keyed by episode/audio/quality/relay settings and consumed once, with route revalidation and fallback to fresh resolution. Prefetch starts during the last 20 seconds (last fifth for short media), within the default 30-second freshness window. Numeric signed-URL expiries can shorten that window. Fifty-seven new handoff/gesture/preference tests plus coordinator timing tests await Actions.
- Agent 8: backup reads are capped at 2 MiB before full allocation, use strict UTF-8 and validate complete v1 structure, types, ranges, duplicate keys and collection limits before one preferences apply. Compatible merge/export behavior and legacy on-device progress are preserved. Thirty-two new Android tests await Actions.
- Coordinator verification so far: the performance script's 31 tests passed both normally and under Python `-O`. Twenty-eight completed Kotlin source/test files parsed without tree-sitter grammar errors; this is not Android compilation or type checking. The combined backend run currently reports 92 passing tests with source-only coverage of 88.31% lines / 74.32% branches / 82.90% functions in `/tmp/opencode/skianime-backend-final-coverage.txt`; rerun after all agents finish.
- Agent 1: opaque per-load media IDs, event timeline/request validation and deduplication restore playback callbacks. Explicit resource ownership retires the outgoing player/session before the replacement takes control. Input lock preserves video/subtitle attachment and blocks touch/remote/accessibility/session commands. Audio focus/noisy-output handling and recreation-aware effects were added. Twenty-nine unit and five synthetic instrumentation tests await Actions.
- Agents 5/6/coordinator: offline HLS parsing checks maps, keys, nested playlists, renditions and local sidecars with resource/read limits and cancellation. Stable candidate identities prevent running-download counters from restarting scans; switching always revalidates. AniZone rejects Dub before networking and no longer appears in Dub choices. Episode discovery has short known-count and bounded unknown-count enrichment windows. Native attempts, 18-second server attempts and 30-second overall resolution budgets are separate. Prefetch uses one repository lookup within its 45-second aggregate budget, avoiding truncated retry attempts.
- Agent 4: unsafe/ambiguous playlist children and redirects fail closed; streaming, text, deadline and concurrency limits have synthetic tests. Compressed responses fail closed unless staging confirms decoding and explicitly enables `FETCH_DECODES_CONTENT_ENCODING`. Decoded bytes cannot retain compressed lengths/ranges/ETags. Ninety-four local tests passed; source-only agent coverage was 100% lines / 97.17% branches / 98.11% functions. Strict TypeScript 5.9.3 checking passed from the offline cache.
- Agent 8 follow-up: v1 imports preserve stale-duration progress by increasing a positive duration to at least its saved position after range validation. Missing/zero duration stays unknown. Malformed reader structure/number errors become backup-validation errors; cancellation propagates.
- Coordinator final static checks: 152 Kotlin files parsed with zero new grammar errors and three unchanged baseline parser limitations (this is not compilation/type checking); 36 XML files parsed; 43 JavaScript files passed syntax checks; five workflow/update YAML files parsed and 25 shell blocks passed `bash -n`; `git diff --check` passed. There are 374 unit-test declarations (244 added) and 13 instrumentation declarations (five added), all current Android additions awaiting Actions.

### Connected-phone baseline review

The user connected and authorized the Galaxy S24+ (SM-S926N), Android 16, running installed v0.9.27 (36). No new APK has been installed yet. Home, Catalogue, title details, Settings and light/dark Glass were visually inspected over ADB. Dark mode was restored after the temporary light-theme check. Accounts/downloads were not cleared and no account actions were taken.

- Screenshots are local in `/tmp/opencode/skianime-phone-*-v0.9.27.png`; they are evidence for the old installed APK only.
- A single cold `am start -W` reported 243 ms; this is a launch sample, not a benchmark or evidence for the new candidate.
- The visible "Last crash" message corresponded to Android's `LOW_MEMORY` exit for a cached process (importance 400), not an exception. The current source now excludes this routine event, labels reports "Last app exit" and persists system-exit dismissal. Four added diagnostics tests await Actions.
- Verification of the exact new APK, playback, PiP, offline handoff, decoder behavior and physical Android TV remains open.

### Actions execution

The user authorized committing/pushing the candidate and running preview/regression Actions. Commit `31100c9` was pushed to `player-ui-refresh`; no release or deployment was triggered.

- Preview run `51085607422` and Regression run `51085607476` passed Node/Cloudflare/Python checks, then failed Kotlin compilation at the player view's unqualified `resizeMode` assignment. It resolved to the function parameter. The assignment is now explicitly `this.resizeMode`; verification continues in Actions only.
- Follow-up commit `c7e9ef2`: Preview `51087336914` and Regression `51087336833` passed production/test Kotlin compilation and Node/Cloudflare/Python fixtures. Each ran 374 Android unit tests: 372 passed, one failed and the opt-in live-provider test was skipped. The failed AniZone socket-timeout test exposed a cancellation race: provider code catches the cancelled socket's IOException and throws a title-matching error. The request boundary now checks coroutine cancellation for every provider exception, preserving the timeout. A focused SourceRace regression test covers masked cancellation. Lint/UI/APK verification did not complete.
- The next candidate includes explicit API-30 guards around system-exit diagnostics and legacy read/dismiss tests on APIs 25 and 28. These changes and the cancellation fix will be validated through Actions only.
- The installed v0.9.27 APK was copied from the phone for read-only inspection. `apksigner verify --verbose --print-certs` confirmed valid v2 signing and expected signer SHA-256 `0eb25f4daac4b6d7625882e7fedab303c60b4ddf23390d03358f13d9422b6e35`. No replacement APK has been installed.
- On resuming verification, `adb devices -l` lists no connected devices. Physical-device checks remain blocked until the Galaxy S24+ is reconnected; no app data has been cleared.
- Candidate `6860140`: Preview `51172014623` passed 378 Android unit-test executions with zero failures/errors and one intentional live-provider skip (379 total). This includes the original AniZone timeout regression, masked-cancellation test and APIs 25/28 diagnostics coverage. The Android lint gate then failed with 15 errors: notification permission handling, ten PiP API-26 checks, the MediaSession permission-denied constant and three non-observable Compose locale reads. Regression `51172014581` also failed its Android test/lint step. Neither produced an APK or ran emulator UI checks.
- The next candidate adds explicit PiP version guards, permission-aware notification delivery with grant/revocation tests, the typed Media3 session error constant and observable calendar locale reads. Lint is not suppressed or baselined; all Android validation remains in Actions.

## Preserved product roadmap

Starting from [v0.9.26](https://github.com/iamsigmabooiiii67/skianime/releases/tag/v0.9.26), the roadmap covers six development phases and a final stabilization phase for v1.0.0. The target versions and priorities are proposals. Each phase gets its own GitHub Actions preview APK for testing before release approval.

Start with separate previews for Phase 1 and Phase 2. The first addresses reliability and offline access. The second introduces the player upgrades.

## Phase 1 - Stability and reliability

Target `v0.9.27` · Highest priority

### Backend

- [ ] Restore 123Anime after its hostname resolves and the media checks pass. The staged registry excludes it after eight failed checks.
- [ ] Deploy the pending exact-episode resolution fix after staging and testing it.
- [x] Test Naruto, Boruto, Demon Slayer and Cowboy Bebop in both Sub and Dub on staging.
- [x] Strengthen provider verification so a deployment cannot pass when every Dub check fails.
- [x] Automatically deprioritize consistently failing providers.
- [x] Improve fallback when a provider times out.
- [ ] Verify playback and downloads through `api.banime.top`.

### Android fixes

- [x] Prevent accidental deletion of completed downloads, including episodes hidden by the active filter.
- [x] Show which files will be removed and ask for confirmation before bulk deletion.
- [x] Fix AniList calendar and tracked-list pagination beyond the first 50 entries.
- [x] Preserve MyAnimeList (MAL) metadata during automatic downloads for watch sync and AniSkip.
- [x] Fix missing season finale notifications.
- [x] Preserve search results and scroll position when loading more results or returning from a title.
- [x] Keep the sleep timer running when autoplay advances to another episode.
- [x] Preserve Sub/Dub preferences during offline autoplay.
- [x] Fix Glass compatibility with Material You dynamic colors.
- [x] Improve coroutine cancellation handling across screens.

### Offline experience

- [x] Keep Home accessible without an internet connection.
- [x] Keep Library, Downloads and Continue Watching available offline.
- [x] Automatically play an existing download when it matches the requested episode and audio.
- [x] Cache anime metadata and artwork locally.

### Performance

- [x] Reduce unnecessary AniList response data.
- [x] Load recommendations and relations only when opening anime details.
- [ ] Reduce unnecessary UI recompositions during downloads.
- [x] Measure startup time, memory usage and scrolling performance. See the [preview measurements](TASKS.md#v0927-reliability-and-offline-playback).

### Completion criteria

When a provider fails, playback falls back to another compatible source. A cold start in airplane mode leaves local content accessible. Bulk actions protect saved files outside the selection. Regression tests pass.

## Phase 2 - Advanced video player

Target `v0.9.28` · Highest feature priority

The working tree contains the feature implementation recorded in `TASKS.md`. The unchecked items in this phase are behavioral acceptance checks, which remain open until stabilization, Actions and device verification. They must not be interpreted as missing source files or as permission to publish the candidate.

### Touch gestures

| Gesture | Action |
|---|---|
| Swipe vertically on the left | Adjust brightness |
| Swipe vertically on the right | Adjust volume |
| Swipe horizontally | Seek through the episode |
| Pinch | Zoom and change video fit |
| Double-tap left or right | Seek backward or forward by the configured interval |
| Hold the right side | Temporarily play at 2x speed |
| Single tap | Toggle controls |

- [ ] Add visual indicators for volume, brightness and seeking.
- [ ] Allow users to disable individual gestures.
- [ ] Support seek intervals of 5, 10, 15 and 30 seconds.
- [ ] Prevent accidental gestures while screen lock is enabled.

### Player controls

- [ ] Add previous and next episode buttons.
- [ ] Add a scrollable episode selector inside the player.
- [ ] Add Fit, Fill, Stretch and Zoom options.
- [ ] Remember playback settings per anime.
- [ ] Add audio synchronization adjustment.
- [ ] Show the remaining time on the sleep timer.
- [ ] Add an option to stop playback at the end of the current episode.
- [ ] Make the autoplay countdown configurable.
- [ ] Add a playback statistics overlay.

### Playback optimization

- [ ] Preload the next episode near the end of playback.
- [ ] Check source availability before switching episodes.
- [ ] Preserve progress when switching providers.
- [ ] Improve recovery from buffering and interrupted connections.
- [ ] Add MediaSession support for Bluetooth and headphone controls.
- [ ] Split `PlayerScreen.kt` into smaller, independently testable components.

### Completion criteria

Player controls work during online and offline playback. Screen lock blocks playback gestures. Android TV users can reach and operate the controls with the D-pad.

## Phase 3 - Smart download manager

Target `v0.9.29`

### Download management

- [ ] Show real-time download speed.
- [ ] Show estimated completion time.
- [ ] Display remaining device storage.
- [ ] Group downloads by anime and season.
- [ ] Allow episode groups to expand and collapse.
- [ ] Allow users to reorder queued downloads.
- [ ] Support selecting multiple downloads.
- [ ] Pause, resume, retry and remove selected episodes.
- [ ] Support downloading entire seasons.
- [ ] Verify completed downloads.

### Smart downloads

- [ ] Automatically download the next unwatched episodes.
- [ ] Let users choose how many episodes to keep available offline.
- [ ] Optionally delete watched episodes after a configurable delay.
- [ ] Automatically retry failed downloads through another provider.
- [ ] Add an option to download only while charging.
- [ ] Add a maximum storage allowance.
- [ ] Allow individual anime to have different download preferences.

Automatic deletion defaults to off. Preserve existing download folders, quality selections and audio preferences.

### Proposed download interface

```text
Downloads

12.4 GB used                 86 GB available
━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

Downloading                       2 active

Boruto
Episode 93 · Sub · 1080p
██████████████░░░░░░  72%
8.4 MB/s · 42 seconds remaining
                       Pause    Cancel

Demon Slayer
Episode 5 · Dub · 720p
██████░░░░░░░░░░░░░░  31%
4.2 MB/s · 2 minutes remaining
                       Pause    Cancel

Saved anime

▸ Naruto                   24 episodes
▸ One Piece                12 episodes
▸ Attack on Titan           8 episodes
```

## Phase 4 - Home and library redesign

Target `v0.9.30`

### Personalized Home

- [ ] Redesign the featured anime carousel.
- [ ] Add larger progress indicators to Continue Watching.
- [ ] Show new episodes from watched anime.
- [ ] Show anime airing today.
- [ ] Add personalized recommendations.
- [ ] Show recently added anime.
- [ ] Show upcoming seasons.
- [ ] Add a downloaded anime section.
- [ ] Let users reorder Home sections.
- [ ] Let users hide individual sections.

### Library

- [ ] Support searching within the library.
- [ ] Add custom collections and folders.
- [ ] Sort by recently watched, title, rating and progress.
- [ ] Add a full watch history.
- [ ] Add personal ratings and notes.
- [ ] Show watched episode statistics.
- [ ] Show total anime watch time.
- [ ] Add a calendar of personal viewing activity.
- [ ] Support exporting and importing library data.

### Appearance

- [ ] Refine the Glass interface.
- [ ] Make Glass transparency adjustable.
- [ ] Add real background blur on supported devices.
- [ ] Add an AMOLED black theme.
- [ ] Support custom accent colors.
- [ ] Animate transitions between anime artwork and detail pages.
- [ ] Add collapsing banners on anime detail pages.
- [ ] Show live theme previews.
- [ ] Add a reduced-motion option.
- [ ] Provide a lightweight mode for less powerful devices.

## Phase 5 - Anime discovery and episode management

Target `v0.9.31`

- [ ] Show anime watch order.
- [ ] Add navigation between seasons and sequels.
- [ ] Identify filler episodes.
- [ ] Offer automatic filler skipping as an option.
- [ ] Support episode search by number.
- [ ] Let users jump directly to an episode.
- [ ] Add an option to hide watched episodes.
- [ ] Allow users to mark multiple episodes as watched.
- [ ] Allow users to mark all episodes through a selected episode as watched.
- [ ] Add spoiler-free thumbnails.
- [ ] Add anime trailers.
- [ ] Show character and voice actor information.
- [ ] Show studio information.
- [ ] Add a random anime button.
- [ ] Improve genre and advanced search filters.
- [ ] Show reminder status and provide cancellation controls.

Filler identification depends on a reliable episode classification source. Episodes with unknown classifications remain playable and are excluded from automatic skipping.

### Example episode browser

```text
Naruto Shippuden

500 episodes                 126 watched

[ Resume Episode 127 ]

[ All ] [ Unwatched ] [ Canon ] [ Filler ]

Search episode number...

[ 1–50 ] [ 51–100 ] [ 101–150 ] [ 151–200 ]

124   Completed                         ✓
125   Completed                         ✓
126   Completed                         ✓
127   Continue watching             12:43
128   Unwatched
129   Filler
130   Filler
131   Unwatched
```

## Phase 6 - Android TV and connected devices

Target `v0.9.32`

### Phone and TV integration

- [ ] Add QR code pairing.
- [ ] Send an episode from a phone to a TV.
- [ ] Continue watching across devices.
- [ ] Synchronize playback position.
- [ ] Use a phone as a remote control.
- [ ] Support remote play, pause and seeking.
- [ ] Support remote episode and subtitle selection.
- [ ] Synchronize favorites and local collections.
- [ ] Manage and disconnect paired devices.

### Dedicated Android TV experience

- [ ] Optimize the Home layout for TV.
- [ ] Add larger horizontal artwork rows.
- [ ] Improve D-pad navigation.
- [ ] Make focus changes easier to follow with animations.
- [ ] Add Android TV Home recommendations.
- [ ] Integrate Continue Watching with Android TV Home.
- [ ] Improve remote-control shortcuts.
- [ ] Improve performance on low-memory TV boxes.

### Connected playback

- [ ] Add Chromecast support.
- [ ] Add external player support.
- [ ] Offer optional VLC integration.

Phone-to-TV playback handoff and Chromecast each need a separate technical design.

## Phase 7 - Stable release

Target `v1.0.0`

- [ ] Migrate larger data stores to Room and test the data migration.
- [ ] Finish application architecture cleanup.
- [ ] Improve crash reporting and diagnostics.
- [ ] Reduce memory usage.
- [ ] Optimize network requests and caching.
- [ ] Review dependency upgrades.
- [ ] Expand automated test coverage.
- [ ] Complete accessibility improvements.
- [ ] Test offline recovery and interrupted downloads.
- [ ] Test upgrades from previous versions.
- [ ] Complete physical phone and TV testing.
- [ ] Update documentation and screenshots.

## Development rules

- Build Android exclusively through GitHub Actions.
- Provide a preview APK for testing before each release.
- Before each release, confirm the user's phone is connected with `adb devices -l`. Install the verified Actions preview over the existing app with `adb install -r` and test it on the phone through ADB. Record the build, device and results. If the phone is unavailable, hold the release until the phone checks pass.
- Obtain explicit approval before publishing any new version.
- Preserve existing APK signing compatibility.
- Preserve ARMv7, Android TV installation and D-pad support.
- Keep `api.banime.top` as the server address.
- Keep relay routing optional with direct playback fallback. Keep relay wording out of Settings.
- Preserve existing accounts, downloads, watch progress and settings.
- Keep `prompt.md` local and untracked.

## Testing workflow

```text
Implement changes
        ↓
Regression tests
        ↓
Confirm the Galaxy S24+ is connected and authorized over ADB
        ↓
GitHub Actions preview build
        ↓
Automated UI and performance checks
        ↓
APK verification
        ↓
Install the verified APK on the Galaxy S24+ via ADB and test the app
        ↓
Android TV testing
        ↓
Fix reported issues and repeat affected checks
        ↓
User release approval
        ↓
GitHub release and checksum verification
```

## Recommended implementation order

| Order | Milestone | Priority | Effort |
|---|---|---|---|
| 1 | Backend and stability fixes | Critical | Medium |
| 2 | Offline improvements | Critical | Medium |
| 3 | Advanced player | High | Large |
| 4 | Smart downloads | High | Large |
| 5 | Personalized Home and library | High | Large |
| 6 | Appearance improvements | Medium | Medium |
| 7 | Anime discovery and episode management | High | Large |
| 8 | Phone and TV integration | Medium | Very large |
| 9 | Architecture and final optimization | High | Large |
