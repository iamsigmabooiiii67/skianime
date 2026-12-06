Reduce time spent finding a source and improve recovery from stuttering playback.

- Start a built-in fallback after a 1.2-second grace period while the source server continues. Limit each automatic lookup to two concurrent providers and cancel losing requests.
- Probe direct and relay media paths and use the first working response. Remember the working route briefly, and try the alternate path before giving up on a provider.
- Remember provider playback success, resolution latency, and repeated failures separately for Sub and Dub. Keep manual source selection available.
- Start automatic AniLight MP4 playback at 720p. Lower automatic quality after repeated buffering, with bounded memory use and faster stalled-stream recovery.
- Add a shared playback disk cache with Off, 128 MB, 256 MB, and 512 MB limits and a clear action. Cache changes wait until playback closes.
- Preserve existing downloads, account sign-in, subtitles, and TV controls.

The branch verification passed all 98 tests, including valid Boruto episode 92 Sub/Dub media responses from AniZone, AniLight, and 123Anime. The release pipeline reruns tests, builds the APK, and verifies signature, ARMv7, TV metadata, and account callbacks before publication.

Automated checks do not establish playback smoothness on a physical device. Download pause/resume, pairing, subtitle customization, PiP, and release-profile work are still in progress and are not included in this release.
