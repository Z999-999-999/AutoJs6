#!/usr/bin/env python3
"""Cloud-control (云控) server module for hid-host, phase-1 MVP.

Runs inside the serve-backend panel process (see backend.py): a
dedicated WebSocket endpoint (default :8766) where phones running the
cloud runtime connect in, register, heartbeat, receive inline JS
tasks and report status/logs back.  The panel dispatches tasks by
device / group / all, watches the task list and logs, and can stop a
task remotely.  Scripts live in a server-side script library
(upload .js once, dispatch by scriptId; inline source remains an
advanced option).  Scheduling (定时) and bundle script packages are
phase 2 and deliberately not here.

Wire protocol (v1, fixed with the phone client):

    envelope  {"v": 1, "id": "<uuid>", "type": "...", "ts": <ms>,
               "payload": {...}}
    device -> device.register   {deviceId, deviceName, group,
               capabilities: [ocr|yolo|hid|cloud], appVersion, model,
               androidVersion, screen: {width, height}, imeDefault}
    server -> device.registered {sessionId, serverTime, pendingTasks}
    both    <-> ping / pong     (pong carries currentTaskId,
                                 queueLength)
    server -> task.assign       {taskId, name, script: {mode: "inline",
               source, sha256}, params, requires, timeoutMs, expireAt}
    device -> task.ack          {taskId, accepted, reason}
    device -> task.status       {taskId, status: queued|running|
               succeeded|failed|stopped|timeout, progress, message,
               result}
    device -> log.batch         {taskId, lines: [{ts, level, text}]}
    server -> control.stopTask  {taskId}
    both    <-> error           {code, message}

Auth: pairing codes (panel-generated per owner, TTL + max uses)
mint per-device tokens at first register; the device token is
renewed on every register (sliding 90 days) and can be revoked per
device.  Legacy shared ``?token=xxx`` still works and is migrated
to a device token on register.  Unauthenticated sockets may only
attempt device.register.

Semantics:
  * taskId is idempotent per device: re-dispatching the same taskId
    to the same device never queues/sends twice.
  * Tasks for offline (or not-yet-seen, when addressed by deviceId)
    devices wait in a pending queue and are delivered on register;
    past expireAt they are voided (status "expired") instead.
  * 20s without any frame (app ping/pong or other message) marks a
    device offline; the record (and its pending tasks) is kept.
  * Same deviceId reconnecting replaces the old session; the old
    connection gets an error {code: "SESSION_REPLACED"} and is closed.
  * Unknown message types get error {code: "UNKNOWN_TYPE"} and the
    connection stays up (forward compatibility).

Pure standard library, thread-safe.  CloudManager is transport-free
(connections are send/close callables) so it is unit-testable without
sockets; CloudWebSocketServer is the RFC 6455 endpoint.
"""

from __future__ import annotations

import base64
import collections
import hashlib
import hmac
import json
import socket
import socketserver
import secrets
import struct
import threading
import time
import uuid
from urllib.parse import parse_qs, urlsplit

PROTOCOL_VERSION = 1
DEFAULT_CLOUD_PORT = 8766
HEARTBEAT_TIMEOUT_SECONDS = 20.0
PING_INTERVAL_SECONDS = 5.0
MAX_FRAME_PAYLOAD = 8 << 20          # inline scripts can be large
MAX_SOURCE_CHARS = 2 << 20
MAX_LOG_LINES_PER_TASK = 2000
MAX_TASKS_KEPT = 500                 # terminal tasks pruned beyond this
DEFAULT_TIMEOUT_MS = 30 * 60 * 1000
DEFAULT_EXPIRE_MS = 60 * 60 * 1000
CAPABILITIES = ("ocr", "yolo", "hid", "cloud")
TASK_STATUSES = ("queued", "running", "succeeded", "failed",
                 "stopped", "timeout")
TERMINAL_STATUSES = frozenset(
    ("succeeded", "failed", "stopped", "timeout", "expired",
     "rejected"))
# Pairing (配对码): panel issues short-lived codes per owner; first
# register with a code mints a per-device token (90d sliding, renewed
# on every register, previous token honoured for a short grace).
DEVICE_TOKEN_TTL_SECONDS = 90 * 24 * 3600
DEVICE_TOKEN_GRACE_SECONDS = 600
DEFAULT_PAIRING_TTL_HOURS = 24
PAIRING_CODE_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"


class CloudError(RuntimeError):
    """Client-safe cloud error (bad target, bad payload, ...)."""


def now_ms(now=None) -> int:
    return int((time.time() if now is None else now) * 1000)


def make_envelope(msg_type: str, payload: dict = None,
                  msg_id: str = None, ts: int = None) -> dict:
    return {"v": PROTOCOL_VERSION, "id": msg_id or uuid.uuid4().hex,
            "type": msg_type,
            "ts": now_ms() if ts is None else ts,
            "payload": payload or {}}


def _fmt_ts(epoch):
    if not epoch:
        return None
    return time.strftime("%Y-%m-%dT%H:%M:%S%z", time.localtime(epoch))


class _Device:
    __slots__ = ("device_id", "device_name", "group", "capabilities",
                 "app_version", "model", "android_version", "screen",
                 "ime_default", "serial", "peer", "session_id",
                 "connected", "registered_at", "last_seen_at",
                 "disconnected_at", "disconnect_reason",
                 "current_task_id", "queue_length", "last_error",
                 "conn", "owner", "auth_mode", "wordbank_count", "wordbank_version",
                 "hardware_id", "app_package")

    def __init__(self, device_id):
        self.device_id = device_id
        self.device_name = ""
        self.group = ""
        self.capabilities = []
        self.app_version = ""
        self.model = ""
        self.android_version = ""
        self.screen = {}
        self.ime_default = None
        self.wordbank_count = None
        self.wordbank_version = None
        self.serial = None
        self.peer = None
        self.session_id = None
        self.connected = False
        self.registered_at = None
        self.last_seen_at = None
        self.disconnected_at = None
        self.disconnect_reason = None
        self.current_task_id = None
        self.queue_length = 0
        self.last_error = None
        self.conn = None        # current _Connection or None
        self.owner = ""
        self.auth_mode = ""
        self.hardware_id = ""
        self.app_package = ""


class _Task:
    __slots__ = ("task_id", "device_id", "name", "source", "sha256",
                 "params", "requires", "timeout_ms", "expire_at",
                 "status", "progress", "message", "result",
                 "created_at", "updated_at", "dispatched_at",
                 "ack_accepted", "ack_reason", "stop_requested",
                 "logs", "log_seq", "history", "schedule",
                 "script_id", "script_version")

    def __init__(self, task_id, device_id, name, source, params,
                 requires, timeout_ms, expire_at, created_at, schedule=None,
                 script_id=None, script_version=None):
        self.task_id = task_id
        self.device_id = device_id
        self.name = name
        self.source = source
        self.sha256 = hashlib.sha256(
            source.encode("utf-8")).hexdigest()
        self.params = params
        self.requires = requires
        self.timeout_ms = timeout_ms
        self.expire_at = expire_at          # epoch ms
        self.status = "pending"             # not yet sent to device
        self.progress = None
        self.message = ""
        self.result = None
        self.created_at = created_at        # epoch seconds
        self.updated_at = created_at
        self.dispatched_at = None
        self.ack_accepted = None
        self.ack_reason = ""
        self.stop_requested = False
        self.logs = collections.deque(maxlen=MAX_LOG_LINES_PER_TASK)
        self.log_seq = 0
        self.history = []                   # [{status, at, message}]
        self.schedule = dict(schedule) if isinstance(schedule, dict) else {}
        self.script_id = script_id
        self.script_version = script_version


class _Connection:
    """One phone WS connection bound (after register) to a device.

    ``send(envelope_dict) -> bool`` and ``close(reason)`` are supplied
    by the transport (real socket handler or a test fake)."""

    def __init__(self, manager, peer, send, close=None,
                 auth_tokens=None):
        self.manager = manager
        self.peer = peer
        self.auth_tokens = list(auth_tokens or [])
        self._send = send
        self._close = close
        self.device_id = None
        self.session_id = uuid.uuid4().hex
        self.closed = False

    def send(self, envelope) -> bool:
        if self.closed:
            return False
        try:
            return self._send(envelope) is not False
        except Exception:
            return False

    def close(self, reason="closed"):
        if self.closed:
            return
        self.closed = True
        if self._close is not None:
            try:
                self._close(reason)
            except Exception:
                pass

    def receive(self, message) -> None:
        """Feed one inbound frame (dict envelope or JSON text)."""
        self.manager._on_message(self, message)

    def disconnected(self, reason="connection closed") -> None:
        self.closed = True
        self.manager._on_disconnect(self, reason)


