#!/usr/bin/env bash
set -euo pipefail

APP_ID="com.kravets.batteryalarm"
APP_COMPONENT="com.kravets.batteryalarm/com.example.batteryalarm.ui.MainActivity"
ALARM_NOTIFICATION_TITLE="Low battery alarm"
TEST_COMPONENT="com.kravets.batteryalarm.test/androidx.test.runner.AndroidJUnitRunner"
TEST_CLASS="com.example.batteryalarm.ProcessDeathRecoveryE2eTest"
MONITOR_TAG="BatteryLowMonitoringSvc"
HANDLER_TAG="BatteryLowAlarmHandler"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

bind_adb_to_serial() {
  ADB=(adb -s "$1")
}

validate_selected_emulator() {
  local serial="$1"
  local state="$2"
  local is_emulator="$3"
  if [[ -z "$serial" ]]; then
    echo "ANDROID_SERIAL must name the emulator explicitly (for example emulator-5580)." >&2
    return 2
  fi
  if [[ "$state" != "device" ]]; then
    echo "Selected Android device '$serial' is not online (state: ${state:-missing})." >&2
    return 2
  fi
  if [[ "$is_emulator" != "1" ]]; then
    echo "Refusing process-death E2E on non-emulator '$serial'." >&2
    return 2
  fi
}

receiver_registered_for_pid() {
  local pid="$1"
  local logs="$2"
  grep -Eq "${MONITOR_TAG}\\([[:space:]]*${pid}\\): Battery event receiver registered" <<<"$logs"
}

has_restart_registration() {
  local previous_pid="$1"
  local current_pid="$2"
  local logs="$3"
  [[ "$current_pid" =~ ^[0-9]+$ && "$current_pid" != "$previous_pid" ]] || return 1
  receiver_registered_for_pid "$current_pid" "$logs"
}

has_active_low_alarm_notification() {
  local notification_dump="$1"
  awk -v app="$APP_ID" -v title="$ALARM_NOTIFICATION_TITLE" '
    function finish_record() {
      if (in_record && package_matches && title_matches) {
        found = 1
      }
    }
    /NotificationRecord\(/ {
      finish_record()
      in_record = 1
      package_matches = index($0, "pkg=" app " ") > 0
      title_matches = 0
      next
    }
    in_record && index($0, "android.title=String (" title ")") > 0 {
      title_matches = 1
    }
    END {
      finish_record()
      exit !found
    }
  ' <<<"$notification_dump"
}

read_app_processes() {
  local process_ids
  process_ids="$("${ADB[@]}" shell pidof "$APP_ID" 2>/dev/null || true)"
  printf '%s' "${process_ids//$'\r'/}"
}

run_self_test() {
  local same_pid_log new_pid_log valid_notification separate_notification_records
  local -a ADB=()
  same_pid_log="D/${MONITOR_TAG}( 4358): Battery event receiver registered"
  new_pid_log="D/${MONITOR_TAG}( 5199): Battery event receiver registered"
  valid_notification="NotificationRecord(pkg=${APP_ID} user=UserHandle{0})
            android.title=String (${ALARM_NOTIFICATION_TITLE})"
  separate_notification_records="NotificationRecord(pkg=${APP_ID} user=UserHandle{0})
            android.title=String (Battery monitoring active)
    NotificationRecord(pkg=com.example.other user=UserHandle{0})
            android.title=String (${ALARM_NOTIFICATION_TITLE})"
  if has_restart_registration 4358 4358 "$same_pid_log"; then
    echo "FAIL: unchanged PID was accepted as a process restart" >&2
    return 1
  fi
  if ! has_restart_registration 4358 5199 "$new_pid_log"; then
    echo "FAIL: a new PID with receiver-registration evidence was rejected" >&2
    return 1
  fi
  if ! has_active_low_alarm_notification "$valid_notification"; then
    echo "FAIL: matching active low-alarm notification record was rejected" >&2
    return 1
  fi
  if has_active_low_alarm_notification "$separate_notification_records"; then
    echo "FAIL: package and low-alarm title in separate notification records were accepted" >&2
    return 1
  fi
  if validate_selected_emulator "" "device" "1" >/dev/null 2>&1; then
    echo "FAIL: missing explicit ANDROID_SERIAL was accepted" >&2
    return 1
  fi
  if validate_selected_emulator "emulator-5580" "offline" "1" >/dev/null 2>&1; then
    echo "FAIL: offline selected target was accepted" >&2
    return 1
  fi
  if validate_selected_emulator "emulator-5580" "device" "0" >/dev/null 2>&1; then
    echo "FAIL: non-emulator device was accepted" >&2
    return 1
  fi
  if ! validate_selected_emulator "emulator-5580" "device" "1" >/dev/null 2>&1; then
    echo "FAIL: explicitly selected online emulator was rejected" >&2
    return 1
  fi
  bind_adb_to_serial "emulator-5580"
  if [[ "${ADB[*]}" != "adb -s emulator-5580" ]]; then
    echo "FAIL: adb command was not bound to the explicit emulator serial" >&2
    return 1
  fi
  "$SCRIPT_DIR/test-process-death-apk-selection.sh"
  echo "PASS: restart/notification assertions; missing/offline/physical device guard; explicit serial binding; APK selection fixtures"
}

if [[ "${1:-}" == "--self-test" ]]; then
  ADB=()
  run_self_test
  exit
fi
mode="${1:-after-restart}"
case "$mode" in
  --check-emulator|after-restart|during-gap|plugged-during-gap|acknowledged|interrupted|reboot) ;;
  *) echo "Usage: $0 [--self-test|--check-emulator|after-restart|during-gap|plugged-during-gap|acknowledged|interrupted|reboot]" >&2; exit 2 ;;
