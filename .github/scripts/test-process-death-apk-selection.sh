#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SELECTOR="$SCRIPT_DIR/select-process-death-apks.py"
E2E_SCRIPT="$SCRIPT_DIR/run-process-death-e2e.sh"
TMP_ROOT="$(mktemp -d)"
trap 'rm -rf "$TMP_ROOT"' EXIT

APP_DIR="$TMP_ROOT/app/build/outputs/apk/debug"
TEST_DIR="$TMP_ROOT/app/build/outputs/apk/androidTest/debug"
mkdir -p "$APP_DIR" "$TEST_DIR"
APP_DIR="$(cd "$APP_DIR" && pwd -P)"
TEST_DIR="$(cd "$TEST_DIR" && pwd -P)"

write_metadata() {
  python3 - "$APP_DIR/output-metadata.json" "$TEST_DIR/output-metadata.json" <<'PY'
import json
import pathlib
import sys

app_path = pathlib.Path(sys.argv[1])
test_path = pathlib.Path(sys.argv[2])
app_path.write_text(json.dumps({
    "version": 3,
    "artifactType": {"type": "APK", "kind": "Directory"},
    "applicationId": "com.kravets.batteryalarm",
    "variantName": "debug",
    "elements": [{
        "type": "SINGLE", "filters": [], "attributes": [],
        "versionCode": 8, "versionName": "0.0.6",
        "outputFile": "BatteryAlarm-0.0.6-debug.apk",
    }],
}), encoding="utf-8")
test_path.write_text(json.dumps({
    "version": 3,
    "artifactType": {"type": "APK", "kind": "Directory"},
    "applicationId": "com.kravets.batteryalarm.test",
    "variantName": "debugAndroidTest",
    "elements": [{
        "type": "SINGLE", "filters": [], "attributes": [],
        "versionCode": 8, "versionName": "0.0.6",
        "outputFile": "app-debug-androidTest.apk",
    }],
}), encoding="utf-8")
PY
}

expect_failure() {
  local artifact="$1"
  local scenario="$2"
  if python3 "$SELECTOR" "$artifact" --root "$TMP_ROOT" >"$TMP_ROOT/out.txt" 2>"$TMP_ROOT/err.txt"; then
    echo "FAIL: selector accepted $scenario" >&2
    cat "$TMP_ROOT/out.txt" >&2
    return 1
  fi
}

write_metadata
# A stale APK deliberately remains alongside the current output. Selection must
# follow Gradle's metadata, never whichever matching filename happens to exist.
printf 'stale app APK\n' > "$APP_DIR/BatteryAlarm-0.0.5-debug.apk"
printf 'current app APK\n' > "$APP_DIR/BatteryAlarm-0.0.6-debug.apk"
printf 'instrumentation APK\n' > "$TEST_DIR/app-debug-androidTest.apk"
expected="$(printf '%s\n%s' "$APP_DIR/BatteryAlarm-0.0.6-debug.apk" "$TEST_DIR/app-debug-androidTest.apk")"
actual="$(printf '%s\n%s' \
  "$(python3 "$SELECTOR" app --root "$TMP_ROOT")" \
  "$(python3 "$SELECTOR" android-test --root "$TMP_ROOT")")"
if [[ "$actual" != "$expected" ]]; then
  echo "FAIL: stale APK selection\nExpected:\n$expected\nActual:\n$actual" >&2
  exit 1
fi

# A metadata entry that points at an old version is rejected, even if that file
# still exists. This prevents silently installing a stale-but-present APK.
python3 - "$APP_DIR/output-metadata.json" <<'PY'
import json, pathlib, sys
p = pathlib.Path(sys.argv[1])
data = json.loads(p.read_text())
data["elements"][0]["outputFile"] = "BatteryAlarm-0.0.5-debug.apk"
p.write_text(json.dumps(data), encoding="utf-8")
PY
expect_failure app "metadata pointing at a stale version"

# A release variant or a missing output must not be accepted as the debug app.
write_metadata
python3 - "$APP_DIR/output-metadata.json" <<'PY'
import json, pathlib, sys
p = pathlib.Path(sys.argv[1])
data = json.loads(p.read_text())
data["variantName"] = "release"
p.write_text(json.dumps(data), encoding="utf-8")
PY
expect_failure app "wrong app variant"
write_metadata
rm "$APP_DIR/BatteryAlarm-0.0.6-debug.apk"
expect_failure app "missing current app APK"

# The instrumentation APK is required too, and its metadata must identify the
# debugAndroidTest output rather than a release or unrelated variant.
write_metadata
printf 'current app APK\n' > "$APP_DIR/BatteryAlarm-0.0.6-debug.apk"
rm "$TEST_DIR/app-debug-androidTest.apk"
expect_failure android-test "missing instrumentation APK"
printf 'instrumentation APK\n' > "$TEST_DIR/app-debug-androidTest.apk"
python3 - "$TEST_DIR/output-metadata.json" <<'PY'
import json, pathlib, sys
p = pathlib.Path(sys.argv[1])
data = json.loads(p.read_text())
data["variantName"] = "releaseAndroidTest"
p.write_text(json.dumps(data), encoding="utf-8")
PY
expect_failure android-test "wrong instrumentation variant"
write_metadata
python3 - "$TEST_DIR/output-metadata.json" <<'PY'
import json, pathlib, sys
p = pathlib.Path(sys.argv[1])
data = json.loads(p.read_text())
data["applicationId"] = "com.example.wrong.test"
p.write_text(json.dumps(data), encoding="utf-8")
PY
expect_failure android-test "wrong instrumentation application ID"
write_metadata
python3 - "$APP_DIR/output-metadata.json" <<'PY'
import json, pathlib, sys
p = pathlib.Path(sys.argv[1])
data = json.loads(p.read_text())
data["elements"].append(dict(data["elements"][0]))
p.write_text(json.dumps(data), encoding="utf-8")
PY
expect_failure app "multiple APK outputs"
write_metadata
python3 - "$APP_DIR/output-metadata.json" <<'PY'
import json, pathlib, sys
p = pathlib.Path(sys.argv[1])
data = json.loads(p.read_text())
data["elements"][0]["filters"] = [{"filterType": "ABI", "value": "x86_64"}]
p.write_text(json.dumps(data), encoding="utf-8")
PY
expect_failure app "filtered split APK"
write_metadata
printf '{not-json' > "$TEST_DIR/output-metadata.json"
expect_failure android-test "malformed instrumentation metadata"

