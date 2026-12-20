#!/usr/bin/env python3
"""Local CLI / socket entry point for the HID host.

Examples (dry-run needs no phone and no extra packages)::

    python3 cli.py serve --dry-run --port 8765 --token SECRET \
        --screen-width 1080 --screen-height 2400
    python3 cli.py click --x 540 --y 1200 --token SECRET
    python3 cli.py swipe --x1 540 --y1 1800 --x2 540 --y2 600 --token SECRET
    python3 cli.py key --key enter --token SECRET
    python3 cli.py stop-all --token SECRET
    python3 cli.py raw --json '{"id":"1","type":"click","x":10,"y":20}' --token SECRET
    python3 cli.py click --x 540 --y 1200 --dry-run   # print only, no server

Real-device serving (needs pyusb + udev rules, see README.md)::

    python3 cli.py serve --port 8765 --token SECRET \
        --screen-width 1080 --screen-height 2400
    # phone not yet in accessory mode:
    python3 cli.py serve --usb-vid 0x2717 --usb-pid 0xff40 ...   # switch first
"""

from __future__ import annotations

import argparse
import base64
import json
import os
import socket
import sys
import time
import uuid

from aoa_hid import AoaDevice, AoaError, RecordingDevice
from commands import CommandExecutor
from server import decode_frame_header, encode_frame, serve, unmask_payload


# --------------------------------------------------------------------------
# Minimal WebSocket client (standard library only)
# --------------------------------------------------------------------------

class WsClient:
    def __init__(self, host: str, port: int, token: str = None,
                 path: str = "/", timeout: float = 15.0):
        self.sock = socket.create_connection((host, port), timeout=timeout)
        key = base64.b64encode(os.urandom(16)).decode("ascii")
        if token:
            sep = "&" if "?" in path else "?"
            path = "%s%stoken=%s" % (path, sep, token)
        request = (
            "GET %s HTTP/1.1\r\nHost: %s:%d\r\nUpgrade: websocket\r\n"
            "Connection: Upgrade\r\nSec-WebSocket-Key: %s\r\n"
            "Sec-WebSocket-Version: 13\r\n\r\n" % (path, host, port, key))
        self.sock.sendall(request.encode("ascii"))
        data = b""
        while b"\r\n\r\n" not in data:
            chunk = self.sock.recv(4096)
            if not chunk:
                raise ConnectionError("server closed during handshake")
            data += chunk
        head, _, self._buffer = data.partition(b"\r\n\r\n")
        status = head.split(b"\r\n", 1)[0].decode("iso-8859-1")
        if "101" not in status:
            self.sock.close()
            raise ConnectionError("WebSocket handshake failed: %s" % status)

    def send_json(self, obj: dict) -> None:
        payload = json.dumps(obj).encode("utf-8")
        self.sock.sendall(encode_frame(payload, opcode=1,
                                       mask_key=os.urandom(4)))

    def recv_json(self) -> dict:
        while True:
            parsed = decode_frame_header(self._buffer)
            if parsed is not None:
                fin, opcode, masked, length, header_len = parsed
                if len(self._buffer) >= header_len + length:
                    payload = self._buffer[header_len:header_len + length]
                    if masked:
                        payload = unmask_payload(
                            payload, self._buffer[header_len - 4:header_len])
                    self._buffer = self._buffer[header_len + length:]
                    if opcode == 9:      # ping -> pong
                        self.sock.sendall(encode_frame(
                            payload, opcode=10, mask_key=os.urandom(4)))
                        continue
                    if opcode == 8:
                        raise ConnectionError("server closed the connection")
                    if opcode in (1, 2):
                        return json.loads(payload.decode("utf-8"))
                    continue
            chunk = self.sock.recv(65536)
            if not chunk:
                raise ConnectionError("server closed the connection")
            self._buffer += chunk

    def close(self) -> None:
        try:
            self.sock.sendall(encode_frame(b"", opcode=8,
                                           mask_key=os.urandom(4)))
        except OSError:
            pass
        self.sock.close()


# --------------------------------------------------------------------------
# Commands
# --------------------------------------------------------------------------

def _open_device(args):
    if args.dry_run:
        print("[dry-run] no USB device; HID reports will be printed")
        return RecordingDevice(echo=True)
    if args.usb_vid and args.usb_pid:
        print("switching %s:%s into accessory mode..." % (args.usb_vid, args.usb_pid))
        phone = AoaDevice.find_by_ids(int(args.usb_vid, 0), int(args.usb_pid, 0))
        phone.start_accessory()
        # Phone re-enumerates as 18d1:2d00/2d01; give it a moment.
        deadline = time.time() + 10
        while True:
            try:
                device = AoaDevice.find_accessory()
                break
            except AoaError:
                if time.time() > deadline:
                    raise
                time.sleep(0.5)
    else:
        device = AoaDevice.find_accessory()
    device.register_all()
    print("AOA HID registered: keyboard=1 mouse=2 touch=3")
    return device


