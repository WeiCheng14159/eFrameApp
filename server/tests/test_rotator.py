from __future__ import annotations

import random
import threading
from datetime import datetime, timezone

import pytest

from conftest import FakeClock, FakePanel, frame
from eframe_server.rotator import Rotator
from eframe_server.store import FrameStore, Playlist

pytestmark = pytest.mark.unit

WALL = datetime(2026, 11, 30, 12, 0, tzinfo=timezone.utc)


def make(store: FrameStore, panel: FakePanel, clock: FakeClock, seed: int = 1) -> Rotator:
    return Rotator(panel, store, clock=clock, wall_clock=lambda: WALL, rng=random.Random(seed))


def seed_frames(store: FrameStore, *names: str) -> None:
    for i, name in enumerate(names):
        store.put(name, frame(i + 1))


def test_nothing_to_do_without_playlist(store, panel, clock) -> None:
    rotator = make(store, panel, clock)
    assert rotator.run_pending() is False
    assert panel.shown == []
    assert rotator.status().current is None


def test_setting_playlist_shows_first_frame(store, panel, clock) -> None:
    seed_frames(store, "a", "b")
    rotator = make(store, panel, clock)
    rotator.set_playlist(Playlist(("a", "b"), interval_s=60))
    assert rotator.run_pending() is True
    assert panel.shown == [frame(1)]
    status = rotator.status()
    assert status.current == "a"
    assert status.shown_at == WALL
    assert status.last_error is None


def test_advances_after_interval_and_wraps(store, panel, clock) -> None:
    seed_frames(store, "a", "b")
    rotator = make(store, panel, clock)
    rotator.set_playlist(Playlist(("a", "b"), interval_s=60))
    rotator.run_pending()
    clock.advance(59)
    assert rotator.run_pending() is False
    clock.advance(1)
    rotator.run_pending()
    clock.advance(60)
    rotator.run_pending()
    assert panel.shown == [frame(1), frame(2), frame(1)]


def test_seconds_until_due(store, panel, clock) -> None:
    seed_frames(store, "a", "b")
    rotator = make(store, panel, clock)
    assert rotator.seconds_until_due() is None
    rotator.set_playlist(Playlist(("a", "b"), interval_s=60))
    assert rotator.seconds_until_due() == 0  # first frame is pending
    rotator.run_pending()
    clock.advance(20)
    assert rotator.seconds_until_due() == pytest.approx(40)


class SlowPanel(FakePanel):
    """A panel whose refresh takes ``refresh_s`` seconds of the fake clock."""

    def __init__(self, clock: FakeClock, refresh_s: float) -> None:
        super().__init__()
        self._clock = clock
        self._refresh_s = refresh_s

    def show(self, data: bytes) -> None:
        self._clock.advance(self._refresh_s)
        super().show(data)


def test_interval_counts_from_the_end_of_the_refresh(store, clock) -> None:
    # A 3 s interval on a panel that takes 5 s to redraw: every picture must still
    # stay up for the full 3 s instead of the next refresh starting straight away.
    panel = SlowPanel(clock, refresh_s=5)
    seed_frames(store, "a", "b")
    rotator = make(store, panel, clock)
    rotator.set_playlist(Playlist(("a", "b"), interval_s=3))
    rotator.run_pending()
    assert rotator.seconds_until_due() == pytest.approx(3)
    clock.advance(2.9)
    assert rotator.run_pending() is False
    clock.advance(0.1)
    assert rotator.run_pending() is True
    assert panel.shown == [frame(1), frame(2)]


def test_three_second_interval_rotates(store, panel, clock) -> None:
    seed_frames(store, "a", "b", "c")
    rotator = make(store, panel, clock)
    rotator.set_playlist(Playlist(("a", "b", "c"), interval_s=3))
    for _ in range(3):
        rotator.run_pending()
        clock.advance(3)
    assert panel.shown == [frame(1), frame(2), frame(3)]


def test_next_advances_immediately(store, panel, clock) -> None:
    seed_frames(store, "a", "b", "c")
    rotator = make(store, panel, clock)
    rotator.set_playlist(Playlist(("a", "b", "c"), interval_s=60))
    rotator.run_pending()
    rotator.next()
    rotator.run_pending()
    assert rotator.status().current == "b"
    clock.advance(59)  # the timer restarted at the manual advance
    assert rotator.run_pending() is False


def test_next_without_playlist_is_noop(store, panel, clock) -> None:
    rotator = make(store, panel, clock)
    rotator.next()
    assert rotator.run_pending() is False


def test_single_frame_playlist_never_refreshes_again(store, panel, clock) -> None:
    seed_frames(store, "cal")
    rotator = make(store, panel, clock)
    rotator.set_playlist(Playlist(("cal",), interval_s=30))
    for _ in range(5):
        rotator.run_pending()
        clock.advance(30)
    assert panel.shown == [frame(1)]


