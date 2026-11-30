"""The entry point: configuration in, a running service out, clean shutdown."""

from __future__ import annotations

import dataclasses
import json
import threading
import urllib.request
from pathlib import Path

import pytest

from eframe_server.__main__ import main, run_service
from eframe_server.config import load_config

pytestmark = pytest.mark.integration

TOKEN = "x" * 32


def test_run_service_serves_and_shuts_down(tmp_path: Path) -> None:
    config = load_config(
        ["--port", "1", "--backend", "file", "--data-dir", str(tmp_path)], {"EFRAME_TOKEN": TOKEN}
    )
    config = dataclasses.replace(config, port=0)  # let the OS pick a free port
    stop = threading.Event()
    ports: list[int] = []
    ready = threading.Event()

    def on_ready(port: int) -> None:
        ports.append(port)
        ready.set()

    thread = threading.Thread(target=run_service, args=(config, stop, on_ready))
    thread.start()
    try:
        assert ready.wait(10)
        request = urllib.request.Request(
            f"http://127.0.0.1:{ports[0]}/api/status",
            headers={"Authorization": f"Bearer {TOKEN}"},
        )
        with urllib.request.urlopen(request, timeout=10) as response:
            body = json.loads(response.read())
        assert body["backend"] == "file"
    finally:
        stop.set()
        thread.join(10)
    assert not thread.is_alive()


def test_main_reports_bad_config(caplog: pytest.LogCaptureFixture, monkeypatch) -> None:
    monkeypatch.delenv("EFRAME_TOKEN", raising=False)
    assert main(["--backend", "none"]) == 2
    assert "token" in caplog.text.lower()


def test_main_reports_panel_failure(tmp_path: Path, monkeypatch) -> None:
    monkeypatch.setenv("EFRAME_TOKEN", TOKEN)
    code = main(
        [
            "--backend",
            "epaper",
            "--epaper-lib",
            str(tmp_path),
            "--panel",
            "epd_does_not_exist",
            "--data-dir",
            str(tmp_path),
        ]
    )
    assert code == 1
