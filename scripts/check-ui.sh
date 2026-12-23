#!/usr/bin/env bash
set -u

status=0
# Gradle's uninstall step would remove the screenshots before adb can copy them.
./gradlew :app:connectedDebugAndroidTest \
    -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true \
    --no-daemon --stacktrace "$@" || status=$?
if ! adb pull /sdcard/Android/data/com.skianime.app/files/player-ui player-ui-screenshots; then
    status=1
fi
exit "$status"
