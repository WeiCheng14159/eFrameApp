"""End-to-end tests: the real HTTP server on an ephemeral port, drawing to files."""

from __future__ import annotations

import gzip
import http.client
import json
import threading
from collections.abc import Iterator
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import pytest

from eframe_server import __version__
from eframe_server.app import AppContext, make_server
from eframe_server.panel import FilePanel
from eframe_server.rotator import Rotator
from eframe_server.store import FrameStore

pytestmark = pytest.mark.integration

TOKEN = "s3cret-token-for-tests"
WIDTH, HEIGHT = 800, 480
SIZE = WIDTH * HEIGHT // 8
AUTH = {"Authorization": f"Bearer {TOKEN}"}


def frame(fill: int) -> bytes:
    return bytes([fill]) * SIZE


@dataclass
class Server:
    port: int
    rotator: Rotator
    output: Path

    def request(
        self,
        method: str,
        path: str,
        body: bytes | None = None,
        headers: dict[str, str] | None = None,
        auth: bool = True,
    ) -> tuple[int, dict[str, str], bytes]:
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        all_headers = dict(AUTH if auth else {})
        all_headers.update(headers or {})
        conn.request(method, path, body=body, headers=all_headers)
        response = conn.getresponse()
        data = response.read()
        result = response.status, {k.lower(): v for k, v in response.getheaders()}, data
        conn.close()
        return result

    def json(self, method: str, path: str, payload: Any = None, **kwargs: Any) -> tuple[int, Any]:
        body = None if payload is None else json.dumps(payload).encode()
        status, headers, data = self.request(
            method, path, body, {"Content-Type": "application/json"}, **kwargs
        )
        if data:
            assert headers["content-type"] == "application/json"
            return status, json.loads(data)
        return status, None

    def put_frame(self, frame_id: str, data: bytes, **headers: str) -> int:
        return self.request(
            "PUT",
            f"/api/frames/{frame_id}",
            data,
            {"Content-Type": "application/octet-stream", **headers},
        )[0]


@pytest.fixture
def server(tmp_path: Path) -> Iterator[Server]:
    store = FrameStore(tmp_path / "data", SIZE, max_frames=4)
    panel = FilePanel(tmp_path / "out", WIDTH, HEIGHT)
    rotator = Rotator(panel, store)
    context = AppContext(store=store, rotator=rotator, panel=panel, token=TOKEN, model="epd7in5_V2")
    httpd = make_server(context, "127.0.0.1", 0)
    rotator.start()
    thread = threading.Thread(target=httpd.serve_forever, daemon=True)
    thread.start()
    try:
        yield Server(httpd.server_address[1], rotator, tmp_path / "out" / "latest.pbm")
    finally:
        httpd.shutdown()
        httpd.server_close()
        rotator.stop()


def test_healthz_needs_no_token(server: Server) -> None:
    assert server.json("GET", "/healthz", auth=False) == (200, {"ok": True})


@pytest.mark.parametrize(
    "headers",
    [{}, {"Authorization": "Bearer wrong"}, {"Authorization": TOKEN}, {"Authorization": "Basic x"}],
)
def test_api_requires_token(server: Server, headers: dict[str, str]) -> None:
    status, _, data = server.request("GET", "/api/status", headers=headers, auth=False)
    assert status == 401
    assert "error" in json.loads(data)


def test_status_initial(server: Server) -> None:
    status, body = server.json("GET", "/api/status")
    assert status == 200
    assert body == {
        "version": __version__,
        "panel": "epd7in5_V2",
        "backend": "file",
        "width": WIDTH,
        "height": HEIGHT,
        "frame_count": 0,
        "playlist": {"frames": [], "interval_s": 300, "shuffle": False},
        "current": None,
        "shown_at": None,
        "last_error": None,
    }


def test_full_flow(server: Server) -> None:
    assert server.put_frame("zen_1", frame(0x00)) == 201
    assert (
        server.put_frame("zen_2", gzip.compress(frame(0xAA)), **{"Content-Encoding": "gzip"}) == 201
    )
    assert server.put_frame("zen_2", frame(0xFF)) == 200
    assert server.json("GET", "/api/frames") == (200, {"frames": ["zen_1", "zen_2"]})

    status, body = server.json(
        "PUT", "/api/playlist", {"frames": ["zen_2", "zen_1"], "interval_s": 60, "shuffle": False}
    )
    assert status == 200
    assert body["playlist"] == {"frames": ["zen_2", "zen_1"], "interval_s": 60, "shuffle": False}
    assert server.rotator.wait_idle(5)
    assert server.output.read_bytes() == b"P4\n800 480\n" + frame(0xFF)

    status, body = server.json("POST", "/api/next")
    assert status == 200
    assert server.rotator.wait_idle(5)
    assert server.output.read_bytes().endswith(frame(0x00))
    _, body = server.json("GET", "/api/status")
    assert body["current"] == "zen_1"
    assert body["shown_at"] is not None
    assert body["frame_count"] == 2


