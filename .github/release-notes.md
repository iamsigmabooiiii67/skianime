Faster source lookup and playback recovery, with resumable downloads and phone-to-TV account pairing.

- Start a built-in fallback after a 1.2-second grace period while the source server continues. Limit each automatic lookup to two concurrent providers and cancel losing requests.
- Probe direct and relay media paths and use the first working response. Remember the working route briefly, and try the alternate path before giving up on a provider.
- Remember provider playback success, resolution latency, and repeated failures separately for Sub and Dub. Keep manual source selection available.
- Start automatic AniLight MP4 playback at 720p. Lower automatic quality after repeated buffering, with bounded memory use and faster stalled-stream recovery.
- Add a shared playback disk cache with Off, 128 MB, 256 MB, and 512 MB limits and a clear action. Cache changes wait until playback closes.
- Keep partial MP4 and HLS downloads after an interruption. Validate media identity and byte ranges before resuming, and keep pause, resume, cancel, retry, and remove as separate actions.
- Queue episode ranges with the chosen folder, Sub/Dub audio and quality. Add unmetered-only downloads and a global concurrency limit. Download entries and notifications identify the show, episode, audio and quality.
- Apply subtitle size, background, timing and saved language/off preferences to online and offline playback. Restore episode focus and scroll position after returning from playback on TV.
- Transfer connected AniList and MyAnimeList sessions from a phone using an expiring pairing code, matching security numbers, explicit receiver approval and phone confirmation. Credentials are encrypted between devices; a transfer can be collected only once.
- Keep phone playback running in picture-in-picture with play/pause actions on supported devices. Closing playback or the PiP window releases the player.
- Enable R8 and resource shrinking. Generate an app Baseline Profile and record startup and scrolling measurements in GitHub Actions.

The production API now advertises AniLight and 123Anime for Sub and Dub after live media checks. AniZone remains available through its built-in adapter. The API also cancels provider work when a lookup client disconnects and preserves HTTP range responses needed by resumable downloads.

Before publication, Actions reruns the Android and backend regression suites, generates and checks the profile, measures startup and scrolling, and verifies the release APK's signature, size, ARMv7 libraries, TV metadata and account callbacks. Live Boruto episode 92 checks found working 720p H.264 video and AAC audio for both advertised providers in Sub and Dub. Pairing checks passed approval, role isolation, encryption, one-time delivery and replay rejection.

Performance measurements use an API 34 x86_64 emulator. Playback smoothness, PiP behavior and D-pad focus on physical phones and TVs still need device confirmation.
