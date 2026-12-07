#!/usr/bin/env bash
set -u

status=0
./gradlew :app:connectedDebugAndroidTest --no-daemon --stacktrace || status=$?
if ! adb pull /sdcard/Android/data/com.skianime.app/files/player-ui player-ui-screenshots; then
    status=1
fi
exit "$status"
