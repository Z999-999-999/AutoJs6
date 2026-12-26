#!/usr/bin/env python3
"""Host backend (control panel) for hid-host: overview / devices / scan /
activate / reset / manual inject / coordinate calibration / live logs,
no authentication (test-stage decision 2026-12-21;
a SaaS cloud-control backend may replace this later).

    python3 cli.py serve-backend --host 0.0.0.0 --port 8770   # trusted LAN only

ONE process does everything, with one INDEPENDENT session per
phone: each device gets its own AoaDevice, CommandExecutor, built-in
USB direct NDJSON channel thread (phone script transport:"usb"),
calibration/offset and channel state, so several phones can be
activated and injected concurrently without interfering.  Panel
operations route to the checked device's session.  No separate
serve-usb process is needed (it remains for headless use); serve /
serve-ble may still report in via --backend-url with a device
identity.  On start the panel scans and auto-takes-over every phone
already in accessory mode (--no-auto-activate disables); a
normal-mode phone cannot register HID directly (AOA HID only works
in accessory mode) and is never switched without the operator
clicking its row activate + confirm -- that one step switches mode
and registers HID.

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
    POST /api/scan      -> {devices: [{vid, pid, accessory, kind, id,
                            action: {type, label, enabled, reason}, ...}]}
                           kind is accessory|phone|other; ``devices``
                           holds phone-class rows only, hubs/controllers
                           go to ``otherDevices`` so the phone is not
                           buried among USB infrastructure.
    POST /api/activate  -> {vid, pid, confirm: true} switch/register HID;
                           or {device: {vid, pid, serial}, confirm: true}
                           to act on the row the operator selected
    POST /api/reset     -> stopAll + unregister + close, back to scanned;
                           optional {device: {...}} target check
    POST /api/inject    -> {command: {type: click|doubleClick|press|swipe|
                            key|text|paste|home|back|recents|
                            openNotification|setOffset|stopAll, ...}}
                           (home/back/recents/openNotification/text/paste
                           are panel conveniences mapped onto the same
                           CommandExecutor path; text is ASCII-only, use
                           paste = Ctrl+V for Chinese from the clipboard).
                           inject/offset/five-point/reset accept a
                           {device: {vid, pid, serial, bus, address}}
                           target and route to that phone's own
                           session; with several sessions and no target
                           the error asks the operator to check one.
    POST /api/offset    -> {offsetX, offsetY} setOffset micro-adjustment;
                           stored panel-side and pushed to the live
                           executor when active, applied on next activate
    GET  /api/cloud/status -> cloud control (云控一期): server info
                            (ws://...:8766 + token), registered cloud
                            devices, groups, task list + counts
    GET  /api/cloud/scripts -> script library list (no source)
    GET  /api/cloud/scripts/<id> -> one script incl. source
    POST /api/cloud/scripts -> {name, source, description?} upload
                            a .js script into the library
    POST /api/cloud/scripts/update -> {scriptId|id, name?, source?,
                            description?} edit (source change bumps
                            version)
    POST /api/cloud/scripts/delete -> {scriptId|id}
    POST /api/cloud/task   -> {name?, scriptId? | source, params,
                            requires, timeoutMs,
                            expireAt|expireMinutes,
                            deviceId|deviceIds|group|all, taskId?}
                            dispatch from the script library by
                            scriptId (preferred) or inline source
                            (advanced); idempotent taskId
    POST /api/cloud/task/stop -> {taskId, deviceId?} remote stop
    GET  /api/cloud/logs?taskId=&deviceId=&afterSeq=&limit=
                        -> per-task log lines reported by the phone
    POST /api/cloud/token  -> {regenerate|noToken|token} rotate the
                            cloud WS token (phones must reconnect)
    POST /api/calibrate/five-point
                        -> {holdMs} press the five calibration points
                           (corners + centre) so the operator can read
                           the landing spots with pointer-location on

    A legacy external serve-usb reporting in is surfaced as
    usbExternal with a banner telling the operator to stop it (the
    panel has the channel built in now); row actions stay enabled as
    a take-over attempt instead of disabling the whole page.

Safety: activation switches the phone into AOA accessory mode, which can
drop ADB.  It therefore requires an explicit ``confirm: true`` (the panel
checkbox "phone is in hand") and is never triggered by scan/status.
Bind defaults to loopback; a non-loopback bind has NO auth by design for
now, so only use it on a trusted LAN.
"""

from __future__ import annotations

import collections
import json
import queue
import re
import subprocess
import secrets
import socket
import threading
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from aoa_hid import (ACCESSORY_PIDS, ACCESSORY_VID, AoaDevice, AoaError,
                     RecordingDevice, scan_usb_devices)
from commands import CommandError, CommandExecutor, make_ack, parse_command
from usb_channel import NdjsonDecoder, encode_message, handle_line

try:
    from cloud import CloudError, CloudManager, CloudWebSocketServer
except Exception:  # cloud.py missing/broken: panel still serves HID
    CloudError = CloudManager = CloudWebSocketServer = None


class BackendError(RuntimeError):
    """Client-safe backend error (bad state, missing confirm, ...)."""


class _MemoryBulkChannel:
    """In-memory bulk stream for dry-run / tests: feed() injects phone
    NDJSON lines, written ACKs collect in ``outbox``.  read() raises
    TimeoutError on poll timeout (like a pyusb bulk timeout) and
    returns b"" once closed, so the channel loop treats both the
    same as the real BulkChannel."""

    def __init__(self):
        self._inbox = queue.Queue()
        self.outbox = []
        self._closed = False

    def feed(self, data: bytes) -> None:
        self._inbox.put(data)

    def read(self, size: int) -> bytes:
        if self._closed and self._inbox.empty():
            return b""
        try:
            return self._inbox.get(timeout=0.2)
        except queue.Empty:
            if self._closed:
                return b""
            raise TimeoutError("bulk read timed out")

    def write(self, data: bytes) -> None:
        self.outbox.append(data)

    def close(self) -> None:
        self._closed = True


class _Session:
    """One phone's independent HID session: its own AoaDevice,
    CommandExecutor, bulk NDJSON thread, calibration/offset and
    channel state.  Sessions never share mutable state, so several
    phones can be activated and injected concurrently."""

    def __init__(self, key, ident, device, executor, offset_x, offset_y,
                 hid_registered=True, app_listening=True):
        self.key = key
        self.ident = ident          # accessory-mode {vid,pid,serial,bus,address}
        self.device = device
        self.executor = executor
        self.exec_lock = threading.Lock()
        self.usb_thread = None
        self.usb_channel_obj = None
        self.usb_stop = threading.Event()
        self.gen = 0
        self.connected_at = time.time()
        self.offset_x = offset_x
        self.offset_y = offset_y
        self.info = None
        # USB has two distinct sub-states: HID injection (host
        # registers virtual touch/keyboard, phone shows no popup)
        # vs the App bulk channel (phone App opens the accessory
        # bulk endpoint; first time Android pops a permission
        # dialog).  bulk_connected only turns true once the App
        # actually says hello over bulk.
        # Two independent switches: HID registration (host-side,
        # no popup) and App-channel listening (host waits; the
        # phone App connects and taps Allow first time).
        self.hid_registered = hid_registered
        self.app_listening = app_listening
        self.bulk_connected = False
        self.bulk_connected_at = None
        self.last_hello_at = None
        self.hello_identity = {}
        self.app_disconnected_at = None
        self.app_requested_at = None
        self.activation_source = "manual"
        self.scan_misses = 0  # consecutive scans without this phone
        self.usb_channel_state = DeviceManager._blank_channel()
        self.usb_channel_state.update(
            reported=True, connected=True,
            connected_at=self.connected_at,
            last_seen_at=self.connected_at,
            peer="aoa-bulk (built-in)", built_in_session=True,
            device=dict(ident))


