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

USB direct serving (no WebSocket; phone script uses transport:"usb",
commands arrive as NDJSON on the AOA accessory bulk stream)::

    python3 cli.py serve-usb --screen-width 1080 --screen-height 2400
    python3 cli.py serve-usb --dry-run   # NDJSON on stdin/stdout, no phone

Bluetooth serving (phone script uses transport:"ble", commands arrive
as NDJSON chunked over the NUS GATT service; needs pip install bless):

    python3 cli.py serve-ble --screen-width 1080 --screen-height 2400
    python3 cli.py serve-ble --dry-run   # chunked NDJSON on stdin/stdout

Host backend panel (ONE process: panel + built-in USB channel):

    python3 cli.py serve-backend --host 0.0.0.0 --port 8770
    # open http://127.0.0.1:8770/ ; --host 0.0.0.0 = trusted LAN only
    # The panel itself owns the AOA device and serves the USB direct
    # channel (phone script transport:"usb"); no serve-usb needed.
    # A phone already in accessory mode is auto-taken-over on start
    # (--no-auto-activate disables); normal-mode phones still need
    # the panel activate click + confirm.
"""

from __future__ import annotations

import argparse
import base64
import json
import os
import socket
import ssl
import sys
import time
import uuid

from aoa_hid import AoaDevice, AoaError, RecordingDevice
from backend import serve_backend
from channel_report import make_reporter
from commands import CommandExecutor
from ble_channel import DEFAULT_DEVICE_NAME, BleSession, serve_ble
from usb_channel import serve_usb_channel
from server import (decode_frame_header, encode_frame,
                    is_loopback_host, make_server_ssl_context, serve,
                    unmask_payload)


# --------------------------------------------------------------------------
# Minimal WebSocket client (standard library only)
# --------------------------------------------------------------------------

class WsClient:
    def __init__(self, host: str, port: int, token: str = None,
                 path: str = "/", timeout: float = 15.0,
                 use_tls: bool = False, tls_cafile: str = None,
                 tls_insecure: bool = False):
        self.sock = socket.create_connection((host, port), timeout=timeout)
        if use_tls:
            if tls_insecure:
                context = ssl._create_unverified_context()
            else:
                context = ssl.create_default_context(cafile=tls_cafile)
            self.sock = context.wrap_socket(self.sock, server_hostname=host)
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
                               default_screen_h=args.screen_height,
                               manual_screen=bool(args.screen_width
                                                  and args.screen_height))
    token = args.token or os.environ.get("HID_HOST_TOKEN")
    ssl_context = None
    if bool(args.tls_cert) != bool(args.tls_key):
        print("error: --tls-cert and --tls-key must be given together",
              file=sys.stderr)
        device.close()
        return 2
    if args.tls_cert:
        try:
            ssl_context = make_server_ssl_context(args.tls_cert, args.tls_key)
        except (OSError, ssl.SSLError, ValueError) as exc:
            print("error: cannot load TLS certificate/key: %s" % exc,
                  file=sys.stderr)
            device.close()
            return 1
    if args.allow_insecure and not is_loopback_host(args.host):
        print("warning: --allow-insecure on %s: plaintext ws://%s, anyone "
              "on the path can sniff the token and control the phone; "
              "trusted LAN only" % (args.host, " without a token"
                                     if not token else ""),
              file=sys.stderr)
    try:
        server = serve(args.host, args.port, executor, token=token,
                       ssl_context=ssl_context,
                       allow_insecure=args.allow_insecure)
    except ValueError as exc:
        print("error: %s" % exc, file=sys.stderr)
        device.close()
        return 2
    reporter = make_reporter(getattr(args, "backend_url", None), "network")
    if reporter is not None:
        server.on_client_event = lambda event, peer, reason: (
            reporter.connected(peer) if event == "connected"
            else reporter.disconnected(reason))
    scheme = "wss" if ssl_context is not None else "ws"
    print("hid-host listening on %s://%s:%d (Ctrl-C to stop)"
          % (scheme, args.host, args.port))
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\nstopping...")
    finally:
        if reporter is not None:
            reporter.close()
        executor.stop_all()
        server.shutdown()
        server.server_close()
        device.close()
    return 0



class _StdioChannel:
    """NDJSON channel over stdin/stdout for serve-usb --dry-run."""

    def read(self, size: int) -> bytes:
        return os.read(0, size)

    def write(self, data: bytes) -> None:
        os.write(1, data)

    def close(self) -> None:
        pass


def cmd_serve_usb(args) -> int:
    """Serve the USB direct transport (same executor as WebSocket serve).

    WARNING: with a real phone this switches it into AOA accessory mode
    when --usb-vid/--usb-pid are given, which can drop ADB.  Only run it
    with the phone in hand; never unattended against a remote device.
    """
    try:
        device = _open_device(args)
    except AoaError as exc:
        print("error: %s" % exc, file=sys.stderr)
        return 1
    executor = CommandExecutor(device, default_screen_w=args.screen_width,
                               default_screen_h=args.screen_height,
                               manual_screen=bool(args.screen_width
                                                  and args.screen_height))
    if args.dry_run:
        channel = _StdioChannel()
        print("[dry-run] NDJSON commands on stdin, ACKs on stdout",
              file=sys.stderr)
    else:
        try:
            channel = device.open_bulk_channel()
        except AoaError as exc:
            print("error: %s" % exc, file=sys.stderr)
            device.close()
            return 1
        print("hid-host USB direct channel open "
              "(phone script: hidEvent.init({transport:\"usb\"}))",
              file=sys.stderr)
    reporter = make_reporter(
        getattr(args, "backend_url", None), "usb",
        peer="aoa-bulk" if not args.dry_run else "dry-run",
        # After _open_device the phone is in accessory mode, so the
        # row it belongs to is the 18d1:2d01 accessory row.
        device=({"vid": "18d1", "pid": "2d01"}
                if not args.dry_run else None))
    if reporter is not None:
        reporter.connected()
    try:
        handled = serve_usb_channel(
            channel, executor,
            log=lambda msg: print(msg, file=sys.stderr))
        print("usb channel closed after %d commands" % handled,
              file=sys.stderr)
    except KeyboardInterrupt:
        print("\nstopping...", file=sys.stderr)
    except AoaError as exc:
        print("usb channel lost: %s" % exc, file=sys.stderr)
        if reporter is not None:
            reporter.disconnected("usb channel lost: %s" % exc)
        return 1
    finally:
        if reporter is not None:
            reporter.close("usb serve stopping")
        executor.stop_all()
        channel.close()
        device.close()
    return 0


def cmd_serve_ble(args) -> int:
    """Serve the BLE transport (same executor as WebSocket/USB serve).

    The phone is the GATT client; this host advertises the NUS service
    as --ble-name (default autojs-hid-ble).  Pairing, if the phone asks,
    needs the user present to confirm the system dialog.
    """
    try:
        device = _open_device(args)
    except AoaError as exc:
        print("error: %s" % exc, file=sys.stderr)
        return 1
    executor = CommandExecutor(device, default_screen_w=args.screen_width,
                               default_screen_h=args.screen_height,
                               manual_screen=bool(args.screen_width
                                                  and args.screen_height))
    reporter = make_reporter(getattr(args, "backend_url", None), "ble",
                             peer=args.ble_name)
    if reporter is not None:
        reporter.connected()
    try:
        if args.dry_run:
            # Chunked NDJSON on stdin, chunked ACKs on stdout: exactly
            # the byte stream a GATT link would carry, no hardware.
            session = BleSession(
                executor, lambda packet: os.write(1, packet),
                log=lambda msg: print(msg, file=sys.stderr))
            print("[dry-run] BLE NDJSON chunks on stdin, ACK chunks on "
                  "stdout", file=sys.stderr)
            try:
                while True:
                    packet = os.read(0, 20)
                    if not packet:
                        break
                    session.feed_write(packet)
            finally:
                session.close()
            handled = session.handled
        else:
            handled = serve_ble(
                executor, device_name=args.ble_name,
                log=lambda msg: print(msg, file=sys.stderr))
        print("ble channel closed after %d commands" % handled,
              file=sys.stderr)
    except RuntimeError as exc:
        print("error: %s" % exc, file=sys.stderr)
        return 1
    except KeyboardInterrupt:
        print("\nstopping...", file=sys.stderr)
    finally:
        if reporter is not None:
            reporter.close("ble serve stopping")
        executor.stop_all()
        device.close()
    return 0


def cmd_serve_backend(args) -> int:
    """Control panel + built-in USB channel in one process.

    No authentication (test-stage decision); default bind is loopback.
    Switching a normal-mode phone to accessory still needs the panel
    confirm because it can drop ADB; an already-accessory phone is
    auto-taken-over unless --no-auto-activate.
    """
    server, manager = serve_backend(
        args.host, args.port, dry_run=args.dry_run,
        screen_w=args.screen_width, screen_h=args.screen_height,
        auto_activate=not args.no_auto_activate,
        ws_port=args.ws_port, ws_token=args.ws_token or args.token,
        ws_enabled=not args.no_ws, ws_no_token=args.ws_no_token,
        cloud_port=args.cloud_port, cloud_token=args.cloud_token,
        cloud_enabled=not args.no_cloud,
        cloud_no_token=args.cloud_no_token)
    print("hid-host backend on http://%s:%d/ (dry-run=%s, no auth; "
          "USB + WS channels built in, no serve/serve-usb needed; "
          "Ctrl-C to stop)"
          % (args.host, args.port, args.dry_run))
    ws = manager.status().get("ws") or {}
    if ws.get("running"):
        print("WS remote: phone HID settings -> WS, address %s, "
              "token %s" % (ws.get("address"),
                             ws.get("token") or "(none, LAN only)"))
    elif not args.no_ws:
        print("warning: WS service not running: %s" % ws.get("error"),
              file=sys.stderr)
    cloud = manager.status().get("cloud") or {}
    if cloud.get("running"):
        print("Cloud control: phone cloud settings -> address %s, "
              "token %s" % (cloud.get("address"),
                            cloud.get("token") or "(none, LAN only)"))
    elif not args.no_cloud:
        print("warning: cloud service not running: %s"
              % cloud.get("error"), file=sys.stderr)
    if args.host not in ("127.0.0.1", "localhost", "::1"):
        print("warning: non-loopback bind without authentication; "
              "trusted LAN only", file=sys.stderr)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\nstopping...")
    finally:
        manager.shutdown()
        server.shutdown()
        server.server_close()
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
                                   default_screen_h=args.screen_height,
                                   manual_screen=bool(args.screen_width
                                                      and args.screen_height))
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
        client = WsClient(args.host, args.port, token=token,
                          use_tls=args.tls, tls_cafile=args.tls_cafile,
                          tls_insecure=args.tls_insecure)
    except (OSError, ConnectionError) as exc:
        print("error: cannot connect to %s://%s:%d: %s"
              % ("wss" if args.tls else "ws", args.host, args.port, exc),
              file=sys.stderr)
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
        p.add_argument("--tls", action="store_true",
                       help="client commands: connect with wss:// (TLS)")
        p.add_argument("--tls-cafile", default=None,
                       help="client commands: CA bundle for --tls")
        if serve_only:
            p.add_argument("--backend-url", default=None,
                           help="report channel state/duration/drops to "
                                "the serve-backend panel, e.g. "
                                "http://127.0.0.1:8770")
        p.add_argument("--tls-insecure", action="store_true",
                       help="client commands: skip TLS verification "
                            "(self-signed test certificates only)")

    p = sub.add_parser("serve", help="run the WebSocket HID server")
    common(p, serve_only=True)
    p.add_argument("--usb-vid", default=None,
                   help="phone VID before accessory switch, e.g. 0x2717")
    p.add_argument("--usb-pid", default=None,
                   help="phone PID before accessory switch, e.g. 0xff40")
    p.add_argument("--tls-cert", default=None,
                   help="serve wss:// with this certificate file "
                        "(needs --tls-key; phone requires a system-"
                        "trusted certificate)")
    p.add_argument("--tls-key", default=None,
                   help="private key file for --tls-cert")
    p.add_argument("--allow-insecure", action="store_true",
                   help="allow non-loopback plaintext ws:// and/or no "
                        "token (trusted LAN only; default refuses)")
    p.set_defaults(func=cmd_serve)

    p = sub.add_parser(
        "serve-usb",
        help="serve USB direct transport (NDJSON on AOA accessory stream)")
    common(p, serve_only=True)
    p.add_argument("--usb-vid", default=None,
                   help="phone VID before accessory switch, e.g. 0x2717")
    p.add_argument("--usb-pid", default=None,
                   help="phone PID before accessory switch, e.g. 0xff40")
    p.set_defaults(func=cmd_serve_usb)

    p = sub.add_parser(
        "serve-ble",
        help="serve BLE transport (NDJSON chunked over NUS GATT service)")
    common(p, serve_only=True)
    p.add_argument("--ble-name", default=DEFAULT_DEVICE_NAME,
                   help="advertised BLE name the phone scans for")
    p.add_argument("--usb-vid", default=None,
                   help="phone VID before accessory switch, e.g. 0x2717")
    p.add_argument("--usb-pid", default=None,
                   help="phone PID before accessory switch, e.g. 0xff40")
    p.set_defaults(func=cmd_serve_ble)

    p = sub.add_parser(
        "serve-backend",
        help="host panel + built-in USB channel, one process (no auth)")
    common(p)
    p.add_argument("--no-auto-activate", action="store_true",
                   help="do not auto-take-over a phone already in "
                        "accessory mode on panel start")
    p.add_argument("--ws-port", type=int, default=8765,
                   help="built-in WS remote channel port (default "
                        "8765); phone fills ws://<LAN IP>:<ws-port>")
    p.add_argument("--ws-token", default=None,
                   help="WS auth token shown in the panel for the "
                        "phone to fill; generated+persisted if unset")
    p.add_argument("--ws-no-token", action="store_true",
                   help="WS without token (trusted LAN only, panel "
                        "shows a warning)")
    p.add_argument("--no-ws", action="store_true",
                   help="disable the panel built-in WS service")
    p.add_argument("--cloud-port", type=int, default=8766,
                   help="built-in cloud-control WS port (default "
                        "8766); phone fills ws://<LAN IP>:<cloud-port>")
    p.add_argument("--cloud-token", default=None,
                   help="cloud-control auth token shown in the panel "
                        "for the phone to fill; generated+persisted "
                        "if unset")
    p.add_argument("--cloud-no-token", action="store_true",
                   help="cloud control without token (trusted LAN "
                        "only, panel shows a warning)")
    p.add_argument("--no-cloud", action="store_true",
                   help="disable the panel built-in cloud-control "
                        "service")
    p.set_defaults(func=cmd_serve_backend, port=8770)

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
