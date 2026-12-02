"""Command-line flags, with ``EFRAME_*`` environment variables as defaults."""

from __future__ import annotations

import argparse
from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from pathlib import Path

# Waveshare's driver for the 7.5" V2 panel ships with the server (see _vendor/README.md).
# EFRAME_EPAPER_LIB points at another copy of the library, e.g. for a different panel.
BUNDLED_EPAPER_LIB = str(Path(__file__).resolve().parent / "_vendor")
DEFAULT_EPAPER_LIBS = (BUNDLED_EPAPER_LIB,)
BACKENDS = ("auto", "epaper", "file", "none")
MIN_TOKEN_LENGTH = 16


class ConfigError(ValueError):
    """Settings the server cannot start with."""


@dataclass(frozen=True)
class ServerConfig:
    host: str
    port: int
    data_dir: Path
    token: str
    backend: str
    panel: str
    epaper_lib: tuple[str, ...]
    width: int
    height: int
    output_dir: Path
    max_frames: int
    log_level: str


class _Parser(argparse.ArgumentParser):
    def error(self, message: str) -> None:  # type: ignore[override]
        raise ConfigError(message)


def _parser(env: Mapping[str, str]) -> argparse.ArgumentParser:
    parser = _Parser(prog="eframe-server", description=__doc__)
    parser.add_argument("--host", default=env.get("EFRAME_HOST", "127.0.0.1"))
    parser.add_argument("--port", default=env.get("EFRAME_PORT", "8090"))
    parser.add_argument("--data-dir", default=env.get("EFRAME_DATA_DIR", "~/.local/share/eframe"))
    parser.add_argument("--token-file", help="file holding the API token (else $EFRAME_TOKEN)")
    parser.add_argument("--backend", default=env.get("EFRAME_BACKEND", "auto"))
    parser.add_argument("--panel", default=env.get("EFRAME_PANEL", "epd7in5_V2"))
    parser.add_argument("--epaper-lib", default=env.get("EFRAME_EPAPER_LIB"))
    parser.add_argument("--width", default="800", help="panel width for file/none backends")
    parser.add_argument("--height", default="480", help="panel height for file/none backends")
    parser.add_argument("--output-dir", help="where the file backend writes latest.pbm")
    parser.add_argument("--max-frames", default="2000")
    parser.add_argument("--log-level", default=env.get("EFRAME_LOG_LEVEL", "INFO"))
    return parser


def _int(name: str, value: str, low: int, high: int) -> int:
    try:
        number = int(value)
    except ValueError:
        raise ConfigError(f"{name} must be a whole number, got {value!r}") from None
    if not low <= number <= high:
        raise ConfigError(f"{name} must be between {low} and {high}, got {number}")
    return number


def _token(token_file: str | None, env: Mapping[str, str]) -> str:
    if token_file:
        try:
            token = Path(token_file).expanduser().read_text().strip()
        except OSError as error:
            raise ConfigError(f"cannot read token file: {error}") from error
    else:
        token = env.get("EFRAME_TOKEN", "").strip()
    if len(token) < MIN_TOKEN_LENGTH:
        raise ConfigError(
            f"an API token of at least {MIN_TOKEN_LENGTH} characters is required "
            "(set EFRAME_TOKEN or pass --token-file)"
        )
    return token


def load_config(argv: Sequence[str] | None, env: Mapping[str, str]) -> ServerConfig:
    args = _parser(env).parse_args(argv)
    if args.backend not in BACKENDS:
        raise ConfigError(f"backend must be one of {', '.join(BACKENDS)}, got {args.backend!r}")
    width = _int("width", args.width, 16, 4096)
    height = _int("height", args.height, 16, 4096)
    if width % 8:
        raise ConfigError("width must be a multiple of 8")
    data_dir = Path(args.data_dir).expanduser()
    return ServerConfig(
        host=args.host,
        port=_int("port", args.port, 1, 65535),
        data_dir=data_dir,
        token=_token(args.token_file, env),
        backend=args.backend,
        panel=args.panel,
        epaper_lib=(args.epaper_lib,) if args.epaper_lib else DEFAULT_EPAPER_LIBS,
        width=width,
        height=height,
        output_dir=Path(args.output_dir).expanduser() if args.output_dir else data_dir / "output",
        max_frames=_int("max-frames", args.max_frames, 1, 100_000),
        log_level=args.log_level.upper(),
    )