def test_same_frame_already_on_panel_is_not_redrawn(store, panel, clock) -> None:
    seed_frames(store, "a", "b")
    rotator = make(store, panel, clock)
    rotator.set_playlist(Playlist(("a", "b"), interval_s=60))
    rotator.run_pending()
    rotator.set_playlist(Playlist(("a",), interval_s=120))
    rotator.run_pending()
    assert panel.shown == [frame(1)]


def test_changed_bytes_under_same_id_are_redrawn(store, panel, clock) -> None:
    seed_frames(store, "cal")
    rotator = make(store, panel, clock)
    rotator.set_playlist(Playlist(("cal",)))
    rotator.run_pending()
    store.put("cal", frame(9))
    rotator.set_playlist(Playlist(("cal",)))
    rotator.run_pending()
    assert panel.shown == [frame(1), frame(9)]


def test_empty_playlist_stops_rotation(store, panel, clock) -> None:
    seed_frames(store, "a", "b")
    rotator = make(store, panel, clock)
    rotator.set_playlist(Playlist(("a", "b"), interval_s=60))
    rotator.run_pending()
    rotator.set_playlist(Playlist((), interval_s=60))
    clock.advance(600)
    assert rotator.run_pending() is False
    assert panel.shown == [frame(1)]
    assert rotator.status().current == "a"  # the panel still shows it


def test_shuffle_uses_every_frame_once_per_cycle_and_reshuffles(store, panel, clock) -> None:
    names = [f"f{i}" for i in range(8)]
    seed_frames(store, *names)
    rotator = make(store, panel, clock, seed=3)
    rotator.set_playlist(Playlist(tuple(names), interval_s=30, shuffle=True))
    cycles: list[list[str]] = []
    for _cycle in range(3):
        seen = []
        for _ in names:
            rotator.run_pending()
            seen.append(rotator.status().current)
            clock.advance(30)
        cycles.append(seen)
    for seen in cycles:
        assert sorted(seen) == sorted(names)
    assert cycles[0] != cycles[1] or cycles[1] != cycles[2]


def test_panel_error_is_recorded_and_rotation_continues(store, panel, clock) -> None:
    seed_frames(store, "a", "b")
    rotator = make(store, panel, clock)
    rotator.set_playlist(Playlist(("a", "b"), interval_s=60))
    panel.fail_with = OSError("SPI timeout")
    rotator.run_pending()
    assert "SPI timeout" in (rotator.status().last_error or "")
    assert rotator.status().current is None
    panel.fail_with = None
    clock.advance(60)
    rotator.run_pending()
    assert rotator.status().current == "b"
    assert rotator.status().last_error is None


def test_missing_frame_is_reported(store, panel, clock) -> None:
    seed_frames(store, "a")
    rotator = make(store, panel, clock)
    rotator.set_playlist(Playlist(("a",)))
    store.delete("a")
    rotator.run_pending()
    assert "a" in (rotator.status().last_error or "")


def test_forget_removes_frame_from_playlist(store, panel, clock) -> None:
    seed_frames(store, "a", "b", "c")
    rotator = make(store, panel, clock)
    rotator.set_playlist(Playlist(("a", "b", "c"), interval_s=60))
    rotator.run_pending()
    rotator.next()
    rotator.run_pending()  # showing b
    rotator.forget("a")
    assert rotator.status().playlist.frames == ("b", "c")
    clock.advance(60)
    rotator.run_pending()
    assert rotator.status().current == "c"
    rotator.forget("zzz")  # unknown ids are ignored
    assert rotator.status().playlist.frames == ("b", "c")


def test_forget_last_frame_stops(store, panel, clock) -> None:
    seed_frames(store, "a")
    rotator = make(store, panel, clock)
    rotator.set_playlist(Playlist(("a",)))
    rotator.run_pending()
    rotator.forget("a")
    clock.advance(10_000)
    assert rotator.run_pending() is False


def test_state_is_persisted_and_restored(store, panel, clock) -> None:
    seed_frames(store, "a", "b", "c")
    rotator = make(store, panel, clock)
    rotator.set_playlist(Playlist(("a", "b", "c"), interval_s=60))
    rotator.run_pending()
    rotator.next()
    rotator.run_pending()

    restarted_panel = FakePanel()
    restarted = make(store, restarted_panel, clock)
    restarted.restore()
    restarted.run_pending()
    assert restarted_panel.shown == [frame(2)]
    assert restarted.status().playlist == Playlist(("a", "b", "c"), interval_s=60)


