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

- [ ] Source scheduler and provider health tests
- [ ] Checkpointed downloads, batch UI, constraints and concurrency tests
- [ ] Disk cache and storage controls
- [ ] Subtitle controls and TV focus restoration
- [ ] Pairing backend, app flow, deployment and live verification
- [ ] PiP and media controls
- [ ] R8, generated Baseline Profile and measured Actions checks
- [ ] Full regression suite and verified Actions release

Physical TV/ARMv7 playback and performance still require device confirmation.
