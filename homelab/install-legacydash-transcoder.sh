#!/usr/bin/env bash
set -euo pipefail

if [[ "$(id -u)" -ne 0 ]]; then
  echo "Run with sudo: sudo bash install-legacydash-transcoder.sh" >&2
  exit 1
fi

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
SOURCE_SCRIPT="${SCRIPT_DIR}/legacydash-transcoder.py"
INSTALL_DIR="/opt/legacydash-transcoder"

if [[ ! -f "${SOURCE_SCRIPT}" ]]; then
  echo "Place legacydash-transcoder.py beside this installer." >&2
  exit 1
fi

export DEBIAN_FRONTEND=noninteractive
apt-get update
apt-get install -y ffmpeg python3

install -d -m 0755 "${INSTALL_DIR}"
install -m 0755 "${SOURCE_SCRIPT}" "${INSTALL_DIR}/legacydash-transcoder.py"

cat > /etc/systemd/system/legacydash-transcoder.service <<'UNIT'
[Unit]
Description=LegacyDash FFmpeg video transcoder
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
Environment=TRANSCODER_HOST=0.0.0.0
Environment=TRANSCODER_PORT=8787
Environment=TRANSCODER_MAX_CLIENTS=2
ExecStart=/usr/bin/python3 /opt/legacydash-transcoder/legacydash-transcoder.py
Restart=on-failure
RestartSec=3
User=nobody
Group=nogroup
NoNewPrivileges=true
PrivateTmp=true
ProtectSystem=strict
ProtectHome=true
ProtectKernelTunables=true
ProtectKernelModules=true
ProtectControlGroups=true
RestrictSUIDSGID=true
LockPersonality=true

[Install]
WantedBy=multi-user.target
UNIT

systemctl daemon-reload
systemctl enable --now legacydash-transcoder.service

echo
echo "LegacyDash transcoder installed."
echo "Test from your LAN: curl http://$(hostname -I | awk '{print $1}'):8787/health"
echo "Set this base URL in LegacyDash Cast receiver: http://<THIS-VM-IP>:8787"
echo
echo "Restrict TCP port 8787 to your trusted LAN/device in the Proxmox or VM firewall."
echo "This service accepts source URLs from clients and should not be exposed to the internet."
