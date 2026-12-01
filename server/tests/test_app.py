"""End-to-end tests: the real HTTP server on an ephemeral port, drawing to files."""

from __future__ import annotations

import gzip
import http.client
import json
import socket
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
        {"frames": [], "interval_s": 2},
        {"frames": [], "interval_s": 0},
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
    status, body = server.json("PUT", "/api/playlist", {"frames": [], "interval_s": 3})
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
    # Only the header is sent: the server must refuse on Content-Length alone. (Sending
    # the megabyte races the server's early 413-and-close into a client EPIPE.)
    request = (
        f"PUT /api/frames/big HTTP/1.1\r\nHost: x\r\nAuthorization: Bearer {TOKEN}\r\n"
        f"Content-Length: {1024 * 1024 + 1}\r\n\r\n"
    ).encode()
    status_line, headers, body = raw(server, request)
    assert " 413 " in status_line
    assert headers.get("connection") == "close"
    assert "error" in json.loads(body)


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


def raw(server: Server, request: bytes) -> tuple[str, dict[str, str], bytes]:
    """Send bytes as is; return the status line, headers and body of the first response."""
    with socket.create_connection(("127.0.0.1", server.port), timeout=10) as sock:
        sock.sendall(request)
        data = b""
        while b"\r\n\r\n" not in data:
            chunk = sock.recv(65536)
            if not chunk:
                break
            data += chunk
        head, _, body = data.partition(b"\r\n\r\n")
        lines = head.decode("latin-1").split("\r\n")
        headers = {}
        for line in lines[1:]:
            name, _, value = line.partition(":")
            headers[name.strip().lower()] = value.strip()
        length = int(headers.get("content-length", "0"))
        while len(body) < length:
            chunk = sock.recv(65536)
            if not chunk:
                break
            body += chunk
        return lines[0], headers, body


@pytest.mark.parametrize("method", ["PATCH", "OPTIONS", "TRACE"])
def test_unknown_methods_get_json_405(server: Server, method: str) -> None:
    status, headers, data = server.request(method, "/api/status")
    assert status == 405
    assert headers["content-type"] == "application/json"
    assert headers["allow"] == "GET"
    assert "error" in json.loads(data)


def test_head_gets_405_without_body(server: Server) -> None:
    status, headers, data = server.request("HEAD", "/healthz", auth=False)
    assert status == 405
    assert data == b""
    assert headers["allow"] == "GET"


def test_unknown_method_on_unknown_path(server: Server) -> None:
    status, headers, data = server.request("PATCH", "/nope")
    assert status == 405
    assert "allow" not in headers
    assert "error" in json.loads(data)


def test_malformed_request_gets_json_error(server: Server) -> None:
    status_line, headers, body = raw(server, b"NOT A REAL REQUEST LINE AT ALL\r\n\r\n")
    assert " 400 " in status_line
    assert headers["content-type"] == "application/json"
    assert "error" in json.loads(body)


def test_unread_get_body_closes_the_connection(server: Server) -> None:
    request = (
        f"GET /api/status HTTP/1.1\r\nHost: x\r\nAuthorization: Bearer {TOKEN}\r\n"
        "Content-Length: 5\r\n\r\nXXXXX"
    ).encode()
    status_line, headers, _ = raw(server, request)
    assert " 200 " in status_line
    assert headers.get("connection") == "close"


def test_consumed_body_keeps_the_connection(server: Server) -> None:
    body = json.dumps({"frames": []}).encode()
    request = (
        f"PUT /api/playlist HTTP/1.1\r\nHost: x\r\nAuthorization: Bearer {TOKEN}\r\n"
        f"Content-Length: {len(body)}\r\n\r\n"
    ).encode() + body
    status_line, headers, _ = raw(server, request)
    assert " 200 " in status_line
    assert headers.get("connection") != "close"


def test_chunked_upload_is_refused_and_closes(server: Server) -> None:
    request = (
        f"PUT /api/frames/a HTTP/1.1\r\nHost: x\r\nAuthorization: Bearer {TOKEN}\r\n"
        "Transfer-Encoding: chunked\r\nContent-Length: 5\r\n\r\n5\r\nXXXXX\r\n0\r\n\r\n"
    ).encode()
    status_line, headers, body = raw(server, request)
    assert " 411 " in status_line
    assert headers.get("connection") == "close"
    assert "error" in json.loads(body)


def test_any_transfer_encoding_closes(server: Server) -> None:
    request = (
        f"GET /api/status HTTP/1.1\r\nHost: x\r\nAuthorization: Bearer {TOKEN}\r\n"
        "Transfer-Encoding: chunked\r\n\r\n0\r\n\r\n"
    ).encode()
    _, headers, _ = raw(server, request)
    assert headers.get("connection") == "close"


def test_rejected_upload_with_body_closes(server: Server) -> None:
    # No token: the 401 is sent before the body is read.
    request = b"PUT /api/frames/a HTTP/1.1\r\nHost: x\r\nContent-Length: 4\r\n\r\nXXXX"
    status_line, headers, _ = raw(server, request)
    assert " 401 " in status_line
    assert headers.get("connection") == "close"


def test_idle_connections_time_out(tmp_path: Path) -> None:
    store = FrameStore(tmp_path / "data", SIZE)
    panel = FilePanel(tmp_path / "out", WIDTH, HEIGHT)
    context = AppContext(store, Rotator(panel, store), panel, TOKEN, "epd7in5_V2")
    httpd = make_server(context, "127.0.0.1", 0)
    try:
        assert httpd.RequestHandlerClass.timeout == 30
    finally:
        httpd.server_close()
