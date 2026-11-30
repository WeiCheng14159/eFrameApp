"""Frames and the playlist, kept on disk so a reboot resumes where it left off.

A frame is the panel's own buffer: row-major, 8 pixels per byte, most
significant bit first, bit 1 = black. The server never decodes it.
"""

from __future__ import annotations

import json
import logging
import os
import re
import tempfile
import threading
import zlib
from collections.abc import Iterable
from dataclasses import dataclass
from pathlib import Path
from typing import Any

logger = logging.getLogger(__name__)

FRAME_ID_PATTERN = re.compile(r"^[A-Za-z0-9_-]{1,64}$")
FRAME_SUFFIX = ".bin"
STATE_FILE = "playlist.json"
DEFAULT_INTERVAL_S = 300


class InvalidFrameIdError(ValueError):
    """A frame id that could escape the frame directory or is otherwise unusable."""


class FrameFormatError(ValueError):
    """A request body that is not exactly one frame for this panel."""


class StoreFullError(Exception):
    """The frame cap is reached; delete or prune frames first."""


@dataclass(frozen=True)
class Playlist:
    """Which frames rotate, how often, and in what order."""

    frames: tuple[str, ...] = ()
    interval_s: int = DEFAULT_INTERVAL_S
    shuffle: bool = False


@dataclass(frozen=True)
class PlaylistState:
    """A playlist plus where the rotation is in it (``order`` is shuffled when asked)."""

    playlist: Playlist
    order: tuple[str, ...]
    index: int


def validate_frame_id(frame_id: str) -> str:
    """Return ``frame_id`` if it is safe to use as a file name, else raise."""
    if not FRAME_ID_PATTERN.fullmatch(frame_id):
        raise InvalidFrameIdError(f"invalid frame id {frame_id!r}: use 1-64 of A-Z a-z 0-9 _ -")
    return frame_id


def decode_frame(body: bytes, content_encoding: str | None, expected_size: int) -> bytes:
    """Undo an optional gzip encoding and check the frame is exactly one panel's worth."""
    encoding = (content_encoding or "identity").strip().lower()
    if encoding == "gzip":
        body = _gunzip(body, expected_size)
    elif encoding != "identity":
        raise FrameFormatError(f"unsupported Content-Encoding {content_encoding!r}")
    if len(body) != expected_size:
        raise FrameFormatError(f"frame must be {expected_size} bytes, got {len(body)}")
    return body


def _gunzip(body: bytes, expected_size: int) -> bytes:
    """Inflate at most one byte more than a frame, so a gzip bomb costs nothing."""
    inflater = zlib.decompressobj(16 + zlib.MAX_WBITS)
    try:
        data = inflater.decompress(body, expected_size + 1)
    except zlib.error as error:
        raise FrameFormatError(f"invalid gzip body: {error}") from error
    if len(data) > expected_size or inflater.unconsumed_tail:
        raise FrameFormatError(f"frame must be {expected_size} bytes, got more")
    if not inflater.eof:
        raise FrameFormatError("truncated gzip body")
    return data


def _atomic_write(path: Path, data: bytes) -> None:
    """Write via a temporary file and rename, so readers never see half a file."""
    fd, temp = tempfile.mkstemp(dir=path.parent, prefix=f".{path.name}.", suffix=".tmp")
    try:
        with os.fdopen(fd, "wb") as handle:
            handle.write(data)
            handle.flush()
            os.fsync(handle.fileno())
        os.replace(temp, path)
    except BaseException:
        Path(temp).unlink(missing_ok=True)
        raise


class FrameStore:
    """Frame files under ``<data_dir>/frames`` and the playlist in ``playlist.json``."""

    def __init__(self, data_dir: Path, frame_size: int, max_frames: int = 2000) -> None:
        self._dir = Path(data_dir)
        self._frames = self._dir / "frames"
        self._frames.mkdir(parents=True, exist_ok=True)
        self.frame_size = frame_size
        self.max_frames = max_frames
        self._lock = threading.Lock()

    def _path(self, frame_id: str) -> Path:
        return self._frames / f"{validate_frame_id(frame_id)}{FRAME_SUFFIX}"

    def put(self, frame_id: str, data: bytes) -> bool:
        """Store a frame; True if it is new, False if it replaced one."""
        path = self._path(frame_id)
        if len(data) != self.frame_size:
            raise FrameFormatError(f"frame must be {self.frame_size} bytes, got {len(data)}")
        with self._lock:
            created = not path.exists()
            if created and self.count() >= self.max_frames:
                raise StoreFullError(f"frame store is full ({self.max_frames} frames)")
            _atomic_write(path, data)
        return created

    def get(self, frame_id: str) -> bytes:
        path = self._path(frame_id)
        try:
            return path.read_bytes()
        except FileNotFoundError:
            raise KeyError(frame_id) from None

    def exists(self, frame_id: str) -> bool:
        return self._path(frame_id).is_file()

    def delete(self, frame_id: str) -> bool:
        path = self._path(frame_id)
        with self._lock:
            return self._unlink(path)

    @staticmethod
    def _unlink(path: Path) -> bool:
        try:
            path.unlink()
        except FileNotFoundError:
            return False
        return True

    def ids(self) -> list[str]:
        return sorted(
            path.stem
            for path in self._frames.glob(f"*{FRAME_SUFFIX}")
            if FRAME_ID_PATTERN.fullmatch(path.stem)
        )

    def count(self) -> int:
        return len(self.ids())

    def prune(self, keep: Iterable[str]) -> list[str]:
        """Delete every frame not in ``keep``; return what was removed."""
        wanted = set(keep)
        # Listing and deleting under one lock: a frame uploaded meanwhile is
        # either listed and judged, or not touched at all.
        with self._lock:
            removed = [frame_id for frame_id in self.ids() if frame_id not in wanted]
            for frame_id in removed:
                self._unlink(self._path(frame_id))
        return removed

    def save_state(self, state: PlaylistState) -> None:
        raw = {
            "frames": list(state.playlist.frames),
            "interval_s": state.playlist.interval_s,
            "shuffle": state.playlist.shuffle,
            "order": list(state.order),
            "index": state.index,
        }
        _atomic_write(self._dir / STATE_FILE, json.dumps(raw, indent=1).encode())

    def load_state(self) -> PlaylistState | None:
        path = self._dir / STATE_FILE
        if not path.is_file():
            return None
        try:
            return _parse_state(json.loads(path.read_text()))
        except (ValueError, TypeError, KeyError) as error:
            logger.warning("ignoring unreadable %s: %s", path, error)
            return None


def _parse_state(raw: Any) -> PlaylistState:
    frames = tuple(validate_frame_id(str(name)) for name in raw["frames"])
    order = tuple(validate_frame_id(str(name)) for name in raw["order"])
    playlist = Playlist(frames, int(raw["interval_s"]), bool(raw["shuffle"]))
    index = int(raw["index"])
    if not 0 <= index < max(1, len(order)):
        index = 0
    return PlaylistState(playlist, order, index)
