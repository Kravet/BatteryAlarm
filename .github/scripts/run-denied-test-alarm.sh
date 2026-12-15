#!/usr/bin/env bash
# Host driver: revoking POST_NOTIFICATIONS inside the instrumentation process would kill it.
# Use a dedicated API 33+ test emulator, with debug and androidTest APKs already installed.
set -euo pipefail

app=com.kravets.batteryalarm
permission=android.permission.POST_NOTIFICATIONS
runner=com.kravets.batteryalarm.test/androidx.test.runner.AndroidJUnitRunner
test_class=com.example.batteryalarm.DeniedTestAlarmE2eTest
serial="${ANDROID_SERIAL:?Select an explicit emulator first}"
adb_target=(adb -s "$serial")
[[ "$("${adb_target[@]}" shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]] || {
  echo "This test only runs on an Android emulator." >&2; exit 2
}
sdk="$("${adb_target[@]}" shell getprop ro.build.version.sdk | tr -d '\r')"
[[ "$sdk" =~ ^[0-9]+$ && "$sdk" -ge 33 ]] || { echo "Requires API 33+" >&2; exit 2; }

permission_state() {
  "${adb_target[@]}" shell dumpsys package "$app" |
    sed -n 's/.*android.permission.POST_NOTIFICATIONS: granted=\([a-z]*\).*/\1/p'
}

prior="$(permission_state)"
[[ "$prior" == true || "$prior" == false ]] || { echo "Cannot establish notification permission state." >&2; exit 2; }
restore() {
  "${adb_target[@]}" shell dumpsys battery reset
  if [[ "$prior" == true ]]; then "${adb_target[@]}" shell pm grant "$app" "$permission"; fi
  [[ "$(permission_state)" == "$prior" ]] || { echo "Notification permission not restored." >&2; exit 1; }
  echo "Battery reset; notification permission restored."
}
trap restore EXIT
if [[ "$prior" == true ]]; then "${adb_target[@]}" shell pm revoke "$app" "$permission"; fi
[[ "$(permission_state)" == false ]] || { echo "Notifications still allowed." >&2; exit 2; }

status=0
for method in \
  chargerStopsBackgroundTestWithoutReopeningApp \
  foregroundStopIsAccessibleWhileNotificationsAreDenied \
  newTaskDuringCountdownShowsStopWhenPlaybackStarts \
  returnToSameTaskAfterPlaybackStartsShowsStop; do
  echo "Running $method"
  result="$("${adb_target[@]}" shell am instrument -w -e class "${test_class}#${method}" -e deniedAlarmHarness true "$runner")"
  printf '%s\n' "$result"
  grep -Fq 'OK (1 test)' <<<"$result" || status=1
done
exit "$status"