esac
if [[ -z "${ANDROID_SERIAL:-}" ]]; then
  validate_selected_emulator "" "" "" || exit 2
fi
bind_adb_to_serial "$ANDROID_SERIAL"
state="$("${ADB[@]}" get-state 2>/dev/null || true)"
if [[ "$state" != "device" ]]; then
  validate_selected_emulator "$ANDROID_SERIAL" "$state" "" || exit 2
fi
is_emulator="$("${ADB[@]}" shell getprop ro.kernel.qemu | tr -d '\r')"
if ! validate_selected_emulator "$ANDROID_SERIAL" "$state" "$is_emulator"; then
  exit 2
fi
if [[ "${1:-}" == "--check-emulator" ]]; then
  echo "PASS: selected Android emulator '$ANDROID_SERIAL' is online and explicitly bound to adb."
  exit 0
fi

LOG_DIR="${RUNNER_TEMP:-/tmp}"
mkdir -p "$LOG_DIR"
SETUP_OUT="$LOG_DIR/process-death-instrumentation-setup.txt"
KILL_OUT="$LOG_DIR/process-death-run-as-kill.txt"

cleanup_needed=true
cleanup() {
  local cleanup_status=0
  "${ADB[@]}" shell dumpsys battery reset >/dev/null 2>&1 || true
  if [[ "$cleanup_needed" == "true" ]]; then
    "${ADB[@]}" shell am instrument -w \
      -e class "${TEST_CLASS}#cleanupForHostDriver" \
      -e processDeathHarness true \
      "$TEST_COMPONENT" >"$LOG_DIR/process-death-cleanup.txt" 2>&1 || cleanup_status=$?
  fi
  if [[ $cleanup_status -ne 0 ]]; then
    echo "Warning: host cleanup instrumentation returned $cleanup_status; see $LOG_DIR/process-death-cleanup.txt" >&2
  fi
  "${ADB[@]}" shell dumpsys battery reset >/dev/null 2>&1 || true
}
trap cleanup EXIT

# Build without invoking a device-aware Gradle install task, then install only
# through the adb client explicitly bound to the selected emulator serial.
./gradlew --no-daemon :app:assembleDebug :app:assembleDebugAndroidTest
APP_APK="$(python3 "$SCRIPT_DIR/select-process-death-apks.py" app --root "$PWD")"
TEST_APK="$(python3 "$SCRIPT_DIR/select-process-death-apks.py" android-test --root "$PWD")"
for apk in "$APP_APK" "$TEST_APK"; do
  if [[ ! -f "$apk" ]]; then
    echo "Expected APK was not built: $apk" >&2
    exit 1
  fi
done
"${ADB[@]}" install -r -t "$APP_APK"
"${ADB[@]}" install -r -t "$TEST_APK"
run_self_test
"${ADB[@]}" logcat -c

# This helper enables monitoring, grants test permissions, and exits completely.
# The process under test is launched normally after instrumentation finishes.
set +e
"${ADB[@]}" shell am instrument -w \
  -e class "${TEST_CLASS}#persistEnabledMonitoringForHostRun" -e episode "$mode" \
  -e processDeathHarness true \
  "$TEST_COMPONENT" >"$SETUP_OUT" 2>&1
