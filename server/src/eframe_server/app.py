"""The HTTP API. See docs/frame-api.md for the contract the Android app relies on."""

from __future__ import annotations

import hmac
import json
import logging
import re
from collections.abc import Callable
from dataclasses import dataclass
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import unquote, urlsplit

from . import __version__
from .panel import Panel
from .rotator import Rotator
from .store import (
    FrameFormatError,
    FrameStore,
    InvalidFrameIdError,
    Playlist,
    StoreFullError,
    decode_frame,
    validate_frame_id,
)

logger = logging.getLogger(__name__)

MAX_BODY = 1024 * 1024
MIN_INTERVAL_S = 30
MAX_INTERVAL_S = 86_400
_FRAME_PATH = re.compile(r"^/api/frames/([^/]+)$")


class ApiError(Exception):
    """An error that becomes a JSON ``{"error": ...}`` response."""

    def __init__(self, status: HTTPStatus, message: str, allow: str | None = None) -> None:
        super().__init__(message)
        self.status = status
        self.message = message
        self.allow = allow


@dataclass(frozen=True)
class AppContext:
    store: FrameStore
    rotator: Rotator
    panel: Panel
    token: str
    model: str


@dataclass(frozen=True)
class Reply:
    status: HTTPStatus
    body: Any = None


def status_payload(context: AppContext) -> dict[str, Any]:
    state = context.rotator.status()
    return {
        "version": __version__,
        "panel": context.model,
        "backend": context.panel.name,
        "width": context.panel.width,
        "height": context.panel.height,
        "frame_count": context.store.count(),
        "playlist": {
            "frames": list(state.playlist.frames),
            "interval_s": state.playlist.interval_s,
            "shuffle": state.playlist.shuffle,
        },
        "current": state.current,
        "shown_at": state.shown_at.isoformat() if state.shown_at else None,
        "last_error": state.last_error,
    }


def parse_playlist(raw: Any) -> tuple[Playlist, bool]:
    """Validate a ``PUT /api/playlist`` body; returns the playlist and the prune flag."""
    if not isinstance(raw, dict) or not isinstance(raw.get("frames"), list):
        raise ApiError(HTTPStatus.BAD_REQUEST, '"frames" must be a list of frame ids')
    frames = raw["frames"]
    if not all(isinstance(name, str) for name in frames):
        raise ApiError(HTTPStatus.BAD_REQUEST, '"frames" must contain strings')
    try:
        frames = [validate_frame_id(name) for name in frames]
    except InvalidFrameIdError as error:
        raise ApiError(HTTPStatus.BAD_REQUEST, str(error)) from None
    interval = raw.get("interval_s", 300)
    if type(interval) is not int or not MIN_INTERVAL_S <= interval <= MAX_INTERVAL_S:
        raise ApiError(
            HTTPStatus.BAD_REQUEST,
            f'"interval_s" must be a whole number from {MIN_INTERVAL_S} to {MAX_INTERVAL_S}',
        )
    shuffle = raw.get("shuffle", False)
    prune = raw.get("prune", False)
    if not isinstance(shuffle, bool) or not isinstance(prune, bool):
        raise ApiError(HTTPStatus.BAD_REQUEST, '"shuffle" and "prune" must be true or false')
    return Playlist(tuple(frames), interval, shuffle), prune


class Api:
    """Request handling independent of the socket plumbing."""

    def __init__(self, context: AppContext) -> None:
        self.ctx = context

    def authorised(self, header: str | None) -> bool:
        scheme, _, token = (header or "").partition(" ")
        if scheme.lower() != "bearer" or not token:
            return False
        return hmac.compare_digest(token.strip().encode(), self.ctx.token.encode())

    def route(self, method: str, path: str) -> Callable[..., Reply]:
        routes: dict[str, dict[str, Callable[..., Reply]]] = {
            "/healthz": {"GET": self.healthz},
            "/api/status": {"GET": self.status},
            "/api/frames": {"GET": self.list_frames},
            "/api/playlist": {"PUT": self.put_playlist},
            "/api/next": {"POST": self.next},
        }
        handlers = routes.get(path)
        if handlers is None and _FRAME_PATH.match(path):
            handlers = {"PUT": self.put_frame, "DELETE": self.delete_frame}
        if handlers is None:
            raise ApiError(HTTPStatus.NOT_FOUND, f"no such endpoint: {path}")
        if method not in handlers:
            allow = ", ".join(sorted(handlers))
            raise ApiError(HTTPStatus.METHOD_NOT_ALLOWED, f"use {allow} for {path}", allow)
        return handlers[method]

    def healthz(self, **_: Any) -> Reply:
        return Reply(HTTPStatus.OK, {"ok": True})

    def status(self, **_: Any) -> Reply:
        return Reply(HTTPStatus.OK, status_payload(self.ctx))

    def list_frames(self, **_: Any) -> Reply:
        return Reply(HTTPStatus.OK, {"frames": self.ctx.store.ids()})

    def put_frame(self, path: str, body: bytes, encoding: str | None, **_: Any) -> Reply:
        frame_id = _frame_id(path)
        try:
            data = decode_frame(body, encoding, self.ctx.store.frame_size)
            created = self.ctx.store.put(frame_id, data)
        except FrameFormatError as error:
            raise ApiError(HTTPStatus.BAD_REQUEST, str(error)) from None
        except StoreFullError as error:
            raise ApiError(HTTPStatus.INSUFFICIENT_STORAGE, str(error)) from None
        return Reply(HTTPStatus.CREATED if created else HTTPStatus.OK, {"id": frame_id})

    def delete_frame(self, path: str, **_: Any) -> Reply:
        frame_id = _frame_id(path)
        if not self.ctx.store.delete(frame_id):
            raise ApiError(HTTPStatus.NOT_FOUND, f"no frame {frame_id!r}")
        self.ctx.rotator.forget(frame_id)
        return Reply(HTTPStatus.NO_CONTENT)

    def put_playlist(self, body: bytes, **_: Any) -> Reply:
        try:
            raw = json.loads(body or b"null")
        except (ValueError, UnicodeDecodeError) as error:
            raise ApiError(HTTPStatus.BAD_REQUEST, f"malformed JSON: {error}") from None
        playlist, prune = parse_playlist(raw)
        missing = sorted({name for name in playlist.frames if not self.ctx.store.exists(name)})
        if missing:
            raise ApiError(HTTPStatus.BAD_REQUEST, f"unknown frames: {', '.join(missing)}")
        self.ctx.rotator.set_playlist(playlist)
        if prune:
            self.ctx.store.prune(playlist.frames)
        return Reply(HTTPStatus.OK, status_payload(self.ctx))

    def next(self, **_: Any) -> Reply:
        self.ctx.rotator.next()
        return Reply(HTTPStatus.OK, status_payload(self.ctx))


