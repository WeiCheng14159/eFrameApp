"""Where frames end up: the Waveshare panel, a PBM file, or nowhere."""

from __future__ import annotations

import importlib
import logging
import re
import sys
from collections.abc import Callable, Sequence
from pathlib import Path
from types import ModuleType
from typing import Any, Protocol

from .store import _atomic_write

logger = logging.getLogger(__name__)

Importer = Callable[[str], ModuleType]
_MODULE_NAME = re.compile(r"^epd[A-Za-z0-9_]+$")


class PanelError(RuntimeError):
    """The panel could not be opened or did not accept a frame."""


class Panel(Protocol):
    name: str
    width: int
    height: int

    def show(self, frame: bytes) -> None: ...

    def close(self) -> None: ...


class EpaperPanel:
    """A Waveshare SPI panel driven through its vendor Python module.

    Every frame wakes the controller, draws, and puts it back into deep sleep:
    leaving e-ink powered between refreshes shortens its life. The buffer goes
    to ``EPD.display`` as is; it already is the controller's format.
    """

    name = "epaper"

    def __init__(
        self,
        module_name: str,
        lib_paths: Sequence[str],
        importer: Importer = importlib.import_module,
    ) -> None:
        if not _MODULE_NAME.fullmatch(module_name):
            raise PanelError(f"not a Waveshare panel module name: {module_name!r}")
        for lib in lib_paths:
            path = Path(lib).expanduser()
            if path.is_dir() and str(path) not in sys.path:
                sys.path.append(str(path))
        try:
            module = importer(f"waveshare_epd.{module_name}")
            self._epd: Any = module.EPD()
        except Exception as error:  # noqa: BLE001 - ImportError, missing SPI, GPIO busy...
            raise PanelError(f"cannot open waveshare_epd.{module_name}: {error}") from error
        self.width = int(self._epd.width)
        self.height = int(self._epd.height)
        self._awake = False

    def show(self, frame: bytes) -> None:
        self._awake = True
        if self._epd.init() not in (0, None):
            raise PanelError("panel init failed")
        self._epd.display(bytearray(frame))
        self._sleep()

    def _sleep(self) -> None:
        self._epd.sleep()
        self._awake = False

    def close(self) -> None:
        if self._awake:
            self._sleep()


class FilePanel:
    """Writes ``latest.pbm`` (binary PBM uses the same bits: 1 = black, MSB first)."""

    name = "file"

    def __init__(self, output_dir: Path, width: int, height: int) -> None:
        self._path = Path(output_dir) / "latest.pbm"
        self._path.parent.mkdir(parents=True, exist_ok=True)
        self.width = width
        self.height = height

    def show(self, frame: bytes) -> None:
        header = f"P4\n{self.width} {self.height}\n".encode()
        _atomic_write(self._path, header + frame)
        logger.debug("frame written to %s", self._path)

    def close(self) -> None:
        return


class NullPanel:
    """Accepts frames and discards them."""

    name = "none"

    def __init__(self, width: int, height: int) -> None:
        self.width = width
        self.height = height

    def show(self, frame: bytes) -> None:
        return

    def close(self) -> None:
        return


def build_panel(
    backend: str,
    *,
    module_name: str,
    lib_paths: Sequence[str],
    output_dir: Path,
    width: int,
    height: int,
    importer: Importer = importlib.import_module,
) -> Panel:
    """``auto`` tries the real panel and falls back to a file, so the service still starts."""
    if backend == "none":
        return NullPanel(width, height)
    if backend == "file":
        return FilePanel(output_dir, width, height)
    try:
        return EpaperPanel(module_name, lib_paths, importer)
    except PanelError as error:
        if backend == "epaper":
            raise
        logger.warning("e-paper panel unavailable (%s); writing frames to %s", error, output_dir)
        return FilePanel(output_dir, width, height)