setup_status=$?
set -e
if [[ $setup_status -ne 0 ]] || ! grep -q "OK (1 test)" "$SETUP_OUT"; then
  cat "$SETUP_OUT" >&2
  echo "Could not prepare enabled monitoring in the selected emulator." >&2
  exit 1
fi

# Clear instrumentation-era log lines, then launch the app outside instrumentation.
"${ADB[@]}" logcat -c
"${ADB[@]}" shell am start -W -n "$APP_COMPONENT"

initial_pid=""
initial_logs=""
initial_deadline=$((SECONDS + 30))
while (( SECONDS < initial_deadline )); do
  current_pids="$(read_app_processes)"
  initial_logs="$("${ADB[@]}" logcat -d -v brief -s "${MONITOR_TAG}:D" 2>/dev/null || true)"
  if [[ -n "$current_pids" ]]; then
    for candidate in $current_pids; do
      if receiver_registered_for_pid "$candidate" "$initial_logs"; then
        initial_pid="$candidate"
        break
      fi
    done
  fi
  [[ -n "$initial_pid" ]] && break
  sleep 0.25
done
if [[ -z "$initial_pid" ]]; then
  echo "Normal MainActivity launch did not start monitoring/receiver within 30s." >&2
  printf '%s\n' "$initial_logs" >&2
  exit 1
fi

# Prove the normal app process and foreground service remain stable in background,
# with no instrumentation active, before killing the exact PID.
"${ADB[@]}" shell input keyevent KEYCODE_HOME
stable_deadline=$((SECONDS + 3))
while (( SECONDS < stable_deadline )); do
  current_pids="$(read_app_processes)"
  service_dump="$("${ADB[@]}" shell dumpsys activity services "$APP_ID" | tr -d '\r')"
  if [[ " $current_pids " != *" $initial_pid "* ]] || ! grep -q "BatteryLowMonitoringService" <<<"$service_dump"; then
    echo "Monitoring process/service was not stable before kill. PID list: ${current_pids:-empty}." >&2
    printf '%s\n' "$service_dump" >&2
    exit 1
  fi
  sleep 0.25
done
echo "Normal app/service PID=$initial_pid is backgrounded and stable on $ANDROID_SERIAL."

has_alarm_playback() {
  local pid="$1"
  "${ADB[@]}" shell dumpsys audio |
    grep -E "AudioPlaybackConfiguration .*u/pid:[0-9]+/${pid} state:started .*usage=USAGE_ALARM" >/dev/null
}

if [[ "$mode" == interrupted ]]; then
  # A still-active notification may outlive its process. Require Android's
  # actual alarm player in each PID, not just a notification or a start log.
  boot_before="$("${ADB[@]}" shell settings get global boot_count | tr -d '\r')"
  "${ADB[@]}" shell dumpsys battery set -f level 5
  playing=false
  deadline=$((SECONDS + 15))
  while (( SECONDS < deadline )); do
    logs="$("${ADB[@]}" logcat -d -v brief -s "${HANDLER_TAG}:D" "${MONITOR_TAG}:D")"
    if grep -Eq "${MONITOR_TAG}\\([[:space:]]*${initial_pid}\\): ACTION_BATTERY_LOW received" <<<"$logs" &&
        grep -Eq "${HANDLER_TAG}\\([[:space:]]*${initial_pid}\\): startAlarm reason=SystemLowBattery result=Started" <<<"$logs" &&
        has_alarm_playback "$initial_pid"; then
      playing=true
      break
    fi
    sleep 0.25
  done
  [[ "$playing" == true ]] || { echo "Invalid setup: real LOW and active alarm audio not proven in original PID." >&2; exit 1; }
  echo "Android confirmed USAGE_ALARM playback in normal PID $initial_pid before kill. No dismissal."
fi

if [[ "$mode" == reboot ]]; then
  boot_before="$("${ADB[@]}" shell settings get global boot_count | tr -d '\r')"
  "${ADB[@]}" reboot
  boot_deadline=$((SECONDS + 180))
  rebooted=false
  while (( SECONDS < boot_deadline )); do
    boot_now="$("${ADB[@]}" shell settings get global boot_count 2>/dev/null | tr -d '\r' || true)"
    boot_complete="$("${ADB[@]}" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)"
    if [[ "$boot_now" =~ ^[0-9]+$ && "$boot_now" != "$boot_before" && "$boot_complete" == 1 ]]; then
      rebooted=true
      break
    fi
    sleep 1
  done
  [[ "$rebooted" == true ]] || { echo "Emulator reboot did not complete." >&2; exit 1; }
  echo "Boot count changed $boot_before -> $boot_now without reopening the app."
  # PID numbers can repeat across different kernel boots.
  initial_pid=0
