# eFrame frame API

The contract between the eFrame Android app (client) and the eFrame server on
the Raspberry Pi. The phone does all image work: it renders, rotates and
converts each page to the panel's native 1-bit buffer. The Pi stores those
buffers, cycles through a playlist, and pushes bytes to the panel.

```
phone ──HTTPS (tailnet)──► tailscale serve ──HTTP──► 127.0.0.1:8090 eframe-server ──SPI──► panel
        https://<machine>.<tailnet>.ts.net/
```

## Transport and authentication

- The server listens on `127.0.0.1:8090`. `tailscale serve --bg 8090` publishes it
  on the tailnet as `https://<pi>.<tailnet>.ts.net/` with a Let's Encrypt certificate.
  Only devices on your tailnet can reach it.
- Every `/api/*` request needs `Authorization: Bearer <token>`. The token is in
  `~/.config/eframe/env` on the Pi (`EFRAME_TOKEN=...`). A missing or wrong token gets
  `401`.
- `GET /healthz` needs no token.
- Every response with a body is `Content-Type: application/json`. Errors look like
  `{"error": "human readable message"}`.
- Request bodies are limited to 1 MiB (`413`). `PUT` and `POST` need a
  `Content-Length` header (`411`); chunked uploads are not supported.

## Frame format

| Property | Value |
|---|---|
| Size | `width × height / 8` bytes. 48 000 for the 7.5" V2 (800 × 480) |
| Orientation | The panel's native orientation, as reported by `/api/status` (800 × 480 landscape for `epd7in5_V2`). The client rotates portrait pages before encoding. |
| Layout | Row-major, top row first, 8 pixels per byte, most significant bit = leftmost pixel |
| Polarity | **bit 1 = black**, bit 0 = white |

This is exactly the buffer `waveshare_epd.epd7in5_V2.EPD.display()` takes, and the
same bits as a binary PBM (`P4`). The Android NFC encoder uses the opposite
polarity (1 = white), so invert before sending.

A frame body may be sent with `Content-Encoding: gzip`. Mostly-white pages shrink
a lot. The decompressed size must still be exactly one frame.

**Frame ids** are chosen by the client: 1–64 characters from `A-Z a-z 0-9 _ -`.
Use a content hash (for example the first 32 hex characters of a SHA-256 of the
frame bytes, plus a prefix) so a re-render with the same pixels reuses the stored
frame and is not uploaded twice.

## Endpoints

### `GET /healthz`
`200 {"ok": true}`. No token needed.

### `GET /api/status`
```json
{
  "version": "0.1.0",
  "panel": "epd7in5_V2",
  "backend": "epaper",
  "width": 800,
  "height": 480,
  "frame_count": 192,
  "playlist": {"frames": ["zen-1a2b", "zen-3c4d"], "interval_s": 300, "shuffle": false},
  "current": "zen-1a2b",
  "shown_at": "2026-11-30T13:54:36.385742+00:00",
  "last_error": null
}
```
- `backend`: `epaper` (the real panel), `file` (writes `latest.pbm`, used off-Pi) or `none`.
- `width` / `height`: the native frame size to render for.
- `current`: the frame on the panel now (`null` before the first refresh).
- `shown_at`: when it was drawn (UTC, ISO 8601).
- `last_error`: the last panel or storage failure (`null` after a successful refresh).

### `GET /api/frames`
`200 {"frames": ["id", ...]}`, sorted.

### `PUT /api/frames/{id}`
Body: the frame bytes (`application/octet-stream`), optionally gzip-encoded.

| Status | Meaning |
|---|---|
| `201 {"id": id}` | stored, new |
| `200 {"id": id}` | stored, replaced an existing frame with the same id |
| `400` | bad id, wrong size, or broken gzip |
| `413` | body over 1 MiB |
| `507` | store full (default cap 2000 frames). Delete or prune first. |

Uploading does not change what is on the panel.

### `DELETE /api/frames/{id}`
`204` with no body, or `404`. A deleted frame is also removed from the playlist.
The panel keeps showing it until the next change.

### `PUT /api/playlist`
```json
{"frames": ["zen-1a2b", "zen-3c4d"], "interval_s": 300, "shuffle": false, "prune": true}
```
| Field | Type | Default | Meaning |
|---|---|---|---|
| `frames` | list of ids | required | the rotation, in order. Repeats are allowed. Empty stops rotation and leaves the panel as is. |
| `interval_s` | int, 3–86400 | 300 | seconds each frame stays up, counted from the end of its refresh |
| `shuffle` | bool | false | random order, reshuffled every cycle |
| `prune` | bool | false | delete stored frames that are not in `frames` |

Replies `200` with the status object, or `400` for malformed JSON, a bad field, or
ids that are not stored (the message lists them).

Setting a playlist restarts the rotation at its first frame (the first of the
shuffled order) and shows it right away, unless the same bytes are already on the
panel. That avoids a pointless e-ink refresh. A one-frame playlist is a static
picture, for example a calendar page that the phone refreshes now and then.

The playlist and position survive restarts. After a reboot the current frame is
drawn once and rotation carries on.

**The reply does not wait for the panel.** A refresh takes several seconds, so
`PUT /api/playlist` and `POST /api/next` answer as soon as the change is
scheduled. In that reply, `current` and `shown_at` still describe the frame drawn
before. Poll `GET /api/status` to see when `current` reaches the new frame, or
when `last_error` reports a failed refresh.

### `POST /api/next`
Shows the next frame now and restarts the interval timer. `200` with the status
object. As with the playlist, `current` may lag behind until the refresh finishes.
Does nothing when the playlist is empty.

### Errors
- Unknown path: `404`.
- Wrong or unsupported method, including `HEAD`, `PATCH` and `OPTIONS`: `405`. The
  `Allow` header is included when the path exists.
- A malformed request gets a JSON `400`.
- Every error body is JSON.

### Connections
Keep-alive is supported. The server closes the connection after any response
that leaves request bytes unread: a rejected upload, a body sent with `GET` or
`DELETE`, or any `Transfer-Encoding`. Idle connections are dropped after 30 s.

### Failure recovery
If a single refresh hangs for more than 120 s, the server sets `last_error`
and exits. This happens when the panel's BUSY line is stuck, because the
vendor driver has no timeout. systemd then restarts it with fresh SPI and GPIO
state, and the playlist resumes.

## Typical sync (what the app does)

1. `GET /api/status` gives the panel size; render pages to it.
2. `GET /api/frames`, then `PUT` only the frames the server does not have.
3. `PUT /api/playlist` with the ordered ids and `"prune": true`.

## Example with curl

```bash
TOKEN=...   # from ~/.config/eframe/env on the Pi
URL=https://<machine>.<tailnet>.ts.net   # the address deploy.sh printed
curl -H "Authorization: Bearer $TOKEN" $URL/api/status
# an all-black test frame
head -c 48000 /dev/zero | tr '\0' '\377' > black.bin
curl -X PUT -H "Authorization: Bearer $TOKEN" --data-binary @black.bin $URL/api/frames/test-black
curl -X PUT -H "Authorization: Bearer $TOKEN" -d '{"frames":["test-black"]}' $URL/api/playlist
```
