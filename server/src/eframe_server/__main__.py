"""Entry point: ``python -m eframe_server``."""

from __future__ import annotations

import logging
import os
import signal
import sys
import threading
from collections.abc import Callable, Sequence

from .app import AppContext, make_server
from .config import ConfigError, ServerConfig, load_config
from .panel import PanelError, build_panel
from .rotator import Rotator
from .store import FrameStore

logger = logging.getLogger("eframe_server")
STOP_SIGNALS = (signal.SIGINT, signal.SIGTERM)


def run_service(
    config: ServerConfig,
    stop: threading.Event,
    on_ready: Callable[[int], None] | None = None,
) -> None:
    """Open the panel, resume the playlist and serve until ``stop`` is set."""
    panel = build_panel(
        config.backend,
        module_name=config.panel,
        lib_paths=config.epaper_lib,
        output_dir=config.output_dir,
        width=config.width,
        height=config.height,
    )
    store = FrameStore(config.data_dir, panel.width * panel.height // 8, config.max_frames)
    rotator = Rotator(panel, store)
    rotator.restore()
    context = AppContext(store, rotator, panel, config.token, config.panel)
    server = make_server(context, config.host, config.port)
    port = server.server_address[1]
    rotator.start()
    serving = threading.Thread(target=server.serve_forever, name="eframe-http", daemon=True)
    serving.start()
    logger.info(
        "serving %s panel (%dx%d) on http://%s:%d",
        panel.name,
        panel.width,
        panel.height,
        config.host,
        port,
    )
    if on_ready is not None:
        on_ready(port)
    try:
        stop.wait()
    finally:
        logger.info("shutting down")
        server.shutdown()
        server.server_close()
        rotator.stop()


def main(argv: Sequence[str] | None = None) -> int:
    logging.basicConfig(
        level=os.environ.get("EFRAME_LOG_LEVEL", "INFO").upper(),
        format="%(asctime)s %(levelname)s %(name)s: %(message)s",
    )
    try:
        config = load_config(argv, os.environ)
    except ConfigError as error:
        logger.error("configuration error: %s", error)
        return 2
    logging.getLogger().setLevel(config.log_level)
    stop = threading.Event()
    previous = {sig: signal.signal(sig, lambda *_: stop.set()) for sig in STOP_SIGNALS}
    try:
        run_service(config, stop)
    except (PanelError, OSError) as error:
        logger.error("cannot start: %s", error)
        return 1
    finally:
        for sig, handler in previous.items():
            signal.signal(sig, handler)
    return 0


if __name__ == "__main__":
    sys.exit(main())
