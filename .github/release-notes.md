Fix source lookup for Boruto and other titles with punctuation, and return AniLight video sooner.

- Retry 123Anime searches with normalized and shorter titles when the full title returns no usable match. Keep the requested episode and Sub/Dub selection.
- Return AniLight video without resolving every subtitle link first. Keep subtitle links available for playback to load when needed.
- Add regression coverage for Boruto episode 92 in Sub and Dub, search fallback, subtitle requests, and session reuse.
- Check live provider resolution and returned HLS/MP4 media responses in GitHub Actions.
- Retain the playback recovery, downloads, TV controls, and AniList/MAL account fixes from v0.9.20.

The GitHub Actions release gate runs regression tests, builds the APK, and checks its signature, ARMv7 support, Android TV metadata, and account callbacks before publication.

Live checks validate provider responses from the Actions runner. Playback, downloads, and remote controls still need confirmation on physical devices. Provider availability can change; built-in sources remain available when the source server fails.
