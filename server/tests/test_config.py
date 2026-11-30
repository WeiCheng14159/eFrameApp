from __future__ import annotations

from pathlib import Path

import pytest

from eframe_server.config import DEFAULT_EPAPER_LIBS, ConfigError, load_config

pytestmark = pytest.mark.unit

TOKEN = "t" * 24


def test_defaults_with_env_token() -> None:
    config = load_config([], {"EFRAME_TOKEN": TOKEN})
    assert config.host == "127.0.0.1"
    assert config.port == 8090
    assert config.token == TOKEN
    assert config.backend == "auto"
    assert config.panel == "epd7in5_V2"
    assert config.epaper_lib == DEFAULT_EPAPER_LIBS
    assert (config.width, config.height) == (800, 480)
    assert config.data_dir == Path("~/.local/share/eframe").expanduser()
    assert config.output_dir == config.data_dir / "output"
    assert config.max_frames == 2000


def test_env_overrides() -> None:
    env = {
        "EFRAME_TOKEN": TOKEN,
        "EFRAME_HOST": "0.0.0.0",
        "EFRAME_PORT": "9000",
        "EFRAME_DATA_DIR": "/tmp/ef",
        "EFRAME_BACKEND": "file",
        "EFRAME_PANEL": "epd7in5_HD",
        "EFRAME_EPAPER_LIB": "/opt/lib",
    }
    config = load_config([], env)
    assert (config.host, config.port, config.backend, config.panel) == (
        "0.0.0.0",
        9000,
        "file",
        "epd7in5_HD",
    )
    assert config.data_dir == Path("/tmp/ef")
    assert config.epaper_lib == ("/opt/lib",)


def test_flags_beat_env(tmp_path: Path) -> None:
    token_file = tmp_path / "token"
    token_file.write_text(f"  {'f' * 20}\n")
    config = load_config(
        [
            "--port",
            "7000",
            "--token-file",
            str(token_file),
            "--backend",
            "none",
            "--width",
            "400",
            "--height",
            "300",
            "--output-dir",
            str(tmp_path / "out"),
            "--max-frames",
            "5",
        ],
        {"EFRAME_TOKEN": TOKEN, "EFRAME_PORT": "9000"},
    )
    assert config.port == 7000
    assert config.token == "f" * 20
    assert (config.backend, config.width, config.height) == ("none", 400, 300)
    assert config.output_dir == tmp_path / "out"
    assert config.max_frames == 5


@pytest.mark.parametrize("env", [{}, {"EFRAME_TOKEN": "short"}, {"EFRAME_TOKEN": "   "}])
def test_token_required(env: dict[str, str]) -> None:
    with pytest.raises(ConfigError):
        load_config([], env)


def test_unreadable_token_file(tmp_path: Path) -> None:
    with pytest.raises(ConfigError):
        load_config(["--token-file", str(tmp_path / "missing")], {})


@pytest.mark.parametrize(
    "argv",
    [["--port", "0"], ["--port", "70000"], ["--width", "12"], ["--max-frames", "0"]],
)
def test_bad_numbers(argv: list[str]) -> None:
    with pytest.raises(ConfigError):
        load_config(argv, {"EFRAME_TOKEN": TOKEN})


def test_bad_env_port() -> None:
    with pytest.raises(ConfigError):
        load_config([], {"EFRAME_TOKEN": TOKEN, "EFRAME_PORT": "http"})


def test_bad_backend() -> None:
    with pytest.raises(ConfigError):
        load_config([], {"EFRAME_TOKEN": TOKEN, "EFRAME_BACKEND": "hdmi"})
