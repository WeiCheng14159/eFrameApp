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

1. **Pre-flight, before touching anything.** Checks that:
   - you are logged in as `wei`,
   - `sudo -n` works,
   - `/usr/bin/python3` is 3.10 or newer and imports `spidev` and `gpiozero`,
   - SPI is enabled (`/dev/spidev0.0` exists),
   - the directory named by `EFRAME_EPAPER_LIB` has a `waveshare_epd` package, if that override is set,
   - `curl` and `tailscale` are installed.

   It also prints the current `tailscale serve status`.
2. **MyGallery.** Stops with an error if MyGallery is running or enabled, unless you pass
   `--replace-mygallery`. It also stops if MyGallery runs outside systemd
   (`pgrep -f mygallery.main`).
3. **Copy.** Copies `server/src` and `server/deploy` to `~/eframe-server` on the Pi.
4. **Token.** Makes sure `~/.config/eframe/env` (mode 600) holds an `EFRAME_TOKEN`. It
   creates the file, or adds a random token to an existing file that has none. An
   existing token is kept.
5. **Stop MyGallery.** With `--replace-mygallery`, runs `systemctl disable --now mygallery`.
6. **Start eframe.** Installs and starts `eframe.service`, which runs as `wei` with the
   groups `spi` and `gpio`, uses `EFRAME_BACKEND=epaper`, and declares
   `Conflicts=mygallery.service`. A panel that fails to open makes the service exit,
   and systemd retries it; it never falls back to writing files. A configuration
   error (exit status 2) is not retried.
7. **Health check.** Reads `/api/status` with the token and requires
   `"backend": "epaper"`.
8. **Publish.** Only after that, runs `tailscale serve --bg <port>` with a 20 s timeout.
   This publishes `https://rpi0-epd0.<tailnet>.ts.net/` on port 443 with a valid
   certificate, proxied to `127.0.0.1:<port>`. The port is `EFRAME_PORT` from the Pi's
   env file, default 8090. The server itself only listens on localhost.

   On first use Tailscale may ask you to enable HTTPS for the tailnet. If the step
   times out, run `sudo tailscale serve --bg 8090` on the Pi once and follow the link
   it prints.

If anything fails after MyGallery was stopped, the script prints the eframe logs and
the exact rollback commands. Then copy the token into the app (Settings › Wi-Fi frame):

```bash
ssh rpi0-epd0 cat ~/.config/eframe/env
```

To go back to MyGallery, run on the Pi:

```bash
sudo systemctl disable --now eframe && sudo systemctl enable --now mygallery
sudo tailscale serve --bg 8080   # only if MyGallery was served on the tailnet before
```

**Requirements on the Pi:**

- User `wei` with passwordless sudo.
- `/usr/bin/python3` 3.10 or newer, with `spidev` and `gpiozero` (both included in Raspberry Pi OS).
- SPI enabled (`raspi-config`).
- Nothing else: Waveshare's driver for the 7.5" V2 panel is bundled in
  [`src/eframe_server/_vendor`](src/eframe_server/_vendor/README.md), so neither MyGallery nor
  Waveshare's repository needs to be on the Pi.
- curl, and Tailscale logged in.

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
| `--panel` | `EFRAME_PANEL` | `epd7in5_V2` | a `waveshare_epd` module; other panels need `--epaper-lib` |
| `--epaper-lib` | `EFRAME_EPAPER_LIB` | the bundled driver | a full copy of Waveshare's `lib` directory, for other panels |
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
| Service keeps restarting | `journalctl -u eframe -n 50`. Usually the panel can't be opened: SPI is off, or MyGallery still holds the GPIO pins. The log names the driver file in use (`panel driver: …`). |
| Service stopped with status 2 | A configuration error such as a missing or short token. systemd does not retry it. Fix `~/.config/eframe/env`, then `sudo systemctl restart eframe`. |
| `last_error` says a refresh hung | The panel's BUSY line got stuck. The service exited and systemd restarted it. If it keeps happening, check the cable and the HAT. |
| `last_error: panel refresh failed` | Panel cable, or another process using SPI (`systemctl status mygallery`). |
| App reports 401 | The token in the app doesn't match `~/.config/eframe/env`. Restart the service after editing that file. |
| HTTPS URL doesn't answer | `tailscale serve status` on the Pi, and is the phone on the tailnet? |
| Picture rotated or upside down | Change the frame orientation in the app. The server never rotates. |
