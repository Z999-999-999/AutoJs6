"""WebSocket server exposing the HID executor to the phone script.

Standard-library implementation of the minimal RFC 6455 subset needed here:
HTTP Upgrade handshake, text frames (with fragmentation reassembly),
ping/pong heartbeat, close.  The optional ``websockets`` package is *not*
required; if it is installed it is still not used, so behaviour is identical
everywhere.  (``requirements.txt`` lists it only as an optional alternative
for future work.)

Protocol: client sends one JSON command per text frame (see commands.py),
server replies one JSON ACK per command: ``{"id": ..., "ok": true/false}``.

Auth: if a token is configured the client must present it as
``?token=...`` in the URL, an ``Authorization: Bearer ...`` header, or an
``X-Auth-Token`` / ``X-HID-Token`` header (the Android client sends
the latter; never put the token in the URL outside loopback testing).
Transport security: pass an ``ssl_context`` (see
``make_server_ssl_context``) for wss://.  ``serve()`` refuses a
non-loopback bind without both a token and TLS unless the caller
explicitly passes ``allow_insecure=True`` (trusted LAN only: a
plaintext ws:// token can be sniffed by anyone on the path, and
whoever connects can control the phone).  Commands run one at a
time on a single worker
thread (HID is a serial resource); ``stopAll`` bypasses the queue, cancels
queued/running work, and is ACKed immediately.  When a client disconnects,
stopAll is triggered so no finger/key stays stuck down.
"""

from __future__ import annotations

import base64
import hashlib
import hmac
import ipaddress
import json
import queue
import socket
import socketserver
import ssl
import struct
import threading
import time
from typing import Optional
from urllib.parse import parse_qs, urlsplit

from commands import CommandError, CommandExecutor, make_ack

_WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
OP_CONT, OP_TEXT, OP_BINARY, OP_CLOSE, OP_PING, OP_PONG = 0, 1, 2, 8, 9, 10
MAX_FRAME_PAYLOAD = 1 << 20  # 1 MiB; commands are tiny


# --------------------------------------------------------------------------
# Frame codec (pure helpers, unit-tested)
# --------------------------------------------------------------------------

def websocket_accept_key(client_key: str) -> str:
    digest = hashlib.sha1((client_key + _WS_GUID).encode("ascii")).digest()
    return base64.b64encode(digest).decode("ascii")


def encode_frame(payload: bytes, opcode: int = OP_TEXT,
                 mask_key: Optional[bytes] = None) -> bytes:
    """Encode one FIN frame.  Server frames are unmasked; a client must
    pass a 4-byte ``mask_key`` (used by cli.py's minimal client)."""
    if isinstance(payload, str):
        payload = payload.encode("utf-8")
    header = bytearray([0x80 | opcode])
    mask_bit = 0x80 if mask_key else 0
    length = len(payload)
    if length < 126:
        header.append(mask_bit | length)
    elif length <= 0xFFFF:
        header.append(mask_bit | 126)
        header += struct.pack(">H", length)
    else:
        header.append(mask_bit | 127)
        header += struct.pack(">Q", length)
    if mask_key:
        if len(mask_key) != 4:
            raise ValueError("mask_key must be 4 bytes")
        header += mask_key
        payload = bytes(b ^ mask_key[i % 4] for i, b in enumerate(payload))
    return bytes(header) + payload


def decode_frame_header(data: bytes):
    """Parse a frame header from ``data``.

    Returns ``(fin, opcode, masked, payload_len, header_len)`` or ``None``
    if more bytes are needed.  Raises ValueError on protocol violations.
    """
    if len(data) < 2:
        return None
    b0, b1 = data[0], data[1]
    fin = bool(b0 & 0x80)
    opcode = b0 & 0x0F
    masked = bool(b1 & 0x80)
    length = b1 & 0x7F
    offset = 2
    if length == 126:
        if len(data) < offset + 2:
            return None
        length = struct.unpack(">H", data[offset:offset + 2])[0]
        offset += 2
    elif length == 127:
        if len(data) < offset + 8:
            return None
        length = struct.unpack(">Q", data[offset:offset + 8])[0]
        offset += 8
    if length > MAX_FRAME_PAYLOAD:
        raise ValueError("frame payload too large: %d" % length)
    if masked:
        offset += 4
    if len(data) < offset:
        return None
    return fin, opcode, masked, length, offset


