#!/usr/bin/env python3
"""Host backend (control panel) for hid-host: overview / devices / scan /
activate / reset / manual inject / coordinate calibration / live logs,
no authentication (test-stage decision 2026-12-21;
a SaaS cloud-control backend may replace this later).

    python3 cli.py serve-backend --host 0.0.0.0 --port 8770   # trusted LAN only

ONE process does everything: the panel process itself owns the AOA
device, registers HID and serves the USB direct NDJSON channel
(phone script transport:"usb") on a background thread, sharing one
AoaDevice session + CommandExecutor with panel manual inject.  No
separate serve-usb process is needed (it remains for headless use);
serve / serve-ble may still report in via --backend-url.  On start
the panel scans and auto-takes-over a phone already in accessory
mode (--no-auto-activate disables); a normal-mode phone is never
switched without the operator clicking activate + confirm.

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
                           inject/offset/five-point/reset also accept a
                           {device: {vid, pid, serial}} target: the panel
                           sends the checked device, and this single-
                           session backend rejects a target that is not
                           the active session with a readable error
                           (multi-device sessions are a future step).
    POST /api/offset    -> {offsetX, offsetY} setOffset micro-adjustment;
                           stored panel-side and pushed to the live
                           executor when active, applied on next activate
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
import threading
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from aoa_hid import (ACCESSORY_PIDS, ACCESSORY_VID, AoaDevice, AoaError,
                     RecordingDevice, scan_usb_devices)
from commands import CommandError, CommandExecutor
from usb_channel import NdjsonDecoder, encode_message, handle_line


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


class DeviceManager:
    """Owns the one phone session: idle -> scanned -> active -> reset."""

    def __init__(self, dry_run: bool = False, screen_w=None, screen_h=None,
                 auto_activate: bool = True):
        self.dry_run = dry_run
        self.screen_w = screen_w
        self.screen_h = screen_h
        self.auto_activate = auto_activate
        self._lock = threading.RLock()
        # Serializes executor use between panel inject (HTTP threads)
        # and the built-in USB channel thread: one AoaDevice, one
        # executor, commands never interleave HID reports.
        self._exec_lock = threading.Lock()
        # Built-in USB direct channel (serve-usb folded into panel).
        self._usb_thread = None
        self._usb_channel_obj = None
        self._usb_stop = threading.Event()
        self._session_gen = 0
        # Watcher: auto-take-over an already-accessory phone at start
        # and after an unexpected drop; disarmed by manual reset so
        # reset does not instantly re-activate behind the operator.
        self._watcher_thread = None
        self._watcher_stop = threading.Event()
        self._auto_armed = True
        self._state = "idle"
        self._scanned = False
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
                "calibration": None, "device": None,
                "built_in_session": False}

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
            usb["built_in_session"] = False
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
                "device": ch.get("device"),
                # usb is served by this very process now; network/ble
                # still report in from their own serve processes.
                "builtIn": name == "usb",
                "builtInSession": bool(ch.get("built_in_session")),
            }
        return out

    def report_channel(self, name, event, peer=None, reason=None,
                       calibration=None, device=None) -> dict:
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
            if isinstance(device, dict) and device.get("vid"):
                # Which physical device this channel belongs to, so
                # the per-row channel column never attributes one
                # phone's link state to another.
                ch["device"] = {
                    "vid": str(device.get("vid")).lower().replace(
                        "0x", ""),
                    "pid": str(device.get("pid") or "").lower().replace(
                        "0x", ""),
                    "serial": device.get("serial") or None}
            if name == "usb":
                ch["built_in_session"] = False
            if name == "usb" and self._state != "active":
                # A legacy external serve-usb still running alongside
                # the panel (which now has the channel built in).
                # Surfaced as a banner; it does not disable the page.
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

    # Android phone / SoC vendor ids seen in normal (pre-accessory)
    # mode; combined with USB interface classes this separates phones
    # from hubs/keyboards/storage sticks in the scan list.
    _PHONE_VIDS = {
        "18d1", "339b", "2717", "22b8", "04e8", "12d1", "2a70", "22d9",
        "2d95", "0fce", "1004", "0bb4", "17ef", "19d2", "05c6", "0e8d",
        "1782", "2ae5", "0fca", "0930", "04dd", "1ebf", "2b4c", "3310",
    }
    # USB classes that are never a phone on their own: audio, HID,
    # printer, mass storage, video, hub.
    _NON_PHONE_CLASSES = {"01", "03", "07", "08", "09", "0e"}

    @classmethod
    def _device_kind(cls, item) -> str:
        """accessory | phone | other, for row actions in the panel."""
        if item.get("accessory"):
            return "accessory"
        vid = str(item.get("vid", "")).lower().replace("0x", "")
        classes = {str(c).lower().replace("0x", "")
                   for c in item.get("interfaceClasses") or []}
        device_class = str(item.get("deviceClass") or "").lower()
        device_class = device_class.replace("0x", "")
        # ADB is vendor-specific (ff), MTP/PTP is 06, RNDIS/CDC phones
        # expose 02/0a; any of those marks a phone candidate.
        if classes & {"ff", "06", "02", "0a"}:
            return "phone"
        if vid in cls._PHONE_VIDS:
            return "phone"
        if device_class in cls._NON_PHONE_CLASSES:
            return "other"
        if classes and classes <= cls._NON_PHONE_CLASSES:
            return "other"
        # No class info (old scan / permission): normal-mode candidate;
        # the confirm dialog asks the operator to verify it is the phone.
        return "phone"

    @classmethod
    def _classify(cls, devices, hid_registered: bool,
                  usb_external: bool = False) -> list:
        """Annotate scanned devices for the panel: kind
        (accessory/phone/other), stable row id, ADB interface, HID
        registration, and the row action (activate/register/reset/
        none + enabled + reason) so the list renders working buttons
        instead of making the operator retype VID/PID at the top.
        While an external serve-usb owns the AOA device the action is
        disabled up front with the reason, not after a failed click."""
        out = []
        for dev in devices:
            item = dict(dev)
            pid = str(item.get("pid", "")).lower()
            item["mode"] = "accessory" if item.get("accessory") else "normal"
            item["kind"] = cls._device_kind(item)
            item["id"] = "%s:%s:%s" % (item.get("vid"), item.get("pid"),
                                       item.get("serial") or "")
            item["adbInterface"] = bool(item.get("accessory")
                                        and pid == "2d01")
            item["hidRegistered"] = bool(hid_registered
                                         and item.get("accessory"))
            if item["kind"] == "other":
                action = {"type": "none", "label": "不可激活",
                          "enabled": False,
                          "reason": "非手机 USB 设备（hub/键盘/存储等），"
                                    "不能切换 accessory / 注册 HID"}
            elif item["hidRegistered"]:
                action = {"type": "reset", "label": "已注册 · 重置",
                          "enabled": True,
                          "reason": "HID 已注册，重置将 stopAll 并注销"}
            elif usb_external:
                # Panel has the USB channel built in; an external
                # serve-usb report means a legacy process is still
                # running.  Keep the row usable as a take-over
                # attempt (bulk claim fails readably if it truly
                # owns the device) instead of disabling the page.
                action = {"type": "activate" if item["kind"] == "phone"
                          else "register",
                          "label": "接管激活（停掉 serve-usb）",
                          "enabled": True,
                          "reason": "检测到外部 serve-usb 进程上报；"
                                    "新版面板已内置 USB 通道，请停掉 "
                                    "serve-usb 后点此接管激活"}
            elif hid_registered:
                action = {"type": "none", "label": "已有会话",
                          "enabled": False,
                          "reason": "面板已有 active 会话，先重置再操作"
                                    "其他设备"}
            elif item["kind"] == "accessory":
                action = {"type": "register", "label": "注册 HID",
                          "enabled": True,
                          "reason": "已在 accessory 模式，直接注册 HID"}
            else:
                action = {"type": "activate", "label": "激活 / 注册 HID",
                          "enabled": True,
                          "reason": "切换到 accessory 模式并注册 HID，"
                                    "可能断开 adb"}
            item["action"] = action
            item["activatable"] = bool(action["enabled"]
                                       and action["type"] in
                                       ("activate", "register"))
            out.append(item)
        return out

    # -- selected-device target validation --------------------------------
    @staticmethod
    def _parse_usb_id(value, field):
        """Accept 0x339b / 339b style hex ids from the panel."""
        if value is None:
            return None
        if isinstance(value, int):
            return value
        text = str(value).strip().lower()
        if not text:
            return None
        try:
            # USB ids are hex by convention (339b, 0610, 0x18d1);
            # a bare decimal would be ambiguous, so always hex.
            return int(text, 16)
        except ValueError:
            raise BackendError("%s 不是有效的 USB id: %r" % (field, value))

    def _resolve_target_locked(self, device, vid=None, pid=None):
        """Validate an optional selected-device target against the scan
        list.  Returns (vid, pid, matched_row_or_None); caller holds
        the lock.  An unscanned target or non-phone USB gear is a
        readable error instead of a blind USB switch."""
        serial = None
        if isinstance(device, dict):
            vid = device.get("vid", vid)
            pid = device.get("pid", pid)
            serial = device.get("serial")
        elif isinstance(device, str) and device:
            parts = device.split(":")
            if len(parts) >= 2:
                vid, pid = parts[0], parts[1]
            serial = parts[2] if len(parts) > 2 else None
        vid_i = self._parse_usb_id(vid, "vid")
        pid_i = self._parse_usb_id(pid, "pid")
        matched = None
        if vid_i is not None and pid_i is not None and self._devices:
            for row in self._classify(self._devices,
                                      self._state == "active",
                                      self._usb_external):
                if (self._parse_usb_id(row.get("vid"), "vid") == vid_i
                        and self._parse_usb_id(row.get("pid"), "pid")
                        == pid_i
                        and (not serial or str(row.get("serial") or "")
                             == str(serial))):
                    matched = row
                    break
            if matched is None and device:
                raise BackendError(
                    "选中设备 %04x:%04x 不在最近扫描列表中，"
                    "请重新扫描后再操作" % (vid_i, pid_i))
            if matched is not None and matched["kind"] == "other":
                raise BackendError(
                    "选中设备 %04x:%04x 是非手机 USB 设备，"
                    "不能激活 / 注册 HID" % (vid_i, pid_i))
        return vid_i, pid_i, matched

    def _check_session_target_locked(self, device, action_label):
        """inject/offset/five-point/reset act on the one active
        session; a checked device that is not that session gets a
        readable error (multi-device sessions are not implemented)."""
        if not device:
            return
        _vid, _pid, matched = self._resolve_target_locked(device)
        if matched is not None and not matched.get("accessory"):
            raise BackendError(
                "%s 的目标设备尚未激活（普通模式）；先对选中设备点"
                "「激活 / 注册 HID」" % action_label)
        if self._state == "active" and matched is None and self._devices:
            raise BackendError(
                "%s 的目标不是当前 active 会话设备；当前单会话实现"
                "只支持操作已激活设备" % action_label)

    # -- introspection ---------------------------------------------------
    def _device_channels_locked(self, devices) -> None:
        """Attach per-row usb/network/ble channel state in place.

        A channel report carrying a device identity only lands on the
        matching row; an identity-less report (older serve processes,
        WS/BLE peers) is attributed only when exactly one phone/
        accessory candidate is scanned.  Anything else reads 未上报
        on that row instead of borrowing another device's state."""
        channels = self._channels_locked()
        candidates = [d for d in devices if d["kind"] != "other"]

        def ident_matches(ident, row):
            return (ident.get("vid") == str(row.get("vid")).lower()
                    and (not ident.get("pid") or ident.get("pid")
                         == str(row.get("pid")).lower())
                    and (not ident.get("serial")
                         or str(ident.get("serial"))
                         == str(row.get("serial") or "")))

        for row in devices:
            per = {}
            for name, ch in channels.items():
                ident = ch.get("device")
                if (name == "usb" and ch.get("builtInSession")
                        and self._state == "active"):
                    # Panel's own session: it belongs to the accessory
                    # row, never to a normal-mode row (the phone
                    # re-enumerates 339b:107d -> 18d1:2d01 on switch,
                    # so a pre-switch identity matches nothing).
                    # Serial identity wins; without one, only a sole
                    # accessory row is unambiguous (no 串台).
                    acc = [d for d in devices if d.get("accessory")]
                    if ident and ident.get("serial"):
                        match = (ident_matches(ident, row)
                                 and sum(1 for d in devices
                                         if ident_matches(ident, d)) == 1)
                    else:
                        match = len(acc) == 1 and acc[0] is row
                elif ident:
                    # Ambiguous identity (e.g. accessory VID/PID with
                    # no serial and two such phones): attribute to
                    # none rather than to both.
                    match = (ident_matches(ident, row)
                             and sum(1 for d in devices
                                     if ident_matches(ident, d)) == 1)
                else:
                    match = (len(candidates) == 1
                             and candidates[0] is row)
                if match and ch["reported"]:
                    per[name] = ch
                else:
                    per[name] = {
                        "reported": False, "connected": False,
                        "peer": None, "connectedSince": None,
                        "durationSeconds": None, "lastSeen": None,
                        "heartbeatAgeSeconds": None,
                        "lastDisconnect": None, "disconnectCount": 0,
                        "calibration": None, "device": None}
            row["channels"] = per

    def _split_devices_locked(self):
        """(phones, others) classified rows with channel state.

        The main list is phones only (accessory + activatable normal
        phones); hubs/xHCI controllers/storage fold into otherDevices
        so the phone is never buried among USB infrastructure."""
        hid = self._state == "active"
        rows = self._classify(self._devices, hid, self._usb_external)
        self._device_channels_locked(rows)
        phones = [r for r in rows if r["kind"] != "other"]
        others = [r for r in rows if r["kind"] == "other"]
        return phones, others

    def status(self) -> dict:
        with self._lock:
            hid = self._state == "active"
            devices, other_devices = self._split_devices_locked()
            return {
                "state": self._state,
                "scanned": self._scanned,
                "usbExternal": self._usb_external,
                "dryRun": self.dry_run,
                "device": self._active_info,
                "devices": devices,
                "otherDevices": other_devices,
                "otherCount": len(other_devices),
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
        # devices here is the phone-class list; other USB gear is
        # counted separately and never inflates the phone total.
        channels = self._channels_locked()
        return {
            "deviceCount": len(devices),
            "otherCount": sum(1 for d in self._devices
                              if self._device_kind(d) == "other"),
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

    # -- lifecycle: one process owns panel + USB channel -----------------
    def start(self) -> None:
        """Scan once and (unless --no-auto-activate) auto-take-over a
        phone already in accessory mode, then keep watching for it
        to (re)appear.  Normal-mode phones are never auto-switched."""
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

    def shutdown(self) -> None:
        self._watcher_stop.set()
        with self._lock:
            self._auto_armed = False
            parts = self._teardown_session_locked("panel shutdown",
                                                  rearm=False)
        self._close_session_parts(parts)

    def _watcher_loop(self) -> None:
        while not self._watcher_stop.wait(1.5):
            try:
                self._maybe_auto_takeover()
            except Exception:
                pass  # watcher must never die on a USB hiccup

    def _maybe_auto_takeover(self) -> None:
        if not self.auto_activate:
            return
        with self._lock:
            if (not self._auto_armed or self._state == "active"
                    or self._usb_external):
                return
        self.scan(_quiet=True)
        with self._lock:
            accessory = any(d.get("accessory") for d in self._devices)
            if (not accessory or self._state == "active"
                    or not self._auto_armed or self._usb_external):
                return
        # Already accessory: registering HID + opening bulk needs no
        # mode switch, so no confirm gate (that gate exists for the
        # normal->accessory switch which can drop ADB).
        try:
            result = self.activate(confirm=True, _auto=True)
            with self._lock:
                self._log("auto-takeover", result.get("device"))
        except BackendError as exc:
            with self._lock:
                self._last_error = str(exc)
                self._log("auto-takeover-failed", str(exc))

    def _teardown_session_locked(self, reason, rearm):
        """Detach the active session; caller closes the parts via
        _close_session_parts (joining the channel thread must not
        happen while it might need this lock -- it checks the stop
        event first, so a bounded join is safe either way)."""
        device, executor = self._device, self._executor
        channel, thread = self._usb_channel_obj, self._usb_thread
        self._session_gen += 1
        self._usb_stop.set()
        self._usb_channel_obj = None
        self._usb_thread = None
        self._mark_disconnected_locked(reason)
        self._device = None
        self._executor = None
        self._active_info = None
        if self._state == "active":
            self._state = "scanned" if self._devices else "idle"
        self._auto_armed = bool(rearm)
        return device, executor, channel, thread

    @staticmethod
    def _close_session_parts(parts) -> None:
        device, executor, channel, thread = parts
        if channel is not None:
            try:
                channel.close()
            except Exception:
                pass
        if thread is not None and thread is not threading.current_thread():
            thread.join(timeout=2.0)
        if executor is not None:
            try:
                executor.stop_all()
            except Exception:
                pass
        if device is not None:
            try:
                device.close()
            except Exception:
                pass

    def _start_usb_channel_locked(self, device, executor, gen) -> None:
        """Built-in USB direct channel thread: same executor as panel
        inject, so phone-script commands and manual operations share
        one session and one coordinate calibration."""
        self._usb_stop = threading.Event()
        stop = self._usb_stop
        thread = threading.Thread(
            target=self._usb_channel_loop,
            args=(device, executor, gen, stop),
            name="hid-panel-usb-channel", daemon=True)
        self._usb_thread = thread
        thread.start()

    def _open_bulk(self, device):
        if self.dry_run or not hasattr(device, "open_bulk_channel"):
            channel = _MemoryBulkChannel()
            with self._lock:
                self._usb_channel_obj = channel
            return channel
        # 500ms read timeout so the loop can notice stop/reset;
        # timeouts are poll ticks, not disconnects.
        channel = device.open_bulk_channel(timeout_ms=500)
        with self._lock:
            self._usb_channel_obj = channel
        return channel

    def _usb_channel_loop(self, device, executor, gen, stop) -> None:
        while not stop.is_set():
            try:
                channel = self._open_bulk(device)
            except Exception as exc:
                if stop.is_set():
                    return
                with self._lock:
                    self._log("usb-channel-open-failed", str(exc))
                    self._last_error = str(exc)
                if self._session_gone(gen, stop):
                    return
                stop.wait(1.0)
                continue
            with self._lock:
                self._log("usb-channel-open",
                          {"peer": "aoa-bulk (built-in)"})
            error = self._serve_bulk(channel, executor, gen, stop)
            try:
                channel.close()
            except Exception:
                pass
            if stop.is_set():
                return
            # Bulk stream ended unexpectedly.  If the phone is still
            # in accessory mode, reopen and wait for its next hello
            # (app restarted / stream reopened); if it vanished from
            # USB, tear the session down and let the watcher take
            # over when it reappears in accessory mode.
            with self._lock:
                self._log("usb-channel-closed", {"error": error})
            if self._session_gone(gen, stop):
                return
            stop.wait(0.5)

    def _session_gone(self, gen, stop) -> bool:
        """True when this channel loop should exit: session replaced,
        or phone no longer in accessory mode (tears session down)."""
        if stop.is_set():
            return True
        with self._lock:
            if gen != self._session_gen or self._state != "active":
                return True
        if self.dry_run:
            return False
        self.scan(_quiet=True)
        with self._lock:
            if gen != self._session_gen or self._state != "active":
                return True
            if any(d.get("accessory") for d in self._devices):
                return False
            parts = self._teardown_session_locked(
                "usb device disappeared (bulk channel closed)",
                rearm=True)
        self._close_session_parts(parts)
        return True

    def _serve_bulk(self, channel, executor, gen, stop):
        """NDJSON loop; returns error string or None on clean EOF."""
        decoder = NdjsonDecoder()
        while not stop.is_set():
            try:
                chunk = channel.read(4096)
            except TimeoutError:
                continue
            except Exception as exc:
                if "timed out" in str(exc) or "timeout" in str(exc):
                    continue  # pyusb poll timeout, not a disconnect
                return str(exc)
            if not chunk:
                return None
            try:
                lines = decoder.feed(chunk)
            except ValueError as exc:
                return "protocol error: %s" % exc
            for line in lines:
                if stop.is_set():
                    return None
                with self._exec_lock:
                    ack = handle_line(executor, line)
                try:
                    channel.write(encode_message(ack))
                except Exception as exc:
                    return str(exc)
                self._note_usb_command(line, executor)
        return None

    def _note_usb_command(self, line, executor) -> None:
        """Surface phone hello/calibration in panel state + logs."""
        try:
            raw = json.loads(line)
        except ValueError:
            return
        if not isinstance(raw, dict):
            return
        with self._lock:
            usb = self._channels["usb"]
            usb["reported"] = True
            usb["connected"] = True
            usb["last_seen_at"] = time.time()
            calib = getattr(executor, "calibration", None)
            if calib:
                usb["calibration"] = dict(calib)
            if raw.get("type") in ("hello", "screen"):
                self._log("usb-" + str(raw.get("type")),
                          {"calibration": calib})

    # -- scan --------------------------------------------------------------
    def scan(self, _quiet: bool = False) -> dict:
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
            parts = None
            if self._state == "active" and not self.dry_run and not any(
                    d.get("accessory") for d in self._devices):
                # The accessory device vanished from USB while a session
                # was active: that is a disconnect, not a stale "active".
                # Rearm auto-takeover for when it reappears accessory.
                parts = self._teardown_session_locked(
                    "usb device disappeared on scan", rearm=True)
            if self._state != "active":
                self._state = "scanned"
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
                      "usbExternal": self._usb_external}
            if parts is not None:
                # Joining the channel thread under the lock is safe:
                # it checks the stop event before needing the lock.
                self._close_session_parts(parts)
            return result

    def _session_usb_ident_locked(self, matched):
        """Accessory-mode identity of the just-activated session.

        The checked row may be pre-switch normal mode (339b:107d);
        after activation the same phone enumerates as 18d1:2d01, so
        recording the row identity would match no row in the channel
        column.  Rescan and take the accessory row (serial-matched
        when known, else the sole accessory row); ambiguous cases
        return a serial-only identity / None and the built-in-session
        attribution in _device_channels_locked decides."""
        serial = matched.get("serial") if matched else None
        if not self.dry_run:
            try:
                self._devices = scan_usb_devices()
                self._scanned = True
            except AoaError:
                pass
        acc = [d for d in self._devices if d.get("accessory")]
        pick = None
        if serial:
            pick = next((d for d in acc
                         if str(d.get("serial") or "") == str(serial)),
                        None)
        if pick is None and len(acc) == 1:
            pick = acc[0]
        if pick is not None:
            return {"vid": str(pick.get("vid")).lower(),
                    "pid": str(pick.get("pid")).lower(),
                    "serial": pick.get("serial") or serial}
        if serial:
            return {"vid": "18d1", "pid": "", "serial": serial}
        return None

    # -- activate ------------------------------------------------------------
    def activate(self, vid=None, pid=None, confirm: bool = False,
                 device=None, _auto: bool = False) -> dict:
        """Switch (if needed) + register HID + open built-in USB
        channel.  Requires confirm=True; _auto is the watcher
        take-over of an already-accessory phone (no mode switch)."""
        if not confirm:
            with self._lock:
                self._log("activate-refused", "confirm missing")
            raise BackendError(
                "activation requires confirm=true: switching to accessory "
                "mode can drop ADB; only activate with the phone in hand")
        with self._lock:
            vid_i, pid_i, _matched = self._resolve_target_locked(
                device, vid, pid)
            if self._state == "active":
                return {"state": "active", "device": self._active_info,
                        "alreadyActive": True}
            if _auto and not self.dry_run and not any(
                    d.get("accessory") for d in self._devices):
                raise BackendError(
                    "auto-takeover only applies to a phone already in "
                    "accessory mode")
            try:
                if self.dry_run:
                    device = RecordingDevice(echo=True)
                    info = {"vid": "18d1", "pid": "2d01", "accessory": True,
                            "dryRun": True}
                else:
                    device, info = self._activate_real(vid_i, pid_i)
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
            self._usb_external = False
            self._auto_armed = True
            usb = self._channels["usb"]
            usb.update(reported=True, connected=True,
                       connected_at=self._connected_at,
                       last_seen_at=self._connected_at,
                       peer="aoa-bulk (built-in)",
                       built_in_session=True,
                       device=self._session_usb_ident_locked(_matched))
            self._last_error = None
            self._session_gen += 1
            gen = self._session_gen
            self._log("activate", info)
            # Fold serve-usb into this process: phone scripts using
            # transport:"usb" talk to this thread, panel inject uses
            # the same executor above.
            self._start_usb_channel_locked(device, self._executor, gen)
            return {"state": "active", "device": info,
                    "usbChannel": "built-in",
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
        phone = AoaDevice.find_by_ids(vid, pid)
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
                        "switchedFrom": {"vid": "%04x" % vid, "pid": "%04x" % pid}}

    # -- reset ---------------------------------------------------------------
    def reset(self, device=None) -> dict:
        """stopAll, close built-in channel, unregister HID, close;
        session back to scanned/idle and auto-takeover disarmed so
        the operator can re-activate manually when ready."""
        with self._lock:
            self._check_session_target_locked(device, "重置")
            was_active = self._state == "active"
            parts = self._teardown_session_locked("reset", rearm=False)
            self._state = "scanned" if self._devices else "idle"
            self._close_session_parts(parts)
            self._last_error = None
            self._log("reset", {"state": self._state, "errors": [],
                                "wasActive": was_active,
                                "lastDisconnect": self._last_disconnect})
            return {"state": self._state, "errors": [],
                    "connection": self._connection_locked()}

    # -- offset / calibration ---------------------------------------------
    def set_offset(self, offset_x, offset_y, device=None) -> dict:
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
            if device:
                self._resolve_target_locked(device)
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

    def five_point_test(self, hold_ms=1200, device=None) -> dict:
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
            self._check_session_target_locked(device, "五点测试")
            screen = self._screen_locked()
        w, h = screen["width"], screen["height"]
        points = [(100, 200), (w - 100, 200), (w // 2, h // 2),
                  (100, h - 200), (w - 100, h - 200)]
        results = []
        for x, y in points:
            ack = self.inject({"type": "press", "x": x, "y": y,
                               "durationMs": hold}, device=device)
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

    def inject(self, command, device=None) -> dict:
        """Run one manual/test command through the same executor as
        WS/USB/BLE.  Convenience types (home/back/recents/
        openNotification/text/paste) expand onto executor commands."""
        if not isinstance(command, dict):
            raise BackendError("command must be a JSON object")
        expanded = self._expand_command(dict(command))
        with self._lock:
            self._check_session_target_locked(device, "手动操作")
            if self._state != "active" or self._executor is None:
                raise BackendError(
                    "device is not active (state=%s); scan and click "
                    "activate/register on the phone row first"
                    % self._state)
            results = []
            last_id = None
            for item in expanded:
                item = dict(item)
                item.setdefault("id", uuid.uuid4().hex[:8])
                last_id = item["id"]
                try:
                    with self._exec_lock:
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
                    parts = self._teardown_session_locked(
                        "inject transport failure: %s" % exc,
                        rearm=True)
                    self._close_session_parts(parts)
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
input,select{padding:7px 9px;border:1px solid #cbd5e1;border-radius:8px;font-size:14px}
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
.pill.warn{background:#fef3c7;color:#92400e}.pill.err{background:#fee2e2;color:#991b1b}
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
 <div><h1>hid-host 主控后台</h1><div class="sub">OTG / AOA HID · 单进程内置 USB 通道 · WS/BLE 上报 · 无鉴权（测试阶段，仅可信局域网）</div></div>
 <div><span class="badge" id="stateBadge">状态 …</span> <span class="badge" id="clock">—</span></div>
</header>
<main>
 <div class="cards" id="cards"></div>

 <section><h2>设备</h2>
  <div class="banner" id="extBanner">⚠ 检测到外部 serve-usb 进程还在上报：新版面板已内置 USB 通道，只需启动 serve-backend 一个进程，请停掉 serve-usb 后点行内「接管激活」。</div>
  <div class="row">
   <button class="primary" onclick="scan()">扫描 USB 设备</button>
   <span class="hint" id="selInfo">已选 0 台</span>
   <button id="batchActivate" onclick="batch('activate')">激活 / 注册 HID（选中）</button>
   <button id="batchReset" class="danger" onclick="batch('reset')">重置（选中）</button>
   <button id="batchStop" onclick="batch('stopAll')">stopAll（选中）</button>
  </div>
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
<div id="toast"></div>
<script>
const $=id=>document.getElementById(id);
let lastSeq=0, screenW=1080, screenH=2400, devices=[], otherDevices=[], status={}, busy=false, autoScanned=false;
const selected=new Set();
function esc(v){return String(v==null?'':v).replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]))}
function toast(m){const t=$('toast');t.textContent=m;t.style.display='block';clearTimeout(t._h);t._h=setTimeout(()=>t.style.display='none',4200)}
function fmtDur(s){if(s==null)return '-';s=Math.floor(s);return Math.floor(s/3600)+'h'+Math.floor(s%3600/60)+'m'+(s%60)+'s'}
function devName(v){return ((v.manufacturer||'')+' '+(v.product||'')).trim()||'USB 设备'}
function devLabel(v){return devName(v)+'（'+v.vid+':'+v.pid+' · '+(v.kind==='accessory'?'配件':v.kind==='phone'?'普通':'其他')+'）'}
function devPayload(v){return {vid:v.vid,pid:v.pid,serial:v.serial||null}}
function selectedDevices(){return devices.filter(v=>selected.has(v.id))}
function target(){const s=selectedDevices();return s.length===1?s[0]:null}
async function apiRaw(path,body){const r=await fetch(path,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body||{})});
 const d=await r.json();if(!r.ok||d.ok===false)throw new Error(d.error||('HTTP '+r.status));return d}
