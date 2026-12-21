#!/usr/bin/env python3
"""Minimal host backend (control panel) for hid-host: scan / status /
activate / reset / test-inject / logs, no authentication (test-stage decision 2026-12-21;
a SaaS cloud-control backend may replace this later).

    python3 cli.py serve-backend --dry-run --screen-width 1080 --screen-height 2400
    python3 cli.py serve-backend --host 0.0.0.0 --port 8770   # trusted LAN only

Open http://127.0.0.1:8770/ for the panel, or use the JSON API:

    GET  /api/status    -> {state, dryRun, device, devices, modes, screen,
                            lastError, logCount}
    GET  /api/logs?limit=100 -> {logs: [{time, event, detail}]} (ring buffer)
    POST /api/scan      -> {devices: [{vid, pid, accessory, ...}], error}
    POST /api/activate  -> {vid, pid, confirm: true} switch/register HID
    POST /api/reset     -> stopAll + unregister + close, back to scanned
    POST /api/inject    -> {command: {type: click|swipe|key|stopAll, ...}}

Safety: activation switches the phone into AOA accessory mode, which can
drop ADB.  It therefore requires an explicit ``confirm: true`` (the panel
checkbox "phone is in hand") and is never triggered by scan/status.
Bind defaults to loopback; a non-loopback bind has NO auth by design for
now, so only use it on a trusted LAN.
"""

from __future__ import annotations

import collections
import json
import threading
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from aoa_hid import (ACCESSORY_PIDS, ACCESSORY_VID, AoaDevice, AoaError,
                     RecordingDevice, scan_usb_devices)
from commands import CommandError, CommandExecutor


class BackendError(RuntimeError):
    """Client-safe backend error (bad state, missing confirm, ...)."""


