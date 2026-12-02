#!/usr/bin/env bash
# Install or update the eFrame server on a Raspberry Pi, from the dev machine.
#
#   ./server/deploy/deploy.sh [--replace-mygallery] [HOST]
#
# HOST defaults to rpi0-epd0. The Pi needs, as user "wei" with passwordless
# sudo: /usr/bin/python3 >= 3.10 with spidev and gpiozero (Raspberry Pi OS
# ships them), SPI enabled, curl, and Tailscale. The Waveshare panel driver
# ships with the server (src/eframe_server/_vendor), so nothing from MyGallery
# or Waveshare's own repository needs to be on the Pi.
#
# Only one process can own the panel's SPI bus. If MyGallery is running or
# enabled, the script stops unless --replace-mygallery is given; then it
# disables mygallery.service. To go back, on the Pi:
#
#   sudo systemctl disable --now eframe && sudo systemctl enable --now mygallery
#   sudo tailscale serve --bg 8080    # only if MyGallery was served on the tailnet
#
# shellcheck disable=SC2029 # local values are meant to expand into remote commands
set -euo pipefail

usage() {
  echo "usage: $0 [--replace-mygallery] [HOST]" >&2
  exit 64
}

REPLACE_MYGALLERY=0
HOST=""
for arg in "$@"; do
  case "$arg" in
    --replace-mygallery) REPLACE_MYGALLERY=1 ;;
    -h | --help) usage ;;
    -*) echo "unknown option: $arg" >&2; usage ;;
    *) [[ -z "$HOST" ]] || usage; HOST="$arg" ;;
  esac
done
HOST="${HOST:-rpi0-epd0}"

# eframe.service runs as this user from /home/<user>; keep them in step.
SERVICE_USER="wei"
REMOTE_DIR="eframe-server"
SERVER_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

MYGALLERY_STOPPED=0
EFRAME_INSTALLED=0
SERVE_BEFORE=""

on_exit() {
  local status=$?
  [[ $status -eq 0 ]] && return
  if [[ $EFRAME_INSTALLED -eq 1 ]]; then
    echo >&2
    echo "!! Deploy failed. Recent eframe logs on ${HOST}:" >&2
    ssh "$HOST" 'journalctl -u eframe -n 40 --no-pager' >&2 || true
  fi
  if [[ $MYGALLERY_STOPPED -eq 1 ]]; then
    echo >&2
    echo "!! MyGallery was stopped. To roll back, run on ${HOST}:" >&2
    echo "     sudo systemctl disable --now eframe && sudo systemctl enable --now mygallery" >&2
    if [[ "$SERVE_BEFORE" == *":8080"* ]]; then
      echo "     sudo tailscale serve --bg 8080" >&2
    fi
  fi
}
trap on_exit EXIT

# ----------------------------------------------------------------------------- pre-flight

echo "==> Pre-flight checks on ${HOST}"
ssh "$HOST" bash -s -- "$SERVICE_USER" <<'REMOTE'
set -u
fail() { echo "error: $*" >&2; exit 1; }

[ "$(id -un)" = "$1" ] ||
  fail "logged in as $(id -un), but eframe.service runs as $1 from /home/$1; ssh in as $1"
sudo -n true 2>/dev/null ||
  fail "passwordless sudo is required (sudo -n true failed); allow it for $1 in /etc/sudoers.d"
/usr/bin/python3 -c 'import sys; sys.exit(sys.version_info < (3, 10))' ||
  fail "/usr/bin/python3 must be 3.10 or newer"
/usr/bin/python3 -c 'import spidev, gpiozero' 2>/dev/null ||
  fail "/usr/bin/python3 cannot import spidev and gpiozero (sudo apt install python3-spidev python3-gpiozero)"
command -v curl >/dev/null || fail "curl is not installed"
command -v tailscale >/dev/null || fail "tailscale is not installed"
[ -e /dev/spidev0.0 ] ||
  fail "SPI is off (no /dev/spidev0.0): run 'sudo raspi-config nonint do_spi 0' and reboot"

# The driver ships with the server; EFRAME_EPAPER_LIB only overrides it.
lib=""
if [ -f ~/.config/eframe/env ]; then
  lib="$(sed -n 's/^EFRAME_EPAPER_LIB=//p' ~/.config/eframe/env | tail -n 1)"
fi
if [ -n "$lib" ]; then
  dir="$(/usr/bin/python3 -c 'import os, sys; print(os.path.expanduser(sys.argv[1]))' "$lib")"
  [ -d "$dir/waveshare_epd" ] || fail "EFRAME_EPAPER_LIB=$lib has no waveshare_epd directory"
  echo "    driver: $dir/waveshare_epd (EFRAME_EPAPER_LIB)"
else
  echo "    driver: bundled with the server"
fi
REMOTE

echo "==> Looking for MyGallery"
read -r MG_EXISTS MG_ACTIVE MG_ENABLED MG_STRAY <<<"$(ssh "$HOST" bash -s <<'REMOTE'
exists=0; active=0; enabled=0; stray=0
systemctl cat mygallery >/dev/null 2>&1 && exists=1
systemctl is-active --quiet mygallery && active=1
systemctl is-enabled --quiet mygallery 2>/dev/null && enabled=1
if [ "$active" -eq 0 ] && pgrep -f 'mygallery\.main' >/dev/null; then stray=1; fi
echo "$exists $active $enabled $stray"
REMOTE
)"
if [[ "$MG_STRAY" -eq 1 ]]; then
  echo "error: MyGallery is running outside systemd (pgrep -f mygallery.main) and holds the panel." >&2
  echo "       Stop that process on ${HOST} first." >&2
  exit 1
