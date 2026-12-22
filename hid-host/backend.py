#!/usr/bin/env python3
"""Host backend (control panel) for hid-host: overview / devices / scan /
activate / reset / manual inject / coordinate calibration / live logs,
no authentication (test-stage decision 2026-12-21;
a SaaS cloud-control backend may replace this later).

    python3 cli.py serve-backend --dry-run --screen-width 1080 --screen-height 2400
    python3 cli.py serve-backend --host 0.0.0.0 --port 8770   # trusted LAN only

Open http://127.0.0.1:8770/ for the panel, or use the JSON API:

    GET  /api/status    -> {state, dryRun, device, devices, modes, screen,
                            connection, lastError, logCount}
                            connection: {connected, connectedSince,
                            durationSeconds, lastDisconnect, disconnectCount}
                            so the panel shows USB link state, how long it
                            has been up, and when/why it last dropped.
                            status also carries channels {usb, network,
                            ble}: the same connected/since/duration/
                            lastDisconnect/disconnectCount shape per
                            transport, plus peer, lastSeen and
                            heartbeatAgeSeconds.  USB is observed
                            directly; network (WS) and ble run in
                            separate serve/serve-ble processes and
                            report in (see --backend-url), so a channel
                            that never reported reads connected=false,
                            reported=false instead of a fake state.  A
                            reported channel whose heartbeat is older
                            than heartbeatTimeoutSeconds is marked
                            disconnected (reason heartbeat-timeout) on
                            the next status read and logged.
    POST /api/channels/<usb|network|ble>
                         -> {event: connected|heartbeat|disconnected|
                            inject-failed, peer, reason} channel report
                            from a serve/serve-usb/serve-ble process
    GET  /api/health    -> {ok, state, uptimeSeconds}
    GET  /api/logs?limit=100&since=<seq>
                        -> {logs: [{seq, time, event, detail}], nextSeq}
                           (ring buffer, incremental pull for live tail)
    POST /api/logs/clear -> empty the ring buffer
    POST /api/scan      -> {devices: [{vid, pid, accessory, ...}], error}
    POST /api/activate  -> {vid, pid, confirm: true} switch/register HID
    POST /api/reset     -> stopAll + unregister + close, back to scanned
    POST /api/inject    -> {command: {type: click|doubleClick|press|swipe|
                            key|text|paste|home|back|recents|
                            openNotification|setOffset|stopAll, ...}}
                           (home/back/recents/openNotification/text/paste
                           are panel conveniences mapped onto the same
                           CommandExecutor path; text is ASCII-only, use
                           paste = Ctrl+V for Chinese from the clipboard)
    POST /api/offset    -> {offsetX, offsetY} setOffset micro-adjustment;
                           stored panel-side and pushed to the live
                           executor when active, applied on next activate
    POST /api/calibrate/five-point
                        -> {holdMs} press the five calibration points
                           (corners + centre) so the operator can read
                           the landing spots with pointer-location on

    If a serve-usb process already owns the AOA device (it reports the
    usb channel connected while this panel has no active session),
    activate/inject return a readable conflict error instead of
    fighting over the bulk endpoints.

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
        self._logs = collections.deque(maxlen=500)
        self._log_seq = 0
        self._started_at = time.time()
        # Panel-side setOffset micro-adjustment (AScript set_offset
        # style): survives reset, pushed into the executor on activate
        # and live when already active.
        self._offset_x = 0.0
        self._offset_y = 0.0
        # True while an external serve-usb process reports the usb
        # channel connected and this panel holds no session: the AOA
        # device is owned elsewhere, panel inject must not fight it.
        self._usb_external = False
        # Connection visibility (biao 2026-12-22): when the USB session
        # came up, how long it has been up, and the last drop (time,
        # reason, how long that session lasted).  Disconnects are
        # detected on scan (accessory device vanished), on inject
        # transport failure, and recorded on reset.
        self._connected_at = None      # epoch seconds, None when down
        self._last_disconnect = None   # {time, reason, durationSeconds}
        self._disconnect_count = 0
        # Per-transport visibility for usb/network/ble (biao 2026-12-22:
        # communication state, connection duration, disconnects and
        # reasons, logs).  network/ble are reported by their serve
        # processes; usb mirrors the session above.  A reported channel
        # with no heartbeat for heartbeat_timeout is a drop.
        self.heartbeat_timeout = 75.0
        self._channels = {name: self._blank_channel()
                          for name in ("usb", "network", "ble")}

    @staticmethod
    def _blank_channel() -> dict:
        return {"reported": False, "connected": False, "peer": None,
                "connected_at": None, "last_seen_at": None,
                "last_disconnect": None, "disconnect_count": 0,
                "calibration": None}

    # -- logs --------------------------------------------------------------
    def _log(self, event, detail=None):
        # Caller holds the lock (or is __init__); keep entries JSON-safe.
        self._log_seq += 1
        self._logs.append({
            "seq": self._log_seq,
            "time": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
            "event": event,
            "detail": detail,
        })

    def logs(self, limit: int = 100, since: int = 0) -> dict:
        """Ring-buffer tail; ``since`` (last seq seen) pulls only newer
        entries so the panel can live-tail without re-rendering."""
        with self._lock:
            entries = [e for e in self._logs if e["seq"] > (since or 0)]
            next_seq = self._log_seq
        if limit is not None and limit >= 0:
            entries = entries[-limit:] if limit else []
        return {"logs": entries, "count": len(entries),
                "nextSeq": next_seq}

    def clear_logs(self) -> dict:
        with self._lock:
            cleared = len(self._logs)
            self._logs.clear()
            self._log("logs-cleared", {"cleared": cleared})
            return {"cleared": cleared, "nextSeq": self._log_seq}

    # -- connection state --------------------------------------------------
    def _connection_locked(self) -> dict:
        connected = self._state == "active" and self._connected_at is not None
        return {
            "connected": connected,
            "connectedSince": (
                time.strftime("%Y-%m-%dT%H:%M:%S%z",
                              time.localtime(self._connected_at))
                if connected else None),
            "durationSeconds": (
                round(time.time() - self._connected_at, 1)
                if connected else None),
            "lastDisconnect": self._last_disconnect,
            "disconnectCount": self._disconnect_count,
        }

    def _mark_disconnected_locked(self, reason: str) -> None:
        """Record a drop of the active session and tear it down.

        Caller holds the lock.  Safe to call when not connected (no-op),
        so reset/scan/inject-failure can all funnel through here.
        """
        if self._connected_at is None and self._state != "active":
            return
        duration = (round(time.time() - self._connected_at, 1)
                    if self._connected_at is not None else None)
        self._last_disconnect = {
            "time": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
            "reason": reason,
            "durationSeconds": duration,
        }
        self._disconnect_count += 1
        self._connected_at = None
        usb = self._channels["usb"]
        if usb["connected"]:
            usb["last_disconnect"] = dict(self._last_disconnect)
            usb["disconnect_count"] += 1
            usb["connected"] = False
            usb["connected_at"] = None
            usb["last_seen_at"] = time.time()
        self._device = None
        self._executor = None
        self._active_info = None
        if self._state == "active":
            self._state = "scanned" if self._devices else "idle"
        self._log("disconnect", dict(self._last_disconnect))

    # -- per-channel (usb/network/ble) state ------------------------------
    def _channel_drop_locked(self, name, ch, reason):
        duration = (round(time.time() - ch["connected_at"], 1)
                    if ch["connected_at"] is not None else None)
        ch["last_disconnect"] = {
            "time": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
            "reason": reason, "durationSeconds": duration}
        ch["disconnect_count"] += 1
        ch["connected"] = False
        ch["connected_at"] = None
        self._log("channel-disconnect",
                  {"channel": name, **ch["last_disconnect"]})

    def _channels_locked(self) -> dict:
        now = time.time()
        out = {}
        for name, ch in self._channels.items():
            # usb is observed directly (scan/inject), no heartbeat to
            # time out; only reported channels can go stale.
            if (name != "usb" and ch["connected"]
                    and ch["last_seen_at"] is not None
                    and now - ch["last_seen_at"] > self.heartbeat_timeout):
                self._channel_drop_locked(
                    name, ch,
                    "heartbeat timeout (no report for %.0fs)"
                    % (now - ch["last_seen_at"]))
            out[name] = {
                "reported": ch["reported"],
                "connected": ch["connected"],
                "peer": ch["peer"],
                "connectedSince": (
                    time.strftime("%Y-%m-%dT%H:%M:%S%z",
                                  time.localtime(ch["connected_at"]))
                    if ch["connected"] and ch["connected_at"] else None),
                "durationSeconds": (
                    round(now - ch["connected_at"], 1)
                    if ch["connected"] and ch["connected_at"] else None),
                "lastSeen": (
                    time.strftime("%Y-%m-%dT%H:%M:%S%z",
                                  time.localtime(ch["last_seen_at"]))
                    if ch["last_seen_at"] else None),
                "heartbeatAgeSeconds": (
                    round(now - ch["last_seen_at"], 1)
                    if ch["last_seen_at"] else None),
                "heartbeatTimeoutSeconds": self.heartbeat_timeout,
                "lastDisconnect": ch["last_disconnect"],
                "disconnectCount": ch["disconnect_count"],
                "calibration": ch.get("calibration"),
            }
        return out

    def report_channel(self, name, event, peer=None, reason=None,
                       calibration=None) -> dict:
        """Record a serve/serve-usb/serve-ble process report.

        Events: connected, heartbeat, disconnected, inject-failed.
        Reconnects and drops are logged with timestamps; heartbeats
        only refresh lastSeen (the ring would drown otherwise).
        """
        if name not in self._channels:
            raise BackendError("unknown channel: %s" % name)
        if event not in ("connected", "heartbeat", "disconnected",
                         "inject-failed"):
            raise BackendError("unknown channel event: %s" % event)
        with self._lock:
            ch = self._channels[name]
            ch["reported"] = True
            ch["last_seen_at"] = time.time()
            if peer:
                ch["peer"] = str(peer)
            if isinstance(calibration, dict):
                ch["calibration"] = calibration
            if name == "usb" and self._state != "active":
                # An external serve-usb owns the AOA device while the
                # panel has no session of its own.
                self._usb_external = event in ("connected", "heartbeat")
            if event == "connected":
                if not ch["connected"]:
                    ch["connected"] = True
                    ch["connected_at"] = time.time()
                    self._log("channel-connected",
                              {"channel": name, "peer": ch["peer"]})
            elif event == "heartbeat":
                if not ch["connected"]:
                    # Reporter restarted without a fresh connected
                    # event; treat the heartbeat as the session start.
                    ch["connected"] = True
                    ch["connected_at"] = time.time()
                    self._log("channel-connected",
                              {"channel": name, "peer": ch["peer"],
                               "via": "heartbeat"})
            elif event == "disconnected":
                if ch["connected"]:
                    self._channel_drop_locked(
                        name, ch, reason or "reported disconnect")
                else:
                    self._log("channel-disconnect",
                              {"channel": name,
                               "reason": reason or "reported disconnect",
                               "alreadyDown": True})
            else:  # inject-failed: visible, but not by itself a drop
                self._log("channel-inject-failed",
                          {"channel": name, "reason": reason})
            return {"channel": name,
                    "channels": self._channels_locked()}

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
                    "ble": "separate-process (cli.py serve-ble)",
                },
                "screen": self._screen_locked(),
                "overview": self._overview_locked(devices),
                "uptimeSeconds": round(time.time() - self._started_at, 1),
                "serverTime": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
                "connection": self._connection_locked(),
                "channels": self._channels_locked(),
                "lastError": self._last_error,
                "logCount": len(self._logs),
            }

    def _screen_locked(self) -> dict:
        """Effective coordinate mapping: size, where it came from
        (manual --screen-width/height, phone hello auto-calibration via
        a reporting channel, panel executor, or fallback default) and
        the setOffset micro-adjustment currently in force."""
        width, height = self.screen_w, self.screen_h
        source = "manual" if width and height else "default"
        calib = None
        if self._executor is not None:
            calib = getattr(self._executor, "calibration", None)
            if self._executor.default_screen_w:
                width = self._executor.default_screen_w
                height = self._executor.default_screen_h
        if not calib:
            for name in ("usb", "network", "ble"):
                calib = self._channels[name].get("calibration")
                if calib:
                    break
        if calib:
            width = calib.get("screenWidth", width)
            height = calib.get("screenHeight", height)
            source = calib.get("source", source)
        if not width or not height:
            from commands import FALLBACK_SCREEN_W, FALLBACK_SCREEN_H
            width = width or FALLBACK_SCREEN_W
            height = height or FALLBACK_SCREEN_H
        return {"width": width, "height": height, "source": source,
                "offsetX": self._offset_x, "offsetY": self._offset_y,
                "calibration": calib}

    def _overview_locked(self, devices) -> dict:
        channels = self._channels_locked()
        return {
            "deviceCount": len(devices),
            "usbOnline": sum(1 for d in devices if d.get("accessory")),
            "channelsOnline": sum(1 for c in channels.values()
                                  if c["connected"]),
            "disconnectTotal": sum(c["disconnectCount"]
                                   for c in channels.values()),
            "usbExternal": self._usb_external,
        }

    def health(self) -> dict:
        with self._lock:
            return {"ok": True, "state": self._state,
                    "dryRun": self.dry_run,
                    "uptimeSeconds": round(
                        time.time() - self._started_at, 1)}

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
            if self._state == "active" and not self.dry_run and not any(
                    d.get("accessory") for d in self._devices):
                # The accessory device vanished from USB while a session
                # was active: that is a disconnect, not a stale "active".
                self._mark_disconnected_locked(
                    "usb device disappeared on scan")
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
            if self._usb_external and not self.dry_run:
                raise BackendError(
                    "AOA device is owned by a running serve-usb process "
                    "(usb channel reported connected); stop it first or "
                    "inject through that channel instead of the panel")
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
                default_screen_h=self.screen_h,
                manual_screen=bool(self.screen_w and self.screen_h))
            self._executor.offset_x = self._offset_x
            self._executor.offset_y = self._offset_y
            self._active_info = info
            self._state = "active"
            self._connected_at = time.time()
            usb = self._channels["usb"]
            usb.update(reported=True, connected=True,
                       connected_at=self._connected_at,
                       last_seen_at=self._connected_at,
                       peer=info.get("product") or "aoa-accessory")
            self._last_error = None
            self._log("activate", info)
            return {"state": "active", "device": info,
                    "connection": self._connection_locked()}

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
            was_active = self._state == "active"
            self._mark_disconnected_locked("reset")
            self._device = None
            self._executor = None
            self._active_info = None
            self._state = "scanned" if self._devices else "idle"
            self._last_error = "; ".join(errors) or None
            self._log("reset", {"state": self._state, "errors": errors,
                                "wasActive": was_active,
                                "lastDisconnect": self._last_disconnect})
            return {"state": self._state, "errors": errors,
                    "connection": self._connection_locked()}

    # -- offset / calibration ---------------------------------------------
    def set_offset(self, offset_x, offset_y) -> dict:
        """setOffset micro-adjustment: validate, store panel-side, and
        push into the live executor when a session is active."""
        try:
            ox, oy = float(offset_x), float(offset_y)
        except (TypeError, ValueError):
            raise BackendError("offsetX/offsetY must be numbers")
        if abs(ox) > 500 or abs(oy) > 500:
            raise BackendError(
                "offset out of range (max +/-500px); a bigger error is "
                "a screen-size/calibration problem, not an offset")
        with self._lock:
            self._offset_x, self._offset_y = ox, oy
            applied = False
            if self._executor is not None:
                self._executor.offset_x = ox
                self._executor.offset_y = oy
                applied = True
            self._log("set-offset", {"offsetX": ox, "offsetY": oy,
                                     "appliedLive": applied})
            return {"offsetX": ox, "offsetY": oy, "appliedLive": applied,
                    "screen": self._screen_locked()}

    def five_point_test(self, hold_ms=1200) -> dict:
        """Press corners + centre (inset from the edges) so the
        operator can read landing spots with pointer-location on and
        judge scale/offset error before touching setOffset."""
        try:
            hold = int(hold_ms)
        except (TypeError, ValueError):
            raise BackendError("holdMs must be a number")
        if not 200 <= hold <= 3000:
            raise BackendError("holdMs must be 200..3000")
        with self._lock:
            screen = self._screen_locked()
        w, h = screen["width"], screen["height"]
        points = [(100, 200), (w - 100, 200), (w // 2, h // 2),
                  (100, h - 200), (w - 100, h - 200)]
        results = []
        for x, y in points:
            ack = self.inject({"type": "press", "x": x, "y": y,
                               "durationMs": hold})
            results.append({"x": x, "y": y, "ok": ack["ok"]})
            time.sleep(0.4)
        with self._lock:
            self._log("five-point-test", {"points": results,
                                          "holdMs": hold})
        return {"points": results, "holdMs": hold, "screen": screen}

    # -- manual / test injection -------------------------------------------
    _CONVENIENCE_KEYS = {"home": "home", "back": "back",
                         "recents": "menu"}

    def _expand_command(self, command) -> list:
        """Map panel convenience actions onto executor commands.
        Returns a list (text expands to one key command per char)."""
        ctype = command.get("type") or command.get("cmd")
        if ctype in self._CONVENIENCE_KEYS:
            return [{"type": "key", "key": self._CONVENIENCE_KEYS[ctype]}]
        if ctype == "openNotification":
            with self._lock:
                screen = self._screen_locked()
            w = screen["width"]
            return [{"type": "swipe", "x1": w // 2, "y1": 0,
                     "x2": w // 2, "y2": int(screen["height"] * 0.4),
                     "durationMs": 250}]
        if ctype == "paste":
            return [{"type": "key", "key": "v", "modifiers": ["ctrl"]}]
        if ctype == "text":
            text = command.get("text")
            if not isinstance(text, str) or not text:
                raise BackendError("text command requires non-empty text")
            if len(text) > 200:
                raise BackendError("text too long (max 200 chars)")
            bad = [c for c in text if not (32 <= ord(c) < 127)]
            if bad:
                raise BackendError(
                    "HID keyboard cannot type %r directly; put the text "
                    "on the phone clipboard (setClip) and use paste "
                    "(Ctrl+V) instead" % "".join(bad[:8]))
            return [{"type": "key",
                     "key": "space" if c == " " else c.lower(),
                     "modifiers": ["shift"] if c.isupper() else []}
                    for c in text]
        if ctype == "setOffset":
            return [command]
        return [command]

    def inject(self, command) -> dict:
        """Run one manual/test command through the same executor as
        WS/USB/BLE.  Convenience types (home/back/recents/
        openNotification/text/paste) expand onto executor commands."""
        if not isinstance(command, dict):
            raise BackendError("command must be a JSON object")
        expanded = self._expand_command(dict(command))
        with self._lock:
            if self._state != "active" or self._executor is None:
                if self._usb_external and not self.dry_run:
                    raise BackendError(
                        "AOA device is owned by a running serve-usb "
                        "process; panel inject would fight it for the "
                        "bulk endpoints. Stop serve-usb and activate "
                        "from the panel, or inject via the usb channel")
                raise BackendError(
                    "device is not active (state=%s); scan and activate "
                    "first" % self._state)
            results = []
            last_id = None
            for item in expanded:
                item = dict(item)
                item.setdefault("id", uuid.uuid4().hex[:8])
                last_id = item["id"]
                try:
                    results.append(self._executor.execute(
                        self._executor.parse(item)))
                except CommandError as exc:
                    self._log("inject-failed",
                              {"type": item.get("type"),
                               "error": str(exc)})
                    raise BackendError(str(exc)) from exc
                except Exception as exc:
                    # A device/transport failure mid-inject means the
                    # USB link dropped; surface it as a disconnect with
                    # the session duration instead of a bare error.
                    self._last_error = str(exc)
                    self._mark_disconnected_locked(
                        "inject transport failure: %s" % exc)
                    raise BackendError(
                        "USB link lost during inject: %s" % exc) from exc
            if (command.get("type") or command.get("cmd")) == "setOffset":
                self._offset_x = self._executor.offset_x
                self._offset_y = self._executor.offset_y
            self._log("inject", {"id": last_id,
                                 "type": command.get("type")})
            return {"id": last_id, "ok": True,
                    "result": results[-1] if len(results) == 1 else results}


# --------------------------------------------------------------------------
# HTTP panel + JSON API (stdlib only, no auth by design for now)
# --------------------------------------------------------------------------

_PANEL_HTML = '<!doctype html>\n<html lang="zh-CN"><head><meta charset="utf-8">\n<title>hid-host 主控后台</title>\n<meta name="viewport" content="width=device-width,initial-scale=1">\n<style>\n*{box-sizing:border-box}body{font-family:system-ui,-apple-system,"PingFang SC","Microsoft YaHei",sans-serif;margin:0;background:#f4f6f9;color:#1f2937}\nheader{background:#1e293b;color:#fff;padding:14px 20px;display:flex;flex-wrap:wrap;gap:10px;align-items:center;justify-content:space-between}\nheader h1{font-size:19px;margin:0}header .sub{font-size:12px;color:#94a3b8}\n.badge{display:inline-block;padding:2px 10px;border-radius:999px;font-size:12px;background:#334155;color:#e2e8f0}\n.badge.on{background:#166534}.badge.warn{background:#92400e}\nmain{max-width:1180px;margin:0 auto;padding:16px}\n.cards{display:grid;grid-template-columns:repeat(auto-fit,minmax(150px,1fr));gap:12px;margin-bottom:14px}\n.card{background:#fff;border:1px solid #e2e8f0;border-radius:10px;padding:14px}\n.card .num{font-size:26px;font-weight:700}.card .lab{font-size:12px;color:#64748b;margin-top:2px}\n.card .extra{font-size:12px;color:#475569;margin-top:6px;word-break:break-all}\nsection{background:#fff;border:1px solid #e2e8f0;border-radius:10px;padding:16px;margin-bottom:14px}\nsection h2{font-size:16px;margin:0 0 12px}\nbutton{padding:8px 14px;margin:3px 4px 3px 0;border:1px solid #cbd5e1;border-radius:8px;background:#fff;cursor:pointer;font-size:14px}\nbutton:hover{background:#f1f5f9}button.primary{background:#2563eb;color:#fff;border-color:#2563eb}\nbutton.danger{background:#dc2626;color:#fff;border-color:#dc2626}\ninput,select{padding:7px 9px;border:1px solid #cbd5e1;border-radius:8px;font-size:14px}\ninput[type=number]{width:96px}label{font-size:13px;color:#475569;margin-right:8px}\ntable{width:100%;border-collapse:collapse;font-size:13px}\nth,td{text-align:left;padding:8px 6px;border-bottom:1px solid #e2e8f0;vertical-align:top}\nth{color:#64748b;font-weight:600}.mono{font-family:ui-monospace,Menlo,monospace}\n.pill{display:inline-block;padding:1px 8px;border-radius:999px;font-size:12px;background:#e2e8f0}\n.pill.on{background:#dcfce7;color:#166534}.pill.off{background:#fee2e2;color:#991b1b}\n.row{display:flex;flex-wrap:wrap;gap:6px;align-items:center;margin:6px 0}\n.hint{font-size:12px;color:#64748b}.warn{color:#b91c1c}\n#logs{background:#0f172a;color:#dbeafe;border-radius:8px;padding:12px;height:300px;overflow:auto;font-family:ui-monospace,Menlo,monospace;font-size:12px;white-space:pre-wrap;word-break:break-all}\n#toast{position:fixed;right:16px;bottom:16px;background:#1e293b;color:#fff;padding:10px 16px;border-radius:8px;display:none;max-width:90vw;font-size:13px;z-index:9}\n.grid2{display:grid;grid-template-columns:1fr 1fr;gap:14px}\n@media(max-width:760px){.grid2{grid-template-columns:1fr}main{padding:10px}table{font-size:12px}}\n</style></head><body>\n<header>\n <div><h1>hid-host 主控后台</h1><div class="sub">OTG / AOA HID · USB · WS · BLE 三通道 · 无鉴权（测试阶段，仅可信局域网）</div></div>\n <div><span class="badge" id="stateBadge">状态 …</span> <span class="badge" id="clock">—</span></div>\n</header>\n<main>\n <div class="cards" id="cards"></div>\n\n <section><h2>设备</h2>\n  <div class="row">\n   <button class="primary" onclick="scan()">扫描 USB 设备</button>\n   <label>VID <input id="vid" placeholder="0x339b" style="width:96px"></label>\n   <label>PID <input id="pid" placeholder="0x107d" style="width:96px"></label>\n   <label class="warn"><input type="checkbox" id="confirm"> 手机在手边（激活切 accessory 可能断 adb）</label>\n   <button onclick="activate()">激活 / 注册 HID</button>\n   <button class="danger" onclick="if(confirm(\'重置会话？将 stopAll 并注销 HID\'))api(\'/api/reset\',{})">重置</button>\n  </div>\n  <div id="devices"><p class="hint">尚未扫描。点「扫描 USB 设备」纳管本机 USB。</p></div>\n  <p class="hint" id="modes"></p>\n </section>\n\n <div class="grid2">\n <section><h2>手动操作</h2>\n  <div class="row"><label>X <input id="x" type="number" value="540"></label>\n   <label>Y <input id="y" type="number" value="1200"></label>\n   <button class="primary" onclick="inject({type:\'click\',x:+x.value,y:+y.value})">点击</button>\n   <button onclick="inject({type:\'doubleClick\',x:+x.value,y:+y.value})">双击</button>\n   <button onclick="inject({type:\'press\',x:+x.value,y:+y.value,durationMs:600})">长按</button></div>\n  <div class="row">\n   <button onclick="swipeDir(\'up\')">上滑</button><button onclick="swipeDir(\'down\')">下滑</button>\n   <button onclick="swipeDir(\'left\')">左滑</button><button onclick="swipeDir(\'right\')">右滑</button>\n   <button onclick="inject({type:\'openNotification\'})">下拉通知栏</button></div>\n  <div class="row">\n   <button onclick="inject({type:\'home\'})">Home</button>\n   <button onclick="inject({type:\'back\'})">Back</button>\n   <button onclick="inject({type:\'recents\'})">Recents</button>\n   <button class="danger" onclick="inject({type:\'stopAll\'})">stopAll 释放全部</button></div>\n  <div class="row"><label>按键 <input id="keyName" placeholder="enter / esc / tab" style="width:150px"></label>\n   <button onclick="inject({type:\'key\',key:keyName.value||\'enter\'})">发送按键</button>\n   <button onclick="inject({type:\'paste\'})">粘贴 Ctrl+V</button></div>\n  <div class="row"><label>文本 <input id="textVal" placeholder="ASCII 文本" style="width:200px"></label>\n   <button onclick="inject({type:\'text\',text:textVal.value})">逐字输入</button></div>\n  <p class="hint">HID 键盘不能直接输入中文：先在手机脚本里 setClip("哈哈哈") 写剪贴板，再点「粘贴 Ctrl+V」。</p>\n </section>\n\n <section><h2>坐标校准</h2>\n  <p id="calib" class="hint">—</p>\n  <div class="row"><label>offsetX <input id="offX" type="number" value="0"></label>\n   <label>offsetY <input id="offY" type="number" value="0"></label>\n   <button class="primary" onclick="setOffset()">下发 setOffset</button>\n   <button onclick="offX.value=0;offY.value=0;setOffset()">清零</button></div>\n  <div class="row"><label>每点按住 ms <input id="holdMs" type="number" value="1200"></label>\n   <button onclick="fivePoint()">五点落点测试</button></div>\n  <p class="hint">绝对坐标 Digitizer（0–32767）。先开手机「指针位置」，跑五点看落点：四角同向偏 = offset 问题；越靠边偏越多 = 尺寸/校准来源问题。分辨率由手机 hello 自动上报，--screen-width/height 为手动覆盖。</p>\n </section>\n </div>\n\n <section><h2>任务与实时日志</h2>\n  <div class="row">\n   <label><input type="checkbox" id="follow" checked> 跟随最新</label>\n   <button onclick="clearLogs()">清空日志</button>\n   <span class="hint" id="logMeta"></span></div>\n  <div id="logs"></div>\n </section>\n</main>\n<div id="toast"></div>\n<script>\nconst $=id=>document.getElementById(id);\nlet lastSeq=0, screenW=1080, screenH=2400;\nfunction toast(m){const t=$(\'toast\');t.textContent=m;t.style.display=\'block\';setTimeout(()=>t.style.display=\'none\',4200)}\nfunction fmtDur(s){if(s==null)return \'-\';s=Math.floor(s);return Math.floor(s/3600)+\'h\'+Math.floor(s%3600/60)+\'m\'+(s%60)+\'s\'}\nasync function api(path,body){try{const r=await fetch(path,{method:\'POST\',headers:{\'Content-Type\':\'application/json\'},body:JSON.stringify(body||{})});\n const d=await r.json();if(!r.ok||d.ok===false)toast(\'失败：\'+(d.error||r.status));else toast(\'成功\');refresh();pullLogs();return d}\n catch(e){toast(\'请求失败：\'+e)}}\nfunction scan(){api(\'/api/scan\',{})}\nfunction activate(){api(\'/api/activate\',{vid:$(\'vid\').value||null,pid:$(\'pid\').value||null,confirm:$(\'confirm\').checked})}\nfunction inject(command){api(\'/api/inject\',{command})}\nfunction swipeDir(d){const cx=screenW/2,cy=screenH/2,dx=screenW*0.35,dy=screenH*0.3;\n const m={up:[cx,cy+dy,cx,cy-dy],down:[cx,cy-dy,cx,cy+dy],left:[cx+dx,cy,cx-dx,cy],right:[cx-dx,cy,cx+dx,cy]}[d];\n inject({type:\'swipe\',x1:m[0],y1:m[1],x2:m[2],y2:m[3],durationMs:300})}\nfunction setOffset(){api(\'/api/offset\',{offsetX:+$(\'offX\').value,offsetY:+$(\'offY\').value})}\nfunction fivePoint(){toast(\'五点测试进行中，看手机落点…\');api(\'/api/calibrate/five-point\',{holdMs:+$(\'holdMs\').value})}\nasync function clearLogs(){await api(\'/api/logs/clear\',{});$(\'logs\').textContent=\'\';lastSeq=0;pullLogs()}\nfunction chanCard(name,ch){const st=ch.connected?(\'已连接 \'+fmtDur(ch.durationSeconds)):ch.reported?\'未连接\':\'未上报\';\n const extra=(ch.peer?(\'对端 \'+ch.peer+\'<br>\'):\'\')+(ch.heartbeatAgeSeconds!=null?(\'心跳 \'+Math.floor(ch.heartbeatAgeSeconds)+\'s 前<br>\'):\'\')+\n (ch.lastDisconnect?(\'上次断线 \'+ch.lastDisconnect.time+\' \'+ch.lastDisconnect.reason+\'<br>\'):\'\')+\'断线 \'+ch.disconnectCount+\' 次\';\n return \'<div class="card"><div class="num" style="font-size:19px">\'+name+\'</div><div class="lab">\'+st+\'</div><div class="extra">\'+extra+\'</div></div>\'}\nasync function refresh(){try{const r=await fetch(\'/api/status\');const d=await r.json();\n screenW=(d.screen&&d.screen.width)||1080;screenH=(d.screen&&d.screen.height)||2400;\n $(\'stateBadge\').textContent=\'状态 \'+d.state+(d.dryRun?\'（dry-run）\':\'\');\n $(\'stateBadge\').className=\'badge \'+(d.state===\'active\'?\'on\':\'warn\');\n $(\'clock\').textContent=(d.serverTime||\'\')+\' · 运行 \'+fmtDur(d.uptimeSeconds);\n const o=d.overview||{},ch=d.channels||{};\n $(\'cards\').innerHTML=\n  \'<div class="card"><div class="num">\'+(o.deviceCount??0)+\'</div><div class="lab">总设备（已扫描）</div><div class="extra">USB accessory 在线 \'+(o.usbOnline??0)+\' 台</div></div>\'+\n  chanCard(\'USB 通道\',ch.usb||{})+chanCard(\'WS network 通道\',ch.network||{})+chanCard(\'BLE 通道\',ch.ble||{})+\n  \'<div class="card"><div class="num">\'+(o.disconnectTotal??0)+\'</div><div class="lab">累计断线次数</div><div class="extra">\'+(o.usbExternal?\'serve-usb 进程占用 AOA，面板注入已禁用\':\'面板可激活注入\')+\'</div></div>\';\n const devs=d.devices||[];\n $(\'devices\').innerHTML=devs.length?(\'<table><tr><th>VID:PID</th><th>模式</th><th>产品</th><th>序列号</th><th>adb</th><th>HID</th></tr>\'+\n  devs.map(v=>\'<tr><td class="mono">\'+v.vid+\':\'+v.pid+\'</td><td><span class="pill \'+(v.accessory?\'on\':\'\')+\'">\'+(v.mode===\'accessory\'?\'配件 accessory\':\'普通 normal\')+\'</span></td><td>\'+(v.manufacturer||\'\')+\' \'+(v.product||\'\')+\'</td><td class="mono">\'+(v.serial||\'-\')+\'</td><td>\'+(v.adbInterface?\'accessory+adb\':\'-\')+\'</td><td>\'+(v.hidRegistered?\'<span class="pill on">已注册</span>\':\'未注册\')+\'</td></tr>\').join(\'\')+\'</table>\')\n  :\'<p class="hint">暂无设备。先刷新 USB 设备以纳管本机。</p>\';\n $(\'modes\').textContent=\'模式：\'+JSON.stringify(d.modes||{})+(d.lastError?\' · 最近错误：\'+d.lastError:\'\');\n const s=d.screen||{};\n $(\'calib\').innerHTML=\'生效尺寸 <b>\'+s.width+\'×\'+s.height+\'</b> · 来源 <b>\'+s.source+\'</b> · offset (\'+s.offsetX+\', \'+s.offsetY+\')\'+\n  (s.calibration?(\'<br>校准详情 <span class="mono">\'+JSON.stringify(s.calibration)+\'</span>\'):\'\');\n if(document.activeElement!==$(\'offX\'))$(\'offX\').value=s.offsetX||0;\n if(document.activeElement!==$(\'offY\'))$(\'offY\').value=s.offsetY||0;\n}catch(e){$(\'stateBadge\').textContent=\'状态获取失败\'}}\nasync function pullLogs(){try{const r=await fetch(\'/api/logs?limit=200&since=\'+lastSeq);const d=await r.json();\n if(d.logs&&d.logs.length){const el=$(\'logs\');\n  el.textContent+=d.logs.map(e=>\'#\'+e.seq+\' \'+e.time+\' [\'+e.event+\'] \'+(e.detail==null?\'\':JSON.stringify(e.detail))).join(\'\\n\')+\'\\n\';\n  if(el.textContent.length>60000)el.textContent=el.textContent.slice(-40000);\n  if($(\'follow\').checked)el.scrollTop=el.scrollHeight}\n lastSeq=d.nextSeq||lastSeq;$(\'logMeta\').textContent=\'已拉取至 #\'+lastSeq}catch(e){}}\nrefresh();pullLogs();setInterval(refresh,3000);setInterval(pullLogs,2000);\n</script></body></html>\n'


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
            elif self.path == "/api/health":
                self._json(200, manager.health())
            elif self.path == "/api/logs" or self.path.startswith(
                    "/api/logs?"):
                limit, since = 100, 0
                if "?" in self.path:
                    for pair in self.path.split("?", 1)[1].split("&"):
                        key, _, value = pair.partition("=")
                        try:
                            if key == "limit":
                                limit = max(0, min(500, int(value)))
                            elif key == "since":
                                since = max(0, int(value))
                        except ValueError:
                            pass
                self._json(200, manager.logs(limit, since=since))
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
                elif self.path == "/api/offset":
                    result = manager.set_offset(payload.get("offsetX"),
                                                payload.get("offsetY"))
                elif self.path == "/api/calibrate/five-point":
                    result = manager.five_point_test(
                        payload.get("holdMs", 1200))
                elif self.path == "/api/logs/clear":
                    result = manager.clear_logs()
                elif self.path.startswith("/api/channels/"):
                    result = manager.report_channel(
                        self.path.rsplit("/", 1)[-1],
                        payload.get("event"), peer=payload.get("peer"),
                        reason=payload.get("reason"),
                        calibration=payload.get("calibration"))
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