def unmask_payload(payload: bytes, mask_key: bytes) -> bytes:
    return bytes(b ^ mask_key[i % 4] for i, b in enumerate(payload))


# --------------------------------------------------------------------------
# Server
# --------------------------------------------------------------------------

class _Job:
    __slots__ = ("command", "generation", "reply")

    def __init__(self, command, generation, reply):
        self.command = command
        self.generation = generation
        self.reply = reply  # callable(dict) -> None, sends the ACK


# --------------------------------------------------------------------------
# Transport security
# --------------------------------------------------------------------------

def is_loopback_host(host: str) -> bool:
    """True only for hosts reachable solely from this machine."""
    if not host:
        return False
    if host.lower() in ("localhost",):
        return True
    try:
        return ipaddress.ip_address(host).is_loopback
    except ValueError:
        return False


def make_server_ssl_context(certfile: str, keyfile: str) -> ssl.SSLContext:
    """TLS server context (TLS >= 1.2) for wss:// serving.

    The Android client verifies against the system trust store, so a
    self-signed certificate will be rejected on the phone; use a real
    certificate (or a TLS reverse proxy / VPN) for remote use.
    """
    if not certfile or not keyfile:
        raise ValueError("both a TLS certificate and key file are required")
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    context.load_cert_chain(certfile=certfile, keyfile=keyfile)
    return context


def validate_bind_security(host: str, token_value, ssl_context,
                           allow_insecure: bool = False) -> None:
    """Refuse to expose phone control on a network without token + TLS.

    Loopback binds (local testing) and an explicit ``allow_insecure``
    opt-in (trusted LAN) are the only exceptions.
    """
    if allow_insecure or is_loopback_host(host):
        return
    if not token_value:
        raise ValueError(
            "refusing to serve HID on non-loopback host %r without an "
            "auth token; set a token, bind 127.0.0.1, or pass "
            "allow_insecure=True on a trusted LAN only" % host)
    if ssl_context is None:
        raise ValueError(
            "refusing plaintext ws:// HID on non-loopback host %r: the "
            "token and commands would be sniffable; provide TLS "
            "(wss://), use a VPN/reverse proxy, or pass "
            "allow_insecure=True on a trusted LAN only" % host)


class HidWebSocketServer(socketserver.ThreadingTCPServer):
    daemon_threads = True
    allow_reuse_address = True

    def __init__(self, address, executor: CommandExecutor,
                 token: Optional[str] = None,
                 heartbeat_interval: float = 20.0,
                 heartbeat_timeout: float = 60.0,
                 ssl_context: Optional[ssl.SSLContext] = None,
                 on_client_event=None, router=None):
        self.executor = executor
        self.token = token or None
        self.heartbeat_interval = heartbeat_interval
        self.heartbeat_timeout = heartbeat_timeout
        self.ssl_context = ssl_context
        # Optional callback(event, peer, reason) for backend panel
        # channel visibility: connected / disconnected.
        self.on_client_event = on_client_event
        # Optional multi-device router (panel built-in WS): object with
        # ws_connected(peer), ws_message(peer, text, reply) and
        # ws_disconnected(peer, reason).  When set, commands route
        # per phone identity instead of the single executor queue.
        self.router = router
        self._queue = queue.Queue()
        self._worker = threading.Thread(target=self._work, daemon=True,
                                        name="hid-worker")
        super().__init__(address, _Handler)
        self._worker.start()


    def finish_request(self, request, client_address):
        # Wrap in the worker thread: a failed TLS handshake (plain ws
        # client, scanner, ...) must not kill the accept loop.
        if self.ssl_context is not None:
            try:
                request = self.ssl_context.wrap_socket(
                    request, server_side=True)
            except (ssl.SSLError, OSError):
                try:
                    request.close()
                except OSError:
                    pass
                return
        super().finish_request(request, client_address)

    # -- command queue ---------------------------------------------------
    def submit(self, command, reply) -> None:
        """Queue a command, or run stopAll immediately out of band."""
        if command.type == "stopAll":
            dropped = self._drain_queue()
            info = self.executor.stop_all()
            info["droppedQueued"] = dropped
            reply(make_ack(command.id, True, result=info))
            return
        self._queue.put(_Job(command, self.executor.state.generation, reply))

    def _drain_queue(self) -> int:
        dropped = 0
        while True:
            try:
                job = self._queue.get_nowait()
            except queue.Empty:
                return dropped
            dropped += 1
            try:
                job.reply(make_ack(job.command.id, False,
                                   error="cancelled by stopAll"))
            finally:
                self._queue.task_done()

    def _work(self) -> None:
        while True:
            job = self._queue.get()
            try:
                if job is None:  # shutdown sentinel
                    return
                try:
                    result = self.executor.execute(job.command, job.generation)
                    job.reply(make_ack(job.command.id, True, result=result))
                except CommandError as exc:
                    job.reply(make_ack(job.command.id, False, error=str(exc)))
                except Exception as exc:  # device/USB errors etc.
                    job.reply(make_ack(job.command.id, False,
                                       error="execution failed: %s" % exc))
            finally:
                self._queue.task_done()

    def on_client_disconnect(self) -> None:
        """A dropped client must never leave a finger/key held down."""
        self._drain_queue()
        self.executor.stop_all()

    def shutdown(self) -> None:
        super().shutdown()
        self._queue.put(None)