def cmd_serve(args) -> int:
    try:
        device = _open_device(args)
    except AoaError as exc:
        print("error: %s" % exc, file=sys.stderr)
        return 1
    executor = CommandExecutor(device, default_screen_w=args.screen_width,
                               default_screen_h=args.screen_height)
    token = args.token or os.environ.get("HID_HOST_TOKEN")
    if not token:
        print("warning: no --token/HID_HOST_TOKEN set; anyone who can reach "
              "this port can control the phone", file=sys.stderr)
    server = serve(args.host, args.port, executor, token=token)
    print("hid-host listening on ws://%s:%d (Ctrl-C to stop)"
          % (args.host, args.port))
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\nstopping...")
    finally:
        executor.stop_all()
        server.shutdown()
        server.server_close()
        device.close()
    return 0


def _send_command(args, command: dict) -> int:
    command.setdefault("id", uuid.uuid4().hex[:8])
    if args.screen_width:
        command.setdefault("screenWidth", args.screen_width)
    if args.screen_height:
        command.setdefault("screenHeight", args.screen_height)
    if args.dry_run:
        # Validate + execute against the recording device, no server needed.
        executor = CommandExecutor(RecordingDevice(echo=True),
                                   default_screen_w=args.screen_width,
                                   default_screen_h=args.screen_height)
        try:
            result = executor.execute(executor.parse(command))
            print(json.dumps({"id": command["id"], "ok": True,
                              "result": result}, ensure_ascii=False))
            return 0
        except Exception as exc:
            print(json.dumps({"id": command["id"], "ok": False,
                              "error": str(exc)}, ensure_ascii=False))
            return 1
    token = args.token or os.environ.get("HID_HOST_TOKEN")
    try:
        client = WsClient(args.host, args.port, token=token)
    except (OSError, ConnectionError) as exc:
        print("error: cannot connect to ws://%s:%d: %s"
              % (args.host, args.port, exc), file=sys.stderr)
        return 1
    try:
        client.send_json(command)
        ack = client.recv_json()
        print(json.dumps(ack, ensure_ascii=False))
        return 0 if ack.get("ok") else 1
    finally:
        client.close()


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(prog="hid-host", description=__doc__)
    sub = parser.add_subparsers(dest="subcommand", required=True)

    def common(p, serve_only=False):
        p.add_argument("--host", default="127.0.0.1" if not serve_only else "0.0.0.0")
        p.add_argument("--port", type=int, default=8765)
        p.add_argument("--token", default=None,
                       help="auth token (or env HID_HOST_TOKEN)")
        p.add_argument("--screen-width", type=int, default=None)
        p.add_argument("--screen-height", type=int, default=None)
        p.add_argument("--dry-run", action="store_true",
                       help="no USB device / no server; print HID reports")

    p = sub.add_parser("serve", help="run the WebSocket HID server")
    common(p, serve_only=True)
    p.add_argument("--usb-vid", default=None,
                   help="phone VID before accessory switch, e.g. 0x2717")
    p.add_argument("--usb-pid", default=None,
                   help="phone PID before accessory switch, e.g. 0xff40")
    p.set_defaults(func=cmd_serve)

    p = sub.add_parser("click")
    common(p)
    p.add_argument("--x", type=float, required=True)
    p.add_argument("--y", type=float, required=True)
    p.add_argument("--duration-ms", type=int, default=80)
    p.set_defaults(func=lambda a: _send_command(a, {
        "type": "click", "x": a.x, "y": a.y, "durationMs": a.duration_ms}))

    p = sub.add_parser("swipe")
    common(p)
    for name in ("x1", "y1", "x2", "y2"):
        p.add_argument("--" + name, type=float, required=True)
    p.add_argument("--duration-ms", type=int, default=300)
    p.add_argument("--easing", choices=("linear", "easeInOut"), default="linear")
    p.set_defaults(func=lambda a: _send_command(a, {
        "type": "swipe", "x1": a.x1, "y1": a.y1, "x2": a.x2, "y2": a.y2,
        "durationMs": a.duration_ms, "easing": a.easing}))

    p = sub.add_parser("key")
    common(p)
    p.add_argument("--key", required=True, help="e.g. enter, a, f5, back")
    p.add_argument("--modifier", action="append", default=[],
                   help="repeatable: ctrl/shift/alt/meta")
    p.add_argument("--duration-ms", type=int, default=50)
    p.set_defaults(func=lambda a: _send_command(a, {
        "type": "key", "key": a.key, "modifiers": a.modifier,
        "durationMs": a.duration_ms}))

    p = sub.add_parser("stop-all")
    common(p)
    p.set_defaults(func=lambda a: _send_command(a, {"type": "stopAll"}))

    p = sub.add_parser("raw", help="send a raw JSON command")
    common(p)
    p.add_argument("--json", required=True)
    p.set_defaults(func=lambda a: _send_command(a, json.loads(a.json)))
    return parser


def main(argv=None) -> int:
    args = build_parser().parse_args(argv)
    return args.func(args)


if __name__ == "__main__":
    sys.exit(main())
