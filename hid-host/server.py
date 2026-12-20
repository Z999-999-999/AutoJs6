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
``X-Auth-Token`` header.  Commands run one at a time on a single worker
thread (HID is a serial resource); ``stopAll`` bypasses the queue, cancels
queued/running work, and is ACKed immediately.  When a client disconnects,
stopAll is triggered so no finger/key stays stuck down.
"""

from __future__ import annotations

import base64
import hashlib
import hmac
import json
import queue
import socket
import socketserver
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


class HidWebSocketServer(socketserver.ThreadingTCPServer):
    daemon_threads = True
    allow_reuse_address = True

    def __init__(self, address, executor: CommandExecutor,
                 token: Optional[str] = None,
                 heartbeat_interval: float = 20.0,
                 heartbeat_timeout: float = 60.0):
        self.executor = executor
        self.token = token or None
        self.heartbeat_interval = heartbeat_interval
        self.heartbeat_timeout = heartbeat_timeout
        self._queue = queue.Queue()
        self._worker = threading.Thread(target=self._work, daemon=True,
                                        name="hid-worker")
        super().__init__(address, _Handler)
        self._worker.start()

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
        if "x-auth-token" in headers:
            candidates.append(headers["x-auth-token"])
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
                        pass  # heartbeat reply; _last_seen already updated
                    elif opcode == OP_CLOSE:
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
            self.server.on_client_disconnect()

    def _on_message(self, payload: bytes) -> None:
        try:
            text = payload.decode("utf-8")
        except UnicodeDecodeError:
            self.send_json(make_ack(None, False, error="message is not UTF-8"))
            return
        # Application-level heartbeat, handy for clients without WS ping.
        if text.strip() == "ping":
            self.send_json({"type": "pong"})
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
          token: Optional[str] = None, **kwargs) -> HidWebSocketServer:
    """Create (but do not block on) a server; call serve_forever() on it."""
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