class CloudManager:
    """Device registry + task queue/state/logs + pending delivery.

    All public methods are thread-safe.  Sends and event callbacks
    run outside the internal lock."""

    def __init__(self, token=None, no_token=False,
                 heartbeat_timeout=HEARTBEAT_TIMEOUT_SECONDS,
                 now_fn=time.time, on_event=None,
                 on_state_change=None):
        self._lock = threading.RLock()
        self._devices = {}              # device_id -> _Device
        self._tasks = {}                # (device_id, task_id) -> _Task
        self.token = token or None
        self.no_token = bool(no_token)
        self.heartbeat_timeout = float(heartbeat_timeout)
        self._now = now_fn
        self._on_event = on_event       # fn(event, detail) or None
        self._on_state_change = on_state_change
        self._pairing_codes = {}        # id -> record (code hashed)
        self._device_tokens = {}        # device_id -> record (hashed)
        self._scripts = {}              # script_id -> library record
        self._wordbank = {"name":"默认评论词库","lines":[],"version":0,"updatedAt":None}
        self._last_params = {}          # script_id -> last dispatch params
        self._wordbank_synced = {}      # device_id -> {count,version,at}
        self._schedules = {}
        threading.Thread(target=self._schedule_loop, daemon=True).start()

    # -- auth ---------------------------------------------------------
    def check_token(self, provided) -> bool:
        if self.no_token or not self.token:
            return True
        if not provided:
            return False
        return hmac.compare_digest(str(provided), self.token)

    def set_token(self, token=None, no_token=False):
        with self._lock:
            self.no_token = bool(no_token)
            if token:
                self.token = token
            elif no_token:
                pass                    # keep value, just disabled
        return {"tokenSet": bool(self.token) and not self.no_token}


    # -- pairing codes + per-device tokens -----------------------------
    @staticmethod
    def _hash_secret(value):
        return hashlib.sha256(str(value).encode("utf-8")).hexdigest()

    def _state_changed_locked(self):
        if self._on_state_change is not None:
            try:
                self._on_state_change(self.export_state_locked())
            except Exception:
                pass

    def export_state_locked(self):
        return {"pairingCodes": list(self._pairing_codes.values()),
                "deviceTokens": list(self._device_tokens.values()),
                "scripts": list(self._scripts.values()),
                "wordbank": self._wordbank,
                "lastParams": self._last_params, "schedules": list(self._schedules.values())}

    def export_state(self):
        with self._lock:
            return self.export_state_locked()

    def import_state(self, state):
        if not isinstance(state, dict):
            return
        with self._lock:
            for rec in state.get("pairingCodes") or []:
                if isinstance(rec, dict) and rec.get("id"):
                    self._pairing_codes[rec["id"]] = rec
            for rec in state.get("deviceTokens") or []:
                if isinstance(rec, dict) and rec.get("deviceId"):
                    self._device_tokens[rec["deviceId"]] = rec
            for rec in state.get("scripts") or []:
                if isinstance(rec, dict) and rec.get("id") \
                        and isinstance(rec.get("source"), str):
                    self._scripts[rec["id"]] = rec
            if isinstance(state.get("wordbank"), dict):
                self._wordbank = state["wordbank"]
            if isinstance(state.get("lastParams"), dict):
                self._last_params = state["lastParams"]
            for rec in state.get("schedules") or []:
                if isinstance(rec, dict) and rec.get("id"):
                    self._schedules[rec["id"]] = rec

    def create_pairing_code(self, owner="default",
                            ttl_hours=DEFAULT_PAIRING_TTL_HOURS,
                            max_uses=1, code_length=8):
        owner = str(owner or "default").strip() or "default"
        ttl_hours = max(0.01, min(float(ttl_hours or 24), 24 * 30))
        max_uses = max(1, min(int(max_uses or 1), 10000))
        length = max(6, min(int(code_length or 8), 8))
        code = "".join(secrets.choice(PAIRING_CODE_ALPHABET)
                       for _ in range(length))
        now = self._now()
        rec = {"id": uuid.uuid4().hex[:12], "owner": owner,
               "codeHash": self._hash_secret(code.upper()),
               "createdAt": now, "expiresAt": now + ttl_hours * 3600,
               "maxUses": max_uses, "usedCount": 0, "disabled": False}
        with self._lock:
            self._pairing_codes[rec["id"]] = rec
            self._state_changed_locked()
        # Plain code returned exactly once (panel shows it to copy).
        return dict(self._pairing_view(rec, now), code=code)

    @staticmethod
    def _pairing_view(rec, now):
        return {"id": rec["id"], "owner": rec["owner"],
                "createdAt": _fmt_ts(rec["createdAt"]),
                "expiresAt": _fmt_ts(rec["expiresAt"]),
                "maxUses": rec["maxUses"],
                "usedCount": rec["usedCount"],
                "remainingUses": max(0, rec["maxUses"]
                                     - rec["usedCount"]),
                "expired": now >= rec["expiresAt"],
                "disabled": bool(rec.get("disabled")),
                "active": (not rec.get("disabled")
                           and now < rec["expiresAt"]
                           and rec["usedCount"] < rec["maxUses"])}

    def delete_pairing_code(self, code_id):
        with self._lock:
            rec = self._pairing_codes.pop(str(code_id), None)
            if rec is None:
                raise CloudError("配对码不存在")
            self._state_changed_locked()
            return {"deleted": rec["id"], "owner": rec["owner"]}

    def _issue_device_token_locked(self, device_id, owner, now):
        token = secrets.token_urlsafe(32)
        prev = self._device_tokens.get(device_id) or {}
        rec = {"deviceId": device_id, "owner": owner,
               "tokenHash": self._hash_secret(token),
               "prevTokenHash": prev.get("tokenHash"),
               "prevValidUntil": now + DEVICE_TOKEN_GRACE_SECONDS,
               "issuedAt": now,
               "expiresAt": now + DEVICE_TOKEN_TTL_SECONDS,
               "lastSeenAt": now, "revoked": False}
        self._device_tokens[device_id] = rec
        return token, rec

    def revoke_device(self, device_id):
        actions, events = [], []
        with self._lock:
            rec = self._device_tokens.get(str(device_id))
            if rec is None:
                raise CloudError("该设备未配对，无 token 可吊销")
            rec["revoked"] = True
            rec["tokenHash"] = ""
            rec["prevTokenHash"] = None
            dev = self._devices.get(str(device_id))
            if dev is not None and dev.conn is not None:
                actions.append((dev.conn, make_envelope("error", {
                    "code": "TOKEN_REVOKED",
                    "message": "设备 token 已被吊销，请重新配对"}), None))
                actions.append((_CloseAfter(dev.conn), None, None))
            self._state_changed_locked()
            result = {"deviceId": str(device_id),
                      "owner": rec.get("owner"), "revoked": True}
        self._deliver(actions)
        return result

    def _authenticate_locked(self, conn, payload, device_id, now):
        """Return (auth_mode, owner, issued_token_or_None, error).

        Order: pairing code (first pair / re-pair to another owner)
        > per-device token (auto-renewed) > legacy shared token
        (also mints a device token for smooth migration) > no-token
        mode. Anything else is refused: unauthenticated connections
        may only attempt pairing."""
        pairing_code = str(payload.get("pairingCode") or "").strip()
        if pairing_code:
            digest = self._hash_secret(pairing_code.upper())
            for rec in self._pairing_codes.values():
                if not hmac.compare_digest(digest, rec["codeHash"]):
                    continue
                if rec.get("disabled") or now >= rec["expiresAt"] \
                        or rec["usedCount"] >= rec["maxUses"]:
                    return None, None, None, (
                        "PAIRING_INVALID", "配对码已过期或次数用完")
                rec["usedCount"] += 1
                token, trec = self._issue_device_token_locked(
                    device_id, rec["owner"], now)
                self._state_changed_locked()
                return "paired", rec["owner"], (token, trec), None
            return None, None, None, ("PAIRING_INVALID",
                                      "配对码无效")
        candidates = [str(payload.get("deviceToken") or "")]
        candidates += [str(t or "") for t in conn.auth_tokens]
        rec = self._device_tokens.get(device_id)
        if rec is None:
            # deviceId migration (e.g. client started including the
            # package name so host + packaged apps are distinct
            # devices): a valid device token presented under a new
            # deviceId rebinds the pairing record instead of forcing
            # a re-pair.
            for other_id, other in list(self._device_tokens.items()):
                if other.get("revoked"):
                    continue
                for cand in candidates:
                    if not cand:
                        continue
                    digest = self._hash_secret(cand)
                    if hmac.compare_digest(
                            digest, other.get("tokenHash") or "x") or (
                            other.get("prevTokenHash")
                            and now < other.get("prevValidUntil", 0)
                            and hmac.compare_digest(
                                digest, other["prevTokenHash"])):
                        if now >= other.get("expiresAt", 0):
                            return None, None, None, (
                                "TOKEN_EXPIRED",
                                "设备 token 已过期（长期离线），请重新配对")
                        del self._device_tokens[other_id]
                        token, trec = self._issue_device_token_locked(
                            device_id, other.get("owner") or "default",
                            now)
                        self._state_changed_locked()
                        return "device-token", trec["owner"], \
                            (token, trec), None
        if rec is not None and not rec.get("revoked"):
            for cand in candidates:
                if not cand:
                    continue
                digest = self._hash_secret(cand)
                matched = hmac.compare_digest(
                    digest, rec.get("tokenHash") or "x") or (
                    rec.get("prevTokenHash")
                    and now < rec.get("prevValidUntil", 0)
                    and hmac.compare_digest(
                        digest, rec["prevTokenHash"]))
                if matched:
                    if now >= rec.get("expiresAt", 0):
                        return None, None, None, (
                            "TOKEN_EXPIRED",
                            "设备 token 已过期（长期离线），请重新配对")
                    token, trec = self._issue_device_token_locked(
                        device_id, rec.get("owner") or "default", now)
                    self._state_changed_locked()
                    return "device-token", trec["owner"], \
                        (token, trec), None
        elif rec is not None and rec.get("revoked") and any(candidates):
            # Revoked device presenting its old token: tell it plainly
            # (unless it also has the legacy shared token below).
            if not any(self.check_token(c) and not self.no_token
                       and self.token for c in candidates):
                return None, None, None, (
                    "TOKEN_REVOKED", "设备 token 已被吊销，请重新配对")
        if self.no_token or not self.token:
            return "no-token", "default", None, None
        if any(self.check_token(c) for c in candidates if c):
            token, trec = self._issue_device_token_locked(
                device_id, "default", now)
            self._state_changed_locked()
            return "legacy-shared", "default", (token, trec), None
        return None, None, None, (
            "AUTH_REQUIRED", "需要配对码或有效设备 token")

    # -- connection lifecycle -----------------------------------------
    def connect(self, peer, send, close=None,
                auth_tokens=None) -> _Connection:
        return _Connection(self, peer, send, close,
                           auth_tokens=auth_tokens)

    def _emit(self, events):
        if self._on_event is None:
            return
        for event, detail in events:
            try:
                self._on_event(event, detail)
            except Exception:
                pass

    def _deliver(self, actions):
        """actions: [(conn, envelope, task_or_None)] sent outside lock.

        A failed task.assign send puts the task back to pending and
        marks the device offline (the socket is evidently dead)."""
        events = []
        for conn, envelope, task in actions:
            if conn.send(envelope):
                continue
            with self._lock:
                dev = self._devices.get(conn.device_id or "")
                if dev is not None and dev.conn is conn:
                    dev.connected = False
                    dev.disconnected_at = self._now()
                    dev.disconnect_reason = "send failed"
                    dev.conn = None
                    events.append(("cloud-device-offline",
                                   {"deviceId": dev.device_id,
                                    "reason": "send failed"}))
                if task is not None and task.status == "queued" \
                        and task.ack_accepted is None:
                    task.status = "pending"
                    task.dispatched_at = None
                    task.updated_at = self._now()
            conn.close("send failed")
        self._emit(events)

    # -- inbound messages ----------------------------------------------
    def _on_message(self, conn, message):
        actions, events = [], []
        with self._lock:
            now = self._now()
            envelope, error = self._parse_envelope(message)
            if error is not None:
                actions.append((conn, make_envelope(
                    "error", {"code": "BAD_MESSAGE",
                              "message": error}), None))
            else:
                self._handle_locked(conn, envelope, now,
                                    actions, events)
        self._deliver(actions)
        self._emit(events)

    @staticmethod
    def _parse_envelope(message):
        if isinstance(message, (bytes, bytearray)):
            try:
                message = bytes(message).decode("utf-8")
            except UnicodeDecodeError:
                return None, "message is not UTF-8"
        if isinstance(message, str):
            try:
                message = json.loads(message)
            except ValueError:
                return None, "message is not JSON"
        if not isinstance(message, dict):
            return None, "envelope must be a JSON object"
        if message.get("v") not in (PROTOCOL_VERSION, None):
            return None, "unsupported protocol version %r" % (
                message.get("v"),)
        if not isinstance(message.get("type"), str) \
                or not message["type"]:
            return None, "envelope type missing"
        payload = message.get("payload")
        if payload is None:
            message = dict(message, payload={})
        elif not isinstance(payload, dict):
            return None, "envelope payload must be an object"
        return message, None

    def _reply_error(self, conn, actions, code, message):
        actions.append((conn, make_envelope(
            "error", {"code": code, "message": message}), None))

    def _handle_locked(self, conn, envelope, now, actions, events):
        msg_type = envelope["type"]
        payload = envelope["payload"]
        if msg_type == "device.register":
            self._register_locked(conn, payload, now, actions, events)
            return
        dev = self._devices.get(conn.device_id or "")
        if dev is None or dev.conn is not conn:
            self._reply_error(conn, actions, "NOT_REGISTERED",
                              "send device.register first")
            return
        dev.last_seen_at = now
        if msg_type == "ping":
            self._note_pong_locked(dev, payload)
            actions.append((conn, make_envelope("pong", {
                "currentTaskId": dev.current_task_id,
                "queueLength": dev.queue_length}), None))
        elif msg_type == "pong":
            self._note_pong_locked(dev, payload)
        elif msg_type == "task.ack":
            self._task_ack_locked(dev, payload, now, events)
        elif msg_type == "task.status":
            self._task_status_locked(dev, payload, now, events)
        elif msg_type == "wordbank.synced":
            dev.wordbank_count = payload.get("count")
            dev.wordbank_version = payload.get("version")
            self._wordbank_synced[dev.device_id] = {
                "count": dev.wordbank_count, "version": dev.wordbank_version, "at": _fmt_ts(now)}
            events.append(("cloud-wordbank-synced", {"deviceId": dev.device_id,
                "count": dev.wordbank_count, "version": dev.wordbank_version}))
        elif msg_type == "log.batch":
            self._log_batch_locked(dev, payload, now)
        elif msg_type == "error":
            dev.last_error = {"code": payload.get("code"),
                              "message": payload.get("message"),
                              "at": _fmt_ts(now)}
            events.append(("cloud-device-error",
                           {"deviceId": dev.device_id,
                            "code": payload.get("code"),
                            "message": payload.get("message")}))
        else:
            self._reply_error(conn, actions, "UNKNOWN_TYPE",
                              "unknown type %r" % msg_type)

    @staticmethod
    def _note_pong_locked(dev, payload):
        if "currentTaskId" in payload:
            dev.current_task_id = payload.get("currentTaskId")
        if isinstance(payload.get("queueLength"), int):
            dev.queue_length = payload["queueLength"]

    def _register_locked(self, conn, payload, now, actions, events):
        device_id = payload.get("deviceId")
        if not isinstance(device_id, str) or not device_id.strip():
            self._reply_error(conn, actions, "REGISTER_INVALID",
                              "device.register needs a deviceId")
            return
        device_id = device_id.strip()
        auth_mode, owner, issued, error = self._authenticate_locked(
            conn, payload, device_id, now)
        if error is not None:
            self._reply_error(conn, actions, error[0], error[1])
            actions.append((_CloseAfter(conn), None, None))
            events.append(("cloud-auth-rejected", {
                "deviceId": device_id, "code": error[0]}))
            return
        dev = self._devices.get(device_id)
        if dev is None:
            dev = _Device(device_id)
            self._devices[device_id] = dev
        old_conn = dev.conn
        if old_conn is not None and old_conn is not conn:
            # Same device reconnected: old session is replaced.
            actions.append((old_conn, make_envelope("error", {
                "code": "SESSION_REPLACED",
                "message": "同一设备已重新注册，旧连接关闭"}), None))
            events.append(("cloud-session-replaced",
                           {"deviceId": device_id}))
        caps = payload.get("capabilities")
        dev.device_name = str(payload.get("deviceName") or "")
        dev.group = str(payload.get("group") or "")
        dev.capabilities = [str(c).lower() for c in caps] \
            if isinstance(caps, list) else []
        dev.app_version = str(payload.get("appVersion") or "")
        dev.model = str(payload.get("model") or "")
        dev.android_version = str(payload.get("androidVersion") or "")
        screen = payload.get("screen")
        dev.screen = dict(screen) if isinstance(screen, dict) else {}
        dev.ime_default = payload.get("imeDefault")
        if payload.get("serial"):
            dev.serial = str(payload["serial"])
        dev.hardware_id = str(payload.get("hardwareId") or dev.hardware_id or "")
        dev.app_package = str(payload.get("appPackage") or dev.app_package or "")
        dev.owner = owner or ""
        dev.auth_mode = auth_mode or ""
        # Keep name/group/owner on the pairing record too, so the
        # paired-devices list shows them even while offline and
        # renames in the app sync on every (re)register.
        trec = self._device_tokens.get(device_id)
        if trec is not None:
            trec["deviceName"] = dev.device_name
            trec["group"] = dev.group
            trec["owner"] = dev.owner or trec.get("owner")
            trec["hardwareId"] = dev.hardware_id
            trec["appPackage"] = dev.app_package
            trec["lastSeenAt"] = now
            self._state_changed_locked()
        dev.peer = conn.peer
        dev.session_id = conn.session_id
        dev.connected = True
        dev.registered_at = now
        dev.last_seen_at = now
        dev.disconnected_at = None
        dev.disconnect_reason = None
        dev.conn = conn
        conn.device_id = device_id
        self._expire_locked(now, actions, events)
        pending = [t for t in self._device_tasks_locked(device_id)
                   if t.status == "pending"]
        registered = {"sessionId": conn.session_id,
                      "serverTime": now_ms(now),
                      "pendingTasks": len(pending),
                      "authMode": auth_mode, "owner": owner}
        if issued is not None:
            # Device token: save it, pairing code no longer needed.
            # Renewed on every register (sliding 90d).
            registered["deviceToken"] = issued[0]
            registered["tokenExpiresAt"] = now_ms(
                issued[1]["expiresAt"])
        actions.append((conn, make_envelope(
            "device.registered", registered), None))
        # Deliver the pending queue + any stop requested while away.
        for task in pending:
            self._assign_locked(dev, task, now, actions)
        for task in self._device_tasks_locked(device_id):
            if task.stop_requested \
                    and task.status in ("queued", "running"):
                actions.append((conn, make_envelope(
                    "control.stopTask",
                    {"taskId": task.task_id}), None))
        events.append(("cloud-device-registered", {
            "deviceId": device_id, "deviceName": dev.device_name,
            "group": dev.group, "peer": conn.peer,
            "pendingTasks": len(pending)}))
        if old_conn is not None and old_conn is not conn:
            # Close after the error frame above has been delivered:
            # _deliver runs actions in order, so queue a sentinel.
            actions.append((_CloseAfter(old_conn), None, None))

    def _on_disconnect(self, conn, reason):
        events = []
        with self._lock:
            dev = self._devices.get(conn.device_id or "")
            if dev is not None and dev.conn is conn:
                dev.connected = False
                dev.disconnected_at = self._now()
                dev.disconnect_reason = reason
                dev.conn = None
                events.append(("cloud-device-offline",
                               {"deviceId": dev.device_id,
                                "reason": reason}))
        self._emit(events)

    # -- tasks: inbound -------------------------------------------------
    def _task_locked(self, device_id, task_id, create=False, now=None):
        task = self._tasks.get((device_id, task_id))
        if task is None and create and task_id:
            # Status/log for a task this process never dispatched
            # (e.g. panel restarted mid-task): keep a stub record so
            # the panel still shows the outcome (对账).
            task = _Task(task_id, device_id, "(未知任务)", "", {},
                         [], DEFAULT_TIMEOUT_MS,
                         now_ms(now) + DEFAULT_EXPIRE_MS,
                         now or self._now())
            task.status = "queued"
            self._tasks[(device_id, task_id)] = task
        return task

    def _task_ack_locked(self, dev, payload, now, events):
        task = self._task_locked(dev.device_id,
                                 payload.get("taskId"))
        if task is None:
            return
        accepted = bool(payload.get("accepted"))
        task.ack_accepted = accepted
        task.ack_reason = str(payload.get("reason") or "")
        task.updated_at = now
        if not accepted:
            if task.status not in TERMINAL_STATUSES:
                self._set_status_locked(
                    task, "rejected", now,
                    task.ack_reason or "设备拒绝任务")
            events.append(("cloud-task-rejected", {
                "deviceId": dev.device_id,
            "hardwareId": dev.hardware_id or dev.device_id,
            "appPackage": dev.app_package, "taskId": task.task_id,
                "reason": task.ack_reason}))
        elif task.status == "pending":
            self._set_status_locked(task, "queued", now, "")

    def _task_status_locked(self, dev, payload, now, events):
        status = payload.get("status")
        if status not in TASK_STATUSES:
            return
        task = self._task_locked(dev.device_id, payload.get("taskId"),
                                 create=True, now=now)
        if task is None:
            return
        if task.status in TERMINAL_STATUSES \
                and status != task.status:
            return            # no regression out of a terminal state
        # 远程停止后脚本优雅退出常上报 succeeded，面板应显示
        # stopped（已停止）而非成功：服务端以 stop_requested 为准纠正。
        if task.stop_requested and status == "succeeded":
            status = "stopped"
            if not payload.get("message"):
                payload = dict(payload, message="远程停止")
        if isinstance(payload.get("progress"), (int, float)):
            task.progress = payload["progress"]
        if payload.get("message") is not None:
            task.message = str(payload["message"])
        if "result" in payload:
            task.result = payload["result"]
        self._set_status_locked(task, status, now, task.message)
        if status == "running":
            dev.current_task_id = task.task_id
        elif status in TERMINAL_STATUSES \
                and dev.current_task_id == task.task_id:
            dev.current_task_id = None
        events.append(("cloud-task-status", {
            "deviceId": dev.device_id, "taskId": task.task_id,
            "status": status}))

    def _log_batch_locked(self, dev, payload, now):
        task = self._task_locked(dev.device_id, payload.get("taskId"),
                                 create=True, now=now)
        if task is None:
            return
        lines = payload.get("lines")
        if not isinstance(lines, list):
            return
        for line in lines:
            if not isinstance(line, dict):
                continue
            task.log_seq += 1
            task.logs.append({
                "seq": task.log_seq,
                # 执行时间：优先手机上报 ts，缺失用服务端接收时间兜底，
                # 面板每行日志都能显示时分秒。
                "ts": line.get("ts") or now_ms(now),
                "receivedAt": _fmt_ts(now),
                "level": str(line.get("level") or "info"),
                "text": str(line.get("text") or "")})
        task.updated_at = now

    def _set_status_locked(self, task, status, now, message=""):
        task.status = status
        task.updated_at = now
        if message:
            task.message = message
        task.history.append({"status": status, "at": _fmt_ts(now),
                             "message": message or ""})
        del task.history[:-50]


    # -- script library (脚本库) ----------------------------------------
    def _script_view(self, rec, include_source=False):
        view = {"scriptId": rec["id"], "id": rec["id"],
                "name": rec.get("name", ""),
                "description": rec.get("description", ""),
                "version": rec.get("version", 1),
                "size": len(rec.get("source", "").encode("utf-8")),
                "sha256": hashlib.sha256(
                    rec.get("source", "").encode("utf-8")).hexdigest(),
                "createdAt": _fmt_ts(rec.get("createdAt")),
                "updatedAt": _fmt_ts(rec.get("updatedAt"))}
        view["paramTemplate"] = self._param_template(rec.get("source",""))
        view["lastParams"] = self._last_params.get(rec["id"]) or {}
        if include_source:
            view["source"] = rec.get("source", "")
        return view

    @staticmethod
    def _validate_script(name, source):
        name = str(name or "").strip()
        if not name:
            raise CloudError("脚本名称不能为空")
        if len(name) > 120:
            raise CloudError("脚本名称过长（上限 120 字符）")
        if not isinstance(source, str) or not source.strip():
            raise CloudError("脚本源码不能为空")
        if len(source) > MAX_SOURCE_CHARS:
            raise CloudError("脚本源码过大（上限 %d 字符）"
                             % MAX_SOURCE_CHARS)
        return name

    def create_script(self, name, source, description=""):
        """Upload a .js script into the library (version 1)."""
        name = self._validate_script(name, source)
        now = self._now()
        rec = {"id": uuid.uuid4().hex[:16], "name": name,
               "description": str(description or "")[:500],
               "source": source, "version": 1,
               "createdAt": now, "updatedAt": now}
        with self._lock:
            self._scripts[rec["id"]] = rec
            self._state_changed_locked()
            return self._script_view(rec, include_source=True)

    def update_script(self, script_id, name=None, source=None,
                      description=None):
        """Edit a library script; a source change bumps the version.
        Already-dispatched tasks keep their source snapshot."""
        with self._lock:
            rec = self._scripts.get(str(script_id))
            if rec is None:
                raise CloudError("脚本不存在: %s" % script_id)
            new_name = rec["name"] if name is None else name
            new_source = rec["source"] if source is None else source
            rec["name"] = self._validate_script(new_name, new_source)
            if source is not None and source != rec["source"]:
                rec["source"] = source
                rec["version"] = int(rec.get("version", 1)) + 1
            if description is not None:
                rec["description"] = str(description or "")[:500]
            rec["updatedAt"] = self._now()
            self._state_changed_locked()
            return self._script_view(rec, include_source=True)

    def delete_script(self, script_id):
        with self._lock:
            rec = self._scripts.pop(str(script_id), None)
            if rec is None:
                raise CloudError("脚本不存在: %s" % script_id)
            self._state_changed_locked()
            return {"deleted": rec["id"], "name": rec.get("name", "")}

    def get_script(self, script_id, include_source=True):
        with self._lock:
            rec = self._scripts.get(str(script_id))
            if rec is None:
                raise CloudError("脚本不存在: %s" % script_id)
            return self._script_view(rec,
                                     include_source=include_source)

    @staticmethod
    def _param_template(source):
        import re
        m = re.search(r"@params\s+(\{.*\})", source or "")
        if m:
            try:
                v = json.loads(m.group(1))
                if isinstance(v, dict): return v
            except Exception: pass
        return {}

    def save_wordbank(self, text, name=None):
        lines = [x.strip() for x in str(text or "").splitlines() if x.strip()]
        if not lines: raise CloudError("评论词不能为空（每行一条）")
        if len(lines) > 5000: raise CloudError("评论词过多（上限 5000 条）")
        with self._lock:
            self._wordbank = {"name": str(name or "默认评论词库")[:80], "lines": lines,
                "version": int(self._wordbank.get("version",0))+1, "updatedAt": self._now()}
            self._state_changed_locked()
            return self.wordbank_view()

    def wordbank_view(self, include_lines=True):
        wb = dict(self._wordbank); lines = wb.pop("lines", [])
        wb["count"] = len(lines); wb["updatedAt"] = _fmt_ts(wb.get("updatedAt"))
        if include_lines: wb["lines"] = lines; wb["text"] = "\n".join(lines)
        wb["syncedDevices"] = dict(self._wordbank_synced)
        return wb

    def sync_wordbank(self, device_id=None, group=None, all_devices=False):
        actions=[]; targets=[]
        with self._lock:
            if not self._wordbank.get("lines"): raise CloudError("远程词库为空，先粘贴保存评论词")
            devs = self._targets_locked(device_id, None, group, all_devices)
            for dev in devs:
                online = bool(dev.connected and dev.conn is not None)
                if online:
                    actions.append((dev.conn, make_envelope("wordbank.sync", {
                        "name": self._wordbank.get("name"), "version": self._wordbank.get("version"),
                        "lines": list(self._wordbank["lines"])}), None))
                targets.append({"deviceId": dev.device_id, "deviceName": dev.device_name, "online": online})
        self._deliver(actions)
        return {"version": self._wordbank.get("version"), "count": len(self._wordbank["lines"]), "targets": targets}


    # -- schedules ------------------------------------------------------
    def _next_run(self, rec, after):
        import datetime
        t=rec.get("type")
        if t=="once":
            return rec.get("at") if rec.get("at") and rec["at"]>after else None
        if t=="interval":
            return after + max(1,float(rec.get("intervalMin") or 60))*60
        if t=="daily":
            hh,mm=[int(x) for x in str(rec.get("time") or "09:00").split(":")[:2]]
            d=datetime.datetime.fromtimestamp(after).replace(hour=hh,minute=mm,second=0,microsecond=0)
            if d.timestamp()<=after: d+=datetime.timedelta(days=1)
            return d.timestamp()
        return None
    def create_schedule(self, body):
        body=body or {}; now=self._now()
        rec={"id":uuid.uuid4().hex[:12],"name":str(body.get("name") or "定时任务"),
             "scriptId":str(body.get("scriptId") or ""),"deviceId":str(body.get("deviceId") or ""),
             "params":body.get("params") or {},"type":str(body.get("type") or "once"),
             "at":float(body["at"]) if body.get("at") else None,
             "intervalMin":float(body.get("intervalMin") or 60),
             "time":str(body.get("time") or "09:00"),"enabled":True,
             "createdAt":now,"lastRunAt":None,"lastTaskId":None}
        if not rec["scriptId"] or not rec["deviceId"]: raise CloudError("定时任务需选择脚本和设备")
        if rec["type"] not in ("once","interval","daily"): raise CloudError("定时类型须为 once/interval/daily")
        rec["nextRunAt"]=self._next_run(rec, now if rec["type"]!="once" else now-1)
        if rec["type"]=="once" and (not rec["at"] or rec["at"]<=now): raise CloudError("一次性定时时间须在未来")
        with self._lock:
            self._schedules[rec["id"]]=rec; self._state_changed_locked()
        return self._schedule_view(rec)
    def _schedule_view(self, rec):
        v=dict(rec); v["nextRunText"]=_fmt_ts(rec["nextRunAt"]) if rec.get("nextRunAt") else None
        v["lastRunText"]=_fmt_ts(rec["lastRunAt"]) if rec.get("lastRunAt") else None
        v["createdText"]=_fmt_ts(rec["createdAt"]) if rec.get("createdAt") else None
        v["startText"]=_fmt_ts(rec["at"]) if rec.get("type")=="once" and rec.get("at") else (v["nextRunText"] or v["createdText"])
        v["updatedText"]=_fmt_ts(rec["updatedAt"]) if rec.get("updatedAt") else None; return v
    def update_schedule(self, body):
        body=body or {}; sid=str(body.get("id") or "")
        with self._lock:
            rec=self._schedules.get(sid)
            if not rec: raise CloudError("定时任务不存在")
            for k in ("name","scriptId","deviceId"):
                if body.get(k): rec[k]=str(body[k])
            if isinstance(body.get("params"),dict): rec["params"]=body["params"]
            if body.get("type"): rec["type"]=str(body["type"])
            if rec["type"] not in ("once","interval","daily"): raise CloudError("定时类型须为 once/interval/daily")
            if body.get("at"): rec["at"]=float(body["at"])
            if body.get("intervalMin"): rec["intervalMin"]=float(body["intervalMin"])
            if body.get("time"): rec["time"]=str(body["time"])
            if "enabled" in body: rec["enabled"]=bool(body["enabled"])
            now=self._now()
            if rec["type"]=="once" and rec["enabled"] and (not rec.get("at") or rec["at"]<=now): raise CloudError("一次性定时时间须在未来")
            rec["nextRunAt"]=self._next_run(rec, now if rec["type"]!="once" else now-1) if rec["enabled"] else None
            rec["updatedAt"]=now; self._state_changed_locked(); return self._schedule_view(rec)
    def list_schedules(self):
        with self._lock: return [self._schedule_view(r) for r in self._schedules.values()]
    def delete_schedule(self, sid):
        with self._lock:
            ok=self._schedules.pop(str(sid),None) is not None; self._state_changed_locked()
        return {"deleted":ok}
    def toggle_schedule(self, sid, enabled):
        with self._lock:
            rec=self._schedules.get(str(sid))
            if not rec: raise CloudError("定时任务不存在")
            rec["enabled"]=bool(enabled)
            if rec["enabled"]: rec["nextRunAt"]=self._next_run(rec,self._now())
            self._state_changed_locked(); return self._schedule_view(rec)
    def _schedule_loop(self):
        while True:
            time.sleep(5)
            try:
                now=self._now(); due=[]
                with self._lock:
                    for rec in self._schedules.values():
                        if rec.get("enabled") and rec.get("nextRunAt") and rec["nextRunAt"]<=now:
                            due.append(dict(rec))
                            rec["lastRunAt"]=now
                            rec["nextRunAt"]=self._next_run(rec,now) if rec["type"]!="once" else None
                            if rec["type"]=="once": rec["enabled"]=False
                    if due: self._state_changed_locked()
                for rec in due:
                    try:
                        r=self.dispatch(name=rec["name"],script_id=rec["scriptId"],device_id=rec["deviceId"],params=rec.get("params") or {},schedule={"scheduleId":rec["id"],"type":rec["type"]})
                        with self._lock:
                            if rec["id"] in self._schedules:
                                self._schedules[rec["id"]]["lastTaskId"]=r.get("taskId"); self._state_changed_locked()
                    except Exception: pass
            except Exception: pass
    def list_scripts(self):
        with self._lock:
            return [self._script_view(r) for r in sorted(
                self._scripts.values(),
                key=lambda r: -r.get("updatedAt", 0))]

    # -- tasks: dispatch / stop -----------------------------------------
    def dispatch(self, name=None, source=None, params=None,
                 requires=None, timeout_ms=None, expire_at=None,
                 device_id=None, device_ids=None, group=None,
                 all_devices=False, task_id=None, schedule=None,
                 script_id=None) -> dict:
        """Create (idempotently) and deliver a task per target device.

        Target is exactly one of device_id / device_ids / group /
        all_devices.  An unknown device_id creates an offline
        placeholder so the task is delivered when it first registers;
        group/all only cover already-known devices."""
        script_version = None
        if script_id:
            # Library dispatch: snapshot the current version's source
            # so later edits never change an in-flight task.
            with self._lock:
                rec = self._scripts.get(str(script_id))
                if rec is None:
                    raise CloudError("脚本不存在: %s" % script_id)
                source = rec["source"]
                script_version = rec.get("version", 1)
                if not name:
                    name = rec.get("name")
        if not isinstance(source, str) or not source.strip():
            raise CloudError("脚本源码不能为空（或从脚本库选择脚本）")
        if len(source) > MAX_SOURCE_CHARS:
            raise CloudError("脚本源码过大（上限 %d 字符）"
                             % MAX_SOURCE_CHARS)
        if params is None:
            params = {}
        if isinstance(params, dict):
            params = dict(params)
            if params.get("commentSource") == "remote":
                with self._lock:
                    lines = list(self._wordbank.get("lines") or [])
                if lines and not params.get("comments"):
                    params["comments"] = lines
                    params["wordbankVersion"] = self._wordbank.get("version")
            if script_id:
                with self._lock:
                    self._last_params[str(script_id)] = dict(params)
                    self._state_changed_locked()
        if not isinstance(params, dict):
            raise CloudError("params 必须是 JSON 对象")
        requires = [str(r).lower() for r in (requires or [])]
        unknown = [r for r in requires if r not in CAPABILITIES]
        if unknown:
            raise CloudError("requires 含未知能力: %s"
                             % ", ".join(unknown))
        task_id = str(task_id) if task_id else uuid.uuid4().hex
        name = str(name or "云控任务")
        timeout_ms = int(timeout_ms or DEFAULT_TIMEOUT_MS)
        actions, events, results = [], [], []
        with self._lock:
            now = self._now()
            if expire_at is None:
                expire_at = now_ms(now) + DEFAULT_EXPIRE_MS
            expire_at = int(expire_at)
            self._expire_locked(now, actions, events)
            targets = self._targets_locked(device_id, device_ids,
                                           group, all_devices)
            for dev in targets:
                existing = self._tasks.get((dev.device_id, task_id))
                if existing is not None:
                    view = self._task_view_locked(existing)
                    view["duplicate"] = True
                    results.append(view)
                    continue
                task = _Task(task_id, dev.device_id, name, source,
                             params, requires, timeout_ms, expire_at,
                             now, schedule=schedule,
                             script_id=(str(script_id)
                                        if script_id else None),
                             script_version=script_version)
                self._tasks[(dev.device_id, task_id)] = task
                missing = [r for r in requires
                           if dev.capabilities
                           and r not in dev.capabilities]
                if missing:
                    task.ack_accepted = False
                    task.ack_reason = "设备缺少能力: %s" % (
                        ", ".join(missing))
                    self._set_status_locked(task, "rejected", now,
                                            task.ack_reason)
                elif expire_at <= now_ms(now):
                    self._set_status_locked(task, "expired", now,
                                            "下发时已过期")
                elif dev.connected and dev.conn is not None:
                    self._assign_locked(dev, task, now, actions)
                # else: stays pending until the device registers
                view = self._task_view_locked(task)
                view["duplicate"] = False
                results.append(view)
            self._prune_locked()
            events.append(("cloud-task-dispatched", {
                "taskId": task_id, "name": name,
                "devices": [r["deviceId"] for r in results]}))
        self._deliver(actions)
        self._emit(events)
        # Views were taken pre-delivery; refresh statuses post-send.
        with self._lock:
            for view in results:
                task = self._tasks.get((view["deviceId"], task_id))
                if task is not None:
                    view["status"] = task.status
        return {"taskId": task_id, "name": name, "tasks": results}

    def _targets_locked(self, device_id, device_ids, group,
                        all_devices):
        chosen = [bool(device_id), bool(device_ids),
                  group is not None, bool(all_devices)]
        if sum(chosen) != 1:
            raise CloudError(
                "下发目标需且仅需一个：deviceId / deviceIds / "
                "group / all")
        if device_id:
            return [self._resolve_target_locked(str(device_id))]
        if device_ids:
            out, seen = [], set()
            for d in device_ids:
                dev = self._resolve_target_locked(str(d))
                if dev.device_id not in seen:
                    seen.add(dev.device_id); out.append(dev)
            return out
        if group is not None:
            targets = [d for d in self._devices.values()
                       if d.group == str(group)]
            if not targets:
                raise CloudError("分组 %r 下暂无已注册设备" % group)
            return self._dedupe_physical_locked(targets)
        targets = list(self._devices.values())
        if not targets:
            raise CloudError("暂无已注册云控设备，无法按全部下发")
        return self._dedupe_physical_locked(targets)

    def _resolve_target_locked(self, target_id):
        """deviceId = specific app connection; hardwareId = physical
        device, picks an online connection (latest registered)."""
        dev = self._devices.get(target_id)
        if dev is not None:
            return dev
        matches = [d for d in self._devices.values()
                   if d.hardware_id and d.hardware_id == target_id]
        if matches:
            matches.sort(key=lambda d: (bool(d.connected),
                                        d.registered_at or 0,
                                        d.last_seen_at or 0), reverse=True)
            return matches[0]
        return self._device_or_placeholder_locked(target_id)

    def _dedupe_physical_locked(self, devs):
        by_hw = {}
        for d in devs:
            key = d.hardware_id or d.device_id
            cur = by_hw.get(key)
            if cur is None or (d.connected, d.registered_at or 0) > \
                    (cur.connected, cur.registered_at or 0):
                by_hw[key] = d
        return list(by_hw.values())

    def _device_or_placeholder_locked(self, device_id):
        dev = self._devices.get(device_id)
        if dev is None:
            dev = _Device(device_id)
            self._devices[device_id] = dev
        return dev

    def _assign_locked(self, dev, task, now, actions):
        task.status = "queued"
        task.dispatched_at = now
        task.updated_at = now
        task.history.append({"status": "queued", "at": _fmt_ts(now),
                             "message": "已下发"})
        actions.append((dev.conn, make_envelope("task.assign", {
            "taskId": task.task_id, "name": task.name,
            "script": {"mode": "inline", "source": task.source,
                       "sha256": task.sha256,
                       "scriptId": task.script_id,
                       "scriptVersion": task.script_version},
            "params": task.params, "requires": task.requires,
            "timeoutMs": task.timeout_ms,
            "expireAt": task.expire_at,
            "schedule": task.schedule}), task))

    def stop_task(self, task_id, device_id=None) -> dict:
        """Remote stop.  Pending (never sent) tasks stop in place;
        queued/running tasks get control.stopTask (now if online, on
        next register if offline) and finish when the device reports
        task.status stopped."""
        if not task_id:
            raise CloudError("stop 需要 taskId")
        actions, events, results = [], [], []
        with self._lock:
            now = self._now()
            tasks = [t for (did, tid), t in self._tasks.items()
                     if tid == str(task_id)
                     and (device_id is None
                          or did == str(device_id))]
            if not tasks:
                raise CloudError("任务不存在: %s" % task_id)
            for task in tasks:
                dev = self._devices.get(task.device_id)
                if task.status == "pending":
                    self._set_status_locked(task, "stopped", now,
                                            "待发队列中已取消")
                elif task.status in ("queued", "running"):
                    task.stop_requested = True
                    task.updated_at = now
                    if dev is not None and dev.connected \
                            and dev.conn is not None:
                        actions.append((dev.conn, make_envelope(
                            "control.stopTask",
                            {"taskId": task.task_id}), None))
                results.append(self._task_view_locked(task))
            events.append(("cloud-task-stop", {
                "taskId": str(task_id),
                "devices": [r["deviceId"] for r in results]}))
        self._deliver(actions)
        self._emit(events)
        return {"taskId": str(task_id), "tasks": results}

    # -- sweeps ---------------------------------------------------------
    def _expire_locked(self, now, actions, events):
        now_epoch_ms = now_ms(now)
        for task in list(self._tasks.values()):
            if task.status in ("pending", "queued") \
                    and task.expire_at <= now_epoch_ms:
                self._set_status_locked(task, "expired", now,
                                        "expireAt 已过期，任务作废")
                dev = self._devices.get(task.device_id)
                if dev is not None and dev.connected \
                        and dev.conn is not None \
                        and task.dispatched_at is not None:
                    actions.append((dev.conn, make_envelope(
                        "control.stopTask",
                        {"taskId": task.task_id}), None))
                events.append(("cloud-task-expired", {
                    "deviceId": task.device_id,
                    "taskId": task.task_id}))

    def check_expired(self) -> int:
        actions, events = [], []
        with self._lock:
            before = len(events)
            self._expire_locked(self._now(), actions, events)
            count = len(events) - before
        self._deliver(actions)
        self._emit(events)
        return count

    def check_offline(self) -> list:
        """Mark devices silent for > heartbeat_timeout as offline."""
        actions, events, dropped = [], [], []
        with self._lock:
            now = self._now()
            self._expire_locked(now, actions, events)
            for dev in self._devices.values():
                if dev.connected and dev.last_seen_at is not None \
                        and now - dev.last_seen_at \
                        > self.heartbeat_timeout:
                    dev.connected = False
                    dev.disconnected_at = now
                    dev.disconnect_reason = "heartbeat-timeout"
                    conn, dev.conn = dev.conn, None
                    dropped.append(dev.device_id)
                    events.append(("cloud-device-offline", {
                        "deviceId": dev.device_id,
                        "reason": "heartbeat-timeout"}))
                    if conn is not None:
                        actions.append((_CloseAfter(conn), None, None))
        self._deliver(actions)
        self._emit(events)
        return dropped

    def ping_devices(self) -> int:
        actions = []
        with self._lock:
            for dev in self._devices.values():
                if dev.connected and dev.conn is not None:
                    actions.append((dev.conn,
                                    make_envelope("ping", {}), None))
        self._deliver(actions)
        return len(actions)

    def _prune_locked(self):
        if len(self._tasks) <= MAX_TASKS_KEPT:
            return
        terminal = sorted(
            (t for t in self._tasks.values()
             if t.status in TERMINAL_STATUSES),
            key=lambda t: t.updated_at)
        for task in terminal[:len(self._tasks) - MAX_TASKS_KEPT]:
            self._tasks.pop((task.device_id, task.task_id), None)

    # -- views ------------------------------------------------------------
    def _device_tasks_locked(self, device_id):
        return sorted(
            (t for (did, _), t in self._tasks.items()
             if did == device_id),
            key=lambda t: t.created_at)

    def _device_view_locked(self, dev, now):
        tasks = self._device_tasks_locked(dev.device_id)
        trec = self._device_tokens.get(dev.device_id)
        device_paired = bool(trec and not trec.get("revoked"))
        return {
            "deviceId": dev.device_id,
            "hardwareId": dev.hardware_id or dev.device_id,
            "appPackage": dev.app_package,
            "deviceName": dev.device_name,
            "group": dev.group,
            "capabilities": list(dev.capabilities),
            "appVersion": dev.app_version,
            "model": dev.model,
            "androidVersion": dev.android_version,
            "screen": dict(dev.screen),
            "imeDefault": dev.ime_default,
            "serial": dev.serial,
            "peer": dev.peer,
            "online": bool(dev.connected),
            "registeredAt": _fmt_ts(dev.registered_at),
            "lastSeenAt": _fmt_ts(dev.last_seen_at),
            "lastSeenAgoSeconds": (
                round(now - dev.last_seen_at, 1)
                if dev.last_seen_at else None),
            "disconnectedAt": _fmt_ts(dev.disconnected_at),
            "disconnectReason": dev.disconnect_reason,
            "currentTaskId": dev.current_task_id,
            "queueLength": dev.queue_length,
            "pendingTasks": sum(1 for t in tasks
                                if t.status == "pending"),
            "activeTasks": sum(1 for t in tasks
                               if t.status in ("queued", "running")),
            "lastError": dev.last_error,
            "owner": dev.owner,
            "authMode": dev.auth_mode,
            "paired": device_paired,
            "tokenExpiresAt": _fmt_ts(
                trec.get("expiresAt")) if trec else None,
            "tokenRevoked": bool(trec and trec.get("revoked")),
            "wordbankCount": dev.wordbank_count,
            "wordbankVersion": dev.wordbank_version,
        }

    def _task_view_locked(self, task):
        dev = self._devices.get(task.device_id)
        return {
            "taskId": task.task_id,
            "deviceId": task.device_id,
            "deviceName": dev.device_name if dev else "",
            "group": dev.group if dev else "",
            "name": task.name,
            "status": task.status,
            "progress": task.progress,
            "message": task.message,
            "result": task.result,
            "params": task.params,
            "requires": list(task.requires),
            "sha256": task.sha256,
            "timeoutMs": task.timeout_ms,
            "expireAt": task.expire_at,
            "createdAt": _fmt_ts(task.created_at),
            "updatedAt": _fmt_ts(task.updated_at),
            "dispatchedAt": _fmt_ts(task.dispatched_at),
            "ackAccepted": task.ack_accepted,
            "ackReason": task.ack_reason,
            "stopRequested": bool(task.stop_requested and task.status in ("pending","queued","running")),
            "logCount": task.log_seq,
            "schedule": dict(task.schedule),
            "scriptId": task.script_id,
            "scriptVersion": task.script_version,
            "history": list(task.history),
        }

    def status(self, task_limit=100) -> dict:
        actions, events = [], []
        with self._lock:
            now = self._now()
            self._expire_locked(now, actions, events)
            raw_devices = [self._device_view_locked(d, now)
                           for d in self._devices.values()]
            # Merge app connections of one physical phone (same
            # hardwareId) into a single list row.
            merged = {}
            peer_alias = {}
            for d in raw_devices:
                key = d["hardwareId"] or d["deviceId"]
                # Secondary merge: same LAN peer IP + model + screen
                # = same phone even if signing keys differ (hardware
                # id is signing-key scoped on modern Android).
                peer_ip = str(d.get("peer") or "").rsplit(":", 1)[0]
                peer_key = (peer_ip, d.get("model"),
                            (d.get("screen") or {}).get("width"),
                            (d.get("screen") or {}).get("height"))
                if peer_ip and d.get("model"):
                    if peer_key in peer_alias:
                        key = peer_alias[peer_key]
                    else:
                        peer_alias[peer_key] = key
                row = merged.get(key)
                if row is None:
                    row = dict(d); row["connections"] = []
                    merged[key] = row
                row["connections"].append(d)
            devices = []
            for row in merged.values():
                conns = sorted(row["connections"],
                               key=lambda c: (c["online"],
                                              c["lastSeenAt"] or ""),
                               reverse=True)
                primary = conns[0]
                keep = row["connections"]
                row.update(primary)
                row["connections"] = keep
                row["online"] = any(c["online"] for c in keep)
                row["queueLength"] = sum(c["queueLength"] for c in keep)
                row["pendingTasks"] = sum(c["pendingTasks"] for c in keep)
                row["connectionCount"] = len(keep)
                row["onlineConnections"] = sum(
                    1 for c in keep if c["online"])
                devices.append(row)
            devices.sort(key=lambda d: (not d["online"],
                                        d["group"], d["deviceName"],
                                        d["hardwareId"]))
            groups = {}
            for dev in devices:
                entry = groups.setdefault(
                    dev["group"], {"group": dev["group"], "total": 0,
                                   "online": 0})
                entry["total"] += 1
                entry["online"] += 1 if dev["online"] else 0
            tasks = sorted(self._tasks.values(),
                           key=lambda t: t.created_at, reverse=True)
            counts = collections.Counter(t.status for t in tasks)
            result = {
                "devices": devices,
                "groups": sorted(groups.values(),
                                 key=lambda g: g["group"]),
                "tasks": [self._task_view_locked(t)
                          for t in tasks[:task_limit]],
                "counts": {
                    "devices": len(devices),
                    "online": sum(1 for d in devices if d["online"]),
                    "tasks": len(tasks),
                    "pending": counts.get("pending", 0),
                    "queued": counts.get("queued", 0),
                    "running": counts.get("running", 0),
                },
                "heartbeatTimeoutSeconds": self.heartbeat_timeout,
                "wordbank": self.wordbank_view(),
                "schedules": [self._schedule_view(r) for r in self._schedules.values()],
                "scripts": [self._script_view(r) for r in sorted(
                    self._scripts.values(),
                    key=lambda r: -r.get("updatedAt", 0))],
                "pairingCodes": [self._pairing_view(r, now) for r in
                                 sorted(self._pairing_codes.values(),
                                        key=lambda r: -r["createdAt"])],
                "pairedDevices": [
                    {"deviceId": r["deviceId"],
                     "hardwareId": (self._devices[r["deviceId"]].hardware_id
                                    if r["deviceId"] in self._devices
                                    and self._devices[r["deviceId"]].hardware_id
                                    else r.get("hardwareId") or r["deviceId"]),
                     "appPackage": (self._devices[r["deviceId"]].app_package
                                    if r["deviceId"] in self._devices
                                    else r.get("appPackage") or ""),
                     "deviceName": (self._devices[r["deviceId"]]
                                    .device_name
                                    if r["deviceId"] in self._devices
                                    else r.get("deviceName") or ""),
                     "group": (self._devices[r["deviceId"]].group
                               if r["deviceId"] in self._devices
                               else r.get("group") or ""),
                     "online": bool(
                         r["deviceId"] in self._devices
                         and self._devices[r["deviceId"]].connected),
                     "owner": r.get("owner"),
                     "issuedAt": _fmt_ts(r.get("issuedAt")),
                     "expiresAt": _fmt_ts(r.get("expiresAt")),
                     "lastSeenAt": _fmt_ts(r.get("lastSeenAt")),
                     "revoked": bool(r.get("revoked"))}
                    for r in sorted(self._device_tokens.values(),
                                    key=lambda r: r["deviceId"])],
            }
        self._deliver(actions)
        self._emit(events)
        return result

    def device_view(self, device_id):
        with self._lock:
            dev = self._devices.get(str(device_id))
            return (self._device_view_locked(dev, self._now())
                    if dev else None)

    def task_logs(self, task_id, device_id=None, after_seq=0,
                  limit=500) -> dict:
        if not task_id:
            raise CloudError("logs 需要 taskId")
        with self._lock:
            matches = [t for (did, tid), t in self._tasks.items()
                       if tid == str(task_id)
                       and (device_id is None
                            or did == str(device_id))]
            if not matches:
                raise CloudError("任务不存在: %s" % task_id)
            if len(matches) > 1 and device_id is None:
                # Same taskId on several devices: merge is confusing,
                # ask the caller to pick (panel always passes both).
                raise CloudError(
                    "taskId 在多台设备上存在，请带 deviceId 查询")
            task = matches[0]
            lines = [dict(line) for line in task.logs
                     if line["seq"] > int(after_seq or 0)]
            return {"taskId": task.task_id,
                    "deviceId": task.device_id,
                    "status": task.status,
                    "lines": lines[:max(0, int(limit))],
                    "nextSeq": task.log_seq,
                    "logCount": task.log_seq}


