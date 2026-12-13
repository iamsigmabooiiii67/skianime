A redesigned player with rounded controls, a rose play button and settings built for landscape screens.

- Replace the standard bottom navigation and side rail with an inset dock, matching outlined icons, animated active tabs and visible TV focus borders.

- Replace the stock transport buttons and solid black bar with matching controls over a subtle gradient.
- Add larger play/pause and ten-second seek buttons, a slim timeline, readable timestamps and animated press feedback.
- Animate controls as they appear and disappear, with more frequent timeline updates.
- Open subtitles directly from the player. Use a dark side panel for subtitles, quality, playback speed, sources and Sub/Dub switching.
- Scroll every settings list so longer lists remain reachable on short landscape screens. Keep the player panel dark in both app themes.
- Add matching offline playback settings with speed and subtitle controls.
- Keep TV focus outlines and remote actions, and restore Settings focus when a panel closes. Remove duplicate skip buttons while the controls are visible.
- Add a dedicated Downloads page, a local Library for favorites and list status, search history with paged results, Continue Watching progress with direct resume, saved playback speed and optional autoplay.
- Fix backend 123Anime episode resolution to use the exact listed episode ID, expire stale anime and episode caches, and make new-episode notifications more reliable.
- Add related seasons and recommendations on Detail, search and catalogue format/status filters, episode thumbnails, player sleep timer and screen lock, downloads storage totals, optional auto-downloads and calendar reminders.
- Release assets now include SHA256SUMS.txt and build provenance attestation.
- Add an optional glass interface style with translucent tinted surfaces, stronger borders, navigation sheen, a more translucent player panel and shared fade/spring motion. Solid remains the default.
- Fix a Home spotlight pager disposal error that could appear when leaving the main menu during auto-scroll.

GitHub Actions runs Android and backend regression tests, emulator UI checks with screenshots, Baseline Profile generation, startup/scroll measurements and release APK verification before publication. The universal APK supports ARMv7 and Android TV and uses the existing signing key.
