# Vendored: Waveshare e-Paper driver

`waveshare_epd/` holds the Raspberry Pi driver for the Waveshare 7.5" e-Paper HAT (V2),
copied unmodified from the copy of Waveshare's e-Paper library that drove this panel before eFrame
(`python/lib/waveshare_epd` in [WeiCheng14159/e-Paper](https://github.com/WeiCheng14159/e-Paper), a fork of
[waveshare/e-Paper](https://github.com/waveshare/e-Paper)):

| File | Waveshare version |
|---|---|
| `epdconfig.py` | V1.2, 2022-10-29 |
| `epd7in5_V2.py` | V4.0, 2019-06-20 |
| `__init__.py` | empty |

These files are byte-for-byte the ones that drove the panel before eFrame. Bundling them makes the
server self-contained: a fresh Pi needs only Raspberry Pi OS's `python3-spidev` and
`python3-gpiozero`.

The files are under the MIT licence; each keeps its original notice. They are excluded
from formatting, linting, the security scan and coverage so they stay byte-for-byte
identical to upstream. Don't edit them here. To drive a different panel, point
`EFRAME_EPAPER_LIB` at a full copy of Waveshare's `lib` directory instead.
