from __future__ import annotations

import sys
import types
from pathlib import Path

import pytest

from eframe_server.config import BUNDLED_EPAPER_LIB, DEFAULT_EPAPER_LIBS
from eframe_server.panel import EpaperPanel, FilePanel, NullPanel, PanelError, build_panel

pytestmark = pytest.mark.unit


class FakeEPD:
    width = 800
    height = 480

    def __init__(self) -> None:
        self.calls: list[str] = []
        self.buffers: list[bytearray] = []

    def init(self) -> int:
        self.calls.append("init")
        return 0

    def display(self, buffer: bytearray) -> None:
        self.calls.append("display")
        self.buffers.append(buffer)

    def sleep(self) -> None:
        self.calls.append("sleep")


def fake_importer(epd: FakeEPD, seen: list[str]):
    def importer(name: str) -> types.ModuleType:
        seen.append(name)
        module = types.ModuleType(name)
        module.EPD = lambda: epd  # type: ignore[attr-defined]
        # The vendor modules do `from . import epdconfig`; module_exit cuts SPI and power.
        module.epdconfig = types.SimpleNamespace(  # type: ignore[attr-defined]
            module_exit=lambda: epd.calls.append("module_exit")
        )
        return module

    return importer


def test_epaper_panel_cycles_init_display_sleep(tmp_path: Path) -> None:
    epd = FakeEPD()
    seen: list[str] = []
    panel = EpaperPanel("epd7in5_V2", [str(tmp_path)], importer=fake_importer(epd, seen))
    assert seen == ["waveshare_epd.epd7in5_V2"]
    assert (panel.name, panel.width, panel.height) == ("epaper", 800, 480)
    data = b"\x0f" * (800 * 480 // 8)
    panel.show(data)
    panel.show(data)
    assert epd.calls == ["init", "display", "sleep", "init", "display", "sleep"]
    assert bytes(epd.buffers[0]) == data
    assert isinstance(epd.buffers[0], bytearray)
    panel.close()  # already asleep: nothing more to do
    assert epd.calls[-1] == "sleep" and len(epd.calls) == 6


def test_failed_display_cuts_power_instead_of_waiting_on_busy() -> None:
    epd = FakeEPD()

    def broken(_buffer: bytearray) -> None:
        epd.calls.append("display")
        raise OSError("busy pin stuck")

    epd.display = broken  # type: ignore[method-assign]
    panel = EpaperPanel("epd7in5_V2", [], importer=fake_importer(epd, []))
    with pytest.raises(OSError):
        panel.show(b"\x00" * (800 * 480 // 8))
    assert epd.calls == ["init", "display", "module_exit"]
    panel.close()  # already powered off
    assert epd.calls == ["init", "display", "module_exit"]


def test_failed_init_cuts_power() -> None:
    epd = FakeEPD()
    epd.init = lambda: -1  # type: ignore[method-assign]
    panel = EpaperPanel("epd7in5_V2", [], importer=fake_importer(epd, []))
    with pytest.raises(PanelError):
        panel.show(b"\x00" * (800 * 480 // 8))
    assert epd.calls == ["module_exit"]


def test_failed_sleep_cuts_power() -> None:
    epd = FakeEPD()

    def broken_sleep() -> None:
        raise OSError("SPI gone")

    epd.sleep = broken_sleep  # type: ignore[method-assign]
    panel = EpaperPanel("epd7in5_V2", [], importer=fake_importer(epd, []))
    with pytest.raises(OSError):
        panel.show(b"\x00" * (800 * 480 // 8))
    assert epd.calls == ["init", "display", "module_exit"]


def test_power_off_failure_does_not_mask_the_original_error() -> None:
    epd = FakeEPD()
    epd.init = lambda: -1  # type: ignore[method-assign]
    importer = fake_importer(epd, [])

    def importer_with_broken_exit(name: str) -> types.ModuleType:
        module = importer(name)

        def boom() -> None:
            raise OSError("already closed")

        module.epdconfig = types.SimpleNamespace(module_exit=boom)  # type: ignore[attr-defined]
        return module

    panel = EpaperPanel("epd7in5_V2", [], importer=importer_with_broken_exit)
    with pytest.raises(PanelError, match="init"):
        panel.show(b"\x00" * (800 * 480 // 8))


def test_close_powers_off_a_panel_left_awake() -> None:
    epd = FakeEPD()
    panel = EpaperPanel("epd7in5_V2", [], importer=fake_importer(epd, []))
    panel._awake = True  # as if a refresh were cut short
    panel.close()
    assert epd.calls == ["module_exit"]


def test_epaper_panel_import_failure() -> None:
    def importer(name: str) -> types.ModuleType:
        raise ImportError("No module named 'spidev'")

    with pytest.raises(PanelError, match="spidev"):
        EpaperPanel("epd7in5_V2", [], importer=importer)


def test_epaper_panel_rejects_odd_module_names() -> None:
    with pytest.raises(PanelError):
        EpaperPanel("../evil", [], importer=fake_importer(FakeEPD(), []))


def test_file_panel_writes_pbm(tmp_path: Path) -> None:
    panel = FilePanel(tmp_path / "out", 16, 2)
    panel.show(b"\x80\x01\xff\x00")
    data = (tmp_path / "out" / "latest.pbm").read_bytes()
    assert data == b"P4\n16 2\n\x80\x01\xff\x00"
    panel.close()


def test_null_panel(tmp_path: Path) -> None:
    panel = NullPanel(16, 2)
    panel.show(b"\x00" * 4)
    panel.close()
    assert (panel.name, panel.width, panel.height) == ("none", 16, 2)


def test_build_panel_choices(tmp_path: Path) -> None:
    common = dict(module_name="epd7in5_V2", lib_paths=(), output_dir=tmp_path, width=16, height=8)
    assert build_panel("none", **common).name == "none"
    assert build_panel("file", **common).name == "file"
    epd = FakeEPD()
    assert build_panel("epaper", importer=fake_importer(epd, []), **common).name == "epaper"


def test_build_panel_auto_falls_back_to_file(tmp_path: Path) -> None:
    def importer(name: str) -> types.ModuleType:
        raise ImportError("not a Pi")

    panel = build_panel(
        "auto",
        module_name="epd7in5_V2",
        lib_paths=(),
        output_dir=tmp_path,
        width=16,
        height=8,
        importer=importer,
    )
    assert panel.name == "file"


def test_build_panel_epaper_failure_is_fatal(tmp_path: Path) -> None:
    def importer(name: str) -> types.ModuleType:
        raise ImportError("not a Pi")

    with pytest.raises(PanelError):
        build_panel(
            "epaper",
            module_name="epd7in5_V2",
            lib_paths=(),
            output_dir=tmp_path,
            width=16,
            height=8,
            importer=importer,
        )


def test_the_panel_driver_ships_with_the_server() -> None:
    # The service must not depend on a driver checked out elsewhere on the Pi.
    # (Only check the files: importing epdconfig off a Pi raises.)
    driver = Path(BUNDLED_EPAPER_LIB) / "waveshare_epd"
    for name in ("__init__.py", "epdconfig.py", "epd7in5_V2.py"):
        assert (driver / name).is_file(), name
    assert DEFAULT_EPAPER_LIBS == (BUNDLED_EPAPER_LIB,)


def test_driver_directory_takes_precedence_on_sys_path(tmp_path: Path, monkeypatch) -> None:
    monkeypatch.setattr(sys, "path", ["/usr/lib/python3/dist-packages"])
    first, second = tmp_path / "a", tmp_path / "b"
    first.mkdir()
    second.mkdir()
    EpaperPanel("epd7in5_V2", [str(first), str(second)], importer=fake_importer(FakeEPD(), []))
    assert sys.path[:2] == [str(first), str(second)]