class _CloseAfter:
    """Action sentinel: close this connection when reached."""

    def __init__(self, conn):
        self.conn = conn

    @property
    def device_id(self):
        return self.conn.device_id

    def send(self, _envelope):
        self.conn.close("session replaced / heartbeat timeout")
        return True

    def close(self, _reason):
        pass


# ----------------------------------------------------------------------
# WebSocket endpoint (RFC 6455 subset, stdlib only; mirrors server.py
# but with a larger frame cap for inline scripts)
# ----------------------------------------------------------------------

_WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
_OP_CONT, _OP_TEXT, _OP_BINARY, _OP_CLOSE, _OP_PING, _OP_PONG = \
    0, 1, 2, 8, 9, 10


def _accept_key(client_key: str) -> str:
    digest = hashlib.sha1(
        (client_key + _WS_GUID).encode("ascii")).digest()
    return base64.b64encode(digest).decode("ascii")


def encode_frame(payload: bytes, opcode: int = _OP_TEXT,
                 mask_key: bytes = None) -> bytes:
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
        header += mask_key
        payload = bytes(b ^ mask_key[i % 4]
                        for i, b in enumerate(payload))
    return bytes(header) + payload


def _decode_frame_header(data: bytes):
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


class CloudWebSocketServer(socketserver.ThreadingTCPServer):
    daemon_threads = True
    allow_reuse_address = True

    def __init__(self, address, manager: CloudManager,
                 ping_interval=PING_INTERVAL_SECONDS,
                 sweep_interval=5.0):
        self.manager = manager
        self.ping_interval = ping_interval
        self.sweep_interval = sweep_interval
        self._handlers = set()
        self._handlers_lock = threading.Lock()
        self._stop = threading.Event()
        super().__init__(address, _CloudHandler)
        self._sweeper = threading.Thread(
            target=self._sweep_loop, name="cloud-sweeper",
            daemon=True)
        self._sweeper.start()

    def _sweep_loop(self):
        last_ping = 0.0
        while not self._stop.wait(self.sweep_interval):
            try:
                self.manager.check_offline()   # also expires tasks
                if time.monotonic() - last_ping >= self.ping_interval:
                    last_ping = time.monotonic()
                    self.manager.ping_devices()
            except Exception:
                pass

    def shutdown(self):
        self._stop.set()
        with self._handlers_lock:
            handlers = list(self._handlers)
        for handler in handlers:
            handler.close_socket()
        super().shutdown()


