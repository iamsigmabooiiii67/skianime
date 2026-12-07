# Player UI refresh

The player used stock Android buttons, a solid bottom bar and a separate options dropdown. v0.9.24 replaces them with matching controls and a dark side panel suited to landscape playback.

The transport keeps Media3's play/pause, rewind, forward and timeline IDs. The larger play button uses the app's rose accent; surrounding controls have rounded backgrounds, press feedback and visible TV focus outlines. A gradient keeps the controls readable without a solid bar. The timeline keeps AniSkip markers and ten-second remote increments.

Settings, subtitles, sources, quality and speed use a shared scrollable side panel with a close button. The panel stays dark in light mode. A direct subtitle button avoids opening Settings first. Online playback keeps Sub/Dub and provider changes; offline playback has subtitle and speed settings. Closing a panel restores Settings focus on TV.

Controller animations are enabled, progress can update every 33 ms, and Compose overlays use short fades. PiP still suppresses the controls. The standalone skip prompt appears while the native controls are hidden so the player does not show two skip buttons together.

## Acceptance checks

- [ ] Existing Android and backend regression suites pass through Actions.
- [ ] Remote tests cover the subtitle shortcut during transitions, focus restoration, native seek buttons and short landscape sizing.
- [ ] Emulator UI checks cover long-list scrolling, selected values, panel dismissal and D-pad navigation.
- [ ] Inspect emulator screenshots from the player UI artifact.
- [ ] Generate and package the Baseline Profile and retain startup/scroll measurements.
- [ ] Verify APK signature, ARMv7 libraries, TV metadata, OAuth callbacks and release version.
- [ ] Publish v0.9.24 through Actions and compare the final artifact, public APK and signing certificate.

Physical-device smoothness and TV focus still require device confirmation. Emulator measurements and screenshots are kept as CI evidence.
