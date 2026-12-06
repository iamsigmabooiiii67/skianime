Fix download identity, playback recovery, and account progress syncing.

- Show the anime title, episode number, Sub/Dub, and quality in the download list and notification. Download confirmation also names the anime and episode.
- Fix AniList's post-login `unsupported_grant_type` error by using its registered implicit-flow callback. Keep callback state validation and MAL PKCE.
- List source-server and built-in providers together. Clear failed cached streams and keep source/audio choices available after playback errors.
- Buffer further ahead within device memory limits. Recover prolonged or repeated relay stalls, fall back to direct playback, and retain the playback position.
- Preserve discovered soft subtitles and leave unknown subtitle types unreported.
- Keep one Options menu in playback controls, including remote access on Android TV.
- Queue Watching status and completed episode counts for connected AniList/MAL accounts. Retry network failures, renew MAL sessions, and preserve higher remote progress and completed/rewatching entries.
- Add account logos, watch-sync controls, and Sync now. Minute-by-minute resume remains on the device.

The GitHub Actions release gate runs regression tests, builds the APK, and checks its signature, ARMv7 support, Android TV metadata, and account callbacks before publication.

Physical-device confirmation is still needed for AniList browser sign-in and TV playback. Stream availability depends on each provider; a successful live source-server stream has not been verified.
