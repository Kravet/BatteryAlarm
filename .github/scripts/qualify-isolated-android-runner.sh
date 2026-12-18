#!/usr/bin/env bash
# Battery #24: environment-only qualification. No app build, install or data.
set -Eeuo pipefail

readonly image='system-images;android-35;google_apis;x86_64'
readonly avd='battery24-qualification'
readonly serial='emulator-5580'
readonly server_port=5052 console_port=5580 transport_port=5581

inside() {
  local outer_net=$1 scratch=$2 sdk=$3
  local qemu_pid='' adb_pid='' ready=0 target='' kind='' reserved
  local -a adb=("$sdk/platform-tools/adb" -H 127.0.0.1 -P "$server_port")
  local -a guest=("${adb[@]}" -s "$serial")
  stage() { printf '%s\n' "$1" > "$scratch/stage"; }

  cleanup() {
    local rc=$? child port listeners
    trap - EXIT INT TERM
    set +e
    if [[ -n "$qemu_pid" ]] && kill -0 "$qemu_pid" 2>/dev/null; then
      if [[ "$target" == "$serial" ]]; then timeout 5s "${guest[@]}" emu kill || :; fi
    fi
    for child in "$qemu_pid" "$adb_pid"; do
      [[ -n "$child" ]] || continue
      if kill -0 "$child" 2>/dev/null; then kill -TERM "$child"; fi
      for _ in {1..15}; do
        kill -0 "$child" 2>/dev/null || break
        sleep 0.2
      done
      if kill -0 "$child" 2>/dev/null; then kill -KILL "$child"; fi
      wait "$child" >/dev/null 2>&1 || :
      if kill -0 "$child" 2>/dev/null; then stage cleanup; rc=1; fi
    done
    listeners=$(ss -H -ltn) || { stage cleanup; rc=1; }
    for port in "$server_port" "$console_port" "$transport_port"; do
      if awk -v p=":$port" '$4 ~ (p "$") { found=1 } END { exit !found }' <<<"$listeners"; then
        stage cleanup
        rc=1
      fi
    done
    if [[ "$rc" == 0 ]]; then stage qualified || rc=1; fi
    exit "$rc"
  }
  trap cleanup EXIT
  trap 'exit 130' INT
  trap 'exit 143' TERM
  stage namespace
  [[ $(readlink /proc/self/ns/net) != "$outer_net" ]]
  [[ $(id -u) != 0 && $(id -G | wc -w) == 1 ]]
  [[ -r /dev/kvm && -w /dev/kvm ]]
  awk '/^Cap(Inh|Prm|Eff|Bnd|Amb):/ { if ($2 !~ /^0+$/) exit 1; caps++ }
       /^NoNewPrivs:/ { nnp=$2 }
       END { if (caps != 5 || nnp != 1) exit 1 }' /proc/self/status
  [[ $(ip -o link show | awk -F ': ' '{print $2}') == lo ]]
  [[ -z $(ip -4 route show default) && -z $(ip -6 route show default) ]]

  stage host-connectivity
  # The only sends are synthetic bytes to owned local listeners. Test-net
  # addresses are used only for kernel route lookup and UDP connect (no send).
  python3 -I - <<'PYHOST'
import errno
import socket
for family, local, remote in (
    (socket.AF_INET, ("127.0.0.1", 0), ("192.0.2.1", 9)),
    (socket.AF_INET6, ("::1", 0, 0, 0), ("2001:db8::1", 9, 0, 0)),
):
    with socket.socket(family) as listener, socket.socket(family) as client:
        listener.settimeout(3)
        client.settimeout(3)
        listener.bind(local)
        listener.listen()
        client.connect(listener.getsockname())
        with listener.accept()[0] as peer:
            peer.settimeout(3)
            client.sendall(b"battery24")
            with peer.makefile("rb") as stream:
                assert stream.read(len(b"battery24")) == b"battery24"
    with socket.socket(family, socket.SOCK_DGRAM) as probe:
        try:
            probe.connect(remote)
        except OSError as exc:
            assert exc.errno in (errno.ENETUNREACH, errno.EHOSTUNREACH, errno.EACCES, errno.EPERM)
        else:
            raise RuntimeError("off-host path was not denied")
PYHOST
  for kind in 4 6; do
    reserved='192.0.2.1'
    if [[ "$kind" == 6 ]]; then reserved='2001:db8::1'; fi
    if ip "-$kind" route get "$reserved" >"$scratch/route-$kind" 2>&1; then exit 1; fi
    grep -qi unreachable "$scratch/route-$kind"
  done

  stage emulator-transport
  # Bring up the private server first. Only the isolated namespace's own
  # emulator can announce itself, and subsequent clients never auto-start
  # or select an ordinary daemon.
  "$sdk/platform-tools/adb" -L "tcp:127.0.0.1:$server_port" \
    server nodaemon >"$scratch/adb.log" 2>&1 &
  adb_pid=$!
  for _ in {1..20}; do
    kill -0 "$adb_pid"
    if ss -H -ltnp | awk -v p="127.0.0.1:$server_port" -v pid="pid=$adb_pid," \
      '$4 == p && index($0, pid) { found=1 } END { exit !found }'; then ready=1; break; fi
    sleep 0.25
  done
  [[ "$ready" == 1 ]]
  local before_emulator
  before_emulator=$(timeout 3s "${adb[@]}" devices | tr -d '\r' | awk 'NR > 1 && NF')
  [[ -z "$before_emulator" ]]
  ready=0
  "$sdk/emulator/emulator" -avd "$avd" -port "$console_port" -no-window -no-snapshot \
    -no-audio -no-boot-anim -no-metrics -gpu swiftshader_indirect \
    >"$scratch/qemu.log" 2>&1 &
  qemu_pid=$!
  for _ in {1..45}; do
    kill -0 "$qemu_pid"
    if ss -H -ltnp | awk -v p=":$transport_port" -v pid="pid=$qemu_pid," \
      '$4 ~ (p "$") && index($0, pid) { found=1 } END { exit !found }'; then
      ready=1
      break
    fi
    sleep 1
  done
  [[ "$ready" == 1 ]]
  ready=0
  # Namespace has no pre-existing services. All three owned endpoints must
  # expose only loopback, and -s scopes every guest command.
  ss -H -ltn | awk -v a=":$server_port" -v b=":$console_port" -v c=":$transport_port" '
    $4 ~ (a "$") || $4 ~ (b "$") || $4 ~ (c "$") {
      if ($4 != "127.0.0.1" a && $4 != "[::1]" a &&
          $4 != "127.0.0.1" b && $4 != "[::1]" b &&
          $4 != "127.0.0.1" c && $4 != "[::1]" c) exit 1
      if ($4 ~ (a "$")) seen_a=1
      if ($4 ~ (b "$")) seen_b=1
      if ($4 ~ (c "$")) seen_c=1
    }
    END { if (!seen_a || !seen_b || !seen_c) exit 1 }'
  for _ in {1..75}; do
    kill -0 "$adb_pid"
    kill -0 "$qemu_pid"
    local listing
    listing=$(timeout 3s "${adb[@]}" devices | tr -d '\r' | awk 'NR > 1 && NF { print $1, $2 }')
    case "$listing" in
      ""|"$serial offline") ;;
      "$serial device")
        target=$serial
        if [[ $(timeout 3s "${guest[@]}" shell getprop sys.boot_completed | tr -d '\r') == 1 ]]; then
          ready=1
          break
        fi
        ;;
      *) exit 1 ;;
    esac
    sleep 2
  done
  [[ "$ready" == 1 ]]
  gs() { timeout 12s "${guest[@]}" shell "$@" | tr -d '\r'; }
  [[ $(gs getprop ro.kernel.qemu) == 1 && $(gs getprop ro.build.version.sdk) == 35 ]]
  [[ $(timeout 5s "${guest[@]}" emu avd name | tr -d '\r' | sed -n '1p') == "$avd" ]]
  local forward reverse
  forward=$(timeout 5s "${adb[@]}" forward --list)
  reverse=$(timeout 5s "${guest[@]}" reverse --list)
  [[ -z "$forward" && -z "$reverse" ]]
  # Verify the shell reached the owned guest and returned its deliberate exit.
  local marker marker_rc=0
  marker=$(timeout 5s "${guest[@]}" shell 'printf battery24-local; exit 37') || marker_rc=$?
  [[ "$marker" == battery24-local && "$marker_rc" == 37 ]]

  stage guest-isolation
  gs cmd connectivity airplane-mode enable
  gs svc wifi disable
  gs svc data disable
  for _ in {1..10}; do
    if [[ $(gs settings get global airplane_mode_on) == 1 &&
          $(gs settings get global wifi_on) == 0 &&
          $(gs settings get global mobile_data) == 0 ]]; then break; fi
    sleep 1
  done
  [[ $(gs settings get global airplane_mode_on) == 1 &&
     $(gs settings get global wifi_on) == 0 &&
     $(gs settings get global mobile_data) == 0 ]]
  for kind in 4 6; do
    local raw
    reserved='192.0.2.1'
    if [[ "$kind" == 6 ]]; then reserved='2001:db8::1'; fi
    raw=$(gs ip "-$kind" route show table all)
    # Fail closed even on a dummy default outside the main routing table.
    if grep -Eq '(^|[[:space:]])default([[:space:]]|$)' <<<"$raw"; then exit 1; fi
    if timeout 8s "${guest[@]}" shell ip "-$kind" route get "$reserved" \
       >"$scratch/guest-route-$kind" 2>&1; then exit 1; fi
    grep -qi unreachable "$scratch/guest-route-$kind"
  done

  stage guest-controls
  # Verify that the platform exposes the interfaces needed by later approved
  # tests, but do not alter battery state, channels, permissions or app data.
  gs dumpsys battery >"$scratch/battery-readback"
  grep -Eq '(^|[[:space:]])level:' "$scratch/battery-readback"
  gs cmd notification help >"$scratch/notification-help"
  grep -Eqi 'notification|channel' "$scratch/notification-help"
  exit 0
}