class DeviceManager:
    """Owns the one phone session: idle -> scanned -> active -> reset."""

    def __init__(self, dry_run: bool = False, screen_w=None, screen_h=None):
        self.dry_run = dry_run
        self.screen_w = screen_w
        self.screen_h = screen_h
        self._lock = threading.Lock()
        self._state = "idle"
        self._devices = []
        self._device = None        # AoaDevice or RecordingDevice
        self._executor = None
        self._active_info = None
        self._last_error = None
        self._logs = collections.deque(maxlen=200)

    # -- logs --------------------------------------------------------------
    def _log(self, event, detail=None):
        # Caller holds the lock (or is __init__); keep entries JSON-safe.
        self._logs.append({
            "time": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
            "event": event,
            "detail": detail,
        })

    def logs(self, limit: int = 100) -> dict:
        with self._lock:
            entries = list(self._logs)
        if limit is not None and limit >= 0:
            entries = entries[-limit:] if limit else []
        return {"logs": entries, "count": len(entries)}

    @staticmethod
    def _classify(devices, hid_registered: bool) -> list:
        """Annotate scanned devices: normal/accessory mode, ADB interface
        (accessory+adb PID 0x2d01), and whether this backend has HID
        registered on the active session.  WS is served by a separate
        `cli.py serve` process, so the backend reports it as such instead
        of pretending to observe it."""
        out = []
        for dev in devices:
            item = dict(dev)
            pid = str(item.get("pid", "")).lower()
            item["mode"] = "accessory" if item.get("accessory") else "normal"
            item["adbInterface"] = bool(item.get("accessory")
                                        and pid == "2d01")
            item["hidRegistered"] = bool(hid_registered
                                         and item.get("accessory"))
            out.append(item)
        return out

    # -- introspection ---------------------------------------------------
    def status(self) -> dict:
        with self._lock:
            hid = self._state == "active"
            devices = self._classify(self._devices, hid)
            return {
                "state": self._state,
                "dryRun": self.dry_run,
                "device": self._active_info,
                "devices": devices,
                "modes": {
                    "usb": ("accessory" if any(d["accessory"]
                                               for d in devices)
                            else "normal" if devices else "none-scanned"),
                    "hid": "registered" if hid else "not-registered",
                    "adb": ("accessory+adb" if any(d["adbInterface"]
                                                   for d in devices)
                            else "unknown"),
                    "ws": "separate-process (cli.py serve)",
                },
                "screen": {"width": self.screen_w, "height": self.screen_h},
                "lastError": self._last_error,
                "logCount": len(self._logs),
            }

    # -- scan --------------------------------------------------------------
    def scan(self) -> dict:
        with self._lock:
            if self.dry_run:
                self._devices = [{
                    "vid": "18d1", "pid": "2d01", "accessory": True,
                    "manufacturer": "hid-host", "product": "aoa-hid (dry-run)",
                    "serial": "0001",
                }]
                error = None
            else:
                try:
                    self._devices = scan_usb_devices()
                    error = None
                except AoaError as exc:
                    self._devices = []
                    error = str(exc)
            if self._state != "active":
                self._state = "scanned"
            self._last_error = error
            self._log("scan", {"count": len(self._devices),
                               "error": error})
            return {"devices": self._classify(
                        self._devices, self._state == "active"),
                    "error": error, "state": self._state}

    # -- activate ------------------------------------------------------------
    def activate(self, vid=None, pid=None, confirm: bool = False) -> dict:
        """Switch (if needed) + register HID.  Requires confirm=True."""
        if not confirm:
            with self._lock:
                self._log("activate-refused", "confirm missing")
            raise BackendError(
                "activation requires confirm=true: switching to accessory "
                "mode can drop ADB; only activate with the phone in hand")
        with self._lock:
            if self._state == "active":
                return {"state": "active", "device": self._active_info,
                        "alreadyActive": True}
            try:
                if self.dry_run:
                    device = RecordingDevice(echo=True)
                    info = {"vid": "18d1", "pid": "2d01", "accessory": True,
                            "dryRun": True}
                else:
                    device, info = self._activate_real(vid, pid)
            except AoaError as exc:
                self._last_error = str(exc)
                self._log("activate-failed", str(exc))
                raise BackendError(str(exc)) from exc
            self._device = device
            self._executor = CommandExecutor(
                device, default_screen_w=self.screen_w,
                default_screen_h=self.screen_h)
            self._active_info = info
            self._state = "active"
            self._last_error = None
            self._log("activate", info)
            return {"state": "active", "device": info}

    def _activate_real(self, vid, pid):
        # Already in accessory mode: just register HID on it.
        try:
            device = AoaDevice.find_accessory()
            device.register_all()
            return device, {"vid": "%04x" % ACCESSORY_VID,
                            "pid": "2d00/2d01", "accessory": True}
        except AoaError:
            pass
        if vid is None or pid is None:
            raise AoaError(
                "no accessory device found and no vid/pid given; scan "
                "first, then activate with the phone's normal-mode ids")
        phone = AoaDevice.find_by_ids(int(str(vid), 0), int(str(pid), 0))
        phone.start_accessory()
        deadline = time.time() + 10
        while True:
            try:
                device = AoaDevice.find_accessory()
                break
            except AoaError:
                if time.time() > deadline:
                    raise
                time.sleep(0.5)
        device.register_all()
        return device, {"vid": "%04x" % ACCESSORY_VID,
                        "pid": "2d00/2d01", "accessory": True,
                        "switchedFrom": {"vid": str(vid), "pid": str(pid)}}

    # -- reset ---------------------------------------------------------------
    def reset(self) -> dict:
        """stopAll, unregister HID, close; session back to scanned/idle."""
        with self._lock:
            errors = []
            if self._executor is not None:
                try:
                    self._executor.stop_all()
                except Exception as exc:  # release best-effort
                    errors.append(str(exc))
            if self._device is not None:
                try:
                    self._device.close()
                except Exception as exc:
                    errors.append(str(exc))
            self._device = None
            self._executor = None
            self._active_info = None
            self._state = "scanned" if self._devices else "idle"
            self._last_error = "; ".join(errors) or None
            self._log("reset", {"state": self._state, "errors": errors})
            return {"state": self._state, "errors": errors}

    # -- test injection --------------------------------------------------------
    def inject(self, command) -> dict:
        """Run one test command through the same executor as WS/USB."""
        with self._lock:
            if self._state != "active" or self._executor is None:
                raise BackendError(
                    "device is not active (state=%s); scan and activate "
                    "first" % self._state)
            if not isinstance(command, dict):
                raise BackendError("command must be a JSON object")
            command = dict(command)
            command.setdefault("id", uuid.uuid4().hex[:8])
            try:
                result = self._executor.execute(
                    self._executor.parse(command))
            except CommandError as exc:
                self._log("inject-failed",
                          {"type": command.get("type"), "error": str(exc)})
                raise BackendError(str(exc)) from exc
            self._log("inject", {"id": command["id"],
                                 "type": command.get("type")})
            return {"id": command["id"], "ok": True, "result": result}


# --------------------------------------------------------------------------
# HTTP panel + JSON API (stdlib only, no auth by design for now)
# --------------------------------------------------------------------------