class DeviceManager:
    """Owns one independent HID session per phone.

    Each attached phone (serial preferred, vid:pid+bus/address as
    fallback identity) gets its own _Session; panel operations route
    to the checked device's session.  A normal-mode phone cannot
    register HID directly -- AOA HID registration only works in
    accessory mode -- so row activate = switch to accessory +
    register HID in one confirmed step, per device.
    """

    def __init__(self, dry_run: bool = False, screen_w=None, screen_h=None,
                 auto_activate: bool = True, ws_enabled: bool = True,
                 ws_port: int = 8765, ws_token=None,
                 ws_no_token: bool = False,
                 cloud_enabled: bool = True, cloud_port: int = 8766,
                 cloud_token=None, cloud_no_token: bool = False):
        self.dry_run = dry_run
        self.screen_w = screen_w
        self.screen_h = screen_h
        self.auto_activate = auto_activate
        # Insert-to-activate: normal-mode phone plugged in gets
        # switched to accessory + HID registered + App listening,
        # no popup (HID side).  Default on; panel toggle.
        self.auto_insert = auto_activate
        # Two independent insert switches (persisted by panel):
        # auto_hid = switch+register HID (no popup);
        # auto_app = request App channel connection.
        self.auto_hid = auto_activate
        self.auto_app = auto_activate
        self.state_file = None
        self.auto_stable_seconds = 2.0
        self._auto_seen = {}
        # serial -> last hello identity (hardwareId/deviceId/model),
        # persisted so a panel restart still merges the USB row with
        # the cloud row before the App bulk channel reconnects.
        self._hello_by_serial = {}
        self._adb_ip_cache = {}
        self._adb_ip_cache_at = 0.0
        self._auto_failures = {}
        self._lock = threading.RLock()
        self._sessions = {}            # key -> _Session
        self._pending_offsets = {}     # key -> (x, y) pre-activation
        self._suppressed = set()       # keys manually reset: no auto
        self._watcher_thread = None
        self._watcher_stop = threading.Event()
        self._state = "idle"
        self._scanned = False
        self._devices = []
        self._last_error = None
        self._logs = collections.deque(maxlen=500)
        self._log_seq = 0
        self._started_at = time.time()
        self._offset_x = 0.0
        self._offset_y = 0.0
        self._usb_external = False
        self._connected_at = None
        self._last_disconnect = None
        self._disconnect_count = 0
        self.heartbeat_timeout = 75.0
        # Global aggregate per transport (overview cards) plus
        # per-device reported channels keyed (name, ident-key) so
        # WS/BLE reports land on their own row only.
        self._channels = {name: self._blank_channel()
                          for name in ("usb", "network", "ble")}
        self._reported = {}
        # Disconnect visibility: per-device last disconnect + ghost
        # rows for phones that vanished (cable pulled) so the panel
        # still shows WHICH device dropped, when and why.
        self._device_disconnects = {}
        self._recent_disconnects = collections.deque(maxlen=20)
        self._ghost_rows = {}
        # Built-in WS remote channel (panel process, default :8765):
        # phones connect in (transport:"network"), hello identity
        # (deviceId/model/serial) attributes each client to its own
        # device row/session; no separate serve process needed.
        self.ws_enabled = ws_enabled
        self.ws_port = ws_port
        self.ws_token = ws_token
        self.ws_no_token = ws_no_token
        self.ws_host = None
        self.ws_server = None
        self.ws_thread = None
        self.ws_error = None
        self._ws_clients = {}   # peer -> client entry
        self._ws_devices = {}   # identity key -> device entry
        # Cloud control (云控一期, same process, own WS port 8766):
        # phones register/heartbeat, panel dispatches inline tasks.
        # Cloud state shows alongside (never instead of) HID state.
        self.cloud_enabled = cloud_enabled and CloudManager is not None
        self.cloud_port = cloud_port
        self.cloud_token = cloud_token or None
        self.cloud_no_token = bool(cloud_no_token)
        self.cloud_host = None
        self.cloud_server = None
        self.cloud_thread = None
        self.cloud_error = (None if CloudManager is not None
                            else "cloud.py 不可用，云控已禁用")
        self.cloud = (CloudManager(
            token=self.cloud_token, no_token=self.cloud_no_token,
            on_event=self._cloud_event,
            on_state_change=self._cloud_state_changed) if CloudManager else None)
        # Persisted panel state (auto switches + WS token) loads last:
        # _load_auto_state reads self.ws_token, so it must run after the
        # WS fields above exist. Loading earlier raised AttributeError,
        # which the loader swallowed, and the panel generated a fresh
        # WS token on every restart (phones then got 401).
        self._load_auto_state(
            ws_token_explicit=bool(ws_token),
            ws_no_token_explicit=bool(ws_no_token),
            cloud_token_explicit=bool(cloud_token),
            cloud_no_token_explicit=bool(cloud_no_token))
        if self.cloud is not None:
            self.cloud.set_token(token=self.cloud_token,
                                 no_token=self.cloud_no_token)

    # Compat views (first session) for older callers/tests.
    @property
    def _device(self):
        s = self._first_session()
        return s.device if s else None

    @_device.setter
    def _device(self, value):
        pass

    @property
    def _executor(self):
        s = self._first_session()
        return s.executor if s else None

    @_executor.setter
    def _executor(self, value):
        pass

    @property
    def _active_info(self):
        s = self._first_session()
        return s.info if s else None

    @_active_info.setter
    def _active_info(self, value):
        pass

    @property
    def _usb_channel_obj(self):
        s = self._first_session()
        return s.usb_channel_obj if s else None

    @_usb_channel_obj.setter
    def _usb_channel_obj(self, value):
        pass

    def _first_session(self):
        return next(iter(self._sessions.values()), None)

    @staticmethod
    def _blank_channel() -> dict:
        return {"reported": False, "connected": False, "peer": None,
                "connected_at": None, "last_seen_at": None,
                "last_disconnect": None, "disconnect_count": 0,
                "calibration": None, "device": None,
                "built_in_session": False}

    # -- identity ----------------------------------------------------------
    @staticmethod
    def _ident_of(row) -> dict:
        return {"vid": str(row.get("vid") or "").lower().replace("0x", ""),
                "pid": str(row.get("pid") or "").lower().replace("0x", ""),
                "serial": row.get("serial") or None,
                "bus": row.get("bus"), "address": row.get("address")}

    @staticmethod
    def _key_of(ident) -> str:
        if ident.get("serial"):
            return "serial:%s" % ident["serial"]
        return "%s:%s@%s/%s" % (ident.get("vid"), ident.get("pid"),
                                ident.get("bus"), ident.get("address"))

    @classmethod
    def _row_key(cls, row) -> str:
        return cls._key_of(cls._ident_of(row))

    @staticmethod
    def _ident_matches(ident, row) -> bool:
        if not ident:
            return False
        if ident.get("serial") and row.get("serial"):
            return str(ident["serial"]) == str(row["serial"])
        if (ident.get("bus") is not None
                and ident.get("address") is not None
                and row.get("bus") is not None
                and row.get("address") is not None):
            return (ident["bus"] == row["bus"]
                    and ident["address"] == row["address"]
                    and ident.get("vid") == str(row.get("vid")).lower())
        return (ident.get("vid") == str(row.get("vid")).lower()
                and (not ident.get("pid")
                     or ident.get("pid") == str(row.get("pid")).lower())
                and (not ident.get("serial")
                     or str(ident["serial"])
                     == str(row.get("serial") or "")))

    def _session_for_row_locked(self, row):
        if row is None:
            return None
        key = self._row_key(row)
        if key in self._sessions:
            return self._sessions[key]
        for s in self._sessions.values():
            if self._ident_matches(s.ident, row):
                return s
        return None

    def _sync_state_locked(self):
        self._state = ("active" if self._sessions
                       else "scanned" if self._devices else "idle")
        first = self._first_session()
        self._connected_at = first.connected_at if first else None
        usb = self._channels["usb"]
        if self._sessions:
            usb.update(reported=True, connected=True,
                       peer="aoa-bulk (built-in) x%d" % len(self._sessions)
                       if len(self._sessions) > 1 else "aoa-bulk (built-in)",
                       built_in_session=True,
                       connected_at=min(s.connected_at
                                        for s in self._sessions.values()),
                       last_seen_at=time.time(),
                       device=dict(first.ident) if first else None)
        elif usb.get("built_in_session"):
            usb.update(connected=False, connected_at=None,
                       built_in_session=False)

    # -- logs --------------------------------------------------------------
    def _log(self, event, detail=None):
        self._log_seq += 1
        self._logs.append({
            "seq": self._log_seq,
            "time": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
            "event": event,
            "detail": detail,
        })

    def logs(self, limit: int = 100, since: int = 0) -> dict:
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

    # -- connection / channel state ---------------------------------------
    def _connection_locked(self, session=None) -> dict:
        if session is not None:
            return {
                "connected": True,
                "connectedSince": time.strftime(
                    "%Y-%m-%dT%H:%M:%S%z",
                    time.localtime(session.connected_at)),
                "durationSeconds": round(
                    time.time() - session.connected_at, 1),
                "lastDisconnect": self._last_disconnect,
                "disconnectCount": self._disconnect_count}
        first = self._first_session()
        if first is not None:
            return self._connection_locked(first)
        return {"connected": False, "connectedSince": None,
                "durationSeconds": None,
                "lastDisconnect": self._last_disconnect,
                "disconnectCount": self._disconnect_count}

    def _channel_view(self, name, ch) -> dict:
        now = time.time()
        return {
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
            "device": ch.get("device"),
            "builtIn": name == "usb",
            "builtInSession": bool(ch.get("built_in_session")),
        }

    def _channel_drop_locked(self, name, ch, reason):
        ident = ch.get("device") or {}
        code = self._reason_code(reason, name)
        self._record_disconnect_locked(
            (self._key_of(ident) if ident.get("vid") else None),
            ident, name, code)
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
        self._ws_heartbeat_check_locked(now)
        out = {}
        for name, ch in self._channels.items():
            if (name != "usb" and ch["connected"]
                    and ch["last_seen_at"] is not None
                    and now - ch["last_seen_at"] > self.heartbeat_timeout):
                self._channel_drop_locked(
                    name, ch,
                    "heartbeat timeout (no report for %.0fs)"
                    % (now - ch["last_seen_at"]))
            out[name] = self._channel_view(name, ch)
        sessions = list(self._sessions.values())
        ws_entries = list(self._ws_devices.values())
        if ws_entries or self.ws_server is not None:
            connected = [e for e in ws_entries
                         if e["channel"]["connected"]]
            out["network"].update(
                reported=True,
                connected=bool(connected),
                peer=", ".join(sorted(
                    str(e.get("peer")) for e in connected)) or None,
                connectedSince=(
                    time.strftime(
                        "%Y-%m-%dT%H:%M:%S%z",
                        time.localtime(min(
                            e["channel"]["connected_at"]
                            for e in connected
                            if e["channel"]["connected_at"])))
                    if connected else None),
                durationSeconds=(
                    round(now - min(
                        e["channel"]["connected_at"] for e in connected
                        if e["channel"]["connected_at"]), 1)
                    if connected else None),
                lastSeen=(
                    time.strftime(
                        "%Y-%m-%dT%H:%M:%S%z",
                        time.localtime(max(
                            e["channel"]["last_seen_at"]
                            for e in ws_entries
                            if e["channel"]["last_seen_at"])))
                    if any(e["channel"]["last_seen_at"]
                           for e in ws_entries) else None),
                disconnectCount=sum(
                    e["channel"]["disconnect_count"]
                    for e in ws_entries),
                builtIn=True, wsClients=len(connected))
        out["usb"].update(
            hidRegistered=any(s.hid_registered for s in sessions),
            hidRegisteredCount=sum(
                1 for s in sessions if s.hid_registered),
            appListeningCount=sum(
                1 for s in sessions if s.app_listening),
            bulkConnected=any(self._bulk_live(s) for s in sessions),
            bulkConnectedCount=sum(
                1 for s in sessions if self._bulk_live(s)),
            bulkWaiting=any(s.app_listening and not self._bulk_live(s)
                            for s in sessions),
            bulkWaitingCount=sum(
                1 for s in sessions
                if s.app_listening and not self._bulk_live(s)),
            lastHelloAt=(
                time.strftime(
                    "%Y-%m-%dT%H:%M:%S%z",
                    time.localtime(max(
                        s.last_hello_at for s in sessions
                        if s.last_hello_at)))
                if any(s.last_hello_at for s in sessions) else None))
        return out

    def report_channel(self, name, event, peer=None, reason=None,
                       calibration=None, device=None) -> dict:
        """Record a serve/serve-ble process report, attributed to
        the device identity it carries (per-row channel column)."""
        if name not in self._channels:
            raise BackendError("unknown channel: %s" % name)
        if event not in ("connected", "heartbeat", "disconnected",
                         "inject-failed"):
            raise BackendError("unknown channel event: %s" % event)
        ident = None
        if isinstance(device, dict) and device.get("vid"):
            ident = {"vid": str(device.get("vid")).lower().replace(
                         "0x", ""),
                     "pid": str(device.get("pid") or "").lower().replace(
                         "0x", ""),
                     "serial": device.get("serial") or None,
                     "bus": device.get("bus"),
                     "address": device.get("address")}
        with self._lock:
            targets = [self._channels[name]]
            if ident:
                key = (name, self._key_of(ident))
                per = self._reported.setdefault(key, self._blank_channel())
                per["device"] = ident
                targets.append(per)
            for ch in targets:
                ch["reported"] = True
                ch["last_seen_at"] = time.time()
                if peer:
                    ch["peer"] = str(peer)
                if isinstance(calibration, dict):
                    ch["calibration"] = calibration
                if ident:
                    ch["device"] = ident
            if name == "usb" and not self._sessions:
                self._usb_external = event in ("connected", "heartbeat")
            if event in ("connected", "heartbeat"):
                for ch in targets:
                    if not ch["connected"]:
                        ch["connected"] = True
                        ch["connected_at"] = time.time()
                self._log("channel-connected",
                          {"channel": name, "peer": peer,
                           "device": ident})
            elif event == "disconnected":
                for ch in targets:
                    if ch["connected"]:
                        self._channel_drop_locked(
                            name, ch, reason or "reported disconnect")
                    else:
                        self._log("channel-disconnect",
                                  {"channel": name,
                                   "reason": reason
                                   or "reported disconnect",
                                   "alreadyDown": True})
            else:
                self._log("channel-inject-failed",
                          {"channel": name, "reason": reason})
            return {"channel": name,
                    "channels": self._channels_locked()}

    # -- device classification ---------------------------------------------
    _PHONE_VIDS = {
        "18d1", "339b", "2717", "22b8", "04e8", "12d1", "2a70", "22d9",
        "2d95", "0fce", "1004", "0bb4", "17ef", "19d2", "05c6", "0e8d",
        "1782", "2ae5", "0fca", "0930", "04dd", "1ebf", "2b4c", "3310",
    }
    _NON_PHONE_CLASSES = {"01", "03", "07", "08", "09", "0e"}

    @classmethod
    def _device_kind(cls, item) -> str:
        if item.get("accessory"):
            return "accessory"
        vid = str(item.get("vid", "")).lower().replace("0x", "")
        classes = {str(c).lower().replace("0x", "")
                   for c in item.get("interfaceClasses") or []}
        device_class = str(item.get("deviceClass") or "").lower()
        device_class = device_class.replace("0x", "")
        if classes & {"ff", "06", "02", "0a"}:
            return "phone"
        if vid in cls._PHONE_VIDS:
            return "phone"
        if device_class in cls._NON_PHONE_CLASSES:
            return "other"
        if classes and classes <= cls._NON_PHONE_CLASSES:
            return "other"
        return "phone"

    def _classify_locked(self, devices) -> list:
        """Annotate rows; action/hidRegistered are per-device (its
        own session), never blocked by another phone's session."""
        out = []
        for dev in devices:
            item = dict(dev)
            pid = str(item.get("pid", "")).lower()
            if item.get("wsOnly"):
                item["mode"] = "ws"
                item["kind"] = "ws"
            elif item.get("cloudOnly"):
                item["mode"] = "cloud"
                item["kind"] = "cloud"
            else:
                item["mode"] = ("accessory" if item.get("accessory")
                                else "normal")
                item["kind"] = self._device_kind(item)
            ident = self._ident_of(item)
            if item.get("wsOnly"):
                item["id"] = "ws:" + str(item.get("wsKey") or "")
                item["key"] = str(item.get("wsKey") or "")
            elif item.get("cloudOnly"):
                item["id"] = "cloud:" + str(item.get("deviceId") or "")
                item["key"] = "cloud:" + str(
                    item.get("deviceId") or "")
            else:
                item["id"] = "%s:%s:%s:%s:%s" % (
                    item.get("vid"), item.get("pid"),
                    item.get("serial") or "",
                    item.get("bus") if item.get("bus") is not None else "",
                    item.get("address")
                    if item.get("address") is not None else "")
                item["key"] = self._key_of(ident)
            item["adbInterface"] = bool(item.get("accessory")
                                        and pid == "2d01")
            session = (self._session_for_row_locked(item)
                       if item["kind"] not in ("other", "ws", "cloud")
                       else None)
            item["sessionActive"] = session is not None
            item["activationSource"] = (
                session.activation_source if session else None)
            item["hidRegistered"] = bool(
                session is not None and session.hid_registered)
            item["appChannelListening"] = bool(
                session is not None and session.app_listening)
            item["appChannelConnected"] = bool(
                session is not None and self._bulk_live(session))
            if item["kind"] == "cloud":
                action = {"type": "none", "label": "云控设备",
                          "enabled": False,
                          "reason": "手机经云控 WS 连入（无 USB/WS "
                                    "HID 行）；在下方云控区下发任务，"
                                    "HID 注入需该手机 USB 插入并激活"}
            elif item["kind"] == "ws":
                action = {"type": "none", "label": "WS 远程设备",
                          "enabled": False,
                          "reason": "手机经 WS 连入（无 USB 行）；"
                                    "HID 注入需该手机 USB 插入并"
                                    "激活，或改走 USB App 通道"}
            elif item["kind"] == "other":
                action = {"type": "none", "label": "不可激活",
                          "enabled": False,
                          "reason": "非手机 USB 设备（hub/键盘/存储等），"
                                    "不能切换 accessory / 注册 HID"}
            elif session is not None:
                action = {"type": "reset", "label": "已注册 · 重置",
                          "enabled": True,
                          "reason": "该设备 HID 已注册（独立会话），"
                                    "重置只影响这台"}
            elif self._usb_external and item["kind"] == "accessory":
                action = {"type": "register",
                          "label": "接管激活（停掉 serve-usb）",
                          "enabled": True,
                          "reason": "检测到外部 serve-usb 上报；面板已"
                                    "内置 USB 通道，停掉它后点此接管"}
            elif item["kind"] == "accessory":
                action = {"type": "register", "label": "注册 HID",
                          "enabled": True,
                          "reason": "已在配件模式，直接为这台注册 HID"}
            else:
                action = {"type": "activate",
                          "label": "激活 / 注册 HID",
                          "enabled": True,
                          "reason": "普通 USB 模式不能直接注册 HID"
                                    "（AOA 协议限制）；点此一步完成："
                                    "切配件模式 + 注册 HID，可能断 adb"}
            item["action"] = action
            item["activatable"] = bool(action["enabled"]
                                       and action["type"] in
                                       ("activate", "register"))
            item["screen"] = (self._screen_locked(session)
                              if session else None)
            out.append(item)
        return out

    # -- target resolution ---------------------------------------------------
    @staticmethod
    def _parse_usb_id(value, field):
        if value is None:
            return None
        if isinstance(value, int):
            return value
        text = str(value).strip().lower()
        if not text:
            return None
        try:
            return int(text, 16)
        except ValueError:
            raise BackendError("%s 不是有效的 USB id: %r" % (field, value))

    def _resolve_target_locked(self, device, vid=None, pid=None):
        """Resolve checked-device payload to (vid, pid, matched row).
        Matching prefers serial, then bus/address, then vid:pid."""
        serial = bus = address = None
        if isinstance(device, dict):
            vid = device.get("vid", vid)
            pid = device.get("pid", pid)
            serial = device.get("serial")
            bus = device.get("bus")
            address = device.get("address")
        elif isinstance(device, str) and device:
            parts = device.split(":")
            if len(parts) >= 2:
                vid, pid = parts[0], parts[1]
            serial = parts[2] if len(parts) > 2 and parts[2] else None
            bus = int(parts[3]) if len(parts) > 3 and parts[3] else None
            address = (int(parts[4])
                       if len(parts) > 4 and parts[4] else None)
        vid_i = self._parse_usb_id(vid, "vid")
        pid_i = self._parse_usb_id(pid, "pid")
        matched = None
        if self._devices and (vid_i is not None or serial):
            rows = self._classify_locked(self._devices)
            ident = {"vid": "%04x" % vid_i if vid_i is not None else "",
                     "pid": "%04x" % pid_i if pid_i is not None else "",
                     "serial": serial, "bus": bus, "address": address}
            cands = [r for r in rows if self._ident_matches(ident, r)]
            if len(cands) > 1 and not serial and bus is None:
                raise BackendError(
                    "有多台 %04x:%04x 设备，请在列表勾选具体一台"
                    "（按序列号/总线地址区分）" % (vid_i or 0, pid_i or 0))
            matched = cands[0] if cands else None
            if matched is None and device:
                raise BackendError(
                    "选中设备不在最近扫描列表中，请重新扫描后再操作")
            if matched is not None and matched["kind"] == "other":
                raise BackendError(
                    "选中设备是非手机 USB 设备，不能激活 / 注册 HID")
        return vid_i, pid_i, matched

    def _resolve_session_locked(self, device, action_label):
        """Session for an operation: checked device's own session;
        no device -> the only session; ambiguous -> readable error."""
        if device:
            if isinstance(device, dict):
                key = device.get("key") or ""
                if key in self._sessions:
                    return self._sessions[key]
                entry = self._ws_entry_for_target_locked(device)
                if entry is not None:
                    session = self._session_for_ws_entry_locked(entry)
                    if session is None:
                        raise BackendError(
                            "%s 的目标设备经 WS 连入但尚未激活 HID；"
                            "先 USB 插入该手机并在后台点"
                            "「注册 HID」（插入自动激活），"
                            "或改走 USB App 通道" % action_label)
                    return session
            _v, _p, matched = self._resolve_target_locked(device)
            session = self._session_for_row_locked(matched)
            if session is None:
                raise BackendError(
                    "%s 的目标设备尚未激活；先对选中设备点"
                    "「激活 / 注册 HID」（普通模式需先切配件模式，"
                    "一步完成）" % action_label)
            return session
        if len(self._sessions) == 1:
            return self._first_session()
        if not self._sessions:
            raise BackendError(
                "device is not active; scan and click "
                "activate/register on the phone row first")
        raise BackendError(
            "%s 有多台已激活设备，请勾选要操作的那台" % action_label)

    # -- per-row channels ----------------------------------------------------
    def _device_channels_locked(self, devices) -> None:
        candidates = [d for d in devices if d["kind"] != "other"]
        for row in devices:
            per = {}
            session = self._session_for_row_locked(row)
            for name in ("usb", "network", "ble"):
                ch = None
                if name == "usb" and session is not None:
                    ch = session.usb_channel_state
                if name == "network" and ch is None:
                    entry = self._ws_device_for_row_locked(row, session)
                    if entry is not None:
                        ch = entry["channel"]
                if ch is None:
                    for (rname, _k), reported in self._reported.items():
                        if rname != name:
                            continue
                        ident = reported.get("device")
                        if ident and self._ident_matches(ident, row):
                            # Ambiguous ident matching >1 row: none.
                            hits = [d for d in devices
                                    if self._ident_matches(ident, d)]
                            if len(hits) == 1:
                                ch = reported
                            break
                    if ch is None:
                        glob = self._channels[name]
                        if (glob["reported"] and not glob.get("device")
                                and len(candidates) == 1
                                and candidates[0] is row
                                and not (name == "usb"
                                         and self._sessions)):
                            ch = glob
                if ch is not None and ch["reported"]:
                    per[name] = self._channel_view(name, ch)
                else:
                    per[name] = {
                        "reported": False, "connected": False,
                        "peer": None, "connectedSince": None,
                        "durationSeconds": None, "lastSeen": None,
                        "heartbeatAgeSeconds": None,
                        "lastDisconnect": None, "disconnectCount": 0,
                        "calibration": None, "device": None}
            # USB sub-states: HID injection (no popup) vs App bulk
            # channel (first open pops a permission dialog).
            usb = per["usb"]
            usb["hidRegistered"] = bool(
                (session is not None and session.hid_registered)
                or (session is None and row.get("hidRegistered")))
            usb["appListening"] = bool(
                session is not None and session.app_listening)
            if session is not None:
                usb["bulkConnected"] = bool(self._bulk_live(session))
                usb["bulkWaiting"] = bool(session.app_listening
                                          and not self._bulk_live(session))
                usb["bulkConnectedSince"] = (
                    time.strftime(
                        "%Y-%m-%dT%H:%M:%S%z",
                        time.localtime(session.bulk_connected_at))
                    if session.bulk_connected_at
                    and usb["bulkConnected"] else None)
                usb["bulkDurationSeconds"] = (
                    round(time.time() - session.bulk_connected_at, 1)
                    if session.bulk_connected_at
                    and usb["bulkConnected"] else None)
                usb["lastHelloAt"] = (
                    time.strftime(
                        "%Y-%m-%dT%H:%M:%S%z",
                        time.localtime(session.last_hello_at))
                    if session.last_hello_at else None)
                usb["appRequested"] = bool(
                    session.app_requested_at
                    and not self._bulk_live(session))
                usb["appRequestedAt"] = (
                    time.strftime(
                        "%Y-%m-%dT%H:%M:%S%z",
                        time.localtime(session.app_requested_at))
                    if session.app_requested_at else None)
            else:
                # External serve-usb report: bulk is what it reports.
                usb["bulkConnected"] = bool(usb.get("connected"))
                usb["bulkWaiting"] = False
                usb["appListening"] = bool(usb.get("connected"))
                usb["bulkConnectedSince"] = usb.get("connectedSince")
                usb["bulkDurationSeconds"] = usb.get("durationSeconds")
                usb["lastHelloAt"] = usb.get("lastSeen")
                usb["appRequested"] = False
                usb["appRequestedAt"] = None
            row["channels"] = per
            row["cloud"] = self._cloud_for_row_locked(row, session)
            hello = session.hello_identity if session else {}
            row["hardwareId"] = (
                row.get("hardwareId") or hello.get("hardwareId")
                or (row["cloud"] or {}).get("hardwareId") or "")
            row["helloIdentity"] = dict(hello)
            row["displayName"] = self._device_label(
                self._ident_of(row), hello, row)
            disc = (self._device_disconnects.get(row.get("key"))
                    or self._device_disconnects.get(
                        (row.get("key") or "") + ":app"))
            row["lastDisconnect"] = disc
            row["disconnected"] = bool(
                row.get("ghost") or (disc and session is None))

    def _adb_ip_by_serial_locked(self):
        """serial -> wlan IP via adb (accessory+adb phones only).

        The cloud registry knows the phone by peer IP + hardwareId,
        the USB scan knows it by serial; neither side carries the
        other's key until the App bulk hello lands (which needs a
        permission tap).  adb bridges the two: same physical phone,
        serial from USB, IP from wlan0, peer IP from cloud.
        Cached; failures return the last known map.
        """
        now = time.time()
        if now - self._adb_ip_cache_at < 30:
            return self._adb_ip_cache
        self._adb_ip_cache_at = now
        try:
            out = subprocess.run(
                ["adb", "devices"], capture_output=True, text=True,
                timeout=5).stdout
            serials = [ln.split()[0] for ln in out.splitlines()[1:]
                       if len(ln.split()) >= 2
                       and ln.split()[1] == "device"]
            mapping = {}
            for serial in serials:
                try:
                    ip_out = subprocess.run(
                        ["adb", "-s", serial, "shell", "ip", "-f",
                         "inet", "addr", "show", "wlan0"],
                        capture_output=True, text=True,
                        timeout=5).stdout
                except Exception:
                    continue
                m = re.search(r"inet (\d+\.\d+\.\d+\.\d+)/", ip_out)
                if m:
                    mapping[serial] = m.group(1)
            if mapping:
                self._adb_ip_cache = mapping
        except Exception:
            pass
        return self._adb_ip_cache

    def _learn_cloud_identity_locked(self, rows):
        """Merge cloud rows into USB rows lacking hello identity.

        Match order: adb serial<->peer-IP (exact), then unique
        model (exactly one USB row and one online cloud device
        share the model).  Learned identity persists in
        helloBySerial so restarts keep one row per phone.
        """
        if self.cloud is None:
            return
        views = [v for v in self.cloud.status()["devices"]
                 if v.get("online")]
        if not views:
            return
        usb_rows = [r for r in rows if r.get("serial")
                    and not r.get("cloudOnly") and not r.get("wsOnly")]
        if not usb_rows:
            return
        unmatched = [v for v in views
                     if not self._cloud_matches_any_row_locked(v, rows)]
        if not unmatched:
            return
        ip_by_serial = self._adb_ip_by_serial_locked()
        changed = False
        for view in unmatched:
            peer_ip = str(view.get("peer") or "").rsplit(":", 1)[0]
            target = None
            if peer_ip:
                for row in usb_rows:
                    if ip_by_serial.get(str(row.get("serial"))) == peer_ip:
                        target = row
                        break
            if target is None and view.get("model"):
                same = [r for r in usb_rows
                        if str(r.get("product") or "") == str(view["model"])]
                same_views = [v for v in views
                              if str(v.get("model") or "") == str(view["model"])]
                if len(same) == 1 and len(same_views) == 1:
                    target = same[0]
            if target is None:
                continue
            if view.get("hardwareId"):
                target["hardwareId"] = view["hardwareId"]
            if view.get("deviceId"):
                target["deviceId"] = view["deviceId"]
            serial = str(target.get("serial") or "")
            if serial:
                ident = dict(self._hello_by_serial.get(serial) or {})
                ident.update({k: view[k] for k in
                              ("hardwareId", "deviceId", "model")
                              if view.get(k)})
                ident["serial"] = serial
                if self._hello_by_serial.get(serial) != ident:
                    self._hello_by_serial[serial] = ident
                    changed = True
        if changed:
            self._save_auto_state_locked()

    def _split_devices_locked(self):
        present = list(self._devices)
        present_keys = {self._key_of(self._ident_of(d))
                        for d in present}
        for key, ghost in list(self._ghost_rows.items()):
            if key in present_keys:
                self._ghost_rows.pop(key, None)
                continue
            g = dict(ghost)
            g["ghost"] = True
            present.append(g)
        rows = self._classify_locked(present)
        # Enrich USB rows with the session hello identity BEFORE the
        # WS/cloud merge checks below: hardwareId/deviceId only live
        # in hello (the raw USB scan row has neither), so matching
        # against the bare row never hits and the same phone got a
        # second cloud-only row next to its USB row.
        for row in rows:
            session = self._session_for_row_locked(row)
            hello = dict(self._hello_by_serial.get(
                str(row.get("serial") or "")) or {})
            if session:
                hello.update(session.hello_identity or {})
            if hello.get("hardwareId") and not row.get("hardwareId"):
                row["hardwareId"] = hello["hardwareId"]
            if hello.get("deviceId") and not row.get("deviceId"):
                row["deviceId"] = hello["deviceId"]
        self._learn_cloud_identity_locked(rows)
        # WS-only phones (no matching USB row) get their own row;
        # a WS identity matching a USB row merges into that row.
        for key, entry in list(self._ws_devices.items()):
            if self._ws_matches_any_row_locked(entry, rows):
                continue
            ident = entry.get("identity") or {}
            rows.append({
                "vid": "", "pid": "", "accessory": False,
                "wsOnly": True, "wsKey": key,
                "manufacturer": ident.get("manufacturer") or "",
                "product": (ident.get("deviceName")
                            or ident.get("model") or "WS 手机"),
                "serial": ident.get("serial"),
                "hardwareId": ident.get("hardwareId"),
                "deviceId": ident.get("deviceId"),
                "peer": entry.get("peer"),
                "bus": None, "address": None,
            })
        # Cloud-only phones (registered on :8766, no USB/WS-HID row
        # with a matching deviceId/serial) get their own row too, so
        # cloud state is visible next to HID state for every phone.
        if self.cloud is not None:
            for view in self.cloud.status()["devices"]:
                if self._cloud_matches_any_row_locked(view, rows):
                    continue
                rows.append({
                    "vid": "", "pid": "", "accessory": False,
                    "cloudOnly": True,
                    "manufacturer": "",
                    "product": (view.get("deviceName")
                                or view.get("model") or "云控手机"),
                    "serial": view.get("serial"),
                    "hardwareId": view.get("hardwareId"),
                    "deviceId": view.get("deviceId"),
                    "peer": view.get("peer"),
                    "bus": None, "address": None,
                })
        rows = self._classify_locked(
            [r for r in rows
             if not r.get("wsOnly") and not r.get("cloudOnly")]) + \
            self._classify_locked(
                [r for r in rows
                 if r.get("wsOnly") or r.get("cloudOnly")])
        self._device_channels_locked(rows)
        phones = [r for r in rows if r["kind"] != "other"]
        others = [r for r in rows if r["kind"] == "other"]
        return phones, others

    def status(self) -> dict:
        with self._lock:
            self._sync_state_locked()
            devices, other_devices = self._split_devices_locked()
            first = self._first_session()
            return {
                "state": self._state,
                "scanned": self._scanned,
                "usbExternal": self._usb_external,
                "autoInsert": self.auto_insert,
                "autoHid": self.auto_hid,
                "autoApp": self.auto_app,
                "dryRun": self.dry_run,
                "device": first.info if first else None,
                "sessions": [{
                    "key": s.key, "device": dict(s.ident),
                    "info": s.info,
                    "connectedSince": time.strftime(
                        "%Y-%m-%dT%H:%M:%S%z",
                        time.localtime(s.connected_at)),
                    "durationSeconds": round(
                        time.time() - s.connected_at, 1),
                    "screen": self._screen_locked(s),
                } for s in self._sessions.values()],
                "sessionCount": len(self._sessions),
                "devices": devices,
                "otherDevices": other_devices,
                "otherCount": len(other_devices),
                "modes": {
                    "usb": ("accessory" if any(d["accessory"]
                                               for d in devices)
                            else "normal" if devices else "none-scanned"),
                    "hid": ("registered" if self._sessions
                            else "not-registered"),
                    "adb": ("accessory+adb" if any(d["adbInterface"]
                                                   for d in devices)
                            else "unknown"),
                    "ws": ("built-in ws://%s:%s" % (
                        self.ws_host or "0.0.0.0",
                        self._ws_actual_port())
                        if self.ws_server is not None
                        else "built-in (not started)"),
                    "ble": "separate-process (cli.py serve-ble)",
                    "cloud": ("built-in ws://%s:%s" % (
                        self.cloud_host or "0.0.0.0",
                        self._cloud_actual_port())
                        if self.cloud_server is not None
                        else "built-in (not started)"),
                },
                "screen": self._screen_locked(first),
                "overview": self._overview_locked(devices),
                "uptimeSeconds": round(time.time() - self._started_at, 1),
                "serverTime": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
                "connection": self._connection_locked(),
                "channels": self._channels_locked(),
                "ws": self._ws_info_locked(),
                "cloud": self._cloud_status_locked(),
                "recentDisconnects": list(self._recent_disconnects)[:5],
                "lastError": self._last_error,
                "logCount": len(self._logs),
            }

    def _screen_locked(self, session=None) -> dict:
        width, height = self.screen_w, self.screen_h
        source = "manual" if width and height else "default"
        calib = None
        offset_x, offset_y = self._offset_x, self._offset_y
        if session is not None:
            offset_x, offset_y = session.offset_x, session.offset_y
            calib = getattr(session.executor, "calibration", None) or None
            if session.executor.default_screen_w:
                width = session.executor.default_screen_w
                height = session.executor.default_screen_h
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
                "offsetX": offset_x, "offsetY": offset_y,
                "calibration": calib}

    def _overview_locked(self, devices) -> dict:
        channels = self._channels_locked()
        return {
            "deviceCount": len(devices),
            "otherCount": sum(1 for d in self._devices
                              if self._device_kind(d) == "other"),
            "usbOnline": sum(1 for d in devices if d.get("accessory")),
            "sessionCount": len(self._sessions),
            "channelsOnline": sum(1 for c in channels.values()
                                  if c["connected"]),
            "disconnectTotal": sum(c["disconnectCount"]
                                   for c in channels.values()),
            "usbExternal": self._usb_external,
            "hidRegisteredCount": sum(
                1 for s in self._sessions.values()
                if s.hid_registered),
            "appListeningCount": sum(
                1 for s in self._sessions.values()
                if s.app_listening),
            "bulkConnectedCount": sum(
                1 for s in self._sessions.values()
                if self._bulk_live(s)),
            "bulkWaitingCount": sum(
                1 for s in self._sessions.values()
                if s.app_listening and not self._bulk_live(s)),
            "wsConnectedCount": sum(
                1 for e in self._ws_devices.values()
                if e["channel"]["connected"]),
            "cloudOnlineCount": (
                self.cloud.status()["counts"]["online"]
                if self.cloud is not None else 0),
            "cloudRunningCount": (
                self.cloud.status()["counts"]["running"]
                if self.cloud is not None else 0),
        }

    def health(self) -> dict:
        with self._lock:
            return {"ok": True, "state": self._state,
                    "dryRun": self.dry_run,
                    "sessionCount": len(self._sessions),
                    "uptimeSeconds": round(
                        time.time() - self._started_at, 1)}

    # -- lifecycle -----------------------------------------------------------
    def start(self, ws_host=None) -> None:
        with self._lock:
            if self._watcher_thread is not None:
                return
            self._watcher_stop.clear()
            thread = threading.Thread(target=self._watcher_loop,
                                      name="hid-panel-watcher",
                                      daemon=True)
            self._watcher_thread = thread
        try:
            self.scan()
        except Exception:
            pass
        self._maybe_auto_takeover()
        thread.start()
        if self.ws_enabled:
            self.start_ws(ws_host or "127.0.0.1")
        if self.cloud_enabled:
            self.start_cloud(ws_host or "127.0.0.1")

    def shutdown(self) -> None:
        self.stop_cloud()
        self.stop_ws()
        self._watcher_stop.set()
        with self._lock:
            sessions = list(self._sessions.values())
            self._sessions.clear()
            self._sync_state_locked()
        for s in sessions:
            self._close_session(s, "panel shutdown")

    def _watcher_loop(self) -> None:
        while not self._watcher_stop.wait(1.5):
            try:
                self._maybe_auto_takeover()
            except Exception:
                pass

    def _maybe_auto_takeover(self) -> None:
        """Auto-activate phones without a session: accessory phones
        are taken over; with auto_insert on (default) normal-mode
        phones are also switched + HID-registered + App listening
        after stable enumeration (debounce), per device, with
        failure backoff.  Manually reset/unregistered devices are
        suppressed until unplugged and re-inserted."""
        if not self.auto_activate:
            return
        self.scan(_quiet=True)
        now = time.time()
        with self._lock:
            if self._usb_external and not self._sessions:
                return
            present_keys = set()
            targets = []
            for d in self._devices:
                if self._device_kind(d) == "other":
                    continue
                key = self._row_key(d)
                present_keys.add(key)
                if d.get("serial"):
                    present_keys.add("serial:%s" % d["serial"])
                if self._session_for_row_locked(d) is not None:
                    self._auto_seen.pop(key, None)
                    continue
                if key in self._suppressed or (
                        d.get("serial") and
                        "serial:%s" % d["serial"] in self._suppressed):
                    continue
                if not self.auto_hid and not self.auto_app:
                    continue
                first = self._auto_seen.setdefault(key, now)
                if not d.get("accessory") and \
                        now - first < self.auto_stable_seconds:
                    continue
                fail = self._auto_failures.get(key)
                if fail and now < fail["next_ts"]:
                    continue
                targets.append(dict(d))
            # Unplugged: clear suppression/seen so re-insert retries.
            for key in list(self._suppressed):
                if key not in present_keys:
                    self._suppressed.discard(key)
            for key in list(self._auto_seen):
                if key not in present_keys:
                    self._auto_seen.pop(key, None)
                    self._auto_failures.pop(key, None)
        for row in targets:
            key = self._row_key(row)
            label = self._device_label(self._ident_of(row), row=row)
            try:
                result = self.activate(
                    confirm=True, _auto=True,
                    hid=self.auto_hid, app_channel=self.auto_app,
                    device={"vid": row.get("vid"), "pid": row.get("pid"),
                            "serial": row.get("serial"),
                            "bus": row.get("bus"),
                            "address": row.get("address")})
                with self._lock:
                    self._auto_failures.pop(key, None)
                    self._log("auto-activate",
                              {"device": result.get("device"),
                               "label": label,
                               "fromMode": "accessory"
                               if row.get("accessory") else "normal"})
                if self.auto_app:
                    # Auto-request App connection (silent with
                    # default grant ticked once).
                    try:
                        self.request_app_channel(
                            device=result.get("device"), confirm=True)
                    except Exception:
                        pass
            except BackendError as exc:
                with self._lock:
                    fail = self._auto_failures.setdefault(
                        key, {"count": 0, "next_ts": 0})
                    fail["count"] += 1
                    fail["next_ts"] = time.time() + min(
                        60, 5 * (2 ** min(fail["count"] - 1, 4)))
                    self._last_error = str(exc)
                    self._log("auto-activate-failed",
                              {"label": label, "error": str(exc),
                               "attempt": fail["count"],
                               "retryAfterSeconds": round(
                                   fail["next_ts"] - time.time(), 1)})

    def _load_auto_state(self, ws_token_explicit=False,
                         ws_no_token_explicit=False,
                         cloud_token_explicit=False,
                         cloud_no_token_explicit=False):
        import os
        path = os.environ.get("HID_HOST_STATE_FILE")
        if not path:
            return
        self.state_file = path
        try:
            with open(path, encoding="utf-8") as fh:
                data = json.load(fh)
            self.auto_hid = bool(data.get("autoHid", self.auto_hid))
            self.auto_app = bool(data.get("autoApp", self.auto_app))
            self.auto_insert = self.auto_hid
            if not self.ws_token and data.get("wsToken"):
                self.ws_token = str(data["wsToken"])
            # An explicit constructor token/no-token (CLI flags) wins
            # over the persisted choice; otherwise both persist.
            if not ws_token_explicit and not ws_no_token_explicit \
                    and data.get("wsNoToken"):
                self.ws_no_token = True
            if not self.cloud_token and data.get("cloudToken"):
                self.cloud_token = data["cloudToken"]
            if self.cloud is not None and data.get("cloudAuth"):
                self.cloud.import_state(data["cloudAuth"])
            if isinstance(data.get("helloBySerial"), dict):
                self._hello_by_serial = {
                    str(k): dict(v) for k, v
                    in data["helloBySerial"].items()
                    if isinstance(v, dict)}
            if not cloud_token_explicit \
                    and not cloud_no_token_explicit \
                    and data.get("cloudNoToken"):
                self.cloud_no_token = True
        except Exception:
            pass

    def _save_auto_state_locked(self):
        if not self.state_file:
            return
        try:
            with open(self.state_file, "w", encoding="utf-8") as fh:
                json.dump({"autoHid": self.auto_hid,
                           "autoApp": self.auto_app,
                           "wsToken": self.ws_token,
                           "wsNoToken": self.ws_no_token,
                           "cloudToken": self.cloud_token,
                           "cloudNoToken": self.cloud_no_token,
                           "cloudAuth": (self.cloud.export_state()
                                         if self.cloud else None),
                           "helloBySerial": self._hello_by_serial}, fh)
        except Exception:
            pass

    def set_auto_insert(self, on=None, auto_hid=None,
                        auto_app=None) -> dict:
        with self._lock:
            if on is not None:
                auto_hid = bool(on)
            if auto_hid is not None:
                self.auto_hid = bool(auto_hid)
            if auto_app is not None:
                self.auto_app = bool(auto_app)
            self.auto_insert = self.auto_hid
            self._auto_seen.clear()
            self._save_auto_state_locked()
            self._log("auto-switches",
                      {"autoHid": self.auto_hid,
                       "autoApp": self.auto_app})
            return {"autoInsert": self.auto_insert,
                    "autoHid": self.auto_hid,
                    "autoApp": self.auto_app}

    def _close_session(self, session, reason) -> None:
        session.usb_stop.set()
        channel = session.usb_channel_obj
        if channel is not None:
            try:
                channel.close()
            except Exception:
                pass
        thread = session.usb_thread
        if thread is not None and thread is not threading.current_thread():
            thread.join(timeout=2.0)
        try:
            session.executor.stop_all()
        except Exception:
            pass
        try:
            session.device.close()
        except Exception:
            pass

    _REASON_LABELS = {
        "usb-disappeared": "USB 设备消失（线材断开/接触不良）",
        "app-channel-closed": "App 通道断开（bulk 关闭）",
        "ws-heartbeat-timeout": "WS 心跳超时",
        "ble-disconnected": "蓝牙断开",
        "network-disconnected": "WS 断开",
        "reset": "手动重置",
        "manual": "手动操作",
    }

    @classmethod
    def _reason_code(cls, reason, channel="usb"):
        text = str(reason or "")
        if "disappeared" in text or "usb device" in text.lower():
            return "usb-disappeared"
        if "heartbeat" in text:
            return "ws-heartbeat-timeout"
        if channel == "ble":
            return "ble-disconnected"
        if channel == "network":
            return "network-disconnected"
        if "bulk" in text or "app" in text.lower():
            return "app-channel-closed"
        if text in ("reset", "both switches off"):
            return "reset"
        return text or "manual"

    def _device_label(self, ident, hello=None, row=None):
        hello = hello or {}
        name = (hello.get("deviceName") or hello.get("name")
                or hello.get("model")
                or (row or {}).get("product")
                or (ident or {}).get("product"))
        serial = (hello.get("serial") or (ident or {}).get("serial")
                  or (row or {}).get("serial"))
        parts = [str(name)] if name else []
        if serial:
            parts.append("SN %s" % serial)
        if not parts and ident:
            parts.append("%s:%s" % (ident.get("vid"), ident.get("pid")))
        return " · ".join(parts) or "未知设备"

    def _record_disconnect_locked(self, key, ident, channel, reason,
                                  hello=None, row=None, ghost=False):
        code = self._reason_code(reason, channel)
        entry = {
            "time": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
            "ts": time.time(), "channel": channel,
            "reason": code,
            "reasonLabel": self._REASON_LABELS.get(code, code),
            "detail": str(reason or ""),
            "device": dict(ident or {}),
            "label": self._device_label(ident, hello, row),
        }
        if key:
            self._device_disconnects[key] = entry
            if ghost and row is not None:
                self._ghost_rows[key] = dict(row)
        self._recent_disconnects.appendleft(entry)
        self._log("device-disconnect", entry)
        return entry

    def _record_reconnect_locked(self, key, ident, channel,
                                 hello=None, row=None):
        prev = self._device_disconnects.pop(key, None)
        self._ghost_rows.pop(key, None)
        if prev is None:
            return None
        downtime = round(time.time() - prev["ts"], 1)
        entry = {"channel": channel, "device": dict(ident or {}),
                 "label": self._device_label(ident, hello, row),
                 "downtimeSeconds": downtime,
                 "previousReason": prev["reason"],
                 "previousReasonLabel": prev["reasonLabel"],
                 "disconnectedAt": prev["time"]}
        self._log("device-reconnect", entry)
        return entry

    def _teardown_locked(self, session, reason, suppress=False):
        """Detach one session (caller closes it); others untouched."""
        self._sessions.pop(session.key, None)
        duration = round(time.time() - session.connected_at, 1)
        self._last_disconnect = {
            "time": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
            "reason": reason, "durationSeconds": duration,
            "device": dict(session.ident)}
        self._disconnect_count += 1
        ch = session.usb_channel_state
        ch["connected"] = False
        ch["connected_at"] = None
        ch["built_in_session"] = False
        ch["last_disconnect"] = dict(self._last_disconnect)
        ch["disconnect_count"] += 1
        if suppress:
            self._suppressed.add(session.key)
            if session.ident.get("serial"):
                self._suppressed.add(
                    "serial:%s" % session.ident["serial"])
        self._sync_state_locked()
        self._log("disconnect", dict(self._last_disconnect))
        if reason not in ("reset", "both switches off"):
            row = next((dict(d) for d in self._devices
                        if self._ident_matches(session.ident, d)), None)
            if row is None:
                row = dict(session.ident, accessory=True,
                           product=session.hello_identity.get("model")
                           or session.info.get("product")
                           if session.info else None)
            self._record_disconnect_locked(
                session.key, session.ident, "usb", reason,
                hello=session.hello_identity, row=row, ghost=True)
        return session

    # -- built-in USB channel per session ------------------------------------
    def _start_usb_channel_locked(self, session) -> None:
        session.usb_stop = threading.Event()
        session.gen += 1
        thread = threading.Thread(
            target=self._usb_channel_loop,
            args=(session, session.gen, session.usb_stop),
            name="hid-panel-usb-%s" % session.key, daemon=True)
        session.usb_thread = thread
        thread.start()

    def _open_bulk(self, session):
        device = session.device
        if self.dry_run or not hasattr(device, "open_bulk_channel"):
            channel = _MemoryBulkChannel()
            with self._lock:
                session.usb_channel_obj = channel
            return channel
        channel = device.open_bulk_channel(timeout_ms=500)
        with self._lock:
            session.usb_channel_obj = channel
        return channel

    def _usb_channel_loop(self, session, gen, stop) -> None:
        reopen_delay = 0.5
        while not stop.is_set():
            try:
                channel = self._open_bulk(session)
            except Exception as exc:
                if stop.is_set():
                    return
                with self._lock:
                    self._log("usb-channel-open-failed",
                              {"device": dict(session.ident),
                               "error": str(exc)})
                    self._last_error = str(exc)
                if self._session_gone(session, gen, stop):
                    return
                stop.wait(1.0)
                continue
            with self._lock:
                self._log("usb-channel-open",
                          {"peer": "aoa-bulk (built-in)",
                           "device": dict(session.ident)})
            error = self._serve_bulk(session, channel, stop)
            if error is None:
                reopen_delay = 0.5
            with self._lock:
                if session.bulk_connected and session.app_listening:
                    session.app_disconnected_at = time.time()
                    self._record_disconnect_locked(
                        session.key + ":app", session.ident, "usb",
                        "app-channel-closed: %s" % (error or "EOF"),
                        hello=session.hello_identity)
                session.bulk_connected = False
                session.bulk_connected_at = None
            try:
                channel.close()
            except Exception:
                pass
            if stop.is_set():
                return
            with self._lock:
                self._log("usb-channel-closed",
                          {"device": dict(session.ident), "error": error})
            if self._session_gone(session, gen, stop):
                return
            # Back off claim/release churn on repeated bulk errors;
            # hammering reopen every 0.5s broke phone openAccessory.
            stop.wait(reopen_delay)
            reopen_delay = min(reopen_delay * 2, 10.0)

    def _session_gone(self, session, gen, stop) -> bool:
        if stop.is_set():
            return True
        with self._lock:
            if (gen != session.gen
                    or self._sessions.get(session.key) is not session):
                return True
        if self.dry_run:
            return False
        self.scan(_quiet=True)
        with self._lock:
            if self._sessions.get(session.key) is not session:
                return True  # scan already tore this one down
            if any(self._ident_matches(session.ident, d)
                   for d in self._devices if d.get("accessory")):
                return False
            self._teardown_locked(
                session, "usb device disappeared (bulk channel closed)")
        self._close_session(session, "disappeared")
        return True

    def _serve_bulk(self, session, channel, stop):
        decoder = NdjsonDecoder()
        while not stop.is_set():
            try:
                chunk = channel.read(4096)
            except TimeoutError:
                continue
            except Exception as exc:
                if "timed out" in str(exc) or "timeout" in str(exc):
                    continue
                return str(exc)
            if not chunk:
                # Empty poll result is "no data yet", not EOF: keep
                # the bulk interface claimed while waiting for the
                # phone App. Closing/reopening here churned
                # claim/release and broke phone openAccessory.
                stop.wait(0.05)
                continue
            try:
                lines = decoder.feed(chunk)
            except ValueError as exc:
                return "protocol error: %s" % exc
            for line in lines:
                if stop.is_set():
                    return None
                ack = None
                if not session.hid_registered:
                    try:
                        raw = json.loads(line)
                    except ValueError:
                        raw = {}
                    if isinstance(raw, dict) and (raw.get("cmd")
                            or raw.get("type")) \
                            not in ("hello", "screen", "ping",
                                    "stopAll", "setOffset"):
                        ack = {"id": raw.get("id"), "ok": False,
                               "error": "HID_NOT_REGISTERED: register "
                                        "HID in the panel first"}
                if ack is None:
                    with session.exec_lock:
                        ack = handle_line(session.executor, line)
                # Mark bulk state before the ACK: the phone shows
                # "connected" as soon as the hello ACK lands, so the
                # panel must already have bulkConnected/lastHelloAt.
                self._note_usb_command(session, line)
                try:
                    channel.write(encode_message(ack))
                except Exception as exc:
                    return str(exc)
        return None

    def _note_usb_command(self, session, line) -> None:
        try:
            raw = json.loads(line)
        except ValueError:
            return
        if not isinstance(raw, dict):
            return
        with self._lock:
            ch = session.usb_channel_state
            ch["reported"] = True
            ch["connected"] = True
            ch["last_seen_at"] = time.time()
            calib = getattr(session.executor, "calibration", None)
            if calib:
                ch["calibration"] = dict(calib)
            # Phone frames use "cmd" (HidJson.hello/screen), panel
            # inject uses "type"; commands.parse accepts both, and
            # this state marking must too -- checking only "type"
            # ACKed hello fine but never set bulkConnected.
            ctype = raw.get("cmd") or raw.get("type")
            if ctype in ("hello", "screen"):
                for field in ("deviceName", "name", "model",
                              "manufacturer", "serial", "deviceId", "hardwareId"):
                    if raw.get(field):
                        session.hello_identity[field] = str(raw[field])
                if not session.bulk_connected:
                    session.bulk_connected_at = time.time()
                    self._record_reconnect_locked(
                        session.key + ":app", session.ident, "usb",
                        hello=session.hello_identity)
                    self._record_reconnect_locked(
                        session.key, session.ident, "usb",
                        hello=session.hello_identity)
                session.bulk_connected = True
                serial = str(session.ident.get("serial") or "")
                if serial and session.hello_identity:
                    self._hello_by_serial[serial] = dict(
                        session.hello_identity)
                    self._save_auto_state_locked()
                session.app_requested_at = None
                session.last_hello_at = time.time()
                self._log("usb-" + str(ctype),
                          {"device": dict(session.ident),
                           "calibration": calib})

    @staticmethod
    def _bulk_live(session) -> bool:
        """App bulk channel actually alive, not just helloed once.

        The phone pings every 15s over bulk; no frame for 60s means
        the App process died or the cable went away without a bulk
        error, and the panel must agree with the phone UI (已断开)
        instead of showing bulkConnected forever.
        """
        if not session.bulk_connected:
            return False
        last = session.usb_channel_state.get("last_seen_at")
        return not last or (time.time() - last) < 60

    def _expire_stale_bulk_locked(self, session) -> bool:
        """Clear a helloed-once bulk flag whose heartbeat expired.

        Script end stops the phone ping thread without always
        producing a bulk EOF on the host, so bulk_connected can
        stay True forever.  Status already used _bulk_live (panel
        showed 等待手机) while request_app_channel trusted the raw
        flag and answered alreadyConnected -- the toast said
        success and nothing was re-armed.  Expire it here so every
        surface agrees and a fresh request really re-arms.
        """
        if session.bulk_connected and not self._bulk_live(session):
            session.bulk_connected = False
            session.bulk_connected_at = None
            session.app_disconnected_at = time.time()
            self._log("app-channel-stale-expired",
                      {"device": dict(session.ident),
                       "reason": "bulk heartbeat expired"})
            return True
        return False

    # -- built-in WS remote channel -------------------------------------
    def _ws_actual_port(self):
        if self.ws_server is not None:
            try:
                return self.ws_server.server_address[1]
            except Exception:
                pass
        return self.ws_port

    @staticmethod
    def _lan_ip():
        try:
            sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            try:
                sock.connect(("8.8.8.8", 80))
                return sock.getsockname()[0]
            finally:
                sock.close()
        except OSError:
            return None

    def _ws_info_locked(self) -> dict:
        port = self._ws_actual_port()
        host = self.ws_host or "127.0.0.1"
        lan = self._lan_ip() if host in ("0.0.0.0", "::", "") else host
        addresses = []
        for ip in (lan, host):
            addr = "ws://%s:%s" % (ip, port) if ip else None
            if ip and ip not in ("0.0.0.0", "::") \
                    and addr not in addresses:
                addresses.append(addr)
        return {
            "enabled": self.ws_enabled,
            "running": self.ws_server is not None,
            "host": host, "port": port,
            "addresses": addresses,
            "address": addresses[0] if addresses else None,
            "token": None if self.ws_no_token else self.ws_token,
            "tokenSet": bool(self.ws_token) and not self.ws_no_token,
            "warning": ("WS 未设 token：仅可信局域网使用，"
                        "同网任何人都能连入控制手机"
                        if self.ws_no_token or not self.ws_token else
                        "明文 ws:// 仅可信局域网；跨网请用 VPN/"
                        "反向代理或独立 serve 的 wss://"),
            "clients": sum(1 for e in self._ws_devices.values()
                           if e["channel"]["connected"]),
            "error": self.ws_error,
            "phoneHint": "手机 AutoJs6 抽屉「HID 连接」选 WS 远程，"
                         "地址填上面的 ws://局域网IP:端口，"
                         "token 填面板显示的 token，点连接",
        }

    def _resolve_ws_token_locked(self):
        if self.ws_no_token:
            return None
        if not self.ws_token:
            self.ws_token = secrets.token_urlsafe(12)
            self._save_auto_state_locked()
        return self.ws_token

    def start_ws(self, host: str) -> dict:
        with self._lock:
            if self.ws_server is not None:
                return self._ws_info_locked()
            self.ws_host = host
            token = self._resolve_ws_token_locked()
        try:
            from server import HidWebSocketServer
            dummy = CommandExecutor(RecordingDevice())
            server = HidWebSocketServer(
                (host, self.ws_port), dummy, token=token, router=self)
        except Exception as exc:
            with self._lock:
                self.ws_error = "WS 服务启动失败: %s" % exc
                self._log("ws-start-failed", {"error": str(exc),
                                              "host": host,
                                              "port": self.ws_port})
                return self._ws_info_locked()
        thread = threading.Thread(target=server.serve_forever,
                                  name="hid-panel-ws", daemon=True)
        with self._lock:
            self.ws_server = server
            self.ws_thread = thread
            self.ws_error = None
            self._log("ws-started", {k: v for k, v in self._ws_info_locked().items() if k != "token"})
        thread.start()
        with self._lock:
            return self._ws_info_locked()

    def stop_ws(self) -> None:
        with self._lock:
            server, self.ws_server = self.ws_server, None
            self.ws_thread = None
        if server is not None:
            try:
                server.shutdown()
                server.server_close()
            except Exception:
                pass

    def set_ws_token(self, token=None, regenerate: bool = False,
                     no_token: bool = False) -> dict:
        """Set/regenerate/clear the WS token; restarts the WS server
        (connected phones must reconnect with the new token)."""
        with self._lock:
            host = self.ws_host or "127.0.0.1"
            if no_token:
                self.ws_no_token = True
            elif regenerate:
                self.ws_no_token = False
                self.ws_token = secrets.token_urlsafe(12)
            elif token:
                self.ws_no_token = False
                self.ws_token = str(token)
            else:
                raise BackendError(
                    "set_ws_token 需要 token / regenerate / no_token")
            self._save_auto_state_locked()
            self._log("ws-token-changed",
                      {"tokenSet": not self.ws_no_token})
        self.stop_ws()
        if self.ws_enabled:
            return self.start_ws(host)
        with self._lock:
            return self._ws_info_locked()

    # -- cloud control (云控一期, built-in WS :8766) -------------------
    def _cloud_event(self, event, detail):
        # CloudManager calls this outside its own lock.
        self._log(event, detail)

    def _cloud_actual_port(self):
        if self.cloud_server is not None:
            try:
                return self.cloud_server.server_address[1]
            except Exception:
                pass
        return self.cloud_port

    def _cloud_info_locked(self) -> dict:
        port = self._cloud_actual_port()
        host = self.cloud_host or "127.0.0.1"
        lan = self._lan_ip() if host in ("0.0.0.0", "::", "") else host
        addresses = []
        for ip in (lan, host):
            addr = "ws://%s:%s" % (ip, port) if ip else None
            if ip and ip not in ("0.0.0.0", "::") \
                    and addr not in addresses:
                addresses.append(addr)
        counts = (self.cloud.status()["counts"]
                  if self.cloud is not None else {})
        return {
            "enabled": self.cloud_enabled,
            "running": self.cloud_server is not None,
            "host": host, "port": port,
            "addresses": addresses,
            "address": addresses[0] if addresses else None,
            "token": (None if self.cloud_no_token
                      else self.cloud_token),
            "tokenSet": bool(self.cloud_token)
                        and not self.cloud_no_token,
            "warning": ("云控未设 token：同局域网任何人都能冒充设备"
                        "连入/接收任务，仅可信局域网使用"
                        if self.cloud_no_token
                        or not self.cloud_token else
                        "明文 ws:// 仅可信局域网；云控可下发任意 "
                        "JS 执行，勿映射公网（公网需 wss + 任务"
                        "签名，见云控设计稿 §7）"),
            "clients": counts.get("online", 0),
            "error": self.cloud_error,
            "phoneHint": "手机只填中控地址 + 配对码（下方生成），"
                         "首次配对后自动保存设备 token 并续期；"
                         "旧共享 token 仍可连接并自动迁移",
        }

    def _cloud_status_locked(self) -> dict:
        info = self._cloud_info_locked()
        if self.cloud is not None:
            info.update(self.cloud.status())
        else:
            info.update({"devices": [], "groups": [], "tasks": [],
                         "counts": {"devices": 0, "online": 0,
                                    "tasks": 0, "pending": 0,
                                    "queued": 0, "running": 0}})
        return info

    def cloud_status(self) -> dict:
        with self._lock:
            return self._cloud_status_locked()

    def _resolve_cloud_token_locked(self):
        if self.cloud_no_token:
            return None
        if not self.cloud_token:
            self.cloud_token = secrets.token_urlsafe(18)
            self._save_auto_state_locked()
        return self.cloud_token

    def start_cloud(self, host: str) -> dict:
        with self._lock:
            if self.cloud_server is not None or self.cloud is None:
                return self._cloud_info_locked()
            self.cloud_host = host
            token = self._resolve_cloud_token_locked()
            self.cloud.set_token(token=token,
                                 no_token=self.cloud_no_token)
        try:
            server = CloudWebSocketServer(
                (host, self.cloud_port), self.cloud)
        except Exception as exc:
            with self._lock:
                self.cloud_error = "云控服务启动失败: %s" % exc
                self._log("cloud-start-failed",
                          {"error": str(exc), "host": host,
                           "port": self.cloud_port})
                return self._cloud_info_locked()
        thread = threading.Thread(target=server.serve_forever,
                                  name="hid-panel-cloud", daemon=True)
        with self._lock:
            self.cloud_server = server
            self.cloud_thread = thread
            self.cloud_error = None
            self._log("cloud-started", {k: v for k, v in self._cloud_info_locked().items() if k != "token"})
        thread.start()
        with self._lock:
            return self._cloud_info_locked()

    def stop_cloud(self) -> None:
        with self._lock:
            server, self.cloud_server = self.cloud_server, None
            self.cloud_thread = None
        if server is not None:
            try:
                server.shutdown()
                server.server_close()
            except Exception:
                pass

    def set_cloud_token(self, token=None, regenerate: bool = False,
                        no_token: bool = False) -> dict:
        """Set/regenerate/clear the cloud token; restarts the cloud
        WS server (connected phones must reconnect with the new
        token), mirroring set_ws_token."""
        with self._lock:
            host = self.cloud_host or "127.0.0.1"
            if no_token:
                self.cloud_no_token = True
            elif regenerate:
                self.cloud_no_token = False
                self.cloud_token = secrets.token_urlsafe(18)
            elif token:
                self.cloud_no_token = False
                self.cloud_token = str(token)
            else:
                raise BackendError(
                    "set_cloud_token 需要 token / regenerate / "
                    "no_token")
            if self.cloud is not None:
                self.cloud.set_token(
                    token=None if self.cloud_no_token
                    else self.cloud_token,
                    no_token=self.cloud_no_token)
            self._save_auto_state_locked()
            self._log("cloud-token-changed",
                      {"tokenSet": not self.cloud_no_token})
        self.stop_cloud()
        if self.cloud_enabled:
            return self.start_cloud(host)
        with self._lock:
            return self._cloud_info_locked()

    def _require_cloud(self):
        if self.cloud is None:
            raise BackendError("cloud.py 不可用，云控已禁用")
        return self.cloud

    def cloud_dispatch(self, payload: dict) -> dict:
        """Panel/API task dispatch; see cloud.CloudManager.dispatch."""
        cloud = self._require_cloud()
        if not isinstance(payload, dict):
            raise BackendError("cloud task body 必须是 JSON 对象")
        script = payload.get("script")
        source = payload.get("source")
        script_id = payload.get("scriptId") or payload.get("script_id")
        if isinstance(script, dict):
            if script.get("mode") == "library":
                script_id = script_id or script.get("scriptId") \
                    or script.get("id")
            elif script.get("mode") not in (None, "inline"):
                raise BackendError(
                    "只支持脚本库下发或 inline 源码，bundle 为二期")
            if source is None:
                source = script.get("source")
        expire_at = payload.get("expireAt")
        if expire_at is None and payload.get("expireMinutes"):
            expire_at = int((time.time()
                             + float(payload["expireMinutes"]) * 60)
                            * 1000)
        try:
            return cloud.dispatch(
                name=payload.get("name"),
                source=source,
                script_id=script_id,
                params=payload.get("params") or {},
                requires=payload.get("requires") or [],
                timeout_ms=payload.get("timeoutMs"),
                expire_at=expire_at,
                device_id=payload.get("deviceId"),
                device_ids=payload.get("deviceIds"),
                group=payload.get("group"),
                all_devices=bool(payload.get("all")),
                task_id=payload.get("taskId"),
                schedule=payload.get("schedule")
                if isinstance(payload.get("schedule"), dict) else None)
        except CloudError as exc:
            raise BackendError(str(exc))

    def cloud_stop_task(self, payload: dict) -> dict:
        cloud = self._require_cloud()
        try:
            return cloud.stop_task(payload.get("taskId"),
                                   device_id=payload.get("deviceId"))
        except CloudError as exc:
            raise BackendError(str(exc))

    def cloud_logs(self, task_id, device_id=None, after_seq=0,
                   limit=500) -> dict:
        cloud = self._require_cloud()
        try:
            return cloud.task_logs(task_id, device_id=device_id,
                                   after_seq=after_seq, limit=limit)
        except CloudError as exc:
            raise BackendError(str(exc))

    def _cloud_state_changed(self, state):
        # CloudManager callback: it may run while the cloud lock is
        # held, so never take the backend lock here (lock inversion
        # with status(), which holds backend -> cloud). Write the
        # state file directly from the snapshot we were handed.
        if not self.state_file:
            return
        try:
            with open(self.state_file, "w", encoding="utf-8") as fh:
                json.dump({"autoHid": self.auto_hid,
                           "autoApp": self.auto_app,
                           "wsToken": self.ws_token,
                           "wsNoToken": self.ws_no_token,
                           "cloudToken": self.cloud_token,
                           "cloudNoToken": self.cloud_no_token,
                           "cloudAuth": state}, fh)
        except Exception:
            pass

    def cloud_create_pairing(self, payload: dict) -> dict:
        cloud = self._require_cloud()
        try:
            return cloud.create_pairing_code(
                owner=payload.get("owner") or "default",
                ttl_hours=payload.get("ttlHours") or 24,
                max_uses=payload.get("maxUses") or 1)
        except (CloudError, ValueError, TypeError) as exc:
            raise BackendError(str(exc))

    def cloud_delete_pairing(self, payload: dict) -> dict:
        cloud = self._require_cloud()
        try:
            return cloud.delete_pairing_code(payload.get("id"))
        except CloudError as exc:
            raise BackendError(str(exc))

    def cloud_revoke_device(self, payload: dict) -> dict:
        cloud = self._require_cloud()
        try:
            return cloud.revoke_device(payload.get("deviceId"))
        except CloudError as exc:
            raise BackendError(str(exc))

    def cloud_save_wordbank(self, payload):
        try: return self._require_cloud().save_wordbank(payload.get("text"), payload.get("name"))
        except CloudError as exc: raise BackendError(str(exc))
    def cloud_sync_wordbank(self, payload):
        try: return self._require_cloud().sync_wordbank(
            device_id=payload.get("deviceId"), group=payload.get("group"),
            all_devices=bool(payload.get("all")))
        except CloudError as exc: raise BackendError(str(exc))
    def cloud_list_scripts(self) -> dict:
        return {"scripts": self._require_cloud().list_scripts()}

    def cloud_get_script(self, script_id) -> dict:
        try:
            return self._require_cloud().get_script(script_id)
        except CloudError as exc:
            raise BackendError(str(exc))

    def cloud_create_script(self, payload: dict) -> dict:
        cloud = self._require_cloud()
        name = payload.get("name")
        if not name and payload.get("filename"):
            name = str(payload["filename"]).rsplit("/", 1)[-1]
            if name.lower().endswith(".js"):
                name = name[:-3]
        try:
            return cloud.create_script(
                name=name, source=payload.get("source"),
                description=payload.get("description") or "")
        except CloudError as exc:
            raise BackendError(str(exc))

    def cloud_update_script(self, payload: dict) -> dict:
        cloud = self._require_cloud()
        try:
            return cloud.update_script(
                payload.get("scriptId") or payload.get("id"),
                name=payload.get("name"),
                source=payload.get("source"),
                description=payload.get("description"))
        except CloudError as exc:
            raise BackendError(str(exc))

    def cloud_delete_script(self, payload: dict) -> dict:
        cloud = self._require_cloud()
        try:
            return cloud.delete_script(
                payload.get("scriptId") or payload.get("id"))
        except CloudError as exc:
            raise BackendError(str(exc))

    def _cloud_matches_row_locked(self, view, row) -> bool:
        if view.get("hardwareId") and row.get("hardwareId") \
                and str(view["hardwareId"]) == str(row["hardwareId"]):
            return True
        if view.get("deviceId") and row.get("deviceId") \
                and str(view["deviceId"]) == str(row["deviceId"]):
            return True
        if view.get("serial") and row.get("serial") \
                and str(view["serial"]) == str(row["serial"]):
            return True
        return False

    def _cloud_matches_any_row_locked(self, view, rows) -> bool:
        return any(self._cloud_matches_row_locked(view, row)
                   for row in rows)

    def _cloud_for_row_locked(self, row, session=None):
        """Cloud state for one panel device row (None if this phone
        never registered on the cloud channel).  Matching is by
        deviceId (row / USB hello identity) or serial; a phone whose
        cloud deviceId matches nothing shows as its own cloud row."""
        if self.cloud is None:
            return None
        if row.get("cloudOnly"):
            return self.cloud.device_view(row.get("deviceId"))
        candidates = [row]
        hello = session.hello_identity if session else {}
        if hello:
            candidates.append({"deviceId": hello.get("deviceId"),
                               "hardwareId": hello.get("hardwareId"),
                               "serial": hello.get("serial")})
        for view in self.cloud.status()["devices"]:
            if any(self._cloud_matches_row_locked(view, cand)
                   for cand in candidates):
                return view
        return None

    @staticmethod
    def _ws_identity_of(cmd) -> dict:
        ident = {}
        for field, attr in (("deviceId", "device_id"),
                            ("deviceName", "device_name"),
                            ("model", "model"),
                            ("manufacturer", "manufacturer"),
                            ("serial", "serial"),
                            ("hardwareId", "hardware_id")):
            value = getattr(cmd, attr, None)
            if value:
                ident[field] = value
        return ident

    @staticmethod
    def _ws_key_of(identity, peer) -> str:
        if identity.get("serial"):
            return "serial:%s" % identity["serial"]
        if identity.get("deviceId"):
            return "device:%s" % identity["deviceId"]
        return "peer:%s" % str(peer).rsplit(":", 1)[0]

    def _ws_entry_locked(self, peer, identity=None):
        client = self._ws_clients.setdefault(
            peer, {"peer": peer, "key": None,
                   "connected_at": time.time()})
        key = client.get("key")
        if identity:
            new_key = self._ws_key_of(identity, peer)
            # Identity upgrade (peer -> device/serial): migrate entry.
            if key and key != new_key and key in self._ws_devices \
                    and new_key not in self._ws_devices:
                self._ws_devices[new_key] = self._ws_devices.pop(key)
            key = new_key
            client["key"] = key
        if not key:
            key = self._ws_key_of({}, peer)
            client["key"] = key
        entry = self._ws_devices.get(key)
        if entry is None:
            entry = {"key": key, "identity": {}, "peer": peer,
                     "channel": self._blank_channel()}
            entry["channel"].update(reported=True)
            self._ws_devices[key] = entry
        entry["peer"] = peer
        if identity:
            entry["identity"].update(identity)
        return entry

    def _session_for_ws_entry_locked(self, entry):
        ident = entry.get("identity") or {}
        for session in self._sessions.values():
            hello = session.hello_identity or {}
            if ident.get("serial") and (
                    str(ident["serial"]) == str(
                        session.ident.get("serial") or "")
                    or str(ident["serial"]) == str(
                        hello.get("serial") or "")):
                return session
            if ident.get("deviceId") and str(ident["deviceId"]) == str(
                    hello.get("deviceId") or ""):
                return session
            if ident.get("hardwareId") and str(
                    ident["hardwareId"]) == str(
                    hello.get("hardwareId") or ""):
                return session
        if not ident and len(self._sessions) == 1:
            # Legacy client without identity: only unambiguous when a
            # single phone session exists (old serve behaviour).
            return self._first_session()
        if len(self._sessions) == 1 and self.cloud is not None:
            # USB session hello may carry no deviceId/hardwareId yet
            # (App channel not opened since panel restart), so the
            # identity match above misses even though the phone is
            # the one registered HID session. Bind via the cloud
            # registry: same peer IP online, or same hardwareId.
            peer_ip = str(entry.get("peer") or "").rsplit(":", 1)[0]
            for view in self.cloud.status()["devices"]:
                if not view.get("online"):
                    continue
                cloud_ip = str(view.get("peer") or "").rsplit(
                    ":", 1)[0]
                if peer_ip and cloud_ip == peer_ip:
                    return self._first_session()
                if ident.get("hardwareId") and str(
                        ident["hardwareId"]) == str(
                        view.get("hardwareId") or ""):
                    return self._first_session()
        return None

    def _ws_matches_any_row_locked(self, entry, rows) -> bool:
        ident = entry.get("identity") or {}
        if ident.get("hardwareId") and self.cloud is not None:
            for view in self.cloud.status()["devices"]:
                if str(view.get("hardwareId") or "") == \
                        str(ident["hardwareId"]):
                    return True
        if self.cloud is not None and entry.get("peer"):
            ws_ip = str(entry["peer"]).rsplit(":", 1)[0]
            for view in self.cloud.status()["devices"]:
                if view.get("online") and str(
                        view.get("peer") or "").rsplit(":", 1)[0] == ws_ip:
                    return True
        session = self._session_for_ws_entry_locked(entry)
        for row in rows:
            if row.get("kind") == "other":
                continue
            if ident.get("serial") and row.get("serial") and \
                    str(ident["serial"]) == str(row["serial"]):
                return True
            if ident.get("hardwareId") and row.get("hardwareId") and \
                    str(ident["hardwareId"]) == str(row["hardwareId"]):
                return True
            if session is not None and \
                    self._session_for_row_locked(row) is session:
                return True
        return False

    def _ws_device_for_row_locked(self, row, session=None):
        if row.get("wsOnly"):
            return self._ws_devices.get(row.get("wsKey"))
        for entry in self._ws_devices.values():
            ident = entry.get("identity") or {}
            if ident.get("serial") and row.get("serial") and \
                    str(ident["serial"]) == str(row["serial"]):
                return entry
            if ident.get("hardwareId") and (
                    str(ident["hardwareId"]) ==
                    str(row.get("hardwareId") or "")
                    or (session is not None and str(ident["hardwareId"])
                        == str((session.hello_identity or {}).get(
                            "hardwareId") or ""))):
                return entry
            if session is not None and \
                    self._session_for_ws_entry_locked(entry) is session:
                return entry
        return None

    def _ws_entry_for_target_locked(self, device):
        if not isinstance(device, dict):
            return None
        key = device.get("key") or ""
        if key in self._ws_devices:
            return self._ws_devices[key]
        for entry in self._ws_devices.values():
            ident = entry.get("identity") or {}
            if device.get("serial") and ident.get("serial") and \
                    str(device["serial"]) == str(ident["serial"]):
                return entry
            if device.get("deviceId") and ident.get("deviceId") and \
                    str(device["deviceId"]) == str(ident["deviceId"]):
                return entry
        return None

    def _ws_label(self, entry):
        ident = entry.get("identity") or {}
        return (ident.get("deviceName") or ident.get("model")
                or ident.get("deviceId") or ident.get("serial")
                or entry.get("peer") or "WS 手机")

    def ws_connected(self, peer) -> None:
        with self._lock:
            entry = self._ws_entry_locked(peer)
            ch = entry["channel"]
            ch.update(reported=True, connected=True,
                      connected_at=time.time(),
                      last_seen_at=time.time(), peer=peer)
            self._log("ws-connected", {"peer": peer,
                                       "device": self._ws_label(entry)})

    def ws_seen(self, peer) -> None:
        with self._lock:
            entry = self._ws_entry_locked(peer)
            entry["channel"]["last_seen_at"] = time.time()
            if not entry["channel"]["connected"]:
                entry["channel"].update(
                    connected=True, connected_at=time.time(), peer=peer)

    def ws_disconnected(self, peer, reason) -> None:
        with self._lock:
            client = self._ws_clients.pop(peer, None)
            key = (client or {}).get("key")
            entry = self._ws_devices.get(key) if key else None
            if entry is None:
                return
            self._ws_drop_locked(entry, reason or "ws client closed")
            session = self._session_for_ws_entry_locked(entry)
            if session is not None:
                try:
                    session.executor.stop_all()
                except Exception:
                    pass

    def _ws_drop_locked(self, entry, reason):
        ch = entry["channel"]
        if not ch["connected"]:
            return
        ident = entry.get("identity") or {}
        code = ("ws-heartbeat-timeout"
                if "heartbeat" in str(reason)
                else "network-disconnected")
        self._record_disconnect_locked(
            entry["key"],
            {"serial": ident.get("serial"),
             "deviceId": ident.get("deviceId")},
            "network", code,
            hello={"deviceName": self._ws_label(entry),
                   "model": ident.get("model"),
                   "serial": ident.get("serial")})
        duration = (round(time.time() - ch["connected_at"], 1)
                    if ch["connected_at"] else None)
        ch["last_disconnect"] = {
            "time": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
            "reason": reason, "durationSeconds": duration}
        ch["disconnect_count"] += 1
        ch["connected"] = False
        ch["connected_at"] = None
        self._log("ws-disconnect",
                  {"device": self._ws_label(entry),
                   "peer": entry.get("peer"), **ch["last_disconnect"]})

    def _ws_heartbeat_check_locked(self, now):
        for entry in list(self._ws_devices.values()):
            ch = entry["channel"]
            if ch["connected"] and ch["last_seen_at"] is not None \
                    and now - ch["last_seen_at"] > \
                    self.heartbeat_timeout:
                self._ws_drop_locked(
                    entry,
                    "heartbeat timeout (no WS message for %.0fs)"
                    % (now - ch["last_seen_at"]))

    def ws_message(self, peer, text, reply) -> None:
        """Route one WS command to that phone's own HID session."""
        try:
            cmd = parse_command(text)
        except CommandError as exc:
            cmd_id = None
            try:
                cmd_id = json.loads(text).get("id")
            except Exception:
                pass
            reply(make_ack(cmd_id, False, error=str(exc)))
            return
        identity = self._ws_identity_of(cmd)
        with self._lock:
            entry = self._ws_entry_locked(peer, identity or None)
            ch = entry["channel"]
            was_connected = ch["connected"]
            ch.update(reported=True, connected=True, peer=peer,
                      last_seen_at=time.time())
            if not was_connected or ch["connected_at"] is None:
                ch["connected_at"] = time.time()
                self._record_reconnect_locked(
                    entry["key"],
                    {"serial": (entry["identity"] or {}).get("serial")},
                    "network",
                    hello={"deviceName": self._ws_label(entry)})
            session = self._session_for_ws_entry_locked(entry)
            label = self._ws_label(entry)
        if cmd.type in ("hello", "screen", "ping"):
            if session is not None:
                with session.exec_lock:
                    result = session.executor.execute(cmd)
                result = dict(result or {})
                result.update(transport="network",
                              hidRegistered=session.hid_registered,
                              device=label)
                with self._lock:
                    entry["channel"]["calibration"] = dict(
                        getattr(session.executor, "calibration", {})
                        or {})
                    for field in ("deviceName", "model",
                                  "manufacturer", "serial",
                                  "deviceId", "hardwareId"):
                        if (entry["identity"] or {}).get(field):
                            session.hello_identity[field] = \
                                entry["identity"][field]
                    self._log("ws-hello", {"device": label,
                                           "peer": peer,
                                           "session": session.key})
                reply(make_ack(cmd.id, True, result=result))
            else:
                with self._lock:
                    self._log("ws-hello", {"device": label,
                                           "peer": peer,
                                           "session": None})
                reply(make_ack(cmd.id, True, result={
                    "transport": "network", "hidRegistered": False,
                    "device": label,
                    "screenWidth": cmd.screen_w,
                    "screenHeight": cmd.screen_h,
                    "source": "ws-no-session",
                    "warning": "WS 已连入主控，但该手机尚未激活 "
                               "HID；USB 插入并在后台注册 HID "
                               "后注入才可用"}))
            return
        if cmd.type == "stopAll" and session is None:
            reply(make_ack(cmd.id, True, result={"stopped": True,
                                                 "device": label}))
            return
        if session is None or not session.hid_registered:
            reply(make_ack(
                cmd.id, False,
                error="HID_NOT_REGISTERED: %s 经 WS 已连入，"
                      "但尚未激活 HID；先 USB 插入该手机并在"
                      "主控后台点「注册 HID」（或开插入自动"
                      "激活），或改走 USB App 通道" % label))
            with self._lock:
                self._log("ws-inject-failed",
                          {"device": label, "peer": peer,
                           "type": cmd.type,
                           "error": "HID_NOT_REGISTERED"})
            return
        try:
            with session.exec_lock:
                result = session.executor.execute(cmd)
            reply(make_ack(cmd.id, True, result=result))
        except Exception as exc:
            reply(make_ack(cmd.id, False, error=str(exc)))
            with self._lock:
                self._log("ws-inject-failed",
                          {"device": label, "peer": peer,
                           "type": cmd.type, "error": str(exc)})

    # -- scan ------------------------------------------------------------------
    def scan(self, _quiet: bool = False) -> dict:
        with self._lock:
            if self.dry_run:
                if not self._devices:
                    self._devices = [{
                        "vid": "18d1", "pid": "2d01", "accessory": True,
                        "manufacturer": "hid-host",
                        "product": "aoa-hid (dry-run)",
                        "serial": "0001", "bus": 1, "address": 2,
                    }]
                error = None
            else:
                try:
                    self._devices = scan_usb_devices()
                    error = None
                except AoaError as exc:
                    self._devices = []
                    error = str(exc)
            # A session whose phone vanished from USB is a disconnect
            # for that phone only; other sessions keep running.
            gone = []
            if not self.dry_run and error is None:
                # Debounce disappearance: one missed enumeration
                # (USB busy while bulk/HID traffic runs, hub hiccup)
                # must not tear the session down -- teardown ->
                # auto-takeover -> re-register HID -> re-request App
                # channel churned the accessory and spammed
                # "USB 设备消失 / 等待手机" every cycle.  Require
                # ~6s of consecutive misses (watcher scans /1.5s).
                for session in list(self._sessions.values()):
                    if any(self._ident_matches(session.ident, d)
                           for d in self._devices
                           if d.get("accessory")):
                        session.scan_misses = 0
                        continue
                    session.scan_misses += 1
                    if session.scan_misses >= 4:
                        gone.append(self._teardown_locked(
                            session,
                            "usb device disappeared on scan"))
            self._sync_state_locked()
            self._scanned = True
            if error:
                self._last_error = error
            if not _quiet:
                self._log("scan", {"count": len(self._devices),
                                   "error": error})
            devices, other_devices = self._split_devices_locked()
            result = {"devices": devices,
                      "otherDevices": other_devices,
                      "otherCount": len(other_devices),
                      "error": error, "state": self._state,
                      "sessionCount": len(self._sessions),
                      "usbExternal": self._usb_external}
            for session in gone:
                self._close_session(session, "disappeared on scan")
            return result

    # -- activate ---------------------------------------------------------------
    def activate(self, vid=None, pid=None, confirm: bool = False,
                 device=None, _auto: bool = False, hid: bool = True,
                 app_channel: bool = True) -> dict:
        """Activate ONE phone.  Two independent switches: hid =
        register virtual touch/keyboard (host-side, no popup;
        switches to accessory first if needed), app_channel =
        listen for the phone App bulk channel (the App connects
        and taps Allow on the phone; host cannot tap it).
        Legacy activate = both on."""
        if not confirm:
            with self._lock:
                self._log("activate-refused", "confirm missing")
            raise BackendError(
                "activation requires confirm=true: switching to accessory "
                "mode can drop ADB; only activate with the phone in hand")
        with self._lock:
            vid_i, pid_i, matched = self._resolve_target_locked(
                device, vid, pid)
            if matched is None and not device and vid_i is None:
                # No target given: pick the sole accessory phone, else
                # the sole phone; ambiguous multi-phone needs a check.
                phones = [d for d in self._classify_locked(self._devices)
                          if d["kind"] != "other"
                          and self._session_for_row_locked(d) is None]
                acc = [d for d in phones if d["kind"] == "accessory"]
                pool = acc or phones
                if len(pool) == 1:
                    matched = pool[0]
                    vid_i = self._parse_usb_id(matched["vid"], "vid")
                    pid_i = self._parse_usb_id(matched["pid"], "pid")
                elif len(pool) > 1:
                    raise BackendError(
                        "有多台手机，请在列表勾选要激活的那台")
            existing = self._session_for_row_locked(matched)
            if existing is not None:
                self._enable_switches_locked(existing, hid, app_channel)
                return {"state": "active", "device": existing.info,
                        "alreadyActive": True,
                        "hidRegistered": existing.hid_registered,
                        "appListening": existing.app_listening,
                        "sessionCount": len(self._sessions),
                        "connection": self._connection_locked(existing)}
            if _auto and matched is not None \
                    and not matched.get("accessory") \
                    and not (self.auto_hid or self.auto_app):
                raise BackendError(
                    "auto-insert activation is off; normal-mode "
                    "phones need manual activation")
            try:
                if self.dry_run:
                    dev_obj = RecordingDevice(echo=True)
                    ident = (self._ident_of(matched) if matched else
                             {"vid": "18d1", "pid": "2d01",
                              "serial": "0001", "bus": 1, "address": 2})
                    if not matched or not matched.get("accessory"):
                        ident = dict(ident, vid="18d1", pid="2d01")
                    info = dict(ident, accessory=True, dryRun=True)
                else:
                    dev_obj, info, ident = self._activate_real(
                        vid_i, pid_i, matched, register_hid=hid)
            except AoaError as exc:
                self._last_error = str(exc)
                self._log("activate-failed", str(exc))
                raise BackendError(str(exc)) from exc
            key = self._key_of(ident)
            if key in self._sessions:
                try:
                    dev_obj.close()
                except Exception:
                    pass
                existing = self._sessions[key]
                return {"state": "active", "device": existing.info,
                        "alreadyActive": True,
                        "sessionCount": len(self._sessions),
                        "connection": self._connection_locked(existing)}
            executor = CommandExecutor(
                dev_obj, default_screen_w=self.screen_w,
                default_screen_h=self.screen_h,
                manual_screen=bool(self.screen_w and self.screen_h))
            pending = self._pending_offsets.get(key)
            if pending is None and matched is not None:
                pending = self._pending_offsets.get(
                    self._row_key(matched))
            ox, oy = pending if pending else (self._offset_x,
                                              self._offset_y)
            executor.offset_x, executor.offset_y = ox, oy
            session = _Session(key, ident, dev_obj, executor, ox, oy,
                               hid_registered=hid,
                               app_listening=app_channel)
            session.info = info
            session.activation_source = "auto" if _auto else "manual"
            self._sessions[key] = session
            self._suppressed.discard(key)
            self._usb_external = False
            self._last_error = None
            self._sync_state_locked()
            self._log("activate", info)
            if app_channel:
                self._start_usb_channel_locked(session)
            return {"state": "active", "device": info,
                    "hidRegistered": hid,
                    "appListening": app_channel,
                    "usbChannel": "built-in",
                    "sessionCount": len(self._sessions),
                    "connection": self._connection_locked(session)}

    def _activate_real(self, vid, pid, matched, register_hid=True):
        serial = matched.get("serial") if matched else None
        bus = matched.get("bus") if matched else None
        address = matched.get("address") if matched else None
        if matched is not None and matched.get("accessory"):
            device = AoaDevice.find_accessory(
                serial=serial, bus=bus, address=address)
            if register_hid:
                device.register_all()
            ident = device.identity
            return device, dict(ident, accessory=True), ident
        if vid is None or pid is None:
            # No explicit target: sole accessory phone.
            device = AoaDevice.find_accessory()
            if register_hid:
                device.register_all()
            ident = device.identity
            return device, dict(ident, accessory=True), ident
        phone = AoaDevice.find_by_ids(vid, pid, serial=serial,
                                      bus=bus, address=address)
        phone.start_accessory()
        # Wait for THIS phone to re-enumerate accessory: serial match
        # preferred; otherwise an accessory device that is not
        # already owned by another session.
        deadline = time.time() + 10
        while True:
            try:
                if serial:
                    device = AoaDevice.find_accessory(serial=serial)
                else:
                    rows = scan_usb_devices()
                    owned = {s.key for s in self._sessions.values()}
                    fresh = [r for r in rows if r.get("accessory")
                             and self._row_key(r) not in owned
                             and self._session_for_row_locked(r) is None]
                    if not fresh:
                        raise AoaError("accessory re-enumeration pending")
                    row = fresh[0]
                    device = AoaDevice.find_accessory(
                        serial=row.get("serial"), bus=row.get("bus"),
                        address=row.get("address"))
                break
            except AoaError:
                if time.time() > deadline:
                    raise
                time.sleep(0.5)
        if register_hid:
            device.register_all()
        ident = device.identity
        if serial and not ident.get("serial"):
            ident["serial"] = serial
        info = dict(ident, accessory=True,
                    switchedFrom={"vid": "%04x" % vid,
                                  "pid": "%04x" % pid})
        return device, info, ident

    # -- independent HID / App-channel switches -------------------------------
    def _enable_switches_locked(self, session, hid, app_channel):
        if hid and not session.hid_registered:
            if hasattr(session.device, "register_all"):
                session.device.register_all()
            session.hid_registered = True
            self._log("register-hid", {"device": dict(session.ident)})
        if app_channel and not session.app_listening:
            session.app_listening = True
            self._start_usb_channel_locked(session)
            self._log("app-channel-on", {"device": dict(session.ident)})

    def _stop_app_channel_locked(self, session):
        session.app_listening = False
        session.bulk_connected = False
        session.bulk_connected_at = None
        session.usb_stop.set()
        channel = session.usb_channel_obj
        if channel is not None:
            try:
                channel.close()
            except Exception:
                pass

    def _session_or_none_locked(self, device):
        if device:
            if isinstance(device, dict):
                key = device.get("key") or ""
                if key in self._sessions:
                    return None, self._sessions[key]
                entry = self._ws_entry_for_target_locked(device)
                if entry is not None:
                    session = self._session_for_ws_entry_locked(entry)
                    if session is None:
                        raise BackendError(
                            "目标设备经 WS 连入但尚未激活 HID；"
                            "先 USB 插入该手机并在后台点"
                            "「注册 HID」（插入自动激活），"
                            "或改走 USB App 通道")
                    return None, session
            _v, _p, matched = self._resolve_target_locked(device)
            return matched, self._session_for_row_locked(matched)
        if len(self._sessions) == 1:
            return None, self._first_session()
        return None, None

    def register_hid(self, device=None, confirm: bool = False) -> dict:
        """Switch 1: register HID only (App listening defaults on
        for a fresh session, unchanged for an existing one)."""
        with self._lock:
            _m, session = self._session_or_none_locked(device)
            if session is not None:
                self._enable_switches_locked(
                    session, True, session.app_listening)
                return {"state": self._state, "device": session.info,
                        "hidRegistered": True,
                        "appListening": session.app_listening,
                        "sessionCount": len(self._sessions)}
        return self.activate(device=device, confirm=confirm,
                             hid=True, app_channel=True)

    def unregister_hid(self, device=None) -> dict:
        """Unregister HID; App channel listening is unaffected."""
        with self._lock:
            _m, session = self._session_or_none_locked(device)
            if session is None:
                raise BackendError("目标设备尚未激活，无 HID 可注销")
            try:
                session.executor.stop_all()
            except Exception:
                pass
            if hasattr(session.device, "unregister_all"):
                session.device.unregister_all()
            session.hid_registered = False
            self._log("unregister-hid", {"device": dict(session.ident)})
            if not session.app_listening:
                self._teardown_locked(session, "both switches off",
                                      suppress=True)
                self._close_session(session, "both switches off")
            return {"state": self._state,
                    "hidRegistered": False,
                    "appListening": session.app_listening,
                    "sessionCount": len(self._sessions)}

    def set_app_channel(self, on: bool, device=None,
                        confirm: bool = False) -> dict:
        """Switch 2: App-channel listening.  On a normal-mode phone
        this switches it to accessory first (confirm required,
        may drop adb) but does NOT register HID.  The phone App
        still has to connect and tap Allow on the phone."""
        with self._lock:
            _m, session = self._session_or_none_locked(device)
            if session is not None:
                if on:
                    self._enable_switches_locked(session, False, True)
                else:
                    self._stop_app_channel_locked(session)
                    self._log("app-channel-off",
                              {"device": dict(session.ident)})
                    if not session.hid_registered:
                        self._teardown_locked(
                            session, "both switches off", suppress=True)
                        self._close_session(session, "both switches off")
                return {"state": self._state,
                        "hidRegistered": session.hid_registered,
                        "appListening": bool(on),
                        "bulkConnected": self._bulk_live(session),
                        "sessionCount": len(self._sessions)}
            if not on:
                return {"state": self._state, "appListening": False,
                        "sessionCount": len(self._sessions)}
        return self.activate(device=device, confirm=confirm,
                             hid=False, app_channel=True)

    def request_app_channel(self, device=None,
                            confirm: bool = False) -> dict:
        """Host-initiated App-channel connection request.

        Reliable path without re-enumeration (which would drop the
        registered HID session and adb): make sure bulk listening
        is on; a normal-mode phone is switched to accessory, which
        fires USB_ACCESSORY_ATTACHED on the phone and pulls up the
        App (popup, or silent when the default grant was ticked).
        An already-accessory phone cannot be woken over bulk before
        the App opens it, so the request arms listening + records
        the waiting state; the App connects via its auto-reconnect
        / default grant, or the operator taps Allow on the phone.
        HID registration is never touched here.
        """
        with self._lock:
            _m, session = self._session_or_none_locked(device)
            if session is not None:
                self._expire_stale_bulk_locked(session)
            if session is not None and self._bulk_live(session):
                return {"state": self._state, "alreadyConnected": True,
                        "appListening": True, "bulkConnected": True,
                        "device": dict(session.ident)}
            if session is not None:
                if session.app_listening:
                    # Already listening but no live bulk: reopen the
                    # bulk endpoints so the phone accessory channel
                    # is re-presented instead of a no-op arm.
                    self._stop_app_channel_locked(session)
                self._enable_switches_locked(session, False, True)
                session.app_requested_at = time.time()
                self._log("app-channel-requested",
                          {"device": dict(session.ident),
                           "label": self._device_label(
                               session.ident, session.hello_identity),
                           "trigger": "listening-armed"})
                return {"state": self._state, "requested": True,
                        "appListening": True, "bulkConnected": False,
                        "waiting": "等待手机确认/连接（勾过默认则自动连）",
                        "device": dict(session.ident)}
        result = self.set_app_channel(True, device=device,
                                      confirm=confirm)
        with self._lock:
            _m, session = self._session_or_none_locked(device)
            if session is not None:
                session.app_requested_at = time.time()
                self._log("app-channel-requested",
                          {"device": dict(session.ident),
                           "trigger": "accessory-switch"})
        result.update(requested=True, bulkConnected=False,
                      waiting="已切配件模式触发手机 App，等待确认/连接")
        return result

    # -- reset --------------------------------------------------------------------
    def reset(self, device=None) -> dict:
        """Reset ONE phone's session; others keep running.  Manual
        reset suppresses auto-takeover for that phone only."""
        with self._lock:
            if device:
                _v, _p, matched = self._resolve_target_locked(device)
                session = self._session_for_row_locked(matched)
                if session is None:
                    return {"state": self._state, "errors": [],
                            "wasActive": False,
                            "sessionCount": len(self._sessions),
                            "connection": self._connection_locked()}
            elif len(self._sessions) == 1:
                session = self._first_session()
            elif not self._sessions:
                return {"state": self._state, "errors": [],
                        "wasActive": False, "sessionCount": 0,
                        "connection": self._connection_locked()}
            else:
                raise BackendError(
                    "有多台已激活设备，请勾选要重置的那台")
            self._teardown_locked(session, "reset", suppress=True)
            self._close_session(session, "reset")
            self._last_error = None
            self._log("reset", {"device": dict(session.ident),
                                "sessionCount": len(self._sessions),
                                "lastDisconnect": self._last_disconnect})
            return {"state": self._state, "errors": [],
                    "wasActive": True,
                    "sessionCount": len(self._sessions),
                    "connection": self._connection_locked()}

    # -- offset / calibration ------------------------------------------------------
    def set_offset(self, offset_x, offset_y, device=None) -> dict:
        try:
            ox, oy = float(offset_x), float(offset_y)
        except (TypeError, ValueError):
            raise BackendError("offsetX/offsetY must be numbers")
        if abs(ox) > 500 or abs(oy) > 500:
            raise BackendError(
                "offset out of range (max +/-500px); a bigger error is "
                "a screen-size/calibration problem, not an offset")
        with self._lock:
            session = None
            if device:
                _v, _p, matched = self._resolve_target_locked(device)
                session = self._session_for_row_locked(matched)
                if session is None:
                    # Store per-device, applied when it activates.
                    self._pending_offsets[self._row_key(matched)] = (ox, oy)
                    self._log("set-offset",
                              {"offsetX": ox, "offsetY": oy,
                               "appliedLive": False,
                               "device": self._ident_of(matched)})
                    return {"offsetX": ox, "offsetY": oy,
                            "appliedLive": False,
                            "screen": self._screen_locked()}
            elif len(self._sessions) == 1:
                session = self._first_session()
            elif len(self._sessions) > 1:
                raise BackendError(
                    "有多台已激活设备，请勾选要下发 setOffset 的那台")
            self._offset_x, self._offset_y = ox, oy
            applied = False
            if session is not None:
                session.offset_x, session.offset_y = ox, oy
                session.executor.offset_x = ox
                session.executor.offset_y = oy
                applied = True
            self._log("set-offset",
                      {"offsetX": ox, "offsetY": oy,
                       "appliedLive": applied,
                       "device": dict(session.ident) if session else None})
            return {"offsetX": ox, "offsetY": oy, "appliedLive": applied,
                    "screen": self._screen_locked(session)}

    def five_point_test(self, hold_ms=1200, device=None) -> dict:
        try:
            hold = int(hold_ms)
        except (TypeError, ValueError):
            raise BackendError("holdMs must be a number")
        if not 200 <= hold <= 3000:
            raise BackendError("holdMs must be 200..3000")
        with self._lock:
            session = self._resolve_session_locked(device, "五点测试")
            screen = self._screen_locked(session)
            target = dict(session.ident)
        w, h = screen["width"], screen["height"]
        points = [(100, 200), (w - 100, 200), (w // 2, h // 2),
                  (100, h - 200), (w - 100, h - 200)]
        results = []
        for x, y in points:
            ack = self.inject({"type": "press", "x": x, "y": y,
                               "durationMs": hold}, device=target)
            results.append({"x": x, "y": y, "ok": ack["ok"]})
            time.sleep(0.4)
        with self._lock:
            self._log("five-point-test",
                      {"points": results, "holdMs": hold,
                       "device": target})
        return {"points": results, "holdMs": hold, "screen": screen,
                "device": target}

    # -- manual / test injection -----------------------------------------------------
    _CONVENIENCE_KEYS = {"home": "home", "back": "back",
                         "recents": "menu"}

    def _expand_command(self, command, session=None) -> list:
        ctype = command.get("type") or command.get("cmd")
        if ctype in self._CONVENIENCE_KEYS:
            return [{"type": "key", "key": self._CONVENIENCE_KEYS[ctype]}]
        if ctype == "openNotification":
            with self._lock:
                screen = self._screen_locked(session)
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
        return [command]

    def inject(self, command, device=None) -> dict:
        """Manual/test command routed to the checked device's own
        session executor (same path its phone script uses)."""
        if not isinstance(command, dict):
            raise BackendError("command must be a JSON object")
        with self._lock:
            session = self._resolve_session_locked(device, "手动操作")
            if not session.hid_registered and \
                    (command.get("type") or command.get("cmd")) \
                    not in ("stopAll", "setOffset"):
                raise BackendError(
                    "目标设备 HID 未注册：先点行内「注册 HID」"
                    "（App 通道监听不等于 HID 注入）")
            expanded = self._expand_command(dict(command), session)
            results = []
            last_id = None
            for item in expanded:
                item = dict(item)
                item.setdefault("id", uuid.uuid4().hex[:8])
                last_id = item["id"]
                try:
                    with session.exec_lock:
                        results.append(session.executor.execute(
                            session.executor.parse(item)))
                except CommandError as exc:
                    self._log("inject-failed",
                              {"type": item.get("type"),
                               "device": dict(session.ident),
                               "error": str(exc)})
                    raise BackendError(str(exc)) from exc
                except Exception as exc:
                    self._last_error = str(exc)
                    self._teardown_locked(
                        session,
                        "inject transport failure: %s" % exc)
                    self._close_session(session, "inject failure")
                    raise BackendError(
                        "USB link lost during inject: %s" % exc) from exc
            if (command.get("type") or command.get("cmd")) == "setOffset":
                session.offset_x = session.executor.offset_x
                session.offset_y = session.executor.offset_y
            self._log("inject", {"id": last_id,
                                 "type": command.get("type"),
                                 "device": dict(session.ident)})
            return {"id": last_id, "ok": True,
                    "device": dict(session.ident),
                    "result": results[-1] if len(results) == 1 else results}


# --------------------------------------------------------------------------
# HTTP panel + JSON API (stdlib only, no auth by design for now)
# --------------------------------------------------------------------------

_PANEL_HTML = r'''
<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8">
<title>hid-host 主控后台</title>
<meta name="viewport" content="width=device-width,initial-scale=1">
<style>
*{box-sizing:border-box}body{font-family:system-ui,-apple-system,"PingFang SC","Microsoft YaHei",sans-serif;margin:0;background:#f4f6f9;color:#1f2937}
header{background:#1e293b;color:#fff;padding:14px 20px;display:flex;flex-wrap:wrap;gap:10px;align-items:center;justify-content:space-between}
header h1{font-size:19px;margin:0}header .sub{font-size:12px;color:#94a3b8}
.badge{display:inline-block;padding:2px 10px;border-radius:999px;font-size:12px;background:#334155;color:#e2e8f0}
.badge.on{background:#166534}.badge.warn{background:#92400e}
main{max-width:1180px;margin:0 auto;padding:16px}
.cards{display:grid;grid-template-columns:repeat(auto-fit,minmax(150px,1fr));gap:12px;margin-bottom:14px}
.card{background:#fff;border:1px solid #e2e8f0;border-radius:10px;padding:14px}
.card .num{font-size:26px;font-weight:700}.card .lab{font-size:12px;color:#64748b;margin-top:2px}
.card .extra{font-size:12px;color:#475569;margin-top:6px;word-break:break-all}
section{background:#fff;border:1px solid #e2e8f0;border-radius:10px;padding:16px;margin-bottom:14px}
section h2{font-size:16px;margin:0 0 12px}section h2 .target{font-size:13px;color:#2563eb;font-weight:600}
button{padding:8px 14px;margin:3px 4px 3px 0;border:1px solid #cbd5e1;border-radius:8px;background:#fff;cursor:pointer;font-size:14px}
button:hover:not(:disabled){background:#f1f5f9}button.primary{background:#2563eb;color:#fff;border-color:#2563eb}
button.danger{background:#dc2626;color:#fff;border-color:#dc2626}
button:disabled{opacity:.45;cursor:not-allowed}
button.small{padding:5px 10px;font-size:13px;margin:0}
input,select,textarea{padding:7px 9px;border:1px solid #cbd5e1;border-radius:8px;font-size:14px}
textarea{width:100%;font-family:ui-monospace,Menlo,monospace;font-size:13px}
#cloudLogs{background:#0f172a;color:#dbeafe;border-radius:8px;padding:12px;height:220px;overflow:auto;font-family:ui-monospace,Menlo,monospace;font-size:12px;white-space:pre-wrap;word-break:break-all}
input[type=number]{width:96px}input[type=checkbox]{width:17px;height:17px;vertical-align:-3px}
label{font-size:13px;color:#475569;margin-right:8px}
.tablewrap{overflow-x:auto}
table{width:100%;border-collapse:collapse;font-size:13px;min-width:860px}
.chan{display:flex;flex-wrap:wrap;gap:4px;max-width:230px}.chan .pill{white-space:nowrap}
th,td{text-align:left;padding:8px 6px;border-bottom:1px solid #e2e8f0;vertical-align:middle}
th{color:#64748b;font-weight:600}.mono{font-family:ui-monospace,Menlo,monospace}
tr.selected{background:#eff6ff}
.pill{display:inline-block;padding:1px 8px;border-radius:999px;font-size:12px;background:#e2e8f0;color:#475569}
.pill.on{background:#dcfce7;color:#166534}.pill.off{background:#e5e7eb;color:#6b7280}
.pill.warn{background:#fef3c7;color:#92400e}.pill.blue{background:#dbeafe;color:#1d4ed8}.pill.err{background:#fee2e2;color:#991b1b}
.row{display:flex;flex-wrap:wrap;gap:6px;align-items:center;margin:6px 0}
.hint{font-size:12px;color:#64748b}.warn{color:#b91c1c}
.banner{display:none;background:#fef3c7;border:1px solid #f59e0b;color:#92400e;border-radius:8px;padding:10px 12px;font-size:13px;margin:8px 0}
.empty{border:1px dashed #cbd5e1;border-radius:8px;padding:22px;text-align:center;color:#64748b;font-size:14px}
details{margin-top:10px}summary{cursor:pointer;font-size:13px;color:#475569}
#logs{background:#0f172a;color:#dbeafe;border-radius:8px;padding:12px;height:300px;overflow:auto;font-family:ui-monospace,Menlo,monospace;font-size:12px;white-space:pre-wrap;word-break:break-all}
#toast{position:fixed;right:16px;bottom:16px;background:#1e293b;color:#fff;padding:10px 16px;border-radius:8px;display:none;max-width:90vw;font-size:13px;z-index:9}
.grid2{display:grid;grid-template-columns:1fr 1fr;gap:14px}
@media(max-width:760px){.grid2{grid-template-columns:1fr}main{padding:10px}table{font-size:12px}}
</style></head><body>
<header>
 <div><h1>hid-host 主控后台</h1><div class="sub">OTG / AOA HID · 单进程内置 USB 通道 + WS 远程通道 · BLE 上报 · 面板无鉴权（测试阶段，仅可信局域网）</div></div>
 <div><span class="badge" id="stateBadge">状态 …</span> <span class="badge" id="clock">—</span></div>
</header>
<main>
 <div class="cards" id="cards"></div>

 <section><h2>设备</h2>
  <div class="banner" id="extBanner">⚠ 检测到外部 serve-usb 进程还在上报：新版面板已内置 USB 通道，只需启动 serve-backend 一个进程，请停掉 serve-usb 后点行内「接管激活」。</div>
  <div class="row">
   <button class="primary" onclick="scan()">扫描 USB 设备</button>
   <span class="hint" id="selInfo">已选 0 台</span>
   <button id="batchActivate" onclick="batch('activate')">批量注册 HID（选中）</button>
   <button id="batchApp" onclick="batch('appOn')">批量开启 App 通道监听（选中）</button>
   <button id="batchReset" class="danger" onclick="batch('reset')">批量重置（选中）</button>
   <button id="batchStop" onclick="batch('stopAll')">stopAll（选中）</button>
   <label title="插入手机自动切配件模式+注册 HID，不弹窗；手动重置的设备本次插入不自动重激活，拔出再插恢复"><input type="checkbox" id="autoHid" checked onchange="setAutoSwitch()"> 插入自动激活 HID</label>
   <label title="插入手机自动请求 App 通道连接：勾过默认免弹窗，未勾弹一次；只开此项时切配件但不注册 HID"><input type="checkbox" id="autoApp" checked onchange="setAutoSwitch()"> 插入自动请求 App 通道</label>
  </div>
  <p class="hint">两个独立开关：①「注册 HID」是主控侧动作（切配件模式如需 + 注册虚拟触摸/键盘），<b>手机不弹窗</b>；②「App 通道」主控侧只是<b>开启监听等待手机 App 连接</b>，真正连接由手机脚本 hidEvent.init({transport:"usb"}) 发起、首次需在手机上点「允许」并勾「默认用于该 USB 配件」后，<b>重插免弹窗</b>（主控身份固定；换身份/重装 App/清数据需重勾一次），<b>后台不能替手机点弹窗</b>。注销 HID 不关 App 通道，关 App 通道不影响 HID 注入；重置 = 两者都关。图例：<span class="pill on">HID 注入 已注册</span> <span class="pill blue">App 通道 已连接</span> <span class="pill warn">App 通道 等待连接</span> <span class="pill off">未开启</span></p>
  <div id="devices"><div class="empty">正在自动扫描 USB 设备…</div></div>
  <details id="otherWrap" style="display:none"><summary id="otherSummary">其他 USB 设备</summary>
   <div id="otherDevices"></div>
  </details>
  <p class="hint" id="modes"></p>
  <details><summary>高级：手动填写 VID/PID 激活</summary>
   <div class="row">
    <label>VID <input id="vid" placeholder="0x339b" style="width:96px"></label>
    <label>PID <input id="pid" placeholder="0x107d" style="width:96px"></label>
    <label class="warn"><input type="checkbox" id="confirm"> 手机在手边（激活切 accessory 可能断 adb）</label>
    <button id="manualActivate" onclick="activateManual()">激活 / 注册 HID</button>
   </div>
  </details>
 </section>

 <section><h2>WS 远程连接（内置）</h2>
  <p class="hint" id="wsInfo">WS 服务状态加载中…</p>
  <div class="row">
   <button onclick="regenWsToken()">生成新 token</button>
   <button onclick="if(confirm('关闭 WS token？同局域网任何人都能连入控制手机，仅可信局域网可用。'))noWsToken()">关闭 token（仅可信局域网）</button>
  </div>
  <p class="hint">手机端：AutoJs6 抽屉「HID 连接」选 <b>WS 远程</b>，地址填上面显示的 <span class="mono">ws://局域网IP:8765</span>，token 填面板显示的 token，点连接。手机经 WS 连入后按设备名/序列号归到对应设备行（无 USB 行时新建 WS 设备行）；注入打到该手机自己的 HID 会话，未激活 HID 时会明确报错提示先注册。同一手机 USB App 通道与 WS 可同时连，状态分别显示。</p>
 </section>

 <section><h2>云控（任务下发）</h2>
  <p class="hint" id="cloudInfo">云控服务状态加载中…</p>
  <div class="row">
   <button onclick="regenCloudToken()">生成新云控 token</button>
   <button onclick="if(confirm('关闭云控 token？同局域网任何人都能冒充设备连入接收任务，仅可信局域网可用。'))noCloudToken()">关闭云控 token（仅可信局域网）</button>
  </div>
  <h3 style="font-size:14px;margin:14px 0 6px">设备配对（配对码）</h3>
  <div class="row">
   <label>用户 <input id="pairOwner" value="default" style="width:120px"></label>
   <label>有效期(小时) <input id="pairTtl" type="number" value="24" style="width:70px"></label>
   <label>可用次数 <input id="pairUses" type="number" value="1" style="width:70px"></label>
   <button class="primary" onclick="createPairing()">生成配对码</button>
   <span class="hint" id="pairCodeOut"></span>
  </div>
  <div id="pairingCodes"></div>
  <div id="pairedDevices"></div>
  <div id="cloudDevices"><div class="empty">暂无云控设备注册。手机填中控地址+配对码后启动，即会出现在这里。</div></div>
  <h3 style="font-size:14px;margin:14px 0 6px">脚本库</h3>
  <div class="row">
   <label>脚本文件(.js) <input id="scriptFile" type="file" accept=".js,text/javascript"></label>
   <label>脚本名 <input id="scriptName" placeholder="默认用文件名" style="width:160px"></label>
   <button class="primary" onclick="uploadScript()">上传到脚本库</button>
   <span class="hint">写完脚本文件上传到服务器存脚本库，下发时选脚本即可，不用每次粘贴源码。</span>
  </div>
  <div id="cloudScripts"><div class="empty">脚本库为空，先上传一个 .js 脚本文件。</div></div>
  <div id="scriptEditor" style="display:none">
   <label id="scriptEditorTitle">编辑脚本</label>
   <textarea id="scriptEditSource" rows="8" spellcheck="false"></textarea>
   <div class="row"><button class="primary" onclick="saveScriptEdit()">保存（源码变更自动升版本）</button>
    <button onclick="$('scriptEditor').style.display='none'">取消</button></div>
  </div>
  <h3 style="font-size:14px;margin:14px 0 6px">评论词库（远程 / 本地）</h3>
  <p class="hint" id="wordbankInfo">远程词库加载中…</p>
  <label>粘贴评论词（每行一条）</label>
  <textarea id="wordbankText" rows="5" placeholder="拍得真好&#10;学到了"></textarea>
  <div class="row"><button class="primary" onclick="saveWordbank()">保存为远程词库</button>
   <button onclick="syncWordbank()">同步到设备本地</button>
   <span class="hint">同步目标用下方下发目标（单台/分组/全部）；下发弹窗里 commentSource 选 local 用设备本地词库、remote 用远程词库随任务下发。</span></div>
  <h3 style="font-size:14px;margin:14px 0 6px">下发任务（从脚本库选择）</h3>
  <div class="row">
   <label>目标 <select id="cloudTargetType" onchange="cloudTargetTypeChanged()">
    <option value="device">单台设备</option><option value="group">按分组</option><option value="all">全部设备</option></select></label>
   <label id="cloudDeviceWrap">设备 <select id="cloudDevice"></select></label>
   <label id="cloudGroupWrap" style="display:none">分组 <select id="cloudGroup"></select></label>
   <label>任务名 <input id="cloudTaskName" value="云控任务" style="width:150px"></label>
   <label>超时(分钟) <input id="cloudTimeoutMin" type="number" value="30" style="width:70px"></label>
   <label>待发过期(分钟) <input id="cloudExpireMin" type="number" value="60" style="width:70px"></label>
  </div>
  <div class="row"><span class="hint">需要能力（设备未勾选将拒绝）：</span>
   <label><input type="checkbox" class="cloudReq" value="ocr"> OCR</label>
   <label><input type="checkbox" class="cloudReq" value="yolo"> YOLO</label>
   <label><input type="checkbox" class="cloudReq" value="hid"> HID</label>
   <label><input type="checkbox" class="cloudReq" value="cloud" checked> 云控</label>
  </div>
  <div class="row">
   <label>脚本来源 <select id="cloudScriptMode" onchange="cloudScriptModeChanged()">
    <option value="library">脚本库（推荐）</option><option value="inline">inline 源码（高级）</option></select></label>
   <label id="cloudScriptWrap">选择脚本 <select id="cloudScript" style="min-width:220px"></select></label>
  </div>
  <div id="cloudInlineWrap" style="display:none">
  <label>脚本源码（JS，params 在脚本内以 cloud.params 读取）</label>
  <textarea id="cloudSource" rows="7" spellcheck="false">log("cloud task start, params=" + JSON.stringify(cloud.params));
// TODO: 在这里写流程（OCR / YOLO / HID 与本地脚本同一套 API）
log("cloud task done");</textarea>
  </div>
  <label>params（JSON 对象）</label>
  <textarea id="cloudParams" rows="2" spellcheck="false">{}</textarea>
  <div class="row"><button class="primary" onclick="openDispatchModal()">下发任务（弹窗设参数）</button>
   <span class="hint">离线设备任务进待发队列，上线自动补发；过期自动作废。默认串行执行（设备侧排队）。</span></div>
  <h3 style="font-size:14px;margin:14px 0 6px">任务列表</h3>
  <div id="cloudTasks"><div class="empty">暂无云控任务</div></div>
  <div class="row"><span class="hint" id="cloudLogMeta">点任务行「日志」查看该任务回传日志</span></div>
  <div id="cloudLogs"></div>
 </section>

 <div class="grid2">
 <section><h2>手动操作 <span class="target" id="targetLabel1"></span></h2>
  <p class="hint" id="manualHint"></p>
  <div class="row"><label>X <input id="x" type="number" value="540"></label>
   <label>Y <input id="y" type="number" value="1200"></label>
   <button class="primary need-active" onclick="inject({type:'click',x:+x.value,y:+y.value})">点击</button>
   <button class="need-active" onclick="inject({type:'doubleClick',x:+x.value,y:+y.value})">双击</button>
   <button class="need-active" onclick="inject({type:'press',x:+x.value,y:+y.value,durationMs:600})">长按</button></div>
  <div class="row">
   <button class="need-active" onclick="swipeDir('up')">上滑</button><button class="need-active" onclick="swipeDir('down')">下滑</button>
   <button class="need-active" onclick="swipeDir('left')">左滑</button><button class="need-active" onclick="swipeDir('right')">右滑</button>
   <button class="need-active" onclick="inject({type:'openNotification'})">下拉通知栏</button></div>
  <div class="row">
   <button class="need-active" onclick="inject({type:'home'})">Home</button>
   <button class="need-active" onclick="inject({type:'back'})">Back</button>
   <button class="need-active" onclick="inject({type:'recents'})">Recents</button>
   <button class="danger need-active" onclick="inject({type:'stopAll'})">stopAll 释放全部</button></div>
  <div class="row"><label>按键 <input id="keyName" placeholder="enter / esc / tab" style="width:150px"></label>
   <button class="need-active" onclick="inject({type:'key',key:keyName.value||'enter'})">发送按键</button>
   <button class="need-active" onclick="inject({type:'paste'})">粘贴 Ctrl+V</button></div>
  <div class="row"><label>文本 <input id="textVal" placeholder="ASCII 文本" style="width:200px"></label>
   <button class="need-active" onclick="inject({type:'text',text:textVal.value})">逐字输入</button></div>
  <p class="hint">HID 键盘不能直接输入中文：先在手机脚本里 setClip("哈哈哈") 写剪贴板，再点「粘贴 Ctrl+V」。</p>
 </section>

 <section><h2>坐标校准 <span class="target" id="targetLabel2"></span></h2>
  <p id="calib" class="hint">—</p>
  <div class="row"><label>offsetX <input id="offX" type="number" value="0"></label>
   <label>offsetY <input id="offY" type="number" value="0"></label>
   <button class="primary need-selected" onclick="setOffset()">下发 setOffset</button>
   <button class="need-selected" onclick="offX.value=0;offY.value=0;setOffset()">清零</button></div>
  <div class="row"><label>每点按住 ms <input id="holdMs" type="number" value="1200"></label>
   <button class="need-active" onclick="fivePoint()">五点落点测试</button></div>
  <p class="hint">绝对坐标 Digitizer（0–32767）。先开手机「指针位置」，跑五点看落点：四角同向偏 = offset 问题；越靠边偏越多 = 尺寸/校准来源问题。分辨率由手机 hello 自动上报，--screen-width/height 为手动覆盖。</p>
 </section>
 </div>

 <section><h2>任务与实时日志</h2>
  <div class="row">
   <label><input type="checkbox" id="follow" checked> 跟随最新</label>
   <button onclick="clearLogs()">清空日志</button>
   <span class="hint" id="logMeta"></span></div>
  <div id="logs"></div>
 </section>
</main>
<div id="dispatchModal" style="display:none;position:fixed;inset:0;background:rgba(0,0,0,.45);z-index:50;align-items:center;justify-content:center">
 <div style="background:#fff;border-radius:12px;padding:18px;width:min(560px,92vw);max-height:88vh;overflow:auto">
  <h3 id="dispatchTitle" style="margin:0 0 10px">下发参数</h3>
  <div id="dispatchForm"></div>
  <label>params JSON（高级，可直接改）</label>
  <textarea id="dispatchJson" rows="4" spellcheck="false"></textarea>
  <div class="row"><button class="primary" onclick="confirmDispatch()">确认下发</button>
   <button onclick="closeDispatchModal()">取消</button>
   <span class="hint">参数保留：下次打开自动带上次配置</span></div>
 </div></div>
<div id="toast"></div>
<script>
const $=id=>document.getElementById(id);
let lastSeq=0, screenW=1080, screenH=2400, devices=[], otherDevices=[], status={}, busy=false, autoScanned=false;
const selected=new Set();
function esc(v){return String(v==null?'':v).replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]))}
function toast(m){const t=$('toast');t.textContent=m;t.style.display='block';clearTimeout(t._h);t._h=setTimeout(()=>t.style.display='none',4200)}
function fmtDur(s){if(s==null)return '-';s=Math.floor(s);return Math.floor(s/3600)+'h'+Math.floor(s%3600/60)+'m'+(s%60)+'s'}
function devName(v){return ((v.manufacturer||'')+' '+(v.product||'')).trim()||'USB 设备'}
function devLabel(v){if(v.kind==='cloud')return devName(v)+'（云控 · '+(v.peer||'离线')+'）';
 if(v.kind==='ws')return devName(v)+'（WS 远程 · '+(v.peer||'')+'）';return devName(v)+'（'+v.vid+':'+v.pid+' · '+(v.kind==='accessory'?'配件':v.kind==='phone'?'普通':'其他')+'）'}
function devPayload(v){return {vid:v.vid,pid:v.pid,serial:v.serial||null,bus:v.bus,address:v.address,key:v.key||null,deviceId:v.deviceId||null}}
function selectedDevices(){return devices.filter(v=>selected.has(v.id))}
function target(){const s=selectedDevices();return s.length===1?s[0]:null}
async function apiRaw(path,body){const r=await fetch(path,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body||{})});
 const d=await r.json();if(!r.ok||d.ok===false)throw new Error(d.error||('HTTP '+r.status));return d}
async function api(path,body,label){if(busy)return;busy=true;updateControls();
 try{const d=await apiRaw(path,body);toast((label||'操作')+'成功');return d}
 catch(e){toast((label||'操作')+'失败：'+e.message)}
 finally{busy=false;await refresh();pullLogs()}}
function scan(){return api('/api/scan',{},'扫描')}
function setAutoSwitch(){api('/api/auto-activate',{autoHid:$('autoHid').checked,autoApp:$('autoApp').checked},'自动开关设置')}
function regenWsToken(){if(confirm('生成新 WS token？已连接手机需改填新 token 重连。'))api('/api/ws/token',{regenerate:true},'生成 WS token')}
function noWsToken(){api('/api/ws/token',{noToken:true},'关闭 WS token')}
let cloudLogTask=null;
function regenCloudToken(){if(confirm('生成新云控 token？已连接手机需改填新 token 重连。'))api('/api/cloud/token',{regenerate:true},'生成云控 token')}
function noCloudToken(){api('/api/cloud/token',{noToken:true},'关闭云控 token')}
async function createPairing(){const d=await apiRaw('/api/cloud/pairing',{owner:$('pairOwner').value||'default',ttlHours:+$('pairTtl').value||24,maxUses:+$('pairUses').value||1}).catch(e=>{toast('生成配对码失败：'+e.message);return null});
 if(d){$('pairCodeOut').innerHTML='配对码（只显示一次）：<b class="mono" style="font-size:18px">'+esc(d.code)+'</b> · 用户 '+esc(d.owner)+' · 到期 '+esc(d.expiresAt);await refresh()}}
async function deletePairing(id){if(confirm('作废该配对码？'))api('/api/cloud/pairing/delete',{id},'作废配对码')}
async function revokeCloudDevice(deviceId){if(confirm('吊销该设备 token？设备需重新配对才能连接。'))api('/api/cloud/device/revoke',{deviceId},'吊销设备')}
function cloudTargetTypeChanged(){const t=$('cloudTargetType').value;
 $('cloudDeviceWrap').style.display=t==='device'?'':'none';
 $('cloudGroupWrap').style.display=t==='group'?'':'none'}
let editingScriptId=null;
function cloudScriptModeChanged(){const m=$('cloudScriptMode').value;
 $('cloudScriptWrap').style.display=m==='library'?'':'none';
 $('cloudInlineWrap').style.display=m==='inline'?'':'none'}
async function uploadScript(){const f=$('scriptFile').files[0];
 if(!f)return toast('先选择 .js 脚本文件');
 const source=await f.text();
 const name=$('scriptName').value.trim()||f.name.replace(/\.js$/i,'');
 const d=await api('/api/cloud/scripts',{name,source,filename:f.name},'上传脚本');
 if(d){toast('已上传脚本「'+d.name+'」v'+d.version);$('scriptFile').value='';$('scriptName').value=''}}
async function editScript(id){try{const r=await fetch('/api/cloud/scripts/'+encodeURIComponent(id));
 const d=await r.json();if(!r.ok||d.ok===false)throw new Error(d.error||('HTTP '+r.status));
 editingScriptId=id;$('scriptEditorTitle').textContent='编辑脚本：'+d.name+'（当前 v'+d.version+'）';
 $('scriptEditSource').value=d.source||'';$('scriptEditor').style.display='';
 $('scriptEditor').scrollIntoView({behavior:'smooth'})}catch(e){toast('读取脚本失败：'+e.message)}}
async function saveScriptEdit(){if(!editingScriptId)return;
 const d=await api('/api/cloud/scripts/update',{scriptId:editingScriptId,source:$('scriptEditSource').value},'保存脚本');
 if(d){toast('已保存「'+d.name+'」v'+d.version);$('scriptEditor').style.display='none';editingScriptId=null}}
async function deleteScript(id,name){if(confirm('删除脚本「'+name+'」？已下发任务不受影响。'))api('/api/cloud/scripts/delete',{scriptId:id},'删除脚本')}
let dispatchFields=[];
function currentScript(){const c=status.cloud||{};return (c.scripts||[]).find(x=>x.scriptId===$('cloudScript').value)}
function openDispatchModal(){
 const sc=$('cloudScriptMode').value==='library'?currentScript():null;
 const tpl=(sc&&sc.paramTemplate)||{};const last=(sc&&sc.lastParams)||{};
 let base={};try{base=JSON.parse($('cloudParams').value||'{}')}catch(e){}
 const merged=Object.assign({},tpl,last,base);
 $('dispatchTitle').textContent='下发参数'+(sc?' · '+sc.name+' v'+sc.version:'');
 dispatchFields=Object.keys(merged);
 $('dispatchForm').innerHTML=dispatchFields.length?dispatchFields.map(k=>{
  const v=merged[k];
  if(k==='mode')return '<label>模式（mode） <select id="dp_mode"><option value="yanghao"'+(v!=='liuping'?' selected':'')+'>养号</option><option value="liuping"'+(v==='liuping'?' selected':'')+'>留评</option></select></label>';
  if(k==='commentSource')return '<label>'+esc(k)+'（评论词来源） <select id="dp_'+esc(k)+'"><option value="local"'+(v==='local'?' selected':'')+'>local 设备本地词库</option><option value="remote"'+(v==='remote'?' selected':'')+'>remote 远程词库</option></select></label>';
  if(typeof v==='boolean')return '<label><input type="checkbox" id="dp_'+esc(k)+'"'+(v?' checked':'')+'> '+esc(k)+'</label>';
  if(Array.isArray(v))return '<label>'+esc(k)+'（每行一条）<textarea id="dp_'+esc(k)+'" rows="3">'+esc(v.join('\n'))+'</textarea></label>';
  if(typeof v==='number')return '<label>'+esc(k)+' <input id="dp_'+esc(k)+'" type="number" step="any" value="'+v+'"></label>';
  return '<label>'+esc(k)+' <input id="dp_'+esc(k)+'" value="'+esc(v)+'"></label>'}).join('')
  :'<p class="hint">该脚本无参数模板，在下方 JSON 里填参数。</p>';
 $('dispatchJson').value=JSON.stringify(merged,null,1);
 $('dispatchModal').style.display='flex';}
function closeDispatchModal(){$('dispatchModal').style.display='none'}
function collectDispatchParams(){
 let params={};try{params=JSON.parse($('dispatchJson').value||'{}')}catch(e){throw new Error('params JSON 不合法：'+e.message)}
 for(const k of dispatchFields){const el=$('dp_'+k);if(!el)continue;
  if(el.type==='checkbox')params[k]=el.checked;
  else if(el.tagName==='TEXTAREA')params[k]=el.value.split(/\r?\n/).map(x=>x.trim()).filter(Boolean);
  else if(el.type==='number')params[k]=+el.value;
  else params[k]=el.value;}
 return params}
async function confirmDispatch(){let params;
 try{params=collectDispatchParams()}catch(e){return toast(e.message)}
 $('cloudParams').value=JSON.stringify(params);
 closeDispatchModal();await dispatchCloudTask(params)}
async function saveWordbank(){const d=await api('/api/cloud/wordbank',{text:$('wordbankText').value},'保存远程词库');
 if(d)toast('远程词库已保存 v'+d.version+'，共 '+d.count+' 条')}
async function syncWordbank(){const t=$('cloudTargetType').value;const body={};
 if(t==='device'){if(!$('cloudDevice').value)return toast('暂无云控设备可选');body.deviceId=$('cloudDevice').value}
 else if(t==='group')body.group=$('cloudGroup').value;else body.all=true;
 const d=await api('/api/cloud/wordbank/sync',body,'同步词库到设备');
 if(d)toast('已同步词库 v'+d.version+'（'+d.count+' 条）到 '+(d.targets||[]).filter(x=>x.online).length+' 台在线设备')}
async function dispatchCloudTask(paramsOverride){let params=paramsOverride;
 if(!params){try{params=JSON.parse($('cloudParams').value||'{}')}catch(e){return toast('params 不是合法 JSON：'+e.message)}}
 if(!params||typeof params!=='object'||Array.isArray(params))return toast('params 必须是 JSON 对象');
 const body={name:$('cloudTaskName').value||'云控任务',params,
  requires:[...document.querySelectorAll('.cloudReq:checked')].map(c=>c.value),
  timeoutMs:Math.max(1,+$('cloudTimeoutMin').value||30)*60000,
  expireMinutes:Math.max(1,+$('cloudExpireMin').value||60)};
 if($('cloudScriptMode').value==='library'){
  if(!$('cloudScript').value)return toast('脚本库为空或未选择脚本，先上传脚本');
  body.scriptId=$('cloudScript').value;
  const sel=$('cloudScript').selectedOptions[0];
  if(sel&&(!$('cloudTaskName').value||$('cloudTaskName').value==='云控任务'))body.name=sel.dataset.name||body.name;
 }else body.source=$('cloudSource').value;
 const t=$('cloudTargetType').value;
 if(t==='device'){if(!$('cloudDevice').value)return toast('暂无云控设备可选');body.deviceId=$('cloudDevice').value}
 else if(t==='group'){if(!$('cloudGroup').value&&$('cloudGroup').value!=='')return toast('暂无分组可选');body.group=$('cloudGroup').value}
 else body.all=true;
 const d=await api('/api/cloud/task',body,'下发云控任务');
 if(d&&d.tasks)toast('已下发 '+d.tasks.length+' 台：'+d.tasks.map(x=>x.status).join(' / '))}
async function stopCloudTask(taskId,deviceId){if(!confirm('远程停止任务 '+taskId+'？'))return;
 await api('/api/cloud/task/stop',{taskId,deviceId},'停止云控任务')}
async function showCloudLogs(taskId,deviceId){cloudLogTask={taskId,deviceId};await pullCloudLogs()}

const EVENT_ZH={'activate':'激活配件模式','activate-failed':'激活配件模式失败','activate-refused':'拒绝激活配件模式','app-channel-off':'关闭 App 通道','app-channel-on':'开启 App 通道','app-channel-requested':'已请求 App 通道连接','auto-activate':'自动激活配件模式','auto-activate-failed':'自动激活失败','auto-switches':'自动开关变更','channel-connected':'通道已连接','channel-disconnect':'通道已断开','channel-inject-failed':'通道注入失败','cloud-start-failed':'云控服务启动失败','cloud-started':'云控服务已启动','cloud-token-changed':'云控令牌已变更','device-disconnect':'设备已断开','device-reconnect':'设备已重连','disconnect':'已断开连接','five-point-test':'五点校准测试','inject':'注入操作','inject-failed':'注入失败','logs-cleared':'日志已清空','register-hid':'注册 HID','reset':'重置设备','scan':'扫描设备','set-offset':'设置坐标偏移','unregister-hid':'注销 HID','usb-channel-closed':'USB 通道已关闭','usb-channel-open':'USB 通道已打开','usb-channel-open-failed':'USB 通道打开失败','ws-connected':'远程连接已建立','ws-disconnect':'远程连接已断开','ws-hello':'远程设备已注册','ws-inject-failed':'远程注入失败','ws-start-failed':'远程服务启动失败','ws-started':'远程服务已启动','ws-token-changed':'远程令牌已变更','cloud-auth-rejected':'云控认证被拒绝','cloud-device-error':'云控设备错误','cloud-device-offline':'云控设备离线','cloud-device-registered':'云控设备已注册','cloud-session-replaced':'云控会话被新连接替换','cloud-sweeper':'云控离线清理','cloud-task-dispatched':'云控任务已下发','cloud-task-expired':'云控任务已过期','cloud-task-rejected':'云控任务被拒绝','cloud-task-status':'云控任务状态变更','cloud-task-stop':'云控任务远程停止','cloud-token':'云控令牌','cloud-wordbank-synced':'评论词库已同步到设备'};
const DETAIL_KEY_ZH={deviceId:'设备编号',deviceName:'设备名',owner:'用户',group:'分组',status:'状态',reason:'原因',error:'错误',channel:'通道',peer:'对端',taskId:'任务编号',name:'名称',count:'数量',cleared:'已清空条数',durationSeconds:'持续秒数',serial:'序列号',address:'地址',bus:'总线',model:'型号',version:'版本',progress:'进度',message:'消息',code:'错误码',online:'在线',authMode:'认证方式',capabilities:'能力',scriptId:'脚本编号',scriptVersion:'脚本版本'};
const VALUE_ZH={succeeded:'成功',failed:'失败',stopped:'已停止',running:'运行中',queued:'排队中',pending:'待发',timeout:'超时',expired:'已过期',rejected:'已拒绝',connected:'已连接',disconnected:'已断开',heartbeat:'心跳',usb:'USB 通道',network:'远程通道',ble:'蓝牙通道',paired:'已配对','device-token':'设备令牌','legacy-shared':'旧共享令牌',true:'是',false:'否'};
function zhDetail(d){if(d==null)return '';if(typeof d!=='object')return String(d);return Object.keys(d).map(k=>{let v=d[k];if(v&&typeof v==='object')v=JSON.stringify(v);else if(VALUE_ZH[String(v)]!=null)v=VALUE_ZH[String(v)];return (DETAIL_KEY_ZH[k]||k)+'='+v}).join('，')}
function zhEvent(e){return EVENT_ZH[e]||e}

function fmtLogTime(v){if(v==null||v==='')return '--:--:--';let d=(typeof v==='number')?new Date(v):new Date(String(v).replace(/^(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2})([+-]\d{2})(\d{2})$/,'$1$2:$3'));if(isNaN(d))return String(v);const p=n=>String(n).padStart(2,'0');const t=p(d.getHours())+':'+p(d.getMinutes())+':'+p(d.getSeconds());const now=new Date();if(d.getFullYear()!==now.getFullYear())return d.getFullYear()+'-'+p(d.getMonth()+1)+'-'+p(d.getDate())+' '+t;if(d.getMonth()!==now.getMonth()||d.getDate()!==now.getDate())return p(d.getMonth()+1)+'-'+p(d.getDate())+' '+t;return t}
async function pullCloudLogs(){if(!cloudLogTask)return;
 try{const r=await fetch('/api/cloud/logs?taskId='+encodeURIComponent(cloudLogTask.taskId)+'&deviceId='+encodeURIComponent(cloudLogTask.deviceId)+'&limit=1000');
  const d=await r.json();if(!r.ok||d.ok===false)throw new Error(d.error||('HTTP '+r.status));
  $('cloudLogMeta').textContent='任务 '+d.taskId+' · 设备 '+d.deviceId+' · 状态 '+d.status+' · 共 '+d.logCount+' 行';
  const el=$('cloudLogs');el.textContent=(d.lines||[]).map(l=>fmtLogTime(l.ts||l.receivedAt)+' ['+(l.level||'info')+'] '+l.text).join('\n')||'（暂无日志）';
  el.scrollTop=el.scrollHeight}catch(e){$('cloudLogMeta').textContent='日志拉取失败：'+e.message}}
function cloudStatusPill(st){const m={pending:['warn','待发（离线排队）'],queued:['blue','已下发排队'],running:['on','运行中'],succeeded:['on','成功'],failed:['err','失败'],stopped:['off','已停止'],timeout:['err','超时'],expired:['off','已过期作废'],rejected:['err','设备拒绝']};
 const x=m[st]||['off',st];return '<span class="pill '+x[0]+'">'+x[1]+'</span>'}
function renderCloud(){const c=status.cloud||{};const el=$('cloudInfo');if(!el)return;
 el.innerHTML=c.running?('云控服务运行中：<b class="mono">'+esc(c.address||'')+'</b>'+(c.addresses&&c.addresses.length>1?'（另：'+esc(c.addresses.slice(1).join('、'))+'）':'')+' · token：<b class="mono">'+esc(c.tokenSet?c.token:'（未设置）')+'</b> · 在线设备 '+(c.clients||0)+' 台<br><span class="warn">'+esc(c.warning||'')+'</span><br>'+esc(c.phoneHint||''))
  :'云控服务未运行'+(c.error?'：'+esc(c.error):'（--no-cloud 已关闭或尚未启动）')+'<br><span class="warn">'+esc(c.warning||'')+'</span>';
 const pcs=c.pairingCodes||[];
 $('pairingCodes').innerHTML=pcs.length?'<div class="tablewrap"><table style="min-width:640px"><tr><th>配对码</th><th>用户</th><th>到期</th><th>已用/上限</th><th>状态</th><th>操作</th></tr>'+
  pcs.map(x=>'<tr><td class="mono">••••••••</td><td>'+esc(x.owner)+'</td><td>'+esc(x.expiresAt)+'</td><td>'+x.usedCount+'/'+x.maxUses+'</td><td>'+(x.active?'<span class="pill on">可用</span>':'<span class="pill off">失效</span>')+'</td><td><button class="small danger" onclick="deletePairing(\''+esc(x.id)+'\')">作废</button></td></tr>').join('')+'</table></div>':'<div class="empty">暂无配对码</div>';
 const pdsRaw=c.pairedDevices||[];const pdMap={};
 pdsRaw.forEach(x=>{const k=x.hardwareId||x.deviceId;(pdMap[k]=pdMap[k]||[]).push(x)});
 const pds=Object.values(pdMap);
 $('pairedDevices').innerHTML=pds.length?'<div class="tablewrap"><table style="min-width:640px"><tr><th>已配对设备（唯一编号）</th><th>用户</th><th>分组</th><th>在线</th><th>token 到期</th><th>状态</th><th>操作</th></tr>'+
  pds.map(conns=>{const x=conns.find(y=>y.online)||conns[0];const hw=x.hardwareId||x.deviceId;
   return '<tr><td>'+esc(x.deviceName||'（未命名）')+'<br><span class="hint mono">'+esc(hw)+'</span>'+conns.map(y=>'<br><span class="hint">'+esc(y.appPackage||y.deviceId)+' '+(y.online?'在线':'离线')+'</span>').join('')+'</td><td>'+esc(x.owner||'')+'</td><td>'+esc(x.group||'（未分组）')+'</td><td>'+(conns.some(y=>y.online)?'<span class="pill on">在线</span>':'<span class="pill warn">离线</span>')+'</td><td>'+esc(x.expiresAt||'-')+'</td><td>'+(conns.every(y=>y.revoked)?'<span class="pill err">已吊销</span>':'<span class="pill on">已配对</span>')+'</td><td>'+conns.filter(y=>!y.revoked).map(y=>'<button class="small danger" onclick="revokeCloudDevice(\''+esc(y.deviceId)+'\')">吊销 '+esc((y.appPackage||'').split('.').pop()||'连接')+'</button>').join(' ')+'</td></tr>'}).join('')+'</table></div>':'';
 const wb=c.wordbank||{};
 if($('wordbankInfo'))$('wordbankInfo').textContent='远程词库：'+(wb.name||'默认')+' v'+(wb.version||0)+' · '+(wb.count||0)+' 条'+(wb.updatedAt?' · 更新 '+wb.updatedAt:'')+(wb.syncedDevices&&Object.keys(wb.syncedDevices).length?' · 已同步设备 '+Object.keys(wb.syncedDevices).length+' 台':'');
 if(wb.text&&document.activeElement!==$('wordbankText')&&!$('wordbankText').value)$('wordbankText').value=wb.text;
 const scripts=c.scripts||[];
 $('cloudScripts').innerHTML=scripts.length?'<div class="tablewrap"><table style="min-width:680px"><tr><th>脚本</th><th>版本</th><th>大小</th><th>更新时间</th><th>操作</th></tr>'+
  scripts.map(x=>'<tr><td>'+esc(x.name)+'<br><span class="hint mono">'+esc(x.scriptId)+'</span></td><td>v'+x.version+'</td><td>'+x.size+' B</td><td>'+esc(x.updatedAt||'-')+'</td><td><div class="row" style="margin:0"><button class="small" onclick="editScript(\''+esc(x.scriptId)+'\')">编辑</button><button class="small danger" onclick="deleteScript(\''+esc(x.scriptId)+'\',\''+esc(x.name)+'\')">删除</button></div></td></tr>').join('')+'</table></div>'
  :'<div class="empty">脚本库为空，先上传一个 .js 脚本文件。</div>';
 const keepScript=$('cloudScript').value;
 $('cloudScript').innerHTML=scripts.map(x=>'<option value="'+esc(x.scriptId)+'" data-name="'+esc(x.name)+'">'+esc(x.name+'（v'+x.version+' · '+x.size+' B）')+'</option>').join('');
 if(scripts.some(x=>x.scriptId===keepScript))$('cloudScript').value=keepScript;
 const devs=c.devices||[];
 $('cloudDevices').innerHTML='<div class="hint">云控设备已合并到上方「设备」列表同一行（按设备唯一编号），此处不再重复列行；下发时在下方选择设备/连接。</div>';
 const keepDev=$('cloudDevice').value,keepGroup=$('cloudGroup').value;
 $('cloudDevice').innerHTML=devs.map(d=>{const name=d.deviceName||d.model||d.hardwareId;return '<option value="'+esc(d.hardwareId||d.deviceId)+'">'+esc(name+'（'+(d.onlineConnections||0)+'/'+(d.connectionCount||1)+' 连接在线）')+'</option>'}).join('');
 if(devs.some(d=>d.deviceId===keepDev))$('cloudDevice').value=keepDev;
 const groups=c.groups||[];
 $('cloudGroup').innerHTML=groups.map(g=>'<option value="'+esc(g.group)+'">'+esc((g.group||'（未分组）')+'（'+g.online+'/'+g.total+' 在线）')+'</option>').join('');
 if(groups.some(g=>g.group===keepGroup))$('cloudGroup').value=keepGroup;
 const tasks=c.tasks||[];
 $('cloudTasks').innerHTML=tasks.length?'<div class="tablewrap"><table style="min-width:760px"><tr><th>任务</th><th>设备</th><th>状态</th><th>进度 / 信息</th><th>下发时间</th><th>操作</th></tr>'+
  tasks.map(t=>'<tr><td>'+esc(t.name)+'<br><span class="hint mono">'+esc(t.taskId)+'</span></td><td>'+esc(t.deviceName||t.deviceId)+(t.group?'<br><span class="hint">'+esc(t.group)+'</span>':'')+'</td><td>'+cloudStatusPill(t.status)+(t.stopRequested&&['queued','running'].includes(t.status)?'<br><span class="hint">已请求停止</span>':'')+'</td><td>'+(t.progress!=null?esc(Math.round(t.progress*100)+'% '):'')+esc(t.message||t.ackReason||'')+'</td><td>'+esc(t.createdAt||'-')+'</td><td><div class="row" style="margin:0"><button class="small" onclick="showCloudLogs(\''+esc(t.taskId)+'\',\''+esc(t.deviceId)+'\')">日志 ('+t.logCount+')</button>'+(['pending','queued','running'].includes(t.status)?'<button class="small danger" onclick="stopCloudTask(\''+esc(t.taskId)+'\',\''+esc(t.deviceId)+'\')">远程停止</button>':'')+'</div></td></tr>').join('')+'</table></div>'
  :'<div class="empty">暂无云控任务</div>'}
function renderWs(){const w=status.ws||{};const el=$('wsInfo');if(!el)return;
 el.innerHTML=w.running?('WS 服务运行中：<b class="mono">'+esc(w.address||'')+'</b>'+(w.addresses&&w.addresses.length>1?'（另：'+esc(w.addresses.slice(1).join('、'))+'）':'')+' · token：<b class="mono">'+esc(w.tokenSet?w.token:'（未设置）')+'</b> · 已连手机 '+(w.clients||0)+' 台<br><span class="warn">'+esc(w.warning||'')+'</span>')
  :'WS 服务未运行'+(w.error?'：'+esc(w.error):'（--no-ws 已关闭或尚未启动）')+'<br><span class="warn">'+esc(w.warning||'')+'</span>'}
function activateManual(){api('/api/activate',{vid:$('vid').value||null,pid:$('pid').value||null,confirm:$('confirm').checked},'激活')}
function confirmActivate(v){return confirm('对 '+devLabel(v)+' 执行「激活 / 注册 HID」？\n\n'+(v.kind==='accessory'?'设备已在 accessory 模式，将直接注册 HID。':'将切换手机到 accessory 模式，可能断开 adb；请确认手机在手边、能现场恢复。'))}
function rowHid(id,on){const v=devices.find(d=>d.id===id);if(!v)return;
 if(on){if(v.kind!=='accessory'&&!confirm('对 '+devLabel(v)+' 注册 HID？\n\n普通模式需先切配件模式，可能断开 adb；注册本身手机不弹窗。请确认手机在手边。'))return;
  api('/api/register-hid',{device:devPayload(v),confirm:true},'注册 HID')}
 else if(confirm('注销 '+devLabel(v)+' 的 HID？\n\nApp 通道监听不受影响。'))api('/api/unregister-hid',{device:devPayload(v)},'注销 HID')}
function rowApp(id,on){const v=devices.find(d=>d.id===id);if(!v)return;
 if(on){if(v.kind!=='accessory'&&!v.sessionActive&&!confirm('开启 '+devLabel(v)+' 的 App 通道监听？\n\n普通模式需先切配件模式（不注册 HID），可能断开 adb。之后运行手机脚本 transport:"usb"，首次需在手机点允许，后台不能替点。'))return;
  api('/api/app-channel',{device:devPayload(v),on:true,confirm:true},'开启 App 通道监听')}
 else api('/api/app-channel',{device:devPayload(v),on:false},'关闭 App 通道监听')}
function rowAppRequest(id){const v=devices.find(d=>d.id===id);if(!v)return;
 if(v.kind!=='accessory'&&!v.sessionActive&&!confirm('请求 '+devLabel(v)+' 的 App 连接？\n\n将切配件模式触发手机 App（不注册 HID），可能断 adb；勾过默认自动连，否则手机点允许。'))return;
 api('/api/app-channel/request',{device:devPayload(v),confirm:true},'请求 App 连接')}
function rowReset(id){const v=devices.find(d=>d.id===id);if(!v)return;
 if(confirm('重置 '+devLabel(v)+'？\n\n将 stopAll、注销 HID 并关闭 App 通道监听。'))api('/api/reset',{device:devPayload(v)},'重置')}
async function batch(kind){const sel=selectedDevices();if(!sel.length||busy)return;
 const names=sel.map(devLabel).join('\n');
 if(kind==='activate'&&!confirm('对已选 '+sel.length+' 台执行「批量注册 HID」？\n'+names+'\n\n普通模式设备将切换 accessory，可能断开 adb；请确认手机在手边。'))return;
 if(kind==='reset'&&!confirm('重置已选 '+sel.length+' 台？\n'+names+'\n\n将 stopAll、注销 HID 并关闭 App 通道监听。'))return;
 if(kind==='appOn'&&!confirm('对已选 '+sel.length+' 台开启 App 通道监听？\n'+names+'\n\n普通模式设备将切配件模式（不注册 HID），可能断 adb；连接由手机脚本发起、首次需在手机点允许。'))return;
 busy=true;updateControls();let ok=0,fail=[];
 try{for(const v of sel){try{
   if(kind==='activate')await apiRaw('/api/register-hid',{device:devPayload(v),confirm:true});
   else if(kind==='appOn')await apiRaw('/api/app-channel',{device:devPayload(v),on:true,confirm:true});
   else if(kind==='reset')await apiRaw('/api/reset',{device:devPayload(v)});
   else await apiRaw('/api/inject',{command:{type:'stopAll'},device:devPayload(v)});
   ok++}catch(e){fail.push(devLabel(v)+'：'+e.message)}}}
 finally{busy=false;await refresh();pullLogs()}
 toast('批量操作完成：成功 '+ok+' 台'+(fail.length?'，失败 '+fail.length+' 台（'+fail[0]+'）':''))}
function inject(command){const t=target();if(!t)return toast('请先勾选一台目标设备');
 api('/api/inject',{command,device:devPayload(t)},'手动操作')}
function swipeDir(d){const cx=screenW/2,cy=screenH/2,dx=screenW*0.35,dy=screenH*0.3;
 const m={up:[cx,cy+dy,cx,cy-dy],down:[cx,cy-dy,cx,cy+dy],left:[cx+dx,cy,cx-dx,cy],right:[cx-dx,cy,cx+dx,cy]}[d];
 inject({type:'swipe',x1:m[0],y1:m[1],x2:m[2],y2:m[3],durationMs:300})}
function setOffset(){const t=target();if(!t)return toast('请先勾选一台目标设备');
 api('/api/offset',{offsetX:+$('offX').value,offsetY:+$('offY').value,device:devPayload(t)},'setOffset')}
function fivePoint(){const t=target();if(!t)return toast('请先勾选一台目标设备');
 toast('五点测试进行中，看手机落点…');api('/api/calibrate/five-point',{holdMs:+$('holdMs').value,device:devPayload(t)},'五点测试')}
async function clearLogs(){await api('/api/logs/clear',{},'清空日志');$('logs').textContent='';lastSeq=0;pullLogs()}
function toggleSel(id,on){on?selected.add(id):selected.delete(id);renderDevices();updateControls()}
function toggleAll(on){devices.forEach(v=>on?selected.add(v.id):selected.delete(v.id));renderDevices();updateControls()}
function chanPill(label,ch){ch=ch||{};
 if(ch.connected)return '<span class="pill on" title="'+esc(label+' 已连接'+(ch.peer?' · 对端 '+ch.peer:'')+(ch.connectedSince?' · 自 '+ch.connectedSince:''))+'">'+label+' 已连接 '+fmtDur(ch.durationSeconds)+'</span>';
 if(ch.reported){const d=ch.lastDisconnect;
  return '<span class="pill warn" title="'+esc(label+' 未连接'+(d?' · 上次断线 '+d.time+' '+d.reason:''))+'">'+label+' 未连接'+(d?' · 断过 '+ch.disconnectCount+' 次':'')+'</span>'}
 return '<span class="pill off" title="'+esc(label+' 未上报：尚无手机经此通道连入')+'">'+label+' 未上报</span>'}
function usbPills(ch){ch=ch||{};
 const hid=ch.hidRegistered?'<span class="pill on" title="HID 注入已注册：主机模拟触摸/键盘，手机不弹窗">HID 注入 已注册</span>'
  :'<span class="pill off" title="尚未激活/注册 HID（普通模式需先切配件模式）">HID 注入 未注册</span>';
 let bulk;
 if(ch.bulkConnected)bulk='<span class="pill blue" title="App 通道已连接：手机 App 已打开 bulk 通道'+(ch.lastHelloAt?' · 最近 hello '+esc(ch.lastHelloAt):'')+'">App 通道 已连接'+(ch.bulkDurationSeconds!=null?' '+fmtDur(ch.bulkDurationSeconds):'')+'</span>';
 else if(ch.appRequested)bulk='<span class="pill warn" title="已从后台发起连接请求，等待手机确认/连接（勾过默认自动连）">App 通道 已请求·等待手机</span>';
 else if(ch.bulkWaiting)bulk='<span class="pill warn" title="已激活但 App 未连接 bulk 通道：点「请求 App 连接」或运行 transport:\'usb\' 脚本，首次需在手机点允许（勾默认后自动）">App 通道 等待连接</span>';
 else if(ch.reported)bulk='<span class="pill err" title="App 通道已断开'+(ch.lastDisconnect?' · '+esc(ch.lastDisconnect.time)+' '+esc(ch.lastDisconnect.reason):'')+'">App 通道 已断开</span>';
 else bulk='<span class="pill off" title="未激活，App 通道未打开">App 通道 未打开</span>';
 return hid+bulk}
function cloudPill(v){const c=v.cloud;
 if(!c)return '<span class="pill off" title="该手机未在云控通道注册">云控 未注册</span>';
 if(c.online)return '<span class="pill on" title="云控已连接'+(c.group?' · 分组 '+esc(c.group):'')+(c.currentTaskId?' · 当前任务 '+esc(c.currentTaskId):'')+'">云控 已连接'+(c.currentTaskId?' · 任务运行中':'')+(c.pendingTasks?' · 待发 '+c.pendingTasks:'')+'</span>';
 return '<span class="pill warn" title="云控离线'+(c.lastSeenAt?' · 最后心跳 '+esc(c.lastSeenAt):'')+(c.disconnectReason?' · '+esc(c.disconnectReason):'')+'">云控 离线'+(c.pendingTasks?' · 待发 '+c.pendingTasks:'')+'</span>'}
function chanCell(v){const c=v.channels||{};
 return '<div class="chan">'+usbPills(c.usb)+chanPill('WS',c.network)+chanPill('BLE',c.ble)+cloudPill(v)+'</div>'}
function kindPill(v){if(v.kind==='cloud')return '<span class="pill blue">云控</span>';
 if(v.kind==='ws')return '<span class="pill blue">WS 远程</span>';
 if(v.kind==='accessory')return '<span class="pill on">配件 accessory</span>';
 if(v.kind==='phone')return '<span class="pill warn">普通 normal</span>';
 return '<span class="pill off">其他 USB</span>'}
function renderOther(){
 const wrap=$('otherWrap');
 wrap.style.display=otherDevices.length?'block':'none';
 $('otherSummary').textContent='其他 USB 设备（'+otherDevices.length+'）· hub/控制器等，非手机';
 $('otherDevices').innerHTML=otherDevices.length?'<div class="tablewrap"><table><tr><th>VID:PID</th><th>产品</th><th>序列号</th><th>说明</th></tr>'+
  otherDevices.map(v=>'<tr><td class="mono">'+esc(v.vid)+':'+esc(v.pid)+'</td><td>'+esc(devName(v))+'</td><td class="mono">'+esc(v.serial||'-')+'</td><td class="hint">'+esc((v.action||{}).reason||'非手机 USB 设备')+'</td></tr>').join('')+'</table></div>':''}
function renderDevices(){
 renderOther();
 const el=$('devices');
 if(!devices.length){el.innerHTML='<div class="empty">暂无手机设备。插好 USB 线后点「扫描 USB 设备」；hub/控制器等其他 USB 设备在下方折叠区。</div>';return}
 const allSel=devices.every(v=>selected.has(v.id));
 el.innerHTML='<div class="tablewrap"><table><tr><th><input type="checkbox" '+(allSel?'checked':'')+' onchange="toggleAll(this.checked)" title="全选"></th><th>设备（唯一编号）</th><th>云控</th><th>WS 远程</th><th>USB 配件 / App 通道</th><th>蓝牙</th><th>操作</th></tr>'+
  devices.map(v=>{const a=v.action||{label:'-',enabled:false,reason:''};const c=v.channels||{};
   return '<tr class="'+(selected.has(v.id)?'selected':'')+'"><td><input type="checkbox" '+(selected.has(v.id)?'checked':'')+' onchange="toggleSel(\''+esc(v.id)+'\',this.checked)"></td>'+
   '<td>'+esc(v.displayName||devName(v))+' '+kindPill(v)+'<br><span class="hint mono">唯一编号 '+esc(v.hardwareId||v.serial||v.deviceId||'-')+'</span>'+(v.vid?'<br><span class="hint mono">USB '+esc(v.vid)+':'+esc(v.pid)+(v.serial?' · 序列号 '+esc(v.serial):'')+(v.adbInterface?' · accessory+adb':'')+'</span>':'')+(v.disconnected&&v.lastDisconnect?'<br><span class="pill err">已断开 '+esc(v.lastDisconnect.time)+' · '+esc(v.lastDisconnect.reasonLabel)+'</span>':'')+'</td>'+
   '<td><div class="chan">'+cloudPill(v)+((v.cloud&&v.cloud.connections)||[]).map(cn=>'<span class="hint">'+esc(cn.appPackage||cn.deviceId)+' '+(cn.online?'在线':'离线')+'</span>').join('<br>')+'</div></td>'+
   '<td><div class="chan">'+chanPill('WS',c.network)+'</div></td>'+
   '<td><div class="chan">'+usbPills(c.usb)+(v.activationSource?'<span class="hint">'+(v.activationSource==='auto'?'自动激活':'手动激活')+'</span>':'')+'</div></td>'+
   '<td><div class="chan">'+chanPill('BLE',c.ble)+'</div></td>'+
   '<td>'+rowButtons(v)+'</td></tr>'}).join('')+'</table></div>'}
function rowButtons(v){if(v.kind==='cloud')return '<span class="pill blue">云控已注册</span><div class="hint">在下方「云控」区下发/停止任务；HID 注入需该手机 USB 插入并激活</div>';
 if(v.kind==='ws')return '<span class="pill blue">WS 已连入</span><div class="hint">HID 注入需该手机 USB 插入并激活；手动操作选中此行将路由到其 HID 会话</div>';
 if(v.ghost)return '<span class="pill err">已断开（设备不在 USB 上）</span><div class="hint">检查线材/插口，重新插上后自动恢复显示</div>';
 const dis=busy?'disabled':'';
 const hidBtn=v.hidRegistered
  ?'<button class="small" '+dis+' title="注销 HID（不影响 App 通道监听）" onclick="rowHid(\''+esc(v.id)+'\',false)">注销 HID</button>'
  :'<button class="small primary" '+dis+' title="主控侧注册虚拟触摸/键盘，手机不弹窗'+(v.kind==='accessory'?'':'；普通模式先切配件模式')+'" onclick="rowHid(\''+esc(v.id)+'\',true)">注册 HID</button>';
 const reqBtn=(v.channels&&v.channels.usb&&v.channels.usb.bulkConnected)?''
  :'<button class="small primary" '+dis+' title="从后台发起连接请求：开启监听并触发手机 App；勾过默认自动连，否则手机点允许。不会断开 HID 注入" onclick="rowAppRequest(\''+esc(v.id)+'\')">请求 App 连接</button>';
 const appBtn=v.appChannelListening
  ?'<button class="small" '+dis+' title="关闭 App 通道监听（不影响 HID 注入）" onclick="rowApp(\''+esc(v.id)+'\',false)">关闭 App 通道</button>'
  :'<button class="small" '+dis+' title="开启监听等待手机 App 连接；连接由手机脚本发起、首次需在手机点允许，后台不能替点" onclick="rowApp(\''+esc(v.id)+'\',true)">开启 App 通道</button>';
 const resetBtn=v.sessionActive?'<button class="small danger" '+dis+' title="重置 = 注销 HID + 关闭 App 通道监听" onclick="rowReset(\''+esc(v.id)+'\')">重置</button>':'';
 return '<div class="row" style="margin:0">'+hidBtn+reqBtn+appBtn+resetBtn+'</div>'}
function updateControls(){
 const sel=selectedDevices(),t=target(),ext=!!status.usbExternal,active=!!(t&&t.hidRegistered);
 $('selInfo').textContent='已选 '+sel.length+' 台'+(t?' · 目标 '+devLabel(t):sel.length>1?' · 手动/校准需只选 1 台':'');
 $('extBanner').style.display=ext?'block':'none';
 if(document.activeElement!==$('autoHid'))$('autoHid').checked=!!status.autoHid;
 if(document.activeElement!==$('autoApp'))$('autoApp').checked=!!status.autoApp;
 $('batchActivate').disabled=busy||!sel.length;
 $('batchActivate').title=sel.length?'':'先勾选设备';
 $('batchReset').disabled=busy||!sel.length;
 if($('batchApp'))$('batchApp').disabled=busy||!sel.length;
 $('batchStop').disabled=busy||!sel.some(v=>v.sessionActive);
 $('manualActivate').disabled=busy;
 const label=t?'· 目标：'+devLabel(t):'· 未选目标设备';
 $('targetLabel1').textContent=label;$('targetLabel2').textContent=label;
 $('manualHint').textContent=
  !t?'先在设备列表勾选一台目标设备（每台手机独立 HID 会话，勾哪台操作哪台）。':!active?(t.kind==='accessory'?'目标设备已在配件模式，点行内「注册 HID」后即可手动操作。':'普通 USB 模式不能直接用 HID（AOA 协议限制）：点行内「激活 / 注册 HID」一步切配件模式+注册，之后手动操作直接走 HID。'):'操作将下发到目标设备（该设备独立会话，与其手机脚本 USB 通道共用）。';
 document.querySelectorAll('.need-active').forEach(b=>{b.disabled=busy||!t||!active;
  b.title=!t?'先勾选目标设备':!active?'先激活/注册目标设备':''});
 document.querySelectorAll('.need-selected').forEach(b=>{b.disabled=busy||!t;
  b.title=t?'':'先勾选目标设备'})}
function chanCard(name,ch){const st=ch.connected?('已连接 '+fmtDur(ch.durationSeconds)):ch.reported?'未连接':'未上报';
 const extra=(ch.peer?('对端 '+esc(ch.peer)+'<br>'):'')+(ch.heartbeatAgeSeconds!=null?('心跳 '+Math.floor(ch.heartbeatAgeSeconds)+'s 前<br>'):'')+
 (ch.lastDisconnect?('上次断线 '+esc(ch.lastDisconnect.time)+' '+esc(ch.lastDisconnect.reason)+'<br>'):'')+'断线 '+ch.disconnectCount+' 次';
 return '<div class="card"><div class="num" style="font-size:19px">'+name+'</div><div class="lab">'+st+'</div><div class="extra">'+extra+'</div></div>'}
function usbCard(ch){const hid=ch.hidRegisteredCount||0,bulk=ch.bulkConnectedCount||0,wait=ch.bulkWaitingCount||0;
 const st=hid?('HID 注入 '+hid+' 台已注册'):'HID 注入 未注册';
 const extra='<span class="pill on">HID 注入</span> 不弹窗 · '+hid+' 台<br><span class="pill blue">App 通道</span> 已连接 '+bulk+' 台'+(wait?'<br><span class="pill warn">App 通道</span> 等待连接 '+wait+' 台（首次需手机点允许）':'')+(ch.lastHelloAt?'<br>最近 hello '+esc(ch.lastHelloAt):'')+'<br>断线 '+(ch.disconnectCount||0)+' 次';
 return '<div class="card"><div class="num" style="font-size:19px">USB 通道（内置）</div><div class="lab">'+st+'</div><div class="extra">'+extra+'</div></div>'}
function recentDisc(){const list=status.recentDisconnects||[];
 if(!list.length)return '暂无断连记录';
 return list.map(d=>'<span class="pill err">已断开</span> '+esc(d.label)+' · '+esc(d.channel)+' · '+esc(d.reasonLabel)+' · '+esc(d.time)).join('<br>')}
async function refresh(){try{const r=await fetch('/api/status');status=await r.json();
 if(!status.scanned&&!autoScanned){autoScanned=true;try{await apiRaw('/api/scan',{})}catch(e){}
  const r2=await fetch('/api/status');status=await r2.json()}
 const _t=target(),_s=(_t&&_t.screen)||status.screen||{};screenW=_s.width||1080;screenH=_s.height||2400;
 $('stateBadge').textContent='状态 '+status.state+(status.dryRun?'（dry-run）':'');
 $('stateBadge').className='badge '+(status.state==='active'?'on':'warn');
 $('clock').textContent=(status.serverTime||'')+' · 运行 '+fmtDur(status.uptimeSeconds);
 const o=status.overview||{},ch=status.channels||{};
 $('cards').innerHTML=
  '<div class="card"><div class="num">'+(o.deviceCount??0)+'</div><div class="lab">手机设备</div><div class="extra">accessory 在线 '+(o.usbOnline??0)+' 台 · 已激活会话 '+(o.sessionCount??0)+' 个（每台独立）· 其他 USB '+(o.otherCount??0)+' 台（已折叠）</div></div>'+
  usbCard(ch.usb||{})+chanCard('WS 远程通道（内置）',ch.network||{})+chanCard('BLE 通道',ch.ble||{})+
  '<div class="card"><div class="num">'+(o.disconnectTotal??0)+'</div><div class="lab">累计断线次数</div><div class="extra">'+recentDisc()+'</div></div>';
 devices=status.devices||[];otherDevices=status.otherDevices||[];
 const ids=new Set(devices.map(v=>v.id));
 [...selected].forEach(id=>{if(!ids.has(id))selected.delete(id)});
 if(!selected.size&&devices.length){
  const acc=devices.find(v=>v.kind==='accessory');
  selected.add((acc||devices[0]).id)}
 renderDevices();updateControls();renderWs();renderCloud();if(cloudLogTask)pullCloudLogs();
 $('modes').textContent='模式：'+JSON.stringify(status.modes||{})+(status.lastError?' · 最近错误：'+status.lastError:'');
 const t2=target(),s=(t2&&t2.screen)||status.screen||{};
 $('calib').innerHTML=(t2?'目标设备 ':'')+'生效尺寸 <b>'+s.width+'×'+s.height+'</b> · 来源 <b>'+esc(s.source)+'</b> · offset ('+s.offsetX+', '+s.offsetY+')'+
  (s.calibration?('<br>校准详情 <span class="mono">'+esc(JSON.stringify(s.calibration))+'</span>'):'');
 if(document.activeElement!==$('offX'))$('offX').value=s.offsetX||0;
 if(document.activeElement!==$('offY'))$('offY').value=s.offsetY||0;
}catch(e){$('stateBadge').textContent='状态获取失败'}}
async function pullLogs(){try{const r=await fetch('/api/logs?limit=200&since='+lastSeq);const d=await r.json();
 if(d.logs&&d.logs.length){const el=$('logs');
  el.textContent+=d.logs.map(e=>'#'+e.seq+' '+fmtLogTime(e.time)+' ['+zhEvent(e.event)+'] '+zhDetail(e.detail)).join('\n')+'\n';
  if(el.textContent.length>60000)el.textContent=el.textContent.slice(-40000);
  if($('follow').checked)el.scrollTop=el.scrollHeight}
 lastSeq=d.nextSeq||lastSeq;$('logMeta').textContent='已拉取至 #'+lastSeq}catch(e){}}
refresh();pullLogs();setInterval(refresh,3000);setInterval(pullLogs,2000);
</script></body></html>
'''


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
            elif self.path == "/api/cloud/status":
                result = dict(manager.cloud_status())
                result.setdefault("ok", True)
                self._json(200, result)
            elif self.path == "/api/cloud/schedules":
                self._json(200, {"ok": True, "schedules": manager.cloud.list_schedules()})
            elif self.path == "/api/cloud/scripts":
                result = dict(manager.cloud_list_scripts())
                result.setdefault("ok", True)
                self._json(200, result)
            elif self.path.startswith("/api/cloud/scripts/"):
                from urllib.parse import unquote
                try:
                    result = dict(manager.cloud_get_script(
                        unquote(self.path.rsplit("/", 1)[-1])))
                except BackendError as exc:
                    self._json(409, {"ok": False,
                                     "error": str(exc)})
                    return
                result.setdefault("ok", True)
                self._json(200, result)
            elif self.path == "/api/cloud/logs" or self.path.startswith(
                    "/api/cloud/logs?"):
                from urllib.parse import parse_qs, urlsplit
                query = parse_qs(urlsplit(self.path).query)

                def _q(name, default=None):
                    values = query.get(name)
                    return values[0] if values else default
                try:
                    result = manager.cloud_logs(
                        _q("taskId"), device_id=_q("deviceId"),
                        after_seq=int(_q("afterSeq", 0) or 0),
                        limit=max(0, min(2000,
                                         int(_q("limit", 500)))))
                except (BackendError, ValueError) as exc:
                    self._json(409, {"ok": False,
                                     "error": str(exc)})
                    return
                result = dict(result)
                result.setdefault("ok", True)
                self._json(200, result)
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
                        confirm=bool(payload.get("confirm")),
                        device=payload.get("device"))
                elif self.path == "/api/register-hid":
                    result = manager.register_hid(
                        device=payload.get("device"),
                        confirm=bool(payload.get("confirm")))
                elif self.path == "/api/unregister-hid":
                    result = manager.unregister_hid(
                        device=payload.get("device"))
                elif self.path == "/api/app-channel":
                    result = manager.set_app_channel(
                        bool(payload.get("on")),
                        device=payload.get("device"),
                        confirm=bool(payload.get("confirm")))
                elif self.path == "/api/app-channel/request":
                    result = manager.request_app_channel(
                        device=payload.get("device"),
                        confirm=bool(payload.get("confirm")))
                elif self.path == "/api/ws/token":
                    result = manager.set_ws_token(
                        token=payload.get("token"),
                        regenerate=bool(payload.get("regenerate")),
                        no_token=bool(payload.get("noToken")))
                elif self.path == "/api/cloud/scripts":
                    result = manager.cloud_create_script(payload)
                elif self.path == "/api/cloud/scripts/update":
                    result = manager.cloud_update_script(payload)
                elif self.path == "/api/cloud/scripts/delete":
                    result = manager.cloud_delete_script(payload)
                elif self.path == "/api/cloud/wordbank":
                    result = manager.cloud_save_wordbank(payload)
                elif self.path == "/api/cloud/wordbank/sync":
                    result = manager.cloud_sync_wordbank(payload)
                elif self.path == "/api/cloud/schedules":
                    result = {"schedule": manager.cloud.create_schedule(payload)}
                elif self.path == "/api/cloud/schedules/delete":
                    result = manager.cloud.delete_schedule(payload.get("id"))
                elif self.path == "/api/cloud/schedules/update":
                    result = {"schedule": manager.cloud.update_schedule(payload)}
                elif self.path == "/api/cloud/schedules/toggle":
                    result = {"schedule": manager.cloud.toggle_schedule(payload.get("id"), payload.get("enabled"))}
                elif self.path == "/api/cloud/task":
                    result = manager.cloud_dispatch(payload)
                elif self.path == "/api/cloud/task/stop":
                    result = manager.cloud_stop_task(payload)
                elif self.path == "/api/cloud/pairing":
                    result = manager.cloud_create_pairing(payload)
                elif self.path == "/api/cloud/pairing/delete":
                    result = manager.cloud_delete_pairing(payload)
                elif self.path == "/api/cloud/device/revoke":
                    result = manager.cloud_revoke_device(payload)
                elif self.path == "/api/cloud/token":
                    result = manager.set_cloud_token(
                        token=payload.get("token"),
                        regenerate=bool(payload.get("regenerate")),
                        no_token=bool(payload.get("noToken")))
                elif self.path == "/api/auto-activate":
                    result = manager.set_auto_insert(
                        on=payload.get("on"),
                        auto_hid=payload.get("autoHid"),
                        auto_app=payload.get("autoApp"))
                elif self.path == "/api/reset":
                    result = manager.reset(device=payload.get("device"))
                elif self.path == "/api/inject":
                    result = manager.inject(payload.get("command"),
                                            device=payload.get("device"))
                elif self.path == "/api/offset":
                    result = manager.set_offset(
                        payload.get("offsetX"), payload.get("offsetY"),
                        device=payload.get("device"))
                elif self.path == "/api/calibrate/five-point":
                    result = manager.five_point_test(
                        payload.get("holdMs", 1200),
                        device=payload.get("device"))
                elif self.path == "/api/logs/clear":
                    result = manager.clear_logs()
                elif self.path.startswith("/api/channels/"):
                    result = manager.report_channel(
                        self.path.rsplit("/", 1)[-1],
                        payload.get("event"), peer=payload.get("peer"),
                        reason=payload.get("reason"),
                        calibration=payload.get("calibration"),
                        device=payload.get("device"))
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
                  screen_w=None, screen_h=None,
                  auto_activate: bool = True, ws_port: int = 8765,
                  ws_token=None, ws_enabled: bool = True,
                  ws_no_token: bool = False,
                  cloud_port: int = 8766, cloud_token=None,
                  cloud_enabled: bool = True,
                  cloud_no_token: bool = False):
    import os
    os.environ.setdefault(
        "HID_HOST_STATE_FILE",
        os.path.expanduser("~/.hid-host-panel-state.json"))
    manager = DeviceManager(dry_run=dry_run, screen_w=screen_w,
                            screen_h=screen_h,
                            auto_activate=auto_activate,
                            ws_enabled=ws_enabled, ws_port=ws_port,
                            ws_token=ws_token,
                            ws_no_token=ws_no_token,
                            cloud_enabled=cloud_enabled,
                            cloud_port=cloud_port,
                            cloud_token=cloud_token,
                            cloud_no_token=cloud_no_token)
    server = make_backend_server(host, port, manager)
    # One process: scan + auto-take-over accessory phone + built-in
    # USB channel, so opening the panel is immediately usable.
    manager.start(ws_host=host)
    return server, manager
