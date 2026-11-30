# eFrame server

A small HTTP server for the Raspberry Pi Zero that drives a Waveshare e-paper panel.
The eFrame Android app renders every page and uploads ready-made 1-bit frames. The Pi
stores them, rotates through a playlist, and writes the bytes to the panel.

- **Standard library only.** No Flask and no Pillow, so it starts in well under a
  second on an ARMv6 Pi Zero and uses very little memory.
- **One worker thread owns the panel.** HTTP requests never wait for a refresh,
  which takes a few seconds on e-ink.
- **The panel sleeps between refreshes:** init → draw → deep sleep for every frame.
- **The playlist survives a reboot.**

API contract: [`docs/frame-api.md`](../docs/frame-api.md).

## Deploy to the Pi

From the dev machine, at the repository root:

```bash
./server/deploy/deploy.sh rpi0-epd0                      # first install or update
./server/deploy/deploy.sh --replace-mygallery rpi0-epd0  # if MyGallery currently drives the panel
```

The script:

1. Copies `server/src` and `server/deploy` to `~/eframe-server` on the Pi.
2. Creates `~/.config/eframe/env` (mode 600) with a random `EFRAME_TOKEN`, only if it is missing.
3. Installs and starts `eframe.service` (systemd, runs as `wei`, groups `spi` and `gpio`).
4. Runs `sudo tailscale serve --bg 8090`. This publishes `https://rpi0-epd0.<tailnet>.ts.net/`
   on port 443 with a valid certificate, proxied to `127.0.0.1:8090`. The server itself
   only listens on localhost.
5. Health-checks `/healthz` and prints the HTTPS URL.

Then copy the token into the app (Settings › Wi-Fi frame):

```bash
ssh rpi0-epd0 cat ~/.config/eframe/env
```

Only one process can own the panel's SPI bus, so the script refuses to run while
`mygallery.service` is active unless you pass `--replace-mygallery`. With that flag it
stops and disables MyGallery. To go back:
`sudo systemctl disable --now eframe && sudo systemctl enable --now mygallery`.

**Requirements on the Pi:**

- Python ≥ 3.10.
- `spidev` and `gpiozero` (both included in Raspberry Pi OS).
- SPI enabled (`raspi-config`).
- The Waveshare driver package `waveshare_epd`, in `~/MyGallery/lib` or `~/git/e-Paper/python/lib`.
- Tailscale logged in.

## Configuration

Flags override `EFRAME_*` environment variables. On the Pi, put environment variables
in `~/.config/eframe/env`.

| Flag | Env | Default | |
|---|---|---|---|
| `--host` | `EFRAME_HOST` | `127.0.0.1` | keep it on localhost behind `tailscale serve` |
| `--port` | `EFRAME_PORT` | `8090` | |
| `--token-file` | `EFRAME_TOKEN` | — | required, ≥ 16 characters |
| `--data-dir` | `EFRAME_DATA_DIR` | `~/.local/share/eframe` | frames and `playlist.json` |
| `--backend` | `EFRAME_BACKEND` | `auto` | `epaper`, `file`, `none`; `auto` falls back to `file` |
| `--panel` | `EFRAME_PANEL` | `epd7in5_V2` | any `waveshare_epd` module |
| `--epaper-lib` | `EFRAME_EPAPER_LIB` | `~/MyGallery/lib`, `~/git/e-Paper/python/lib` | where `waveshare_epd` lives |
| `--width` / `--height` | — | `800` / `480` | frame size for the `file`/`none` backends |
| `--output-dir` | — | `<data-dir>/output` | where the `file` backend writes `latest.pbm` |
| `--max-frames` | — | `2000` | about 94 MB at 48 KB per frame |
| `--log-level` | `EFRAME_LOG_LEVEL` | `INFO` | `DEBUG` also logs every request |

## Run and test locally

```bash
cd server
python3 -m venv .venv && .venv/bin/pip install -e ".[dev]"
EFRAME_TOKEN=dev-token-1234567890 .venv/bin/python -m eframe_server --backend file
# frames appear as ~/.local/share/eframe/output/latest.pbm (any image viewer opens PBM)

.venv/bin/pytest --cov=eframe_server --cov-report=term-missing
.venv/bin/ruff check src tests && .venv/bin/black --check src tests
```

## Troubleshooting

| Symptom | Check |
|---|---|
| `status.backend` is `file` on the Pi | `journalctl -u eframe -n 50`. Usually the driver isn't found: set `EFRAME_EPAPER_LIB`, or SPI is off. |
| `last_error: panel refresh failed` | Panel cable, or another process using SPI (`systemctl status mygallery`). |
| App reports 401 | The token in the app doesn't match `~/.config/eframe/env`. Restart the service after editing that file. |
| HTTPS URL doesn't answer | `tailscale serve status` on the Pi, and is the phone on the tailnet? |
| Picture rotated or upside down | Change the frame orientation in the app. The server never rotates. |
