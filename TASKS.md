# Current work

## v0.9.20

- [x] Fix AniList's post-login unsupported grant error without changing the working MAL login.
- [x] List server and built-in providers together, retain exact-episode fallback, and allow source selection after errors.
- [x] Prebuffer further ahead within device memory limits and recover from playback stalls without losing position.
- [x] Preserve soft-subtitle metadata and tracks; stop guessing Hardsub from missing text tracks.
- [x] Remove the duplicate three-dot menu and keep one remote-accessible Options button.
- [x] Sync Watching status and completed episode counts to connected accounts with retries and progress protection.
- [x] Show AniList and MyAnimeList logos, sync status, and a manual sync action in Accounts.
- [x] Identify anime, episode, audio, and quality in download entries and notifications.
- [ ] Run regression tests, build and verify in GitHub Actions, and publish the verified APK.
- [ ] Confirm AniList browser sign-in and playback/download behavior on physical TV hardware.

## Previous releases

- [x] Fix Sub/Dub startup: cancel provider HTTP calls, reuse resolved streams, and avoid waiting for a failed relay before direct playback.
- [x] Add AniSkip intro/outro skipping and separate automatic skip preferences.
- [x] Add background episode downloads with a persistent folder picker, Sub/Dub selection, and source quality selection.
- [x] Add offline playback, download progress, cancel, and removal controls.
- [x] Run the Actions build, fix any compile or APK verification failures, then publish the verified release.