fi
if [[ "$MG_ACTIVE" -eq 1 || "$MG_ENABLED" -eq 1 ]] && [[ "$REPLACE_MYGALLERY" -ne 1 ]]; then
  echo "error: mygallery.service is $([[ $MG_ACTIVE -eq 1 ]] && echo running || echo enabled) and owns the e-paper panel." >&2
  echo "       Re-run with --replace-mygallery to stop and disable it." >&2
  exit 1
fi

PORT="$(ssh "$HOST" 'sed -n "s/^EFRAME_PORT=//p" ~/.config/eframe/env 2>/dev/null | tail -n 1')"
PORT="${PORT:-8090}"
[[ "$PORT" =~ ^[0-9]+$ ]] || { echo "error: EFRAME_PORT on ${HOST} is not a number: $PORT" >&2; exit 1; }

echo "==> Current tailscale serve configuration"
SERVE_BEFORE="$(ssh "$HOST" 'sudo -n tailscale serve status 2>&1' || true)"
while IFS= read -r line; do echo "    $line"; done <<<"${SERVE_BEFORE:-(none)}"

# ----------------------------------------------------------------------------- install

echo "==> Copying the server to ${HOST}:~/${REMOTE_DIR}"
ssh "$HOST" "mkdir -p ~/${REMOTE_DIR}"
rsync -az --delete --exclude '__pycache__' --exclude '*.pyc' \
  "${SERVER_DIR}/src" "${SERVER_DIR}/deploy" "${HOST}:${REMOTE_DIR}/"

echo "==> API token in ~/.config/eframe/env"
ssh "$HOST" bash -s <<'REMOTE'
set -eu
mkdir -p ~/.config/eframe
chmod 700 ~/.config/eframe
umask 077
env_file=~/.config/eframe/env
if ! grep -q '^EFRAME_TOKEN=' "$env_file" 2>/dev/null; then
  printf 'EFRAME_TOKEN=%s\n' "$(/usr/bin/python3 -c 'import secrets; print(secrets.token_urlsafe(32))')" >>"$env_file"
  echo "    new token added"
else
  echo "    keeping the existing token"
fi
chmod 600 "$env_file"
REMOTE

if [[ "$MG_EXISTS" -eq 1 && "$REPLACE_MYGALLERY" -eq 1 ]]; then
  echo "==> Stopping and disabling mygallery.service"
  MYGALLERY_STOPPED=1
  ssh "$HOST" 'sudo -n systemctl disable --now mygallery'
  if ssh "$HOST" "sleep 2; pgrep -f 'mygallery\.main'" >/dev/null; then
    echo "error: a MyGallery process is still running on ${HOST} (pgrep -f mygallery.main)." >&2
    exit 1
  fi
fi

echo "==> Installing and starting eframe.service"
EFRAME_INSTALLED=1
ssh "$HOST" "sudo -n install -m 644 ~/${REMOTE_DIR}/deploy/eframe.service /etc/systemd/system/eframe.service \
  && sudo -n systemctl daemon-reload \
  && sudo -n systemctl enable eframe \
  && sudo -n systemctl restart eframe"

# ----------------------------------------------------------------------------- verify

echo "==> Health check: the server must be driving the real panel"
ssh "$HOST" bash -s -- "$PORT" <<'REMOTE'
set -u
set -a; . ~/.config/eframe/env; set +a
body=""
for _ in $(seq 1 30); do
  # The token goes in on stdin so it never shows up in the process list.
  if body="$(printf 'Authorization: Bearer %s\n' "$EFRAME_TOKEN" |
    curl -fsS -H @- "http://127.0.0.1:$1/api/status" 2>/dev/null)"; then
    break
  fi
  body=""
  sleep 2
done
[ -n "$body" ] || { echo "error: no answer from http://127.0.0.1:$1/api/status" >&2; exit 1; }
printf '%s' "$body" | /usr/bin/python3 -c '
import json, sys
s = json.load(sys.stdin)
print("    backend=%s panel=%s %sx%s last_error=%s"
      % (s["backend"], s["panel"], s["width"], s["height"], s["last_error"]))
sys.exit(0 if s["backend"] == "epaper" else 1)
' || { echo "error: the server is not driving the e-paper panel" >&2; exit 1; }
REMOTE

echo "==> Publishing on the tailnet: https://<pi>.ts.net/ -> 127.0.0.1:${PORT}"
if ! ssh "$HOST" "sudo -n timeout 20 tailscale serve --bg ${PORT}"; then
  echo "error: 'tailscale serve' failed or timed out. On first use Tailscale may ask you to" >&2
  echo "       enable HTTPS for the tailnet: run 'sudo tailscale serve --bg ${PORT}' on ${HOST}" >&2
  echo "       and follow its link. The server itself is running." >&2
  exit 1
fi

URL="$(ssh "$HOST" "tailscale status --json | /usr/bin/python3 -c 'import json, sys; print(json.load(sys.stdin)[\"Self\"][\"DNSName\"].rstrip(\".\"))'" 2>/dev/null || true)"
echo "==> eFrame server is up: https://${URL:-<pi>.ts.net}/"
echo "    Read the token for the app with: ssh ${HOST} cat ~/.config/eframe/env"