namespace_init() {
  local scratch=$1 sdk=$2 owner_home=$3 uid=$4 gid=$5 outer_net=$6
  [[ $(readlink /proc/self/ns/net) != "$outer_net" ]]
  [[ $(ip -o link show | awk -F ': ' '{print $2}') == lo ]]
  ip link set lo up
  # unshare creates a private mount namespace: hide runner home and the usual
  # shared runtime/socket directories. No host configuration is modified.
  mount -t tmpfs -o mode=0755,nosuid,nodev tmpfs "$owner_home"
  mount -t tmpfs -o mode=0755,nosuid,nodev tmpfs /run
  mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs /tmp
  # The network namespace does not hide physical USB device nodes. Mask the
  # USB bus in this explicitly private mount namespace before dropping root.
  if [[ -e /dev/bus/usb || -L /dev/bus/usb ]]; then
    [[ -d /dev/bus/usb && ! -L /dev/bus/usb ]]
    mount -t tmpfs -o mode=0000,nosuid,nodev,noexec tmpfs /dev/bus/usb
    [[ $(findmnt -rn --mountpoint /dev/bus/usb -o FSTYPE) == tmpfs ]]
    local usb_mount_opts
    usb_mount_opts=$(findmnt -rn --mountpoint /dev/bus/usb -o OPTIONS)
    [[ ",$usb_mount_opts," == *,nodev,* && ",$usb_mount_opts," == *,nosuid,* ]]
    [[ -z $(find /dev/bus/usb -mindepth 1 -maxdepth 1 -print -quit) ]]
  fi
  cd "$scratch"
  exec /usr/bin/setpriv --reuid "$uid" --regid "$gid" --clear-groups \
    --bounding-set=-all --inh-caps=-all --ambient-caps=-all --no-new-privs \
    /usr/bin/env -i PATH=/usr/sbin:/usr/bin:/sbin:/bin LANG=C HOME="$scratch/home" TMPDIR="$scratch/tmp" \
    ANDROID_HOME="$sdk" ANDROID_SDK_ROOT="$sdk" ANDROID_USER_HOME="$scratch/home/.android" \
    ANDROID_AVD_HOME="$scratch/avd" ANDROID_EMULATOR_HOME="$scratch/emu" \
    ADB_SERVER_SOCKET="tcp:127.0.0.1:$server_port" ANDROID_ADB_SERVER_PORT="$server_port" \
    ADB_LOCAL_TRANSPORT_MAX_PORT="$transport_port" ADB_USB=0 ADB_MDNS=0 \
    ADB_MDNS_AUTO_CONNECT=none ANDROID_EMULATOR_WAIT_TIME_BEFORE_KILL=5 \
    /bin/bash "$scratch/harness.sh" inside "$outer_net" "$scratch" "$sdk"
}

