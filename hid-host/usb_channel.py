"""USB direct command channel: NDJSON over the AOA accessory bulk stream.

This is the wired twin of the WebSocket server in ``server.py``.  The phone
script (``UsbHidTransport`` in modules/feature-hid) writes one JSON command
per line to the accessory stream; this module reads lines, feeds the *same*
``CommandExecutor`` the WebSocket path uses, and writes one JSON ACK per
line back.  Protocol, validation, coordinate conversion and stopAll
semantics are therefore identical on both transports -- only the framing
differs (NDJSON here, RFC 6455 text frames there).

Safety: when the channel ends (cable pulled, phone left accessory mode,
stream error) ``executor.stop_all()`` runs so no finger/key stays down,
mirroring the WebSocket disconnect behaviour.  ``stopAll`` commands bypass
nothing here because execution is synchronous per line: a stopAll line is
only read after the previous command finished, exactly like a queued
WebSocket command that arrives after a long swipe.  (The WebSocket server
additionally preempts queued work; on USB the script side is the only
client and its calls are already serialized by ACK waits.)

The channel object only needs ``read(size) -> bytes`` (b"" on EOF),
``write(bytes)`` and ``close()``; ``aoa_hid.AoaDevice.open_bulk_channel``
provides the real pyusb one, tests use an in-memory fake.
"""

from __future__ import annotations

import json
from typing import Callable, List, Optional

from commands import CommandError, CommandExecutor, make_ack

MAX_LINE_BYTES = 64 * 1024
READ_SIZE = 4096


class NdjsonDecoder:
    """Reassemble NDJSON lines from arbitrary bulk-transfer chunks."""

    def __init__(self, max_line_bytes: int = MAX_LINE_BYTES):
        self.max_line_bytes = max_line_bytes
        self._buffer = bytearray()

    def feed(self, chunk: bytes) -> List[str]:
        lines = []
        for byte in chunk:
            if byte == 0x0A:  # \n
                raw = bytes(self._buffer)
                self._buffer.clear()
                line = raw.decode("utf-8", errors="replace").rstrip("\r")
                if line.strip():
                    lines.append(line)
            else:
                self._buffer.append(byte)
                if len(self._buffer) > self.max_line_bytes:
                    self._buffer.clear()
                    raise ValueError(
                        "NDJSON line exceeds %d bytes without a newline"
                        % self.max_line_bytes)
        return lines


def encode_message(obj: dict) -> bytes:
    return (json.dumps(obj, ensure_ascii=False, separators=(",", ":"))
            + "\n").encode("utf-8")


def handle_line(executor: CommandExecutor, line: str) -> dict:
    """One command line -> ACK dict.  Never raises for bad input."""
    cmd_id = None
    try:
        raw = json.loads(line)
        if isinstance(raw, dict):
            cmd_id = raw.get("id")
        command = executor.parse(raw)
        result = executor.execute(command)
        return make_ack(command.id, True, result=result)
    except CommandError as exc:
        return make_ack(cmd_id, False, error=str(exc))
    except (ValueError, UnicodeDecodeError) as exc:
        return make_ack(cmd_id, False, error="invalid JSON: %s" % exc)
    except Exception as exc:  # device/USB failure while executing
        return make_ack(cmd_id, False, error="HID_EXECUTE_FAILED: %s" % exc)


def serve_usb_channel(channel, executor: CommandExecutor,
                      log: Optional[Callable[[str], None]] = None) -> int:
    """Serve commands until EOF/error; returns lines handled.

    Always stopAll on exit.  The caller owns ``channel`` closing and the
    device lifecycle (HID registration), same split as ``server.serve``.
    """
    decoder = NdjsonDecoder()
    handled = 0
    try:
        while True:
            chunk = channel.read(READ_SIZE)
            if not chunk:
                break
            try:
                lines = decoder.feed(chunk)
            except ValueError as exc:
                if log:
                    log("usb channel protocol error: %s" % exc)
                break
            for line in lines:
                ack = handle_line(executor, line)
                handled += 1
                channel.write(encode_message(ack))
    finally:
        # Cable pulled / stream died / protocol error: release everything.
        try:
            executor.stop_all()
        except Exception:
            pass
    return handled
