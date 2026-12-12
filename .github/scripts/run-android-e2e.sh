#!/usr/bin/env bash
set -euo pipefail

chmod +x ./gradlew
if [[ -z "${ANDROID_SERIAL:-}" ]]; then
  echo "ANDROID_SERIAL must name the emulator explicitly (for example emulator-5554)." >&2
  exit 2
fi
ADB=(adb -s "$ANDROID_SERIAL")
state="$("${ADB[@]}" get-state 2>/dev/null || true)"
is_emulator="$("${ADB[@]}" shell getprop ro.kernel.qemu | tr -d '\r')"
if [[ "$state" != "device" || "$is_emulator" != "1" ]]; then
  echo "Refusing Android E2E without an online emulator selected by ANDROID_SERIAL=$ANDROID_SERIAL." >&2
  exit 2
fi
"${ADB[@]}" shell svc power stayon true

# Capture logs from the explicitly selected emulator while it is still available.
capture_logcat() {
  timeout 20s "${ADB[@]}" logcat -d > "${RUNNER_TEMP:-/tmp}/emulator-logcat.txt" || true
}
trap capture_logcat EXIT

if [[ "${FULL_E2E:-false}" == "true" ]]; then
  status=0
  ./gradlew --no-daemon :app:connectedDebugAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.notClass=com.example.batteryalarm.ProcessDeathRecoveryE2eTest || status=1
  for mode in after-restart during-gap plugged-during-gap acknowledged reboot; do
    echo "Running host recovery case: $mode"
    RUNNER_TEMP="${RUNNER_TEMP:-/tmp}/battery-alarm-$mode" \
      bash .github/scripts/run-process-death-e2e.sh "$mode" || status=1
  done
  exit "$status"
else
  # Fast PR smoke also covers low/charging callback ordering with a controlled dispatcher.
  ./gradlew --no-daemon :app:connectedDebugAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.class=com.example.batteryalarm.LowBatteryE2eTest,com.example.batteryalarm.TestAlarmE2eTest,com.example.batteryalarm.alarm.BatteryLowAlarmHandlerOrderingTest
fi