class _Handler(socketserver.BaseRequestHandler):
    def setup(self):
        self._send_lock = threading.Lock()
        self._last_seen = time.monotonic()
        self._alive = True
        self._close_reason = "ws client closed"

    # -- sending -----------------------------------------------------------
    def _send_frame(self, payload: bytes, opcode: int = OP_TEXT) -> bool:
        try:
            with self._send_lock:
                self.request.sendall(encode_frame(payload, opcode))
            return True
        except OSError:
            return False

    def send_json(self, obj: dict) -> None:
        self._send_frame(json.dumps(obj).encode("utf-8"), OP_TEXT)

    # -- handshake -----------------------------------------------------------
    def _read_http_headers(self):
        data = b""
        self.request.settimeout(10)
        while b"\r\n\r\n" not in data:
            chunk = self.request.recv(4096)
            if not chunk:
                return None, {}
            data += chunk
            if len(data) > 65536:
                return None, {}
        head = data.split(b"\r\n\r\n", 1)[0].decode("iso-8859-1")
        lines = head.split("\r\n")
        request_line = lines[0] if lines else ""
        headers = {}
        for line in lines[1:]:
            if ":" in line:
                name, value = line.split(":", 1)
                headers[name.strip().lower()] = value.strip()
        return request_line, headers

    def _authorized(self, request_line: str, headers: dict) -> bool:
        token = self.server.token
        if not token:
            return True
        candidates = []
        parts = request_line.split(" ")
        if len(parts) >= 2:
            query = parse_qs(urlsplit(parts[1]).query)
            candidates += query.get("token", [])
        auth = headers.get("authorization", "")
        if auth.lower().startswith("bearer "):
            candidates.append(auth[7:].strip())
        for name in ("x-auth-token", "x-hid-token"):
            if name in headers:
                candidates.append(headers[name])
        return any(hmac.compare_digest(c, token) for c in candidates)

    def _handshake(self) -> bool:
        request_line, headers = self._read_http_headers()
        if request_line is None:
            return False
        key = headers.get("sec-websocket-key")
        if not key or "websocket" not in headers.get("upgrade", "").lower():
            self.request.sendall(b"HTTP/1.1 400 Bad Request\r\n\r\n")
            return False
        if not self._authorized(request_line, headers):
            self.request.sendall(b"HTTP/1.1 401 Unauthorized\r\n\r\n")
            return False
        response = (
            "HTTP/1.1 101 Switching Protocols\r\n"
            "Upgrade: websocket\r\n"
            "Connection: Upgrade\r\n"
            "Sec-WebSocket-Accept: %s\r\n\r\n" % websocket_accept_key(key))
        self.request.sendall(response.encode("ascii"))
        return True

    # -- heartbeat -----------------------------------------------------------
    def _heartbeat(self):
        interval = self.server.heartbeat_interval
        timeout = self.server.heartbeat_timeout
        while self._alive:
            time.sleep(interval)
            if not self._alive:
                return
            if time.monotonic() - self._last_seen > timeout:
                self._close_reason = "heartbeat timeout"
                try:
                    self.request.shutdown(socket.SHUT_RDWR)
                except OSError:
                    pass
                return
            if not self._send_frame(b"hb", OP_PING):
                return

    # -- main loop -----------------------------------------------------------
    def handle(self):
        if not self._handshake():
            return
        peer = "%s:%s" % self.client_address[:2]
        router = getattr(self.server, "router", None)
        if router is not None:
            try:
                router.ws_connected(peer)
            except Exception:
                pass
        self._notify("connected")
        self.request.settimeout(None)
        threading.Thread(target=self._heartbeat, daemon=True).start()
        buffer = b""
        fragments = bytearray()
        fragment_opcode = None
        try:
            while True:
                chunk = self.request.recv(65536)
                if not chunk:
                    break
                self._last_seen = time.monotonic()
                buffer += chunk
                while True:
                    parsed = decode_frame_header(buffer)
                    if parsed is None:
                        break
                    fin, opcode, masked, length, header_len = parsed
                    if len(buffer) < header_len + length:
                        break
                    payload = buffer[header_len:header_len + length]
                    if masked:
                        payload = unmask_payload(
                            payload, buffer[header_len - 4:header_len])
                    buffer = buffer[header_len + length:]
                    if opcode == OP_PING:
                        self._send_frame(payload, OP_PONG)
                    elif opcode == OP_PONG:
                        router = getattr(self.server, "router", None)
                        if router is not None:
                            try:
                                router.ws_seen(
                                    "%s:%s" % self.client_address[:2])
                            except Exception:
                                pass
                    elif opcode == OP_CLOSE:
                        self._close_reason = "ws client closed"
                        self._send_frame(b"", OP_CLOSE)
                        return
                    elif opcode in (OP_TEXT, OP_BINARY, OP_CONT):
                        if opcode != OP_CONT:
                            fragment_opcode = opcode
                            fragments = bytearray(payload)
                        else:
                            fragments += payload
                        if fin:
                            self._on_message(bytes(fragments))
                            fragments = bytearray()
                            fragment_opcode = None
                    # unknown opcodes are ignored
        except (OSError, ValueError):
            pass
        finally:
            self._alive = False
            self._notify("disconnected", self._close_reason)
            if router is not None:
                try:
                    router.ws_disconnected(peer, self._close_reason)
                except Exception:
                    pass
            else:
                self.server.on_client_disconnect()

    def _notify(self, event, reason=None):
        callback = getattr(self.server, "on_client_event", None)
        if callback is not None:
            try:
                callback(event, "%s:%s" % self.client_address[:2], reason)
            except Exception:
                pass  # reporting must never break the WS session

    def _on_message(self, payload: bytes) -> None:
        try:
            text = payload.decode("utf-8")
        except UnicodeDecodeError:
            self.send_json(make_ack(None, False, error="message is not UTF-8"))
            return
        # Application-level heartbeat, handy for clients without WS ping.
        if text.strip() == "ping":
            self.send_json({"type": "pong"})
            if getattr(self.server, "router", None) is not None:
                try:
                    self.server.router.ws_seen(
                        "%s:%s" % self.client_address[:2])
                except Exception:
                    pass
            return
        router = getattr(self.server, "router", None)
        if router is not None:
            router.ws_message(
                "%s:%s" % self.client_address[:2], text, self.send_json)
            return
        try:
            command = self.server.executor.parse(text)
        except CommandError as exc:
            cmd_id = None
            try:
                cmd_id = json.loads(text).get("id")
            except Exception:
                pass
            self.send_json(make_ack(cmd_id, False, error=str(exc)))
            return
        self.server.submit(command, self.send_json)


def serve(host: str, port: int, executor: CommandExecutor,
          token: Optional[str] = None, allow_insecure: bool = False,
          **kwargs) -> HidWebSocketServer:
    """Create (but do not block on) a server; call serve_forever() on it.

    Non-loopback binds require a token plus ``ssl_context=...`` in
    kwargs unless ``allow_insecure=True`` (see validate_bind_security).
    """
    validate_bind_security(host, token, kwargs.get("ssl_context"),
                           allow_insecure=allow_insecure)
    return HidWebSocketServer((host, port), executor, token=token, **kwargs)

def check_websockets_available() -> bool:
    """True if the optional ``websockets`` package happens to be installed.

    Not required: this module implements the needed RFC 6455 subset with
    the standard library.  Kept as a clear, non-fatal capability probe.
    """
    try:
        import websockets  # noqa: F401
        return True
    except ImportError:
        return False
