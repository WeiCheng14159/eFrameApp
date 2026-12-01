"""The one thread that owns the panel and cycles the playlist.

HTTP handlers only change the schedule and wake the worker; an e-paper refresh
takes seconds, so it never runs on a request thread.
"""

from __future__ import annotations

import hashlib
import logging
import os
import random
import threading
import time
from collections.abc import Callable
from dataclasses import dataclass, replace
from datetime import datetime, timezone

from .panel import Panel
from .store import FrameStore, Playlist, PlaylistState

logger = logging.getLogger(__name__)

# A 7.5" refresh takes ~5 s with init and sleep. The vendor driver polls BUSY
# with no timeout, so a refresh this slow means the panel is stuck: exit and
# let systemd restart the service with a fresh GPIO/SPI state.
WATCHDOG_S = 120.0


@dataclass(frozen=True)
class RotatorStatus:
    playlist: Playlist
    current: str | None
    shown_at: datetime | None
    last_error: str | None


def _utc_now() -> datetime:
    return datetime.now(timezone.utc)


class Rotator:
    """Shows ``order[index]`` and moves on every ``interval_s`` seconds."""

    def __init__(
        self,
        panel: Panel,
        store: FrameStore,
        *,
        clock: Callable[[], float] = time.monotonic,
        wall_clock: Callable[[], datetime] = _utc_now,
        rng: random.Random | None = None,
        watchdog_s: float = WATCHDOG_S,
        exit_process: Callable[[int], object] = os._exit,
    ) -> None:
        self._panel = panel
        self._store = store
        self._clock = clock
        self._wall_clock = wall_clock
        # Picture order, not security.
        self._rng = rng or random.Random()  # noqa: S311  # nosec B311
        self._watchdog_s = watchdog_s
        self._exit_process = exit_process
        self._cond = threading.Condition()
        self._playlist = Playlist()
        self._order: tuple[str, ...] = ()
        self._index = 0
        self._due: float | None = None
        self._pending = False
        self._busy = False
        self._stopping = False
        self._thread: threading.Thread | None = None
        # What the panel shows now: its id and a digest of its bytes.
        self._current: str | None = None
        self._current_digest: bytes | None = None
        self._shown_at: datetime | None = None
        self._last_error: str | None = None

    # ------------------------------------------------------------------ control

    def restore(self) -> None:
        """Pick up the saved playlist and show its current frame once."""
        state = self._store.load_state()
        if state is None:
            return
        with self._cond:
            self._playlist, self._order, self._index = state.playlist, state.order, state.index
            self._schedule_show()

    def set_playlist(self, playlist: Playlist) -> None:
        with self._cond:
            self._playlist = playlist
            self._order = self._ordered(playlist.frames)
            self._index = 0
            self._schedule_show()

    def next(self) -> None:
        with self._cond:
            if self._order:
                self._advance()

    def forget(self, frame_id: str) -> None:
        """Drop a deleted frame from the playlist without redrawing the panel."""
        with self._cond:
            if frame_id not in self._order and frame_id not in self._playlist.frames:
                return
            before = self._order[: self._index].count(frame_id)
            # If the deleted frame is the one on the panel, step back one so the
            # next advance lands on the frame that followed it. (If it was still
            # waiting to be drawn, the frame that followed it is drawn instead.)
            on_panel = (
                bool(self._order) and self._order[self._index] == frame_id and not self._pending
            )
            self._order = tuple(name for name in self._order if name != frame_id)
            frames = tuple(name for name in self._playlist.frames if name != frame_id)
            self._playlist = replace(self._playlist, frames=frames)
            self._index -= before + (1 if on_panel else 0)
            if self._index < 0:
                self._index = max(0, len(self._order) - 1)
            if self._index >= len(self._order):
                self._index = 0
            if not self._order:
                self._due = None
                self._pending = False
            self._save()

    def status(self) -> RotatorStatus:
        with self._cond:
            return RotatorStatus(self._playlist, self._current, self._shown_at, self._last_error)

    def seconds_until_due(self) -> float | None:
        """How long the worker may sleep; None means until something changes."""
        with self._cond:
            if self._pending:
                return 0.0
            if not self._order or self._due is None:
                return None
            return max(0.0, self._due - self._clock())

    # ------------------------------------------------------------------ the work

    def run_pending(self) -> bool:
        """Advance if the interval has passed and draw if needed. True if it drew or tried."""
        with self._cond:
            if self._order and self._due is not None and self._clock() >= self._due:
                self._advance()
            if not self._pending:
                return False
            self._pending = False
            target = self._order[self._index] if self._order else None
            self._busy = True
        try:
            if target is not None:
                self._show(target)
        finally:
            with self._cond:
                self._busy = False
                if target is not None and self._order and not self._pending:
                    # Count the interval from the end of the refresh, so even a short
                    # interval leaves each picture up for the full time (a 7.5" refresh
                    # takes several seconds).
                    self._due = self._clock() + self._playlist.interval_s
                self._cond.notify_all()
        return target is not None

    def _show(self, frame_id: str) -> None:
        try:
            data = self._store.get(frame_id)
        except KeyError:
            self._record_error(f"frame {frame_id!r} is in the playlist but not stored")
            return
        except Exception as error:  # noqa: BLE001 - keep the worker alive
            self._record_error(f"reading frame {frame_id!r} failed: {error}")
            return
        digest = hashlib.sha256(data).digest()
        with self._cond:
            if digest == self._current_digest and frame_id == self._current:
                return  # already on the panel: an e-ink refresh would only flash
        watchdog = threading.Timer(self._watchdog_s, self._on_hung_refresh, args=(frame_id,))
        watchdog.daemon = True
        watchdog.start()
        try:
            self._panel.show(data)
        except Exception as error:  # noqa: BLE001 - a flaky panel must not stop rotation
            with self._cond:
                # Whatever is on the panel now, it is not known to be the old frame.
                self._current, self._current_digest = None, None
            self._record_error(f"panel refresh failed: {error}")
            return
        finally:
            watchdog.cancel()
        with self._cond:
            self._current, self._current_digest = frame_id, digest
            self._shown_at = self._wall_clock()
            self._last_error = None
        logger.info("showing frame %s", frame_id)

    def _on_hung_refresh(self, frame_id: str) -> None:
        """Runs on the watchdog timer thread when a refresh never returns."""
        self._record_error(
            f"panel refresh of {frame_id!r} hung for over {self._watchdog_s:.0f} s; "
            "exiting so systemd restarts the service"
        )
        for handler in logging.getLogger().handlers:
            handler.flush()  # os._exit skips the usual flush on the way out
        self._exit_process(1)

    def _record_error(self, message: str) -> None:
        logger.error("%s", message)
        with self._cond:
            self._last_error = message

    # ------------------------------------------------------------------ helpers (lock held)

    def _ordered(self, frames: tuple[str, ...]) -> tuple[str, ...]:
        if not self._playlist.shuffle:
            return frames
        shuffled = list(frames)
        self._rng.shuffle(shuffled)
        return tuple(shuffled)

    def _advance(self) -> None:
        self._index += 1
        if self._index >= len(self._order):
            self._index = 0
            self._order = self._ordered(self._playlist.frames)
        self._schedule_show()

    def _schedule_show(self) -> None:
        self._pending = bool(self._order)
        self._due = self._clock() + self._playlist.interval_s if self._order else None
        self._save()
        self._cond.notify_all()

    def _save(self) -> None:
        state = PlaylistState(self._playlist, self._order, self._index)
        try:
            self._store.save_state(state)
        except OSError as error:
            logger.error("could not save the playlist: %s", error)

    # ------------------------------------------------------------------ thread

    def start(self) -> None:
        self._thread = threading.Thread(target=self._loop, name="eframe-rotator", daemon=True)
        self._thread.start()

    def stop(self, timeout: float = 30.0) -> None:
        """Stop the worker (after any refresh in progress) and park the panel."""
        with self._cond:
            self._stopping = True
            self._cond.notify_all()
        if self._thread is not None:
            self._thread.join(timeout)
            if self._thread.is_alive():
                # Still inside a refresh: touching the driver from here would race it.
                logger.warning("panel refresh still running at shutdown; leaving the panel alone")
                return
        try:
            self._panel.close()
        except Exception:  # noqa: BLE001 - shutting down regardless
            logger.exception("failed to park the panel")

    def wait_idle(self, timeout: float) -> bool:
        """Block until nothing is pending or drawing. For tests and orderly shutdown."""
        with self._cond:
            return self._cond.wait_for(lambda: not self._pending and not self._busy, timeout)

    def _loop(self) -> None:
        while True:
            with self._cond:
                if self._stopping:
                    return
            wait = self.seconds_until_due()
            if wait is None or wait > 0:
                with self._cond:
                    if self._stopping:
                        return
                    if not self._pending:
                        self._cond.wait(timeout=wait)
                continue
            try:
                self.run_pending()
            except Exception:  # noqa: BLE001 - last line of defence for the worker
                logger.exception("rotation step failed")