class _CloudHandler(socketserver.BaseRequestHandler):
    def setup(self):
        self._send_lock = threading.Lock()
        self._conn = None
        self._close_reason = "ws client closed"

    # transport callbacks handed to CloudManager
    def _send_envelope(self, envelope) -> bool:
        return self._send_frame(
            json.dumps(envelope, ensure_ascii=False).encode("utf-8"),
            _OP_TEXT)

    def _send_frame(self, payload: bytes, opcode: int) -> bool:
        try:
            with self._send_lock:
                self.request.sendall(encode_frame(payload, opcode))
            return True
        except OSError:
            return False

    def close_socket(self):
        try:
            self.request.shutdown(socket.SHUT_RDWR)
        except OSError:
            pass
        try:
            self.request.close()
        except OSError:
            pass

    def _close_conn(self, reason):
        self._close_reason = reason
        self._send_frame(b"", _OP_CLOSE)
        self.close_socket()

    def _handshake(self) -> bool:
        data = b""
        self.request.settimeout(10)
        while b"\r\n\r\n" not in data:
            chunk = self.request.recv(4096)
            if not chunk:
                return False
            data += chunk
            if len(data) > 65536:
                return False
        head = data.split(b"\r\n\r\n", 1)[0].decode("iso-8859-1")
        lines = head.split("\r\n")
        request_line = lines[0] if lines else ""
        headers = {}
        for line in lines[1:]:
            if ":" in line:
                name, value = line.split(":", 1)
                headers[name.strip().lower()] = value.strip()
        key = headers.get("sec-websocket-key")
        if not key or "websocket" not in \
                headers.get("upgrade", "").lower():
            self.request.sendall(b"HTTP/1.1 400 Bad Request\r\n\r\n")
            return False
        candidates = []
        parts = request_line.split(" ")
        if len(parts) >= 2:
            candidates += parse_qs(
                urlsplit(parts[1]).query).get("token", [])
        auth = headers.get("authorization", "")
        if auth.lower().startswith("bearer "):
            candidates.append(auth[7:].strip())
        for name in ("x-cloud-token", "x-auth-token"):
            if name in headers:
                candidates.append(headers[name])
        # Handshake always upgrades: auth is decided at
        # device.register (pairing code / device token / legacy
        # shared token), so a phone with only a pairing code can
        # connect. Unauthenticated sockets can do nothing else.
        self._auth_candidates = candidates
        response = (
            "HTTP/1.1 101 Switching Protocols\r\n"
            "Upgrade: websocket\r\n"
            "Connection: Upgrade\r\n"
            "Sec-WebSocket-Accept: %s\r\n\r\n" % _accept_key(key))
        self.request.sendall(response.encode("ascii"))
        return True

    def handle(self):
        try:
            if not self._handshake():
                return
        except OSError:
            return
        peer = "%s:%s" % self.client_address[:2]
        conn = self.server.manager.connect(
            peer, self._send_envelope, self._close_conn,
            auth_tokens=getattr(self, "_auth_candidates", []))
        self._conn = conn
        with self.server._handlers_lock:
            self.server._handlers.add(self)
        self.request.settimeout(None)
        buffer = b""
        fragments = bytearray()
        try:
            while True:
                chunk = self.request.recv(65536)
                if not chunk:
                    break
                buffer += chunk
                while True:
                    parsed = _decode_frame_header(buffer)
                    if parsed is None:
                        break
                    fin, opcode, masked, length, header_len = parsed
                    if len(buffer) < header_len + length:
                        break
                    payload = buffer[header_len:header_len + length]
                    if masked:
                        mask = buffer[header_len - 4:header_len]
                        payload = bytes(
                            b ^ mask[i % 4]
                            for i, b in enumerate(payload))
                    buffer = buffer[header_len + length:]
                    if opcode == _OP_PING:
                        self._send_frame(payload, _OP_PONG)
                    elif opcode == _OP_CLOSE:
                        self._close_reason = "ws client closed"
                        self._send_frame(b"", _OP_CLOSE)
                        return
                    elif opcode in (_OP_TEXT, _OP_BINARY, _OP_CONT):
                        if opcode != _OP_CONT:
                            fragments = bytearray(payload)
                        else:
                            fragments += payload
                        if fin:
                            conn.receive(bytes(fragments))
                            fragments = bytearray()
                    # WS pong / unknown opcodes: liveness is tracked
                    # at the app layer (ping/pong envelopes).
        except (OSError, ValueError):
            pass
        finally:
            with self.server._handlers_lock:
                self.server._handlers.discard(self)
            conn.disconnected(self._close_reason)
