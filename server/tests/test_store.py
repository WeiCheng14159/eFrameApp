from __future__ import annotations

import gzip
import json
from pathlib import Path

import pytest

from conftest import FRAME_SIZE, frame
from eframe_server.store import (
    FrameFormatError,
    FrameStore,
    InvalidFrameIdError,
    Playlist,
    PlaylistState,
    StoreFullError,
    decode_frame,
    validate_frame_id,
)

pytestmark = pytest.mark.unit


@pytest.mark.parametrize("frame_id", ["a", "zen_001", "A-b_9", "x" * 64])
def test_valid_frame_ids(frame_id: str) -> None:
    assert validate_frame_id(frame_id) == frame_id


@pytest.mark.parametrize("frame_id", ["", "x" * 65, "../etc", "a b", "a.bin", "é", "a/b"])
def test_invalid_frame_ids(frame_id: str) -> None:
    with pytest.raises(InvalidFrameIdError):
        validate_frame_id(frame_id)


def test_put_get_overwrite_delete(store: FrameStore) -> None:
    assert store.put("one", frame(0x00)) is True
    assert store.put("one", frame(0xFF)) is False
    assert store.get("one") == frame(0xFF)
    assert store.exists("one")
    assert store.delete("one") is True
    assert store.delete("one") is False
    assert not store.exists("one")
    with pytest.raises(KeyError):
        store.get("one")


def test_put_rejects_wrong_size(store: FrameStore) -> None:
    with pytest.raises(FrameFormatError):
        store.put("one", b"\x00" * (FRAME_SIZE - 1))


def test_put_rejects_bad_id(store: FrameStore) -> None:
    with pytest.raises(InvalidFrameIdError):
        store.put("../x", frame(0))


def test_ids_sorted_and_count(store: FrameStore) -> None:
    for name in ["c", "a", "b"]:
        store.put(name, frame(1))
    assert store.ids() == ["a", "b", "c"]
    assert store.count() == 3


def test_cap_applies_to_new_frames_only(store: FrameStore) -> None:
    for i in range(10):
        store.put(f"f{i}", frame(i))
    with pytest.raises(StoreFullError):
        store.put("extra", frame(0))
    assert store.put("f3", frame(9)) is False  # overwriting is still allowed


def test_prune_keeps_listed(store: FrameStore) -> None:
    for name in ["a", "b", "c"]:
        store.put(name, frame(1))
    assert store.prune({"b"}) == ["a", "c"]
    assert store.ids() == ["b"]


def test_prune_lists_and_deletes_under_the_store_lock(store: FrameStore, monkeypatch) -> None:
    for name in ["a", "b"]:
        store.put(name, frame(1))
    real_ids = store.ids
    held: list[bool] = []

    def watched_ids() -> list[str]:
        held.append(store._lock.locked())
        return real_ids()

    monkeypatch.setattr(store, "ids", watched_ids)
    store.prune({"a"})
    assert held == [True]


def test_no_temp_files_left_behind(store: FrameStore, tmp_path: Path) -> None:
    store.put("a", frame(1))
    store.save_state(PlaylistState(Playlist(("a",)), ("a",), 0))
    leftovers = [p.name for p in (tmp_path / "data").rglob("*") if p.name.startswith(".")]
    assert leftovers == []


def test_state_roundtrip(store: FrameStore) -> None:
    state = PlaylistState(Playlist(("a", "b"), interval_s=60, shuffle=True), ("b", "a"), 1)
    store.save_state(state)
    assert store.load_state() == state


def test_missing_state_is_none(store: FrameStore) -> None:
    assert store.load_state() is None


def test_corrupt_state_is_none(store: FrameStore, tmp_path: Path) -> None:
    (tmp_path / "data" / "playlist.json").write_text("{not json")
    assert store.load_state() is None


def test_state_with_bad_index_is_clamped(store: FrameStore, tmp_path: Path) -> None:
    raw = {"frames": ["a"], "interval_s": 60, "shuffle": False, "order": ["a"], "index": 7}
    (tmp_path / "data" / "playlist.json").write_text(json.dumps(raw))
    state = store.load_state()
    assert state is not None and state.index == 0


def test_decode_plain() -> None:
    assert decode_frame(frame(7), None, FRAME_SIZE) == frame(7)
    assert decode_frame(frame(7), "identity", FRAME_SIZE) == frame(7)


def test_decode_gzip() -> None:
    assert decode_frame(gzip.compress(frame(7)), "gzip", FRAME_SIZE) == frame(7)


@pytest.mark.parametrize("payload", [frame(7)[:-1], frame(7) + b"\x00"])
def test_decode_wrong_size(payload: bytes) -> None:
    with pytest.raises(FrameFormatError):
        decode_frame(payload, None, FRAME_SIZE)
    with pytest.raises(FrameFormatError):
        decode_frame(gzip.compress(payload), "gzip", FRAME_SIZE)


def test_decode_gzip_bomb_is_refused_without_inflating_it() -> None:
    bomb = gzip.compress(b"\x00" * (50 * 1024 * 1024))
    with pytest.raises(FrameFormatError):
        decode_frame(bomb, "gzip", FRAME_SIZE)


def test_decode_bad_gzip() -> None:
    with pytest.raises(FrameFormatError):
        decode_frame(b"not gzip at all", "gzip", FRAME_SIZE)


def test_decode_unknown_encoding() -> None:
    with pytest.raises(FrameFormatError):
        decode_frame(frame(1), "br", FRAME_SIZE)
