#!/usr/bin/env bash
# Install or update the eFrame server on a Raspberry Pi, from the dev machine.
#
#   ./server/deploy/deploy.sh [--replace-mygallery] [HOST]
#
# HOST defaults to rpi0-epd0. The Pi needs python3 (>= 3.10), spidev and
# gpiozero (Raspberry Pi OS ships them) and the Waveshare driver in
# ~/MyGallery/lib or ~/git/e-Paper/python/lib (or set EFRAME_EPAPER_LIB in
# ~/.config/eframe/env).
#
# Only one process can own the panel's SPI bus. If mygallery.service is
# running, the script stops unless --replace-mygallery is given, in which
# case mygallery is stopped and disabled (re-enable it with
# `sudo systemctl enable --now mygallery`).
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

PORT="${EFRAME_PORT:-8090}"
REMOTE_DIR="eframe-server"
SERVER_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

echo "==> Checking ${HOST}"
ssh "$HOST" 'python3 -c "import sys; assert sys.version_info >= (3, 10), sys.version"'

MYGALLERY_ACTIVE=0
if ssh "$HOST" 'systemctl is-active --quiet mygallery'; then
  MYGALLERY_ACTIVE=1
  if [[ "$REPLACE_MYGALLERY" -ne 1 ]]; then
    echo "error: mygallery.service is running and owns the e-paper panel." >&2
    echo "       Re-run with --replace-mygallery to stop and disable it." >&2
    exit 1
  fi
fi

echo "==> Copying the server to ${HOST}:~/${REMOTE_DIR}"
ssh "$HOST" "mkdir -p ~/${REMOTE_DIR}"
rsync -az --delete --exclude '__pycache__' --exclude '*.pyc' \
  "${SERVER_DIR}/src" "${SERVER_DIR}/deploy" "${HOST}:${REMOTE_DIR}/"

echo "==> Creating the API token (kept if it already exists)"
# shellcheck disable=SC2016 # expanded on the Pi, not here
ssh "$HOST" 'set -e
  mkdir -p ~/.config/eframe
  chmod 700 ~/.config/eframe
  if [ ! -f ~/.config/eframe/env ]; then
    umask 077
    printf "EFRAME_TOKEN=%s\n" "$(python3 -c "import secrets; print(secrets.token_urlsafe(32))")" \
      > ~/.config/eframe/env
    echo "    new token written to ~/.config/eframe/env"
  fi
  chmod 600 ~/.config/eframe/env'

if [[ "$MYGALLERY_ACTIVE" -eq 1 ]]; then
  echo "==> Stopping and disabling mygallery.service (it owns the panel)"
  ssh "$HOST" 'sudo systemctl disable --now mygallery'
fi

echo "==> Installing and starting eframe.service"
ssh "$HOST" "sudo install -m 644 ~/${REMOTE_DIR}/deploy/eframe.service /etc/systemd/system/eframe.service \
  && sudo systemctl daemon-reload \
  && sudo systemctl enable eframe \
  && sudo systemctl restart eframe"

echo "==> Publishing on the tailnet: https://<pi>.ts.net/ -> 127.0.0.1:${PORT}"
ssh "$HOST" "sudo tailscale serve --bg ${PORT}"

echo "==> Health check"
for _ in $(seq 1 15); do
  if ssh "$HOST" "curl -fsS http://127.0.0.1:${PORT}/healthz" >/dev/null 2>&1; then
    URL="$(ssh "$HOST" "tailscale status --json | python3 -c 'import json,sys; print(json.load(sys.stdin)[\"Self\"][\"DNSName\"].rstrip(\".\"))'" 2>/dev/null || true)"
    echo "==> eFrame server is up: https://${URL:-<pi>.ts.net}/"
    echo "    Read the token for the app with: ssh ${HOST} cat ~/.config/eframe/env"
    exit 0
  fi
  sleep 2
done

echo "error: the server did not answer /healthz; recent logs:" >&2
ssh "$HOST" 'journalctl -u eframe -n 40 --no-pager' >&2 || true
exit 1
