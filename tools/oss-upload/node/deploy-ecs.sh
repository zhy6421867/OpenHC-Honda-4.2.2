#!/bin/bash
set -euo pipefail
umask 027
app=/opt/openhc-oss-grant
runtime=/opt/openhc-node
conf=/etc/openhc-oss-grant
if test -e "$app/server.mjs" || test -e /etc/systemd/system/openhc-oss-grant.service; then
  echo 'Existing OpenHC service present; inspect before changing.'
  exit 1
fi
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
cd "$tmp"
mkdir app runtime
python3 - "$tmp/app" "${1:-/root/OpenHC-OSS-Node-ECS.zip}" <<'PY'
import sys
from pathlib import Path
from zipfile import ZipFile
p = Path(sys.argv[1])
with ZipFile(sys.argv[2]) as z:
    expected = {'server.mjs', 'ecs-server.mjs', 'package.json'}
    if set(z.namelist()) != expected or z.testzip():
        raise RuntimeError('Invalid OpenHC deployment archive')
    for name in expected:
        (p / name).write_bytes(z.read(name))
PY
chmod 0644 app/*.mjs app/package.json
base=https://nodejs.org/dist/latest-v22.x
curl -fsSL --retry 2 --max-time 90 "$base/SHASUMS256.txt" -o SHASUMS256.txt
file=$(awk '$2 ~ /^node-v22\.[0-9]+\.[0-9]+-linux-x64\.tar\.xz$/ {print $2; exit}' SHASUMS256.txt)
test -n "$file"
curl -fsSL --retry 2 --max-time 180 "$base/$file" -o "$file"
awk -v file="$file" '$2 == file' SHASUMS256.txt | sha256sum -c -
tar -xJf "$file" -C runtime --strip-components=1
runtime/bin/node --check app/server.mjs
runtime/bin/node --check app/ecs-server.mjs
install -d -m 0755 "$app" "$runtime/bin"
install -d -m 0700 "$conf"
install -m 0755 runtime/bin/node "$runtime/bin/node"
install -m 0644 app/*.mjs app/package.json "$app/"
"$runtime/bin/node" --version
printf 'OPENHC_ECS_ROLE=openhc-oss-upload-role\nOPENHC_UPLOAD_CODE=%s\n' "$(openssl rand -hex 24)" > "$conf/service.env"
chmod 0600 "$conf/service.env"
cat > /etc/systemd/system/openhc-oss-grant.service <<'UNIT'
[Unit]
Description=OpenHC OSS upload authorization
After=network-online.target
Wants=network-online.target
[Service]
Type=simple
DynamicUser=yes
WorkingDirectory=/opt/openhc-oss-grant
EnvironmentFile=/etc/openhc-oss-grant/service.env
ExecStart=/opt/openhc-node/bin/node /opt/openhc-oss-grant/ecs-server.mjs
Restart=on-failure
RestartSec=5
NoNewPrivileges=yes
PrivateTmp=yes
ProtectSystem=strict
ProtectHome=yes
TimeoutStartSec=15
[Install]
WantedBy=multi-user.target
UNIT
systemctl daemon-reload
systemctl enable --now openhc-oss-grant.service
for i in $(seq 1 8); do
  status=$(curl -s --max-time 2 -o /dev/null -w '%{http_code}' http://127.0.0.1:9000/healthz || true)
  if [ "$status" = 200 ] || [ "$status" = 503 ]; then
    printf 'healthz_http=%s\n' "$status"
    break
  fi
  sleep 1
done
systemctl is-active openhc-oss-grant.service
test "$status" = 200 || test "$status" = 503
