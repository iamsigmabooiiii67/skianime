# Current work

## Required before every release

Check the user's phone with `adb devices -l`, build the candidate in GitHub Actions, verify its signature and install it with `adb install -r` over the existing app. Test the candidate on the phone through ADB. Record the Actions run, APK hash, phone model and test results. Hold publication until the phone checks pass and the user approves the release.

## v0.9.29 preview

`main` builds the v0.9.29 preview. The v0.9.28 release is [published](https://github.com/iamsigmabooiiii67/skianime/releases/tag/v0.9.28); earlier implementation logs below are historical.

- Verify the end prompt with physical TV remotes, including OK, Replay and Cancel autoplay, and check offline gaps and progress on an upgrade install.
- Verify device access and current provider coverage on staging before backend rollout. A prior successful registry does not establish present availability.
- Keep preview builds separate from release approval.

## v0.9.28 advanced video player (historical checklist)

The boxes below record feature implementation, not release readiness. The 2026-12-22 assessment found playback-event, screen-lock, session-lifecycle and relay defects in the uncommitted candidate. [plan.md](plan.md#current-priority-assessment-and-stabilization) tracks the ten-agent fixes and their actual verification. No Actions run or physical-device result from v0.9.27 verifies v0.9.28.

- [x] Add configurable brightness, volume, seek, double-tap, hold-to-2x and pinch gestures with visual feedback and screen-lock protection.
- [x] Add previous/next episode controls, a scrollable episode selector, D-pad navigation and per-anime playback settings.
- [x] Add picture-size modes, audio synchronization, sleep-timer remaining time, stop-at-end, autoplay countdown settings and playback statistics.
- [x] Add source availability checks, progress-preserving episode handoff, bounded next-episode preloading and interrupted-stream recovery.
- [x] Add MediaSession transport controls and preserve offline playback parity.
- [ ] Run the preview and regression workflows on the Phase 2 commit.
- [ ] Install the verified preview over the Galaxy S24+ installation and record playback, PiP, download and settings checks.
- [ ] Obtain release approval, publish v0.9.28 through the release workflow and verify the APK checksum and signer.

### Stabilization gates

- [x] Record the full assessment and acceptance criteria in `plan.md`, preserving the existing roadmap.
- [x] Start ten implementation agents with separate file ownership; keep existing uncommitted work.
- [x] Review and integrate fixes from all ten agents and their regression tests.
- [x] Record deterministic local checks: 92 backend tests, 94 Cloudflare tests and 31 Python tests passed; strict relay TypeScript and static checks passed. Android tests remain unexecuted locally.
- [ ] Obtain authorization to commit/push a preview candidate, then pass Android compilation, regression, lint and UI checks in Actions.
- [ ] Verify first-frame/tracks/errors/completion, screen lock, episode transitions, Bluetooth controls, PiP and cancellation on the current APK.
- [ ] Check connected Galaxy S24+ and physical Android TV playback, offline autoplay/downloads, theme contrast and D-pad navigation.
- [ ] Confirm managed-token provisioning and provider coverage on staging before any production migration.

The user approved committing/pushing the preview branch and Actions builds on 2026-12-22. The connected Galaxy S24+ still has v0.9.27 (36). Home, Catalogue, details and light/dark Glass screenshots were inspected as a baseline; dark mode was restored. A misleading cached-process low-memory "Last crash" card led to a diagnostics fix and tests. None of these observations verifies the new v0.9.28 code, and release/deployment approval has not been given.

## v0.9.27 reliability and offline playback

The user approved release on 2026-12-14 after testing the Phase 1 preview. The only Android change since the tested build is the version bump to 0.9.27 (36).

- [x] [Regression run 49330041401](https://github.com/iamsigmabooiiii67/skianime/actions/runs/49330041401) passed all 130 Android tests. [Preview run 49330041500](https://github.com/iamsigmabooiiii67/skianime/actions/runs/49330041500) at `db141af` passed 48 server tests and seven emulator UI tests, including D-pad selection and focus in the player.
- [x] The [universal APK](https://github.com/iamsigmabooiiii67/skianime/actions/runs/49330041500/artifacts/16781190530) is 3,354,309 bytes. Its SHA-256 is `a5df3737acca736a98db33f8ad432378b7a5eddae2bc80d70357f3a6512bd0f3`. The preview keeps version 0.9.26 (35). Verified ARMv7, the TV launcher, optional touchscreen, both account callbacks and the compiled Baseline Profile.
- [x] Upgraded the Galaxy S24+ (SM-S926N, Android 16) from v0.9.25 via `adb install -r`. The installed APK matches the Actions hash. Both APKs have signer SHA-256 `0eb25f4daac4b6d7625882e7fedab303c60b4ddf23390d03358f13d9422b6e35`. Android retained the original install date and app ID.
- [x] Verified live Home and search, retained Continue Watching entries, account connections, Glass with wallpaper colors and the Sub setting on the phone. Cowboy Bebop episode 1 played through AniLight with H.264 video, AAC audio and soft subtitles. ADB confirmed picture-in-picture and return to fullscreen.
- [x] API 34 emulator median initial display was 849 ms with the profile and 935 ms without it. Settings scroll recorded a median of 70 frames and a CPU frame time of 94.9 ms at the 95th percentile. The phone's first cold launch took 187 ms in `am start -W`. A post-launch sample showed 94,048 KiB PSS.
- [x] Local staging verified AniZone Sub and AniLight Sub and Dub on Boruto 92, Naruto 1, Demon Slayer 1 and Cowboy Bebop 2. Authenticated pairing passed with synthetic data. All six direct and relayed Boruto 92 checks returned H.264 video and AAC audio.
- [ ] Verify coverage on the deployment host and provision clients before enabling bearer authentication in production. The public API still lists 123Anime. Its host failed DNS resolution in staging. AnimeOnsen requires provider credentials and live checks.
- [ ] Finish phone checks for downloads, offline autoplay and sleep timer expiry. Test D-pad navigation on physical Android TV hardware.

## v0.9.24 player and navigation preview

Release approval: the user approved the v0.9.24 release on 2026-12-11. Phone installation and physical-device testing remain pending because the device was disconnected; do not claim physical-device confirmation.

- [x] Replace stock player controls with rounded transport buttons, rose play/pause, a gradient scrim and a slim timeline.
- [x] Enable controller transitions and press feedback, and update timeline progress more often.
- [x] Add a direct subtitle shortcut and scrollable landscape settings panels for online and offline playback.
- [x] Preserve remote focus paths, ten-second seeking, skip controls and PiP controller suppression.
- [x] Redesign the bottom navigation and side rail, including compact screens, both themes and TV focus.
- [x] Pass regression and emulator UI checks in Actions, inspect screenshots and verify the branch APK (run `47943799158`, commit `183d9b3`).
- [ ] Install the Actions preview APK over the existing app and test it on the connected Galaxy S24+.
- [x] Show the completed preview and obtain the user's release approval (approved 2026-12-11; phone install still pending).
- [x] After approval, publish through Actions and compare the released APK with the final artifact and previous signer (release workflow `48876695800` at `9cfc178`; published asset 3,353,453 bytes, SHA-256 `f32bcbf542b8b2b525f9865490bd52de0d484eb67abddb85a6c4a8922c2deb4a`, signer matches v0.9.23).

## Full review follow-up

- [x] Backend 123Anime resolves the exact listed episode ID and returns not-found for missing episodes; backend tests cover episode 2 and alternate server IDs.
- [x] Updater FileProvider exposes the files directory used for downloaded APKs.
- [x] Anime metadata and episode caches expire, stay bounded and use per-title locks; AniList schedule, tracked list and search support pagination.
- [x] Episode notifications mark episodes seen only after a successful alert or when already watched; transient check failures retry.
- [x] Dedicated Downloads page with filters, totals and transfer controls; download notifications refresh during transfers.
- [x] Continue Watching stores duration, shows progress and remaining time, resumes directly and can be removed.
- [x] Online and offline completion share one handler; offline playback shows the end overlay and can advance to the next downloaded episode.
- [x] Search saves and shows history, supports clearing history and loads additional result pages.
- [x] Local Library stores favorites and list status on device, independent of AniList and MAL accounts.
- [x] Playback speed is persisted and autoplay next episode is optional in Settings and the player end overlay.
- [x] Performance script enforces emulator startup, frame-count and frame-duration gates.
- [x] README and Cloudflare relay docs match the current app and default API.
- [x] Verify the new commit in GitHub Actions and inspect the updated artifact (preview run `48857794367` and Regression rerun `48857794281` at code commit `5aeb8f9`; 124 Android tests, 44 backend tests and 7 UI tests passed; APK 3,353,453 bytes, SHA-256 `00d50562e6bccba4bfb0d2c78c7009a64a51c2882743c61ded3c0b6e9f066c96`).
- [ ] Install the updated preview on the Galaxy S24+ and complete phone playback, PiP, download and TV-focus checks.

## Post-release batch

- [x] AniList relations and recommendations on Detail, with navigation to related titles.
- [x] Search year/format/status filters and Catalogue format/status filters.
- [x] Episode thumbnails in the Detail episode list when providers supply artwork.
- [x] Player sleep timer and screen lock for online and offline playback.
- [x] Downloads storage subtotals by show plus Resume paused and Clear finished actions.
- [x] Optional auto-download of new tracked episodes after an AniList alert.
- [x] Calendar per-episode reminders scheduled with WorkManager.
- [x] Deployment provider probe expanded to Boruto, Naruto and Demon Slayer cases.
- [x] Removed the unregistered AnimeOnsen backend adapter, its tests and its media hosts.
- [x] Release workflow now creates SHA256SUMS.txt and attestations; SHA256SUMS.txt was also uploaded to the published v0.9.24 release.
- [x] Verify this batch in GitHub Actions on `player-ui-refresh` (preview run `49049112272` and Regression run `49049112244` at code commit `3cfa1a2`; 124 Android tests, 42 backend tests and 7 UI tests passed; APK 3,353,453 bytes, SHA-256 `1921cad11c1632688fc8eabf9a244e33c2ee6970970ac704b87abea5cf50aeca`). Do not publish a new version without approval.
- [x] Publish v0.9.25 through Actions after approval (release run `49106788742` at `bf82aa4`; published asset 3,353,453 bytes, SHA-256 `124804c799d59822a3f392349500a1762f683ce699b78a9f7ee7f8c09125b49e`, signer matches v0.9.24).
- [ ] Deploy the backend changes, including the exact-episode 123Anime fix, with the staged probe and service restart.
- [ ] Install and test on the Galaxy S24+ and Android TV hardware.

## Glass interface option

- [x] Persisted Solid/Glass interface style in Settings, with Solid as the default.
- [x] Glass color schemes for dark and light themes, with an opaque fallback on TV, low-RAM and 32-bit devices.
- [x] Glass borders on the navigation dock/rail and player panel, plus shared screen fade transitions and spring press motion in navigation.
- [x] Verify this batch in GitHub Actions on `player-ui-refresh` (preview run `49156488874` at code commit `d4304bb`, strengthened glass rerun `49160590908` at `9742559`, pager-disposal guard run `49163205397` at `c60a40c`; latest APK 3,369,837 bytes, SHA-256 `0496a607648b9ebeaabf04b009f1f5d52109cf92870e1bf6fc4c732bf5079dec`). Do not publish a new version without approval.
- [x] Publish v0.9.26 through Actions after approval (release run `49164968246` at `d4b78c6`; published asset 3,369,837 bytes, SHA-256 `7e9bd655b800a82f2522ca1348295e5498a68536b8331814322c4fbe457fda47`, signer matches v0.9.25).
- [ ] Check glass readability, focus borders and frame times on the Galaxy S24+ and Android TV.

## v0.9.23 upgrade

- [x] Publish v0.9.22 startup, provider-health, route-selection and bounded-cache fixes; verify its APK and unchanged signer.
- [x] Implement checkpointed downloads, pause/resume/retry, episode ranges, network constraints and global concurrency.
- [x] Add shared subtitle size/background/timing and language/off preferences, TV episode focus restoration and phone PiP controls.
- [x] Add encrypted, approved phone pairing with validated full-session import and atomic account-version checks.
- [x] Stage and deploy the API with verified Sub/Dub providers; verify encrypted transfer through the public hostname.
- [x] Pass 113 Android regression tests and 40 server tests before release optimization.
- [x] Pass the expanded interruption/range/route regression suite after final hardening (117 Android tests and 43 backend tests in Actions `47716036247`).
- [x] Generate and package the app Baseline Profile, enable R8/resource shrinking, and record Actions emulator measurements (run `47716630887`).
- [x] Publish v0.9.23 through the full Actions gates and compare the published APK with its artifact and prior signer (run `47718617612`).
- [ ] Confirm smoothness, PiP, TV focus and downloads on the user's physical devices.

v0.9.22 was published through Actions run `47712006654`. Published APK SHA-256: `89dfd63ad95ddb7a53c7a82edbb110f2f9e74534138e7f1ae6f2c8c97169ad28`; it matches the CI artifact and keeps the v0.9.21 signing certificate.

Before optimization, Actions run `47714074766` passed all 113 Android tests and built the branch APK. The production API was staged and tested before restart. Its verified catalogue now advertises AniLight and 123Anime for Sub and Dub. Public live Boruto episode 92 resolution took 252–1,688 ms in the subsequent sample; ffprobe found 720p H.264 video and AAC audio through a working route for all four combinations. These network samples do not establish device playback smoothness.

Published v0.9.23 from `bbd8dd021cd64361f3adaddd8e3641c8594aab18` through successful Actions run `47718617612`. All 117 Android tests and 43 backend tests passed. The 3,392,917-byte published APK matches the final CI artifact byte for byte: SHA-256 `30f40126444d07aa45d990cc44509893af319a6c1fcb0a0eaaf52419abaf0f63`. Its signing certificate remains `0eb25f4daac4b6d7625882e7fedab303c60b4ddf23390d03358f13d9422b6e35`. Profile data/metadata, R8 output, ARMv7, TV metadata and account callbacks were verified. Final emulator measurements and delivery evidence are recorded in `specs/playback-download-upgrade.spec.md`.

## v0.9.21

- [x] Reproduce Boruto episode 92 failures and distinguish server lookup errors from built-in provider issues.
- [x] Add normalized and shorter search fallbacks for 123Anime without guessing episode IDs.
- [x] Return AniLight video without resolving every subtitle link first.
- [x] Add regression tests for search fallback, Sub/Dub selection, subtitle loading, and session reuse.
- [x] Verify all three providers resolve Boruto episode 92 in Sub and Dub in GitHub Actions.
- [x] Check returned live media responses and run the final regression suite in GitHub Actions.
- [x] Build, verify, and publish the v0.9.21 APK through GitHub Actions.
- [x] Compare the published APK with the CI artifact and the previous signing certificate.
- [ ] Confirm playback and downloads on the user's device and Android TV hardware.

The branch verification run passed all 88 tests. AniLight resolved Boruto episode 92 in roughly one second after removing the upfront subtitle requests. AniZone resolved successfully without a matching change; its earlier failure was not reproducible in the follow-up run.

Published [v0.9.21](https://github.com/iamsigmabooiiii67/skianime/releases/tag/v0.9.21) from commit `6dbe51f9d0cd0f96c4a620fe5352c902da80abe4` through [Actions run 47660186367](https://github.com/iamsigmabooiiii67/skianime/actions/runs/47660186367). All 88 tests passed with no failures, errors, or skipped tests. AniZone, AniLight, and 123Anime each returned valid HLS/MP4 responses for Boruto episode 92 in Sub and Dub. Separate direct checks fetched video and Japanese/English audio segments and encryption keys, and an AniLight English WebVTT subtitle.

The published APK matches the final CI artifact byte for byte. Signature verification, ARMv7 support, Android TV metadata, and account callback checks passed. Its signing certificate matches v0.9.20.

APK SHA-256: `dbcb4f11d63b2a2b8787748eb62690fed83b0f94063716791db0af4904aecf77`.

## v0.9.20

- [x] Fix AniList's post-login unsupported grant error without changing the working MAL login.
- [x] List server and built-in providers together, retain exact-episode fallback, and allow source selection after errors.
- [x] Prebuffer further ahead within device memory limits and recover from playback stalls without losing position.
- [x] Preserve soft-subtitle metadata and tracks; stop guessing Hardsub from missing text tracks.
- [x] Remove the duplicate three-dot menu and keep one remote-accessible Options button.
- [x] Sync Watching status and completed episode counts to connected accounts with retries and progress protection.
- [x] Show AniList and MyAnimeList logos, sync status, and a manual sync action in Accounts.
- [x] Identify anime, episode, audio, and quality in download entries and notifications.
- [x] Run regression tests, build and verify in GitHub Actions, and publish the verified APK.
- [ ] Confirm AniList browser sign-in and playback/download behavior on physical TV hardware.

Published [v0.9.20](https://github.com/iamsigmabooiiii67/skianime/releases/tag/v0.9.20) from commit `150addf59696734f99458caa3ded9340adc04a6c` through [Actions run 47587910045](https://github.com/iamsigmabooiiii67/skianime/actions/runs/47587910045). All 84 tests passed with no failures or skipped tests. The APK passed signature, ARMv7, Android TV metadata, and account callback checks. The published APK matches the CI artifact byte for byte and uses the same signing certificate as v0.9.19.

APK SHA-256: `8535e55d9e9e36210a5b864da51aeeac67eeb699fe6c9304cad5ffbd8f92d29d`.

## Previous releases

- [x] Fix Sub/Dub startup: cancel provider HTTP calls, reuse resolved streams, and avoid waiting for a failed relay before direct playback.
- [x] Add AniSkip intro/outro skipping and separate automatic skip preferences.
- [x] Add background episode downloads with a persistent folder picker, Sub/Dub selection, and source quality selection.
- [x] Add offline playback, download progress, cancel, and removal controls.
- [x] Run the Actions build, fix any compile or APK verification failures, then publish the verified release.
