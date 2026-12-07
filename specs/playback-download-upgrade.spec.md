# Playback and download upgrade

Scope approved after v0.9.21: faster fallback, resumable downloads and batches, provider health ranking, bounded disk cache, R8/resource shrinking and an app Baseline Profile, subtitle/TV improvements and secure phone pairing, native phone picture-in-picture.

Use api.banime.top. Keep prompt.md untracked. Run all Android compilation, APK builds, profiling, and release checks in GitHub Actions only.

## Acceptance requirements

- When automatic lookup exceeds 1.2 seconds, the app shall start built-in fallback with at most two simultaneous provider lookups. A fast server response shall avoid fallback work. Winning lookups shall cancel losing sockets; manual source selection shall retain priority.
- When a provider repeatedly fails, automatic ranking shall lower its priority temporarily. Ranking shall distinguish Sub and Dub, resolution latency, and actual playback success. Cancellation shall not count as failure.
- When a download is paused or interrupted, the app shall retain verified partial resources. MP4 continuation shall validate byte ranges and resource identity. HLS continuation shall reuse matching resources and publish local playlists only after completion. Changing media shall never join unrelated bytes.
- When a user chooses an episode range, the app shall queue it with shared folder/audio/quality choices. Downloads shall support Wi-Fi-only constraints and a global concurrency setting. Pause, cancel, resume, retry, and remove shall have distinct behavior.
- Where caching is enabled, the app shall use bounded shared disk caching without removing signed URL parameters. Clearing or resizing the cache shall not race active playback. Cache failures shall retain normal streaming.
- The release shall enable tested R8/resource shrinking and package an app-specific generated Baseline Profile. Actions shall record APK size and emulator startup/scroll measurements without claiming physical ARMv7 measurements.
- When subtitle controls change, the player shall apply size, background, timing, and persisted language/off preferences to online and offline playback.
- When returning from playback on TV, the app shall restore episode focus and scroll position.
- Phone pairing shall use short-lived codes, explicit approval, a high-entropy device secret, rate limiting, one-time delivery, and encrypted credential transfer. Tokens shall stay out of URLs, logs, APK constants, and plaintext server storage.
- Where phone PiP is supported, the current player shall survive the transition and provide play/pause actions. Exiting playback or closing PiP shall release resources; unsupported devices shall retain ordinary playback.

## Error handling

Network failures shall preserve resumable state and retry with backoff. Changed MP4 entities or ignored range requests shall restart that resource safely. Revoked folder permission and full storage shall show actionable errors. Expired, guessed, denied, or replayed pairing attempts shall leave existing accounts unchanged. Cache and PiP failures shall not crash playback.

## Delivery

- [x] Source scheduler and provider health tests (98 tests passed in Actions 47711415371 and release run 47712006654)
- [x] Checkpointed downloads, batch UI, constraints and concurrency tests
- [x] Disk cache and storage controls (v0.9.22)
- [x] Subtitle controls and TV focus restoration implemented; physical-device confirmation pending
- [x] Pairing backend, app flow, deployment and live verification
- [x] PiP and media controls implemented; physical-device confirmation pending
- [x] R8, generated Baseline Profile and measured Actions checks (run `47716630887`)
- [x] Full regression suite and verified Actions release (v0.9.23, run `47718617612`)

Physical TV/ARMv7 playback and performance still require device confirmation.

Actions run `47716036247` passed all 117 Android tests with no failures or skips, plus 43 backend tests. Coverage includes interrupted MP4 continuation, changed media identities, HLS checkpoint reuse, separate provider route choices, subtitle preferences, account import races and pairing cryptography. The deployed backend passed the same 43 tests before restart, followed by a successful public pairing check.

The final deployment comparison matched all 35 JavaScript source, script and test files to the repository. The service was active with zero restarts. Fresh Boruto episode 92 checks resolved AniLight Sub/Dub in 206–686 ms and 123Anime in 1,529–1,630 ms. All four combinations had working 720p H.264/AAC media through the relay; both 123Anime combinations also worked directly. AniLight's Sub and Dub recovery streams were verified at 854×480 with AAC audio, HTTP 206 byte ranges and resource validators. These are network samples, not device playback measurements.

The first profile run, `47714484519`, generated app profile rules and R8 output, but the repeated scroll benchmark failed after restoring the previous Settings scroll position. Commit `18ebb25` resets the benchmark task before each launch. Replacement Actions run `47716630887` passed the full regression, profile-generation, startup/scroll measurement and APK gates. Its 3,392,917-byte APK includes compiled profile data and metadata, ARMv7 libraries, TV launch metadata and account callbacks. It is not debuggable and retains the previous signing certificate.

v0.9.22 was published by Actions run 47712006654 from 22bb4fb0d33008548e31109f9d44143937646c5d. Its published APK matches the final CI artifact byte for byte: SHA-256 `89dfd63ad95ddb7a53c7a82edbb110f2f9e74534138e7f1ae6f2c8c97169ad28`. The signing certificate SHA-256 remains `0eb25f4daac4b6d7625882e7fedab303c60b4ddf23390d03358f13d9422b6e35`.

## v0.9.23 release evidence

Actions run `47718617612` published v0.9.23 on December 7, 2026 from `bbd8dd021cd64361f3adaddd8e3641c8594aab18`. The final run passed all 117 Android tests with no failures or skips, all 43 backend tests, profile generation, five iterations of each benchmark and all APK checks. The release tag resolves to the tested commit.

The published 3,392,917-byte APK matches the final CI APK byte for byte and GitHub's asset digest: SHA-256 `30f40126444d07aa45d990cc44509893af319a6c1fcb0a0eaaf52419abaf0f63`. Its signing certificate matches v0.9.22. The APK has ARMv7 libraries, optional touch input, the TV launcher, both OAuth callbacks and PiP metadata, and is not debuggable. It packages `baseline.prof` (11,454 bytes) and `baseline.profm` (428 bytes). The generated text profile contains 1,234 app rules. R8 mapping was retained in the performance artifact.

The final API 34 x86_64 Actions emulator recorded median cold startup of 1,115.80 ms with the profile and 1,173.69 ms without it, with five iterations each. Five Settings scroll iterations recorded 480 frames: CPU frame duration P50 50.50 ms and P95 92.14 ms; frame overrun P50 46.49 ms and P95 110.69 ms. The archived performance JSON matches the CI log. These software-rendered emulator samples are diagnostic results and do not establish smooth playback or scrolling on a physical phone, ARMv7 device or TV.

All seven approved feature areas are delivered. Physical-device playback smoothness, PiP lifecycle, TV focus/D-pad behavior and downloads remain the device acceptance checks.
