#!/usr/bin/env bash
set -euo pipefail
# This script runs on a disposable emulator managed by the smoke-test workflow.
test "${GITHUB_ACTIONS:-}" = true
trap 'timeout 10 adb logcat -d -t 1800 > ci/interop-logcat.txt || true' EXIT
timeout 30 adb wait-for-device
for attempt in {1..4}; do
    if timeout 15 adb root && timeout 20 adb wait-for-device && [ "$(timeout 10 adb shell id -u | tr -d '\r')" = 0 ]; then
        break
    fi
    sleep 3
done
test "$(timeout 10 adb shell id -u | tr -d '\r')" = 0
ca=app/src/runtimeCheck/res/raw/ci_ca.pem
hash=$(openssl x509 -subject_hash_old -noout -in "$ca")
adb push "$ca" /data/local/tmp/jarboa-interop-ca.pem
timeout 30 adb shell sh -s "$hash" <<'ANDROID'
set -eu
temp=/data/local/tmp
certs="$temp/jarboa-interop-certs"
hosts="$temp/jarboa-interop-hosts"
mkdir -p "$certs"
cp /system/etc/security/cacerts/* "$certs/"
cp "$temp/jarboa-interop-ca.pem" "$certs/$1.0"
cat /system/etc/hosts > "$hosts"
printf '%s\n' '10.0.2.2 jarboa.test' '192.0.2.25 upload.jarboa.test' >> "$hosts"
chmod 755 "$certs"
chmod 644 "$certs"/* "$hosts"
chcon -R u:object_r:system_file:s0 "$certs" "$hosts"
for process in 1 $(pidof zygote64 zygote); do
    nsenter -t "$process" -m -- mount -o bind "$certs" /system/etc/security/cacerts
    nsenter -t "$process" -m -- mount -o bind "$hosts" /system/etc/hosts
    nsenter -t "$process" -m -- ls "/system/etc/security/cacerts/$1.0"
done
# Route the documentation-only HTTPS address to the fixture on the same runner.
iptables -w 5 -t nat -A OUTPUT -d 192.0.2.25/32 -p tcp --dport 5281 \
    -j DNAT --to-destination 10.0.2.2:5281
ANDROID
curl --fail --silent --show-error --cacert "$ca" --resolve upload.jarboa.test:5281:127.0.0.1 https://upload.jarboa.test:5281/ -o /dev/null || test "$?" -eq 22
adb install -g "$(find "$RUNNER_TEMP/jarboa" -name app-debug.apk -print -quit)"
adb install -t -g "$(find "$RUNNER_TEMP/jarboa" -name app-debug-androidTest.apk -print -quit)"
adb install -g "$RUNNER_TEMP/conversations.apk"
adb shell cmd deviceidle whitelist +eu.siacs.conversations
printf '%s\n' '<map><boolean name="show_connection_options" value="true"/></map>' > "$RUNNER_TEMP/conversations-prefs.xml"
adb push "$RUNNER_TEMP/conversations-prefs.xml" /data/local/tmp/conversations-prefs.xml
adb shell 'app=/data/data/eu.siacs.conversations; uid=$(stat -c %u "$app"); mkdir -p "$app/shared_prefs"; cp /data/local/tmp/conversations-prefs.xml "$app/shared_prefs/eu.siacs.conversations_preferences.xml"; chown -R "$uid:$uid" "$app/shared_prefs"; chmod 600 "$app/shared_prefs/eu.siacs.conversations_preferences.xml"; restorecon -R "$app/shared_prefs"'
printf '%s\n' 'Encrypted smoke test file from Jarboa' > "$RUNNER_TEMP/from-jarboa.txt"
printf '%s\n' 'Encrypted smoke test file from Conversations' > "$RUNNER_TEMP/from-conversations.txt"
adb push "$RUNNER_TEMP/from-conversations.txt" /sdcard/Download/from-conversations.txt
python3 ci/attachment-interop.py
