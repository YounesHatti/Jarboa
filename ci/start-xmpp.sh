#!/usr/bin/env bash
set -euo pipefail
# This script runs only on disposable GitHub Actions runners.
sudo apt-get update -qq
sudo apt-get install -y prosody
sudo systemctl stop prosody
RUNTIME="$(mktemp -d /tmp/jarboa-xmpp.XXXXXX)"
mkdir -p "$RUNTIME/data" app/src/runtimeCheck/res/raw
openssl req -x509 -newkey rsa:2048 -nodes -days 2 \
  -keyout "$RUNTIME/server.key" -out "$RUNTIME/server.crt" \
  -subj '/CN=jarboa.test' -addext 'subjectAltName=DNS:jarboa.test' \
  -addext 'basicConstraints=critical,CA:TRUE'
cp "$RUNTIME/server.crt" app/src/runtimeCheck/res/raw/ci_ca.pem
cp ci/mod_jarboa_audit.lua "$RUNTIME/mod_jarboa_audit.lua"
cat > "$RUNTIME/prosody.cfg.lua" <<EOF
daemonize = false
pidfile = "$RUNTIME/prosody.pid"
data_path = "$RUNTIME/data"
plugin_paths = { "$RUNTIME" }
log = { { levels = { min = "info" }; to = "console" } }
interfaces = { "0.0.0.0" }
c2s_ports = { 5222 }
s2s_ports = { }
modules_enabled = { "roster"; "saslauth"; "tls"; "disco"; "pep"; "smacks"; "ping"; "offline"; "jarboa_audit"; }
authentication = "internal_hashed"
c2s_require_encryption = true
ssl = { key = "$RUNTIME/server.key"; certificate = "$RUNTIME/server.crt"; }
VirtualHost "jarboa.test"
VirtualHost "wrong.test"
Component "upload.jarboa.test" "http_file_share"
modules_enabled = { "jarboa_audit"; }
http_file_share_size_limit = 26214416
Component "pubsub.jarboa.test" "pubsub"
admins = { "channel-author@jarboa.test"; "channel-follower@jarboa.test" }
expose_publisher = false
EOF
sudo chown -R prosody:prosody "$RUNTIME"
sudo cp "$RUNTIME/prosody.cfg.lua" /etc/prosody/prosody.cfg.lua
sudo -u prosody prosodyctl register alice jarboa.test ci-alice-password
sudo -u prosody prosodyctl register bob jarboa.test ci-bob-password
sudo -u prosody prosodyctl register recovery jarboa.test ci-recovery-password
sudo -u prosody prosodyctl register queue-sender jarboa.test ci-queue-sender-password
sudo -u prosody prosodyctl register queue-peer jarboa.test ci-queue-peer-password
sudo -u prosody prosodyctl register channel-author jarboa.test ci-channel-author-password
sudo -u prosody prosodyctl register channel-follower jarboa.test ci-channel-follower-password
sudo -u prosody prosodyctl register channel-reader jarboa.test ci-channel-reader-password
sudo -u prosody prosody > ci/prosody.log 2>&1 &
for attempt in {1..30}; do
  if (echo > /dev/tcp/127.0.0.1/5222) 2>/dev/null; then exit 0; fi
  sleep 1
done
cat ci/prosody.log
exit 1
