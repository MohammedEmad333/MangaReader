#!/usr/bin/env bash
# Called only inside the CI emulator job, never against a developer's phone.
set -euo pipefail

prior_airplane=$(adb shell settings get global airplane_mode_on | tr -d '\r')
prior_wifi=$(adb shell settings get global wifi_on | tr -d '\r')
restore_radios() {
  if [ "$prior_airplane" != 1 ]; then adb shell cmd connectivity airplane-mode disable; fi
  if [ "$prior_wifi" = 1 ]; then adb shell svc wifi enable; fi
}
trap restore_radios EXIT
adb shell cmd connectivity airplane-mode enable
adb shell svc wifi disable
./gradlew :app:connectedDeviceTestAndroidTest --build-cache \
  -Pandroid.testInstrumentationRunnerArguments.class=com.mangareader.app.SavedDownloadsReaderDeviceTest \
  -Pandroid.testInstrumentationRunnerArguments.requireDownloadsAirplaneMode=true
