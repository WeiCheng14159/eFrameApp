#!/usr/bin/env bash
# Install or update the eFrame server on a Raspberry Pi, from the dev machine.
#
#   ./server/deploy/deploy.sh HOST
#
# HOST is anything ssh accepts: an ssh config alias, a Tailscale machine name
# or an IP address. The Pi needs, as user "wei" with passwordless sudo:
# /usr/bin/python3 >= 3.10 with spidev and gpiozero (Raspberry Pi OS ships
# them), SPI enabled, curl, and Tailscale. The Waveshare panel driver ships
# with the server (src/eframe_server/_vendor), so nothing else needs to be on
# the Pi.
#
# shellcheck disable=SC2029 # local values are meant to expand into remote commands
set -euo pipefail

usage() {
  echo "usage: $0 HOST    (an ssh alias, Tailscale machine name or IP of the Pi)" >&2
  exit 64
}

HOST=""
for arg in "$@"; do
  case "$arg" in
    -h | --help) usage ;;
    -*) echo "unknown option: $arg" >&2; usage ;;
    *) [[ -z "$HOST" ]] || usage; HOST="$arg" ;;
  esac
done
[[ -n "$HOST" ]] || usage

# eframe.service runs as this user from /home/<user>; keep them in step.
SERVICE_USER="wei"
REMOTE_DIR="eframe-server"
SERVER_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

EFRAME_INSTALLED=0

on_exit() {
  local status=$?
  [[ $status -eq 0 ]] && return
  if [[ $EFRAME_INSTALLED -eq 1 ]]; then
    echo >&2
    echo "!! Deploy failed. Recent eframe logs on ${HOST}:" >&2
    ssh "$HOST" 'journalctl -u eframe -n 40 --no-pager' >&2 || true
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

PORT="$(ssh "$HOST" 'sed -n "s/^EFRAME_PORT=//p" ~/.config/eframe/env 2>/dev/null | tail -n 1')"
PORT="${PORT:-8090}"
[[ "$PORT" =~ ^[0-9]+$ ]] || { echo "error: EFRAME_PORT on ${HOST} is not a number: $PORT" >&2; exit 1; }

echo "==> Current tailscale serve configuration"
SERVE_STATUS="$(ssh "$HOST" 'sudo -n tailscale serve status 2>&1' || true)"
while IFS= read -r line; do echo "    $line"; done <<<"${SERVE_STATUS:-(none)}"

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