main() {
  local scratch sdk stage_now='provision' owner_home uid gid outer_net avdmanager
  local kvm_changed=false
  # Provide only a sanitized verdict. No Android/runner log or test artifacts.
  exec 3>&1
  if ! scratch=$(mktemp -d /var/tmp/battery24-runner.XXXXXXXX); then
    printf '%s\n' 'Battery #24: FAIL (scratch)' >&3
    exit 1
  fi
  finish() {
    local rc=$?
    trap - EXIT INT TERM
    local got=''
    if [[ -f "$scratch/stage" ]]; then IFS= read -r got <"$scratch/stage" || :; fi
    case "$got" in
      namespace|host-connectivity|emulator-transport|guest-isolation|guest-controls|cleanup|qualified)
        stage_now=$got ;;
    esac
    if [[ "$kvm_changed" == true ]] && ! sudo -n /usr/bin/setfacl --restore="$scratch/kvm.acl"; then
      rc=1
      stage_now=cleanup
    fi
    if ! rm -rf -- "$scratch" || [[ -e "$scratch" ]]; then
      rc=1
      stage_now=cleanup
    fi
    if [[ "$rc" == 0 && "$stage_now" == qualified ]]; then
      printf '%s\n' 'Battery #24: PASS (isolated Android environment only)' >&3
    else
      printf 'Battery #24: FAIL (%s)\n' "$stage_now" >&3
      if [[ "$rc" == 0 ]]; then rc=1; fi
    fi
    exit "$rc"
  }
  trap finish EXIT
  trap 'exit 130' INT
  trap 'exit 143' TERM
  exec >"$scratch/provision.log" 2>&1
  umask 077
  sdk=$(realpath "${ANDROID_SDK_ROOT:-${ANDROID_HOME:?SDK path missing}}")
  owner_home=$(realpath "$HOME")
  [[ "$owner_home" == /home/runner && "$sdk" == /usr/local/lib/android/sdk ]]
  uid=$(id -u); gid=$(id -g)
  outer_net=$(readlink /proc/self/ns/net)
  command -v setfacl >/dev/null
  command -v getfacl >/dev/null
  avdmanager=$(command -v avdmanager)
  mkdir -p "$scratch"/{avd,home,tmp,emu}
  cp -- "$0" "$scratch/harness.sh"
  sdkmanager --install 'platform-tools' 'emulator' "$image"
  env HOME="$scratch/home" ANDROID_USER_HOME="$scratch/home/.android" \
    ANDROID_AVD_HOME="$scratch/avd" ANDROID_EMULATOR_HOME="$scratch/emu" \
    "$avdmanager" create avd --name "$avd" --package "$image" <<<no
  [[ -c /dev/kvm ]]
  getfacl -p /dev/kvm >"$scratch/kvm.acl"
  kvm_changed=true
  sudo -n /usr/bin/setfacl -m "u:$uid:rw" /dev/kvm
  [[ -r /dev/kvm && -w /dev/kvm ]]
  stage_now=namespace

  # No inherited environment or network/credential FDs. stdin is /dev/null,
  # stdout/stderr are private files, and Python closes every other descriptor.
  python3 -I - "$scratch" "$sdk" "$owner_home" "$uid" "$gid" "$outer_net" <<'PYLAUNCH'
import os
import subprocess
import sys
scratch, sdk, home, uid, gid, outer_net = sys.argv[1:]
with open(os.path.join(scratch, "worker.log"), "wb") as out:
    p = subprocess.run(
        ["/usr/bin/sudo", "-n", "/usr/bin/unshare", "--net", "--pid", "--fork",
         "--mount", "--propagation", "private", "--mount-proc", "--kill-child=SIGKILL",
         "/bin/bash", os.path.join(scratch, "harness.sh"), "namespace-init",
         scratch, sdk, home, uid, gid, outer_net],
        env={"PATH": "/usr/sbin:/usr/bin:/sbin:/bin", "LANG": "C"},
        stdin=subprocess.DEVNULL, stdout=out, stderr=out, close_fds=True,
        cwd=scratch,
    )
raise SystemExit(p.returncode)
PYLAUNCH
  exit 0
}

case "${1:-}" in
  namespace-init) shift; namespace_init "$@" ;;
  inside) shift; inside "$@" ;;
  '') main ;;
  *) exit 2 ;;
esac
