# Player and navigation preview

Historical v0.9.24 preview record. Release-state statements and unchecked acceptance items below describe that preview's review date, not the current branch. Later approvals/releases are recorded in `TASKS.md`; current v0.9.28 stabilization and release gates are in `plan.md`. Preserve these measurements as historical evidence.

Publication is on hold at the user's request. Build only with GitHub Actions on `player-ui-refresh`, verify and install the preview on the connected phone, then present it for approval. Do not advance `main` or publish a release until approval is given.

The replacement workflow is `.github/workflows/android-preview.yml`. It starts on preview-branch pushes and retains regression tests, emulator UI checks and screenshots, Baseline Profile generation, performance measurements and APK verification. It uses read-only repository permissions and uploads artifacts without publishing a release.

UI checks keep the test APKs installed until screenshots have been copied. Gradle's default uninstall removed the app's external files after all seven UI tests passed in run `47935204246`, causing screenshot collection to fail.

Run `47936951330` passed all 121 Android regression tests and retained screenshots, but showed Pixel Launcher ANR dialogs over the app during D-pad checks. The emulator now uses the API 34 AOSP image with a hardware keyboard and 4 GB RAM. D-pad tests dispatch keys to their Compose window, assert focus before activation and reject screenshots covered by a system error dialog.

Run `47939391540` passed all seven UI checks, retained six clean screenshots, generated the Baseline Profile and assembled the APK. Both startup benchmarks passed. Its scroll trace recorded 104 touch callbacks and no RenderThread frames, while the startup trace recorded rendered frames. The scroll benchmark now targets the Settings scroll container and verifies that Appearance leaves the screen and returns after scrolling back up.

Actions run `47943799158` passed the full preview pipeline at commit `183d9b385e674b27f9f71bb962b4cca2eecaa1ae`: 121 Android regression tests, 43 backend tests, seven UI checks, Baseline Profile generation and all three performance checks. The six screenshots were inspected without system dialogs or clipped controls. APK version `0.9.24` / code `33` is 3,337,033 bytes with SHA-256 `66eca73989e290a635b702e647222977c9ac9d587c81b41ff27706e6a9672048`. Its signer matches v0.9.23 (`0eb25f4daac4b6d7625882e7fedab303c60b4ddf23390d03358f13d9422b6e35`). Verification confirmed packaged profile data, R8 mapping, ARMv7 libraries, TV metadata, account callbacks, PiP metadata, a non-debuggable release and the expected API hostname without the private endpoint. Local artifacts and verification are in `/tmp/opencode/skianime-player-ui/preview-47943799158/`.

Five emulator iterations measured median cold startup at 1,049 ms with the profile and 1,143 ms without it. Settings scrolling recorded a median 58 frames per iteration and CPU frame durations of 86 ms at p50 and 112 ms at p95. These are emulator measurements, not confirmation of physical-device smoothness. The phone was disconnected at verification, so installation, playback and PiP testing remain pending. No v0.9.24 tag or release exists; `main` remains at `0052848`.

The player used stock Android buttons, a solid bottom bar and a separate options dropdown. v0.9.24 replaces them with matching controls and a dark side panel suited to landscape playback.

The transport keeps Media3's play/pause, rewind, forward and timeline IDs. The larger play button uses the app's rose accent; surrounding controls have rounded backgrounds, press feedback and visible TV focus outlines. A gradient keeps the controls readable without a solid bar. The timeline keeps AniSkip markers and ten-second remote increments.

Settings, subtitles, sources, quality and speed use a shared scrollable side panel with a close button. The panel stays dark in light mode. A direct subtitle button avoids opening Settings first. Online playback keeps Sub/Dub and provider changes; offline playback has subtitle and speed settings. Closing a panel restores Settings focus on TV.

Controller animations are enabled, progress can update every 33 ms, and Compose overlays use short fades. PiP still suppresses the controls. The standalone skip prompt appears while the native controls are hidden so the player does not show two skip buttons together.

The bottom navigation is an inset dock with outlined icons, animated active tabs and labels for all five destinations. The side rail uses the same controls, a compact layout on short screens and the app mark on taller screens. Both use the selected app theme and keep visible D-pad focus borders. Existing tab state restoration and routes are preserved.

## Acceptance checks

- [x] Existing Android and backend regression suites pass through Actions.
- [x] Remote tests cover the subtitle shortcut during transitions, focus restoration, native seek buttons and short landscape sizing.
- [x] Emulator UI checks cover long-list scrolling, selected values, panel dismissal and D-pad navigation.
- [x] Navigation UI checks cover all five tabs in a narrow dock, compact rail focus and the light theme.
- [x] Inspect emulator screenshots from the player UI artifact.
- [x] Generate and package the Baseline Profile and retain startup/scroll measurements.
- [x] Verify APK signature, ARMv7 libraries, TV metadata, OAuth callbacks and release version.
- [ ] Install and test the Actions preview on the connected phone.
- [ ] Obtain user approval before publication.
- [ ] After approval, publish v0.9.24 through Actions and compare the final artifact, public APK and signing certificate.

Physical-device smoothness and TV focus still require device confirmation. Emulator measurements and screenshots are kept as CI evidence.