_PANEL_HTML = """<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8">
<title>hid-host 主控后台</title>
<meta name="viewport" content="width=device-width,initial-scale=1">
<style>body{font-family:system-ui,sans-serif;margin:16px;max-width:760px}
button{padding:8px 14px;margin:4px 4px 4px 0}input{width:90px;padding:6px}
pre{background:#111;color:#ddd;padding:10px;overflow:auto;max-height:320px}
.warn{color:#b00}</style></head><body>
<h2>hid-host 主控后台（最小版，无鉴权）</h2>
<p id="status">状态：…</p>
<button onclick="api('/api/scan',{})">扫描设备</button>
<label>VID <input id="vid" placeholder="0x2717"></label>
<label>PID <input id="pid" placeholder="0xff40"></label>
<label class="warn"><input type="checkbox" id="confirm" style="width:auto">
手机在手边（激活切 accessory 可能断 adb）</label>
<button onclick="activate()">激活</button>
<button onclick="api('/api/reset',{})">重置</button>
<button onclick="showLogs()">看日志</button>
<h3>测试注入</h3>
<label>X <input id="x" type="number" value="540"></label>
<label>Y <input id="y" type="number" value="1200"></label>
<button onclick="inject({type:'click',x:+x.value,y:+y.value})">点击</button>
<button onclick="inject({type:'swipe',x1:540,y1:1800,x2:540,y2:600})">上滑</button>
<button onclick="inject({type:'key',key:'home'})">Home</button>
<button onclick="inject({type:'key',key:'back'})">Back</button>
<button onclick="inject({type:'stopAll'})">stopAll</button>
<pre id="log"></pre>
<script>
const log=document.getElementById('log');
function show(o){log.textContent=JSON.stringify(o,null,1)+"\\n"+log.textContent}
async function refresh(){const r=await fetch('/api/status');const d=await r.json();
 document.getElementById('status').textContent='状态：'+d.state+
 (d.dryRun?'（dry-run）':'')+' 模式：'+JSON.stringify(d.modes)+
 (d.device?' '+JSON.stringify(d.device):'')}
async function showLogs(){const r=await fetch('/api/logs?limit=100');
 show(await r.json())}
async function api(path,body){const r=await fetch(path,{method:'POST',
 headers:{'Content-Type':'application/json'},body:JSON.stringify(body)});
 show(await r.json());refresh()}
function activate(){api('/api/activate',{vid:vid.value||null,pid:pid.value||null,
 confirm:document.getElementById('confirm').checked})}
function inject(command){api('/api/inject',{command})}
refresh();
</script></body></html>
"""


def make_backend_server(host: str, port: int, manager: DeviceManager):
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args):  # keep panel quiet
            pass

        def _send(self, code, body, content_type="application/json"):
            data = body if isinstance(body, bytes) else body.encode("utf-8")
            self.send_response(code)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)

        def _json(self, code, obj):
            self._send(code, json.dumps(obj, ensure_ascii=False))

        def do_GET(self):
            if self.path in ("/", "/index.html"):
                self._send(200, _PANEL_HTML, "text/html; charset=utf-8")
            elif self.path == "/api/status":
                self._json(200, manager.status())
            elif self.path == "/api/logs" or self.path.startswith(
                    "/api/logs?"):
                limit = 100
                if "?" in self.path:
                    for pair in self.path.split("?", 1)[1].split("&"):
                        if pair.startswith("limit="):
                            try:
                                limit = max(0, min(200, int(pair[6:])))
                            except ValueError:
                                pass
                self._json(200, manager.logs(limit))
            else:
                self._json(404, {"ok": False, "error": "not found"})

        def do_POST(self):
            try:
                length = int(self.headers.get("Content-Length") or 0)
                payload = json.loads(self.rfile.read(length) or b"{}")
                if not isinstance(payload, dict):
                    raise ValueError("body must be a JSON object")
            except (ValueError, UnicodeDecodeError) as exc:
                self._json(400, {"ok": False, "error": "bad JSON: %s" % exc})
                return
            try:
                if self.path == "/api/scan":
                    result = manager.scan()
                elif self.path == "/api/activate":
                    result = manager.activate(
                        vid=payload.get("vid"), pid=payload.get("pid"),
                        confirm=bool(payload.get("confirm")))
                elif self.path == "/api/reset":
                    result = manager.reset()
                elif self.path == "/api/inject":
                    result = manager.inject(payload.get("command"))
                else:
                    self._json(404, {"ok": False, "error": "not found"})
                    return
            except BackendError as exc:
                self._json(409, {"ok": False, "error": str(exc)})
                return
            result = dict(result)
            result.setdefault("ok", True)
            self._json(200, result)

    return ThreadingHTTPServer((host, port), Handler)


def serve_backend(host: str, port: int, dry_run: bool = False,
                  screen_w=None, screen_h=None):
    manager = DeviceManager(dry_run=dry_run, screen_w=screen_w,
                            screen_h=screen_h)
    return make_backend_server(host, port, manager), manager