# Exercise the exact E2E entrypoint with a fake adb. No real device is touched.
# The explicit serial must be passed to adb, and a physical target must be refused.
FAKE_BIN="$TMP_ROOT/fake-bin"
mkdir -p "$FAKE_BIN"
cat > "$FAKE_BIN/adb" <<'SH'
#!/usr/bin/env bash
set -eu
printf '%s\n' "$*" >> "$ADB_CALL_LOG"
case "$*" in
  "-s fake-device get-state") printf '%s\n' "$FAKE_ADB_STATE" ;;
  "-s fake-device shell getprop ro.kernel.qemu") printf '%s\n' "$FAKE_ADB_QEMU" ;;
  *) echo "Unexpected adb invocation: $*" >&2; exit 97 ;;
esac
SH
chmod +x "$FAKE_BIN/adb"
ADB_CALL_LOG="$TMP_ROOT/adb-no-serial.log"
set +e
no_serial_output="$(env -u ANDROID_SERIAL PATH="$FAKE_BIN:$PATH" \
  ADB_CALL_LOG="$ADB_CALL_LOG" bash "$E2E_SCRIPT" --check-emulator 2>&1)"
no_serial_exit=$?
set -e
if [[ $no_serial_exit -ne 2 || -s "$ADB_CALL_LOG" ]]; then
  echo "FAIL: missing serial should fail before adb; exit=$no_serial_exit calls=$(cat "$ADB_CALL_LOG" 2>/dev/null || true)" >&2
  printf '%s\n' "$no_serial_output" >&2
  exit 1
fi

ADB_CALL_LOG="$TMP_ROOT/adb-offline.log"
set +e
offline_output="$(env ANDROID_SERIAL=fake-device FAKE_ADB_STATE=offline FAKE_ADB_QEMU=0 \
  PATH="$FAKE_BIN:$PATH" ADB_CALL_LOG="$ADB_CALL_LOG" \
  bash "$E2E_SCRIPT" --check-emulator 2>&1)"
offline_exit=$?
set -e
actual_calls="$(cat "$ADB_CALL_LOG" 2>/dev/null || true)"
if [[ $offline_exit -ne 2 || "$actual_calls" != "-s fake-device get-state" || \
      "$offline_output" != *"not online (state: offline)"* ]]; then
  echo "FAIL: offline target should stop after get-state (exit=$offline_exit)" >&2
  printf 'Calls:\n%s\nOutput:\n%s\n' "$actual_calls" "$offline_output" >&2
  exit 1
fi

ADB_CALL_LOG="$TMP_ROOT/adb-physical.log"
set +e
physical_output="$(env ANDROID_SERIAL=fake-device FAKE_ADB_STATE=device FAKE_ADB_QEMU=0 \
  PATH="$FAKE_BIN:$PATH" ADB_CALL_LOG="$ADB_CALL_LOG" \
  bash "$E2E_SCRIPT" --check-emulator 2>&1)"
physical_exit=$?
set -e
expected_calls="$(printf '%s\n%s' \
  '-s fake-device get-state' \
  '-s fake-device shell getprop ro.kernel.qemu')"
actual_calls="$(cat "$ADB_CALL_LOG" 2>/dev/null || true)"
if [[ $physical_exit -ne 2 || "$actual_calls" != "$expected_calls" || \
      "$physical_output" != *"Refusing process-death E2E on non-emulator 'fake-device'."* ]]; then
  echo "FAIL: explicit physical-device guard (exit=$physical_exit)" >&2
  printf 'Calls:\n%s\nOutput:\n%s\n' "$actual_calls" "$physical_output" >&2
  exit 1
fi

ADB_CALL_LOG="$TMP_ROOT/adb-emulator.log"
set +e
emulator_output="$(env ANDROID_SERIAL=fake-device FAKE_ADB_STATE=device FAKE_ADB_QEMU=1 \
  PATH="$FAKE_BIN:$PATH" ADB_CALL_LOG="$ADB_CALL_LOG" \
  bash "$E2E_SCRIPT" --check-emulator 2>&1)"
emulator_exit=$?
set -e
actual_calls="$(cat "$ADB_CALL_LOG" 2>/dev/null || true)"
if [[ $emulator_exit -ne 0 || "$actual_calls" != "$expected_calls" || \
      "$emulator_output" != *"PASS: selected Android emulator 'fake-device' is online"* ]]; then
  echo "FAIL: explicit fake-emulator guard (exit=$emulator_exit)" >&2
  printf 'Calls:\n%s\nOutput:\n%s\n' "$actual_calls" "$emulator_output" >&2
  exit 1
fi

echo "PASS: metadata-selected app and test APKs; stale, wrong, filtered/split, malformed, and missing artifacts rejected; no-serial/physical target refused and fake emulator accepted without build/install"