else
  # Kill the exact PID without force-stop, which would disable normal restart.
  if ! "${ADB[@]}" shell "run-as $APP_ID /system/bin/sh -c 'kill -9 $initial_pid'" >"$KILL_OUT" 2>&1; then
    echo "run-as PID kill failed:" >&2
    cat "$KILL_OUT" >&2
    exit 1
  fi
fi

if [[ "$mode" == during-gap || "$mode" == plugged-during-gap ]]; then
  # The device-side checks bracket the synchronous BatteryService update, not merely
  # our host clock. A sticky service that restarted too soon invalidates this run.
  transition="dumpsys battery set -f level 5"
  [[ "$mode" != plugged-during-gap ]] || transition="$transition && dumpsys battery set -f ac 1"
  "${ADB[@]}" shell "if pidof $APP_ID; then exit 41; fi; $transition && ! pidof $APP_ID" || {
    echo "Could not prove the battery crossed while the app PID was absent." >&2; exit 1;
  }
  echo "Crossed from healthy/unplugged to 5% between two absent-PID checks."
fi

new_pid=""
restart_deadline=$((SECONDS + 60))
while (( SECONDS < restart_deadline )); do
  current_pids="$(read_app_processes)"
  if [[ -n "$current_pids" && " $current_pids " != *" $initial_pid "* ]]; then
    new_pid="${current_pids%% *}"
    break
  fi
  sleep 0.25
done
if [[ -z "$new_pid" ]]; then
  echo "No new app PID appeared after killing normal PID $initial_pid; current list: ${current_pids:-empty}." >&2
  [[ ! -f "$KILL_OUT" ]] || cat "$KILL_OUT" >&2
  exit 1
fi

registration_logs=""
registration_deadline=$((SECONDS + 30))
while (( SECONDS < registration_deadline )); do
  registration_logs="$("${ADB[@]}" logcat -d -v brief -s "${MONITOR_TAG}:D" 2>/dev/null || true)"
  if has_restart_registration "$initial_pid" "$new_pid" "$registration_logs"; then
    break
  fi
  sleep 0.25
done
if ! has_restart_registration "$initial_pid" "$new_pid" "$registration_logs"; then
  echo "PID changed $initial_pid -> $new_pid, but no receiver-registration log came from the new PID." >&2
  printf '%s\n' "$registration_logs" >&2
  exit 1
fi
echo "Verified new normal app PID $new_pid registered the battery receiver after PID $initial_pid died."

await_log_for_pid() {
  local tag="$1"
  local expected="$2"
  local deadline=$((SECONDS + 20))
  local logs=""
  while (( SECONDS < deadline )); do
    logs="$("${ADB[@]}" logcat -d -v brief -s "${tag}:D" 2>/dev/null || true)"
    if grep -Eq "${tag}\\([[:space:]]*${new_pid}\\): .*${expected}" <<<"$logs"; then
      return 0
    fi
    sleep 0.25
  done
  echo "No '$expected' event from PID $new_pid in $tag." >&2
  printf '%s\n' "$logs" >&2
  return 1
}
if [[ "$mode" == interrupted ]]; then
  boot_after="$("${ADB[@]}" shell settings get global boot_count | tr -d '\r')"
  [[ "$boot_before" =~ ^[0-9]+$ && "$boot_after" == "$boot_before" ]] || {
    echo "Invalid setup: boot changed." >&2; exit 1;
  }
  await_log_for_pid "$MONITOR_TAG" "(Delivering a low-battery episode from the current snapshot|Low-battery snapshot without new episode evidence)"
  deadline=$((SECONDS + 10))
  while (( SECONDS < deadline )); do
    if has_alarm_playback "$new_pid"; then break; fi
    sleep 0.25
  done
  if ! has_alarm_playback "$new_pid"; then
    echo "FAIL: no resumed USAGE_ALARM playback in replacement PID $new_pid, same boot $boot_after, still LOW and unplugged." >&2
    "${ADB[@]}" logcat -d -v brief -s "${MONITOR_TAG}:D" "${HANDLER_TAG}:D" |
      grep -E "\\([[:space:]]*${new_pid}\\): (Low-battery snapshot|Delivering a low-battery|startAlarm reason=SystemLowBattery)" >&2 || true
    exit 1
  fi
  echo "Alarm audio resumed in replacement PID $new_pid, same boot, still low and unplugged."