async function api(path,body,label){if(busy)return;busy=true;updateControls();
 try{const d=await apiRaw(path,body);toast((label||'操作')+'成功');return d}
 catch(e){toast((label||'操作')+'失败：'+e.message)}
 finally{busy=false;await refresh();pullLogs()}}
function scan(){return api('/api/scan',{},'扫描')}
function activateManual(){api('/api/activate',{vid:$('vid').value||null,pid:$('pid').value||null,confirm:$('confirm').checked},'激活')}
function confirmActivate(v){return confirm('对 '+devLabel(v)+' 执行「激活 / 注册 HID」？\n\n'+(v.kind==='accessory'?'设备已在 accessory 模式，将直接注册 HID。':'将切换手机到 accessory 模式，可能断开 adb；请确认手机在手边、能现场恢复。'))}
async function rowAction(id){const v=devices.find(d=>d.id===id);if(!v||!v.action.enabled)return;
 if(v.action.type==='reset'){if(confirm('重置 '+devLabel(v)+'？\n\n将 stopAll 释放全部触摸/按键并注销 HID。'))api('/api/reset',{device:devPayload(v)},'重置')}
 else if(confirmActivate(v))api('/api/activate',{device:devPayload(v),confirm:true},'激活 / 注册 HID')}
async function batch(kind){const sel=selectedDevices();if(!sel.length||busy)return;
 const names=sel.map(devLabel).join('\n');
 if(kind==='activate'&&!confirm('对已选 '+sel.length+' 台执行「激活 / 注册 HID」？\n'+names+'\n\n普通模式设备将切换 accessory，可能断开 adb；请确认手机在手边。'))return;
 if(kind==='reset'&&!confirm('重置已选 '+sel.length+' 台？\n'+names+'\n\n将 stopAll 并注销 HID。'))return;
 busy=true;updateControls();let ok=0,fail=[];
 try{for(const v of sel){try{
   if(kind==='activate')await apiRaw('/api/activate',{device:devPayload(v),confirm:true});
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
 return '<span class="pill off" title="'+esc(label+' 未上报：对应 serve 进程未启动或未带 --backend-url')+'">'+label+' 未上报</span>'}
function chanCell(v){const c=v.channels||{};
 return '<div class="chan">'+chanPill('USB',c.usb)+chanPill('WS',c.network)+chanPill('BLE',c.ble)+'</div>'}
function kindPill(v){if(v.kind==='accessory')return '<span class="pill on">配件 accessory</span>';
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
 el.innerHTML='<div class="tablewrap"><table><tr><th><input type="checkbox" '+(allSel?'checked':'')+' onchange="toggleAll(this.checked)" title="全选"></th><th>VID:PID</th><th>类型</th><th>产品</th><th>序列号</th><th>adb</th><th>HID</th><th>通道</th><th>操作</th></tr>'+
  devices.map(v=>{const a=v.action||{label:'-',enabled:false,reason:''};
   return '<tr class="'+(selected.has(v.id)?'selected':'')+'"><td><input type="checkbox" '+(selected.has(v.id)?'checked':'')+' onchange="toggleSel(\''+esc(v.id)+'\',this.checked)"></td>'+
   '<td class="mono">'+esc(v.vid)+':'+esc(v.pid)+'</td><td>'+kindPill(v)+'</td>'+
   '<td>'+esc(devName(v))+'</td><td class="mono">'+esc(v.serial||'-')+'</td>'+
   '<td>'+(v.adbInterface?'<span class="pill on">accessory+adb</span>':'<span class="pill off">-</span>')+'</td>'+
   '<td>'+(v.hidRegistered?'<span class="pill on">已注册</span>':'<span class="pill off">未注册</span>')+'</td>'+
   '<td>'+chanCell(v)+'</td>'+
   '<td><button class="small '+(a.type==='reset'?'danger':a.enabled?'primary':'')+'" '+(a.enabled&&!busy?'':'disabled')+' title="'+esc(a.reason||'')+'" onclick="rowAction(\''+esc(v.id)+'\')">'+esc(a.label)+'</button>'+
   (a.enabled?'':'<div class="hint">'+esc(a.reason||'')+'</div>')+'</td></tr>'}).join('')+'</table></div>'}
function updateControls(){
 const sel=selectedDevices(),t=target(),ext=!!status.usbExternal,active=status.state==='active';
 $('selInfo').textContent='已选 '+sel.length+' 台'+(t?' · 目标 '+devLabel(t):sel.length>1?' · 手动/校准需只选 1 台':'');
 $('extBanner').style.display=ext?'block':'none';
 $('batchActivate').disabled=busy||!sel.length;
 $('batchActivate').title=sel.length?'':'先勾选设备';
 $('batchReset').disabled=busy||!sel.length;
 $('batchStop').disabled=busy||!sel.length||!active;
 $('manualActivate').disabled=busy;
 const label=t?'· 目标：'+devLabel(t):'· 未选目标设备';
 $('targetLabel1').textContent=label;$('targetLabel2').textContent=label;
 $('manualHint').textContent=
  !t?'先在设备列表勾选一台目标设备。':!active?'目标设备尚未激活，先点行内「激活 / 注册 HID」。':'操作将下发到目标设备（与手机脚本 USB 通道共用会话）。';
 document.querySelectorAll('.need-active').forEach(b=>{b.disabled=busy||!t||!active;
  b.title=!t?'先勾选目标设备':!active?'先激活目标设备':''});
 document.querySelectorAll('.need-selected').forEach(b=>{b.disabled=busy||!t;
  b.title=t?'':'先勾选目标设备'})}
function chanCard(name,ch){const st=ch.connected?('已连接 '+fmtDur(ch.durationSeconds)):ch.reported?'未连接':'未上报';
 const extra=(ch.peer?('对端 '+esc(ch.peer)+'<br>'):'')+(ch.heartbeatAgeSeconds!=null?('心跳 '+Math.floor(ch.heartbeatAgeSeconds)+'s 前<br>'):'')+
 (ch.lastDisconnect?('上次断线 '+esc(ch.lastDisconnect.time)+' '+esc(ch.lastDisconnect.reason)+'<br>'):'')+'断线 '+ch.disconnectCount+' 次';
 return '<div class="card"><div class="num" style="font-size:19px">'+name+'</div><div class="lab">'+st+'</div><div class="extra">'+extra+'</div></div>'}
async function refresh(){try{const r=await fetch('/api/status');status=await r.json();
 if(!status.scanned&&!autoScanned){autoScanned=true;try{await apiRaw('/api/scan',{})}catch(e){}
  const r2=await fetch('/api/status');status=await r2.json()}
 screenW=(status.screen&&status.screen.width)||1080;screenH=(status.screen&&status.screen.height)||2400;
 $('stateBadge').textContent='状态 '+status.state+(status.dryRun?'（dry-run）':'');
 $('stateBadge').className='badge '+(status.state==='active'?'on':'warn');
 $('clock').textContent=(status.serverTime||'')+' · 运行 '+fmtDur(status.uptimeSeconds);
 const o=status.overview||{},ch=status.channels||{};
 $('cards').innerHTML=
  '<div class="card"><div class="num">'+(o.deviceCount??0)+'</div><div class="lab">手机设备</div><div class="extra">accessory 在线 '+(o.usbOnline??0)+' 台 · 其他 USB '+(o.otherCount??0)+' 台（已折叠）</div></div>'+
  chanCard('USB 通道（内置）',ch.usb||{})+chanCard('WS network 通道',ch.network||{})+chanCard('BLE 通道',ch.ble||{})+
  '<div class="card"><div class="num">'+(o.disconnectTotal??0)+'</div><div class="lab">累计断线次数</div><div class="extra">'+(o.usbExternal?'外部 serve-usb 还在上报，请停掉它':'单进程运行，面板可直接激活注入')+'</div></div>';
 devices=status.devices||[];otherDevices=status.otherDevices||[];
 const ids=new Set(devices.map(v=>v.id));
 [...selected].forEach(id=>{if(!ids.has(id))selected.delete(id)});
 if(!selected.size&&devices.length){
  const acc=devices.find(v=>v.kind==='accessory');
  selected.add((acc||devices[0]).id)}
 renderDevices();updateControls();
 $('modes').textContent='模式：'+JSON.stringify(status.modes||{})+(status.lastError?' · 最近错误：'+status.lastError:'');
 const s=status.screen||{};
 $('calib').innerHTML='生效尺寸 <b>'+s.width+'×'+s.height+'</b> · 来源 <b>'+esc(s.source)+'</b> · offset ('+s.offsetX+', '+s.offsetY+')'+
  (s.calibration?('<br>校准详情 <span class="mono">'+esc(JSON.stringify(s.calibration))+'</span>'):'');
 if(document.activeElement!==$('offX'))$('offX').value=s.offsetX||0;
 if(document.activeElement!==$('offY'))$('offY').value=s.offsetY||0;
}catch(e){$('stateBadge').textContent='状态获取失败'}}
async function pullLogs(){try{const r=await fetch('/api/logs?limit=200&since='+lastSeq);const d=await r.json();
 if(d.logs&&d.logs.length){const el=$('logs');
  el.textContent+=d.logs.map(e=>'#'+e.seq+' '+e.time+' ['+e.event+'] '+(e.detail==null?'':JSON.stringify(e.detail))).join('\n')+'\n';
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
                  auto_activate: bool = True):
    manager = DeviceManager(dry_run=dry_run, screen_w=screen_w,
                            screen_h=screen_h,
                            auto_activate=auto_activate)
    server = make_backend_server(host, port, manager)
    # One process: scan + auto-take-over accessory phone + built-in
    # USB channel, so opening the panel is immediately usable.
    manager.start()
    return server, manager
