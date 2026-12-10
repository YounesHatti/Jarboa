#!/usr/bin/env bash
set -euo pipefail
# This script runs on a disposable emulator managed by the smoke-test workflow.
test "${GITHUB_ACTIONS:-}" = true
trap 'adb logcat -d -t 1800 > ci/interop-logcat.txt || true' EXIT
adb root
adb wait-for-device
if ! adb remount; then
  adb disable-verity
  adb reboot
  adb wait-for-device
  timeout 90 bash -c 'until [[ "$(adb shell getprop sys.boot_completed | tr -d "\r")" == 1 ]]; do sleep 2; done'
  adb root
  adb wait-for-device
  adb remount
fi
ca=app/src/runtimeCheck/res/raw/ci_ca.pem
hash=$(openssl x509 -subject_hash_old -noout -in "$ca")
adb push "$ca" "/system/etc/security/cacerts/$hash.0"
adb shell chmod 644 "/system/etc/security/cacerts/$hash.0"
adb shell "printf '%s\n' '10.0.2.2 jarboa.test upload.jarboa.test' >> /system/etc/hosts"
curl --fail --silent --show-error --cacert "$ca" --resolve upload.jarboa.test:5281:127.0.0.1 https://upload.jarboa.test:5281/ -o /dev/null || test "$?" -eq 22
adb install -g app/build/outputs/apk/debug/app-debug.apk
adb install -g "$RUNNER_TEMP/conversations.apk"
printf '%s\n' '<map><boolean name="show_connection_options" value="true"/></map>' > "$RUNNER_TEMP/conversations-prefs.xml"
adb push "$RUNNER_TEMP/conversations-prefs.xml" /data/local/tmp/conversations-prefs.xml
adb shell 'app=/data/data/eu.siacs.conversations; uid=$(stat -c %u "$app"); mkdir -p "$app/shared_prefs"; cp /data/local/tmp/conversations-prefs.xml "$app/shared_prefs/eu.siacs.conversations_preferences.xml"; chown -R "$uid:$uid" "$app/shared_prefs"; chmod 600 "$app/shared_prefs/eu.siacs.conversations_preferences.xml"; restorecon -R "$app/shared_prefs"'
printf '%s\n' 'Encrypted smoke test file from Jarboa' > "$RUNNER_TEMP/from-jarboa.txt"
printf '%s\n' 'Encrypted smoke test file from Conversations' > "$RUNNER_TEMP/from-conversations.txt"
adb push "$RUNNER_TEMP/from-jarboa.txt" /sdcard/Download/from-jarboa.txt
adb push "$RUNNER_TEMP/from-conversations.txt" /sdcard/Download/from-conversations.txt
python3 ci/attachment-interop.py