def _frame_id(path: str) -> str:
    match = _FRAME_PATH.match(path)
    frame_id = unquote(match.group(1)) if match else ""
    try:
        return validate_frame_id(frame_id)
    except InvalidFrameIdError as error:
        raise ApiError(HTTPStatus.BAD_REQUEST, str(error)) from None


class Handler(BaseHTTPRequestHandler):
    """Socket plumbing: auth, body limits, JSON replies."""

    protocol_version = "HTTP/1.1"
    server_version = f"eframe/{__version__}"
    api: Api  # set on the subclass made by make_server

    def do_GET(self) -> None:  # noqa: N802 - http.server naming
        self._handle("GET")

    def do_PUT(self) -> None:  # noqa: N802
        self._handle("PUT")

    def do_POST(self) -> None:  # noqa: N802
        self._handle("POST")

    def do_DELETE(self) -> None:  # noqa: N802
        self._handle("DELETE")

    def _handle(self, method: str) -> None:
        path = urlsplit(self.path).path
        has_body = method in ("PUT", "POST")
        try:
            if path.startswith("/api/") and not self.api.authorised(
                self.headers.get("Authorization")
            ):
                raise ApiError(HTTPStatus.UNAUTHORIZED, "missing or wrong API token")
            handler = self.api.route(method, path)
            body = self._read_body() if has_body else b""
            has_body = False  # consumed
            reply = handler(path=path, body=body, encoding=self.headers.get("Content-Encoding"))
        except ApiError as error:
            if has_body and self.headers.get("Content-Length") not in (None, "0"):
                self.close_connection = True  # an unread body must not be parsed as a request
            self._send(error.status, {"error": error.message}, allow=error.allow)
            return
        except Exception:  # noqa: BLE001 - never leak a traceback to the client
            logger.exception("%s %s failed", method, path)
            self._send(HTTPStatus.INTERNAL_SERVER_ERROR, {"error": "internal error"})
            return
        self._send(reply.status, reply.body)

    def _read_body(self) -> bytes:
        length_header = self.headers.get("Content-Length")
        if length_header is None:
            self.close_connection = True
            raise ApiError(HTTPStatus.LENGTH_REQUIRED, "Content-Length is required")
        try:
            length = int(length_header)
        except ValueError:
            self.close_connection = True
            raise ApiError(HTTPStatus.BAD_REQUEST, "invalid Content-Length") from None
        if length < 0 or length > MAX_BODY:
            self.close_connection = True  # the unread body must not be parsed as a request
            raise ApiError(HTTPStatus.REQUEST_ENTITY_TOO_LARGE, f"body over {MAX_BODY} bytes")
        return self.rfile.read(length)

    def _send(self, status: HTTPStatus, body: Any, allow: str | None = None) -> None:
        payload = b"" if body is None else json.dumps(body).encode()
        self.send_response(status)
        if allow:
            self.send_header("Allow", allow)
        if body is not None:
            self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(payload)))
        if self.close_connection:
            self.send_header("Connection", "close")
        self.end_headers()
        if payload and self.command != "HEAD":
            self.wfile.write(payload)

    def log_message(self, format: str, *args: Any) -> None:  # noqa: A002 - base signature
        logger.debug("%s %s", self.address_string(), format % args)


def make_server(context: AppContext, host: str, port: int) -> ThreadingHTTPServer:
    handler = type("BoundHandler", (Handler,), {"api": Api(context)})
    server = ThreadingHTTPServer((host, port), handler)
    server.daemon_threads = True
    return server
