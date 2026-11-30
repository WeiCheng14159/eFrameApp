"""Shared fixtures: small fake panels and frames so tests stay fast."""

from __future__ import annotations

from pathlib import Path

import pytest

from eframe_server.store import FrameStore

WIDTH, HEIGHT = 16, 8
FRAME_SIZE = WIDTH * HEIGHT // 8


def frame(fill: int) -> bytes:
    """A frame whose every byte is ``fill``."""
    return bytes([fill]) * FRAME_SIZE


class FakePanel:
    """Records every frame it is asked to show; can be told to fail."""

    name = "fake"
    width = WIDTH
    height = HEIGHT

    def __init__(self) -> None:
        self.shown: list[bytes] = []
        self.fail_with: Exception | None = None
        self.closed = False

    def show(self, data: bytes) -> None:
        if self.fail_with is not None:
            raise self.fail_with
        self.shown.append(data)

    def close(self) -> None:
        self.closed = True


class FakeClock:
    """A monotonic clock the test moves by hand."""

    def __init__(self) -> None:
        self.now = 1000.0

    def __call__(self) -> float:
        return self.now

    def advance(self, seconds: float) -> None:
        self.now += seconds


@pytest.fixture
def store(tmp_path: Path) -> FrameStore:
    return FrameStore(tmp_path / "data", FRAME_SIZE, max_frames=10)


@pytest.fixture
def panel() -> FakePanel:
    return FakePanel()


@pytest.fixture
def clock() -> FakeClock:
    return FakeClock()