elif [[ "$mode" == acknowledged || "$mode" == plugged-during-gap ]]; then
  if [[ "$mode" == acknowledged ]]; then
    await_log_for_pid "$MONITOR_TAG" "Low-battery snapshot without new episode evidence"
  else
    await_log_for_pid "$MONITOR_TAG" "Low-battery snapshot while plugged in"
  fi
  # No test instrumentation is running. Observe both normal launches of the already
  # acknowledged episode; notifications alone would miss transient player starts.
  sleep 3
  logs="$("${ADB[@]}" logcat -d -v brief -s "${HANDLER_TAG}:D")"
  if grep -Fq 'startAlarm reason=SystemLowBattery' <<<"$logs" ||
      "${ADB[@]}" shell cmd notification list | grep -Fq "|${APP_ID}|1001|"; then
    echo "Unexpected alarm during $mode." >&2; exit 1
  fi
  echo "PASS: $mode stayed silent across normal process death."
  exit 0
elif [[ "$mode" == during-gap ]]; then
  await_log_for_pid "$MONITOR_TAG" "Delivering a low-battery episode from the current snapshot"
else
  # Trigger only after verifying the new process and receiver; MainActivity is not reopened.
  "${ADB[@]}" shell dumpsys battery unplug
  "${ADB[@]}" shell dumpsys battery set status 3
  "${ADB[@]}" shell dumpsys battery set level 20
  sleep 0.5
  # A post-reboot unplug reconciliation can observe the simulated transition
  # before the live LOW broadcast. Reject an alarm before the transition.
  low_trigger="ACTION_BATTERY_LOW received"
  if [[ "$mode" == reboot ]]; then
    before_low="$("${ADB[@]}" logcat -d -v brief -s "${HANDLER_TAG}:D")"
    if grep -Eq "${HANDLER_TAG}\\([[:space:]]*${new_pid}\\): .*startAlarm reason=SystemLowBattery result=Started" <<<"$before_low"; then
      echo "A real alarm started before simulating low battery after reboot." >&2
      exit 1
    fi
    low_trigger="(ACTION_BATTERY_LOW received|Delivering a low-battery episode from the current snapshot)"
  fi
  "${ADB[@]}" shell dumpsys battery set level 5
  await_log_for_pid "$MONITOR_TAG" "$low_trigger"
fi
await_log_for_pid "$HANDLER_TAG" "startAlarm reason=SystemLowBattery result=Started"

alarm_output_confirmed=false
alarm_deadline=$((SECONDS + 15))
notification_dump=""
while (( SECONDS < alarm_deadline )); do
  notification_dump="$("${ADB[@]}" shell dumpsys notification --noredact | tr -d '\r')"
  active_keys="$("${ADB[@]}" shell cmd notification list)"
  if grep -Fq "|${APP_ID}|1001|" <<<"$active_keys" && has_active_low_alarm_notification "$notification_dump"; then
    alarm_output_confirmed=true
    break
  fi
  sleep 0.5
done
if [[ "$alarm_output_confirmed" != "true" ]]; then
  echo "Low-battery event was handled, but no active notification record for '$ALARM_NOTIFICATION_TITLE' from $APP_ID appeared without reopening MainActivity." >&2
  printf '%s\n' "$notification_dump" | grep -n -C 4 -F "$APP_ID" >&2 || true
  exit 1
fi
echo "Verified active '$ALARM_NOTIFICATION_TITLE' notification record from $APP_ID."
sleep 3
start_count="$("${ADB[@]}" logcat -d -v brief -s "${HANDLER_TAG}:D" |
  grep -Ec "${HANDLER_TAG}\([[:space:]]*${new_pid}\): .*startAlarm reason=SystemLowBattery result=Started" || true)"
if [[ "$start_count" != 1 ]]; then
  echo "Expected exactly one real alarm start from PID $new_pid; found $start_count." >&2
  exit 1
fi

cleanup_needed=true
echo "PASS: $mode, new PID registered the receiver and started exactly one real alarm with a notification."