def test_restore_without_state(store, panel, clock) -> None:
    rotator = make(store, panel, clock)
    rotator.restore()
    assert rotator.run_pending() is False


def test_worker_thread_shows_and_stops(store, panel, clock) -> None:
    seed_frames(store, "a", "b")
    rotator = make(store, panel, clock)
    rotator.start()
    try:
        rotator.set_playlist(Playlist(("a", "b"), interval_s=60))
        assert rotator.wait_idle(5)
        assert panel.shown == [frame(1)]
        rotator.next()
        assert rotator.wait_idle(5)
        assert panel.shown == [frame(1), frame(2)]
    finally:
        rotator.stop()
    assert not any(t.name == "eframe-rotator" for t in threading.enumerate())
    assert panel.closed


def test_worker_survives_unexpected_store_errors(store, panel, clock, monkeypatch) -> None:
    seed_frames(store, "a")
    rotator = make(store, panel, clock)

    def boom(_frame_id: str) -> bytes:
        raise RuntimeError("disk on fire")

    monkeypatch.setattr(store, "get", boom)
    rotator.start()
    try:
        rotator.set_playlist(Playlist(("a",)))
        assert rotator.wait_idle(5)
        assert "disk on fire" in (rotator.status().last_error or "")
    finally:
        rotator.stop()


def test_failed_draw_forgets_what_is_on_the_panel(store, panel, clock) -> None:
    seed_frames(store, "a", "b")
    rotator = make(store, panel, clock)
    rotator.set_playlist(Playlist(("a", "b")))
    rotator.run_pending()  # a is on the panel
    panel.fail_with = OSError("SPI timeout")
    rotator.set_playlist(Playlist(("b",)))
    rotator.run_pending()  # the panel may now show anything
    assert rotator.status().current is None
    panel.fail_with = None
    rotator.set_playlist(Playlist(("a",)))
    rotator.run_pending()
    assert panel.shown == [frame(1), frame(1)]
    assert rotator.status().current == "a"


def test_deleting_the_current_frame_does_not_skip_the_next(store, panel, clock) -> None:
    seed_frames(store, "a", "b", "c")
    rotator = make(store, panel, clock)
    rotator.set_playlist(Playlist(("a", "b", "c"), interval_s=60))
    rotator.run_pending()
    rotator.next()
    rotator.run_pending()  # showing b
    rotator.forget("b")
    clock.advance(60)
    rotator.run_pending()
    assert rotator.status().current == "c"


def test_deleting_the_first_frame_while_it_shows_moves_to_the_new_first(
    store, panel, clock
) -> None:
    seed_frames(store, "a", "b", "c")
    rotator = make(store, panel, clock)
    rotator.set_playlist(Playlist(("a", "b", "c"), interval_s=60))
    rotator.run_pending()  # showing a
    rotator.forget("a")
    clock.advance(60)
    rotator.run_pending()
    assert rotator.status().current == "b"


def test_hung_refresh_triggers_the_watchdog(store, clock) -> None:
    release = threading.Event()
    exits: list[int] = []

    class HungPanel(FakePanel):
        def show(self, data: bytes) -> None:
            release.wait(10)

    seed_frames(store, "a")
    rotator = Rotator(
        HungPanel(),
        store,
        clock=clock,
        wall_clock=lambda: WALL,
        rng=random.Random(1),
        watchdog_s=0.05,
        exit_process=exits.append,
    )
    rotator.set_playlist(Playlist(("a",)))
    worker = threading.Thread(target=rotator.run_pending)
    worker.start()
    try:
        for _ in range(200):
            if exits:
                break
            threading.Event().wait(0.01)
        assert exits == [1]
        assert "hung" in (rotator.status().last_error or "")
    finally:
        release.set()
        worker.join(5)


def test_watchdog_is_disarmed_after_a_normal_refresh(store, panel, clock) -> None:
    exits: list[int] = []
    seed_frames(store, "a")
    rotator = Rotator(panel, store, clock=clock, watchdog_s=0.05, exit_process=exits.append)
    rotator.set_playlist(Playlist(("a",)))
    rotator.run_pending()
    threading.Event().wait(0.15)
    assert exits == []


def test_stop_does_not_touch_a_panel_still_refreshing(store, clock) -> None:
    release = threading.Event()
    started = threading.Event()

    class SlowPanel(FakePanel):
        def show(self, data: bytes) -> None:
            started.set()
            release.wait(10)

    panel = SlowPanel()
    seed_frames(store, "a")
    rotator = Rotator(panel, store, clock=clock, exit_process=lambda _code: None)
    rotator.start()
    try:
        rotator.set_playlist(Playlist(("a",)))
        assert started.wait(5)
        rotator.stop(timeout=0.05)
        assert panel.closed is False
    finally:
        release.set()