def test_put_playlist_with_prune(server: Server) -> None:
    for name in ["a", "b", "c"]:
        server.put_frame(name, frame(1))
    status, body = server.json("PUT", "/api/playlist", {"frames": ["b"], "prune": True})
    assert status == 200
    assert body["frame_count"] == 1
    assert body["playlist"]["interval_s"] == 300
    assert server.json("GET", "/api/frames") == (200, {"frames": ["b"]})


def test_put_playlist_unknown_frames(server: Server) -> None:
    server.put_frame("a", frame(1))
    status, body = server.json("PUT", "/api/playlist", {"frames": ["a", "nope", "gone"]})
    assert status == 400
    assert "gone" in body["error"] and "nope" in body["error"]


@pytest.mark.parametrize(
    "payload",
    [
        {"frames": "a"},
        {"frames": [1]},
        {"frames": ["../x"]},
        {"frames": [], "interval_s": 29},
        {"frames": [], "interval_s": 86401},
        {"frames": [], "interval_s": "60"},
        {"frames": [], "interval_s": True},
        {"frames": [], "shuffle": "yes"},
        {"frames": [], "prune": 1},
        ["a"],
        {},
    ],
)
def test_put_playlist_validation(server: Server, payload: Any) -> None:
    status, body = server.json("PUT", "/api/playlist", payload)
    assert status == 400, payload
    assert "error" in body


def test_put_playlist_malformed_json(server: Server) -> None:
    status, _, data = server.request("PUT", "/api/playlist", b"{nope", {"Content-Type": "x"})
    assert status == 400
    assert "error" in json.loads(data)


def test_empty_playlist_is_allowed(server: Server) -> None:
    status, body = server.json("PUT", "/api/playlist", {"frames": [], "interval_s": 30})
    assert status == 200
    assert body["playlist"]["frames"] == []
    assert server.json("POST", "/api/next")[0] == 200


def test_frame_errors(server: Server) -> None:
    assert server.put_frame("bad.id", frame(1)) == 400
    assert server.put_frame("short", b"\x00" * 10) == 400
    assert server.put_frame("zip", b"garbage", **{"Content-Encoding": "gzip"}) == 400
    for i in range(4):
        assert server.put_frame(f"f{i}", frame(i)) == 201
    assert server.put_frame("f4", frame(4)) == 507
    assert server.put_frame("f0", frame(9)) == 200


def test_body_too_large(server: Server) -> None:
    status, _, data = server.request(
        "PUT", "/api/frames/big", b"\x00" * (1024 * 1024 + 1), {"Content-Type": "x"}
    )
    assert status == 413
    assert "error" in json.loads(data)


def test_missing_length(server: Server) -> None:
    conn = http.client.HTTPConnection("127.0.0.1", server.port, timeout=10)
    conn.putrequest("PUT", "/api/frames/x")
    conn.putheader("Authorization", f"Bearer {TOKEN}")
    conn.endheaders()
    response = conn.getresponse()
    assert response.status == 411
    conn.close()


def test_delete_frame(server: Server) -> None:
    server.put_frame("a", frame(1))
    server.put_frame("b", frame(2))
    server.json("PUT", "/api/playlist", {"frames": ["a", "b"]})
    status, _, data = server.request("DELETE", "/api/frames/a")
    assert (status, data) == (204, b"")
    assert server.request("DELETE", "/api/frames/a")[0] == 404
    assert server.request("DELETE", "/api/frames/..")[0] == 400
    _, body = server.json("GET", "/api/status")
    assert body["playlist"]["frames"] == ["b"]


@pytest.mark.parametrize(
    "method,path,expected",
    [
        ("GET", "/nope", 404),
        ("GET", "/api/nope", 404),
        ("GET", "/api/frames/a/b", 404),
        ("POST", "/api/status", 405),
        ("DELETE", "/api/frames", 405),
        ("GET", "/api/playlist", 405),
        ("GET", "/api/next", 405),
        ("GET", "/api/frames/a", 405),
        ("POST", "/healthz", 405),
    ],
)
def test_routing_errors(server: Server, method: str, path: str, expected: int) -> None:
    status, headers, data = server.request(method, path, b"" if method != "GET" else None)
    assert status == expected
    assert headers["content-type"] == "application/json"
    assert "error" in json.loads(data)
    if expected == 405:
        assert "allow" in headers


def test_query_string_is_ignored(server: Server) -> None:
    assert server.json("GET", "/api/status?x=1")[0] == 200
