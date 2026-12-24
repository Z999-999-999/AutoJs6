"""Unit tests for cloud control phase-1 (cloud.py + backend wiring).

No phone needed: CloudManager is driven through fake connections,
plus one real loopback WebSocket round-trip and one panel HTTP
round-trip.  Run from the hid-host directory:

    python3 -m unittest discover -s tests -v
    python3 -m pytest tests/test_cloud.py -v
"""

import base64
import hashlib
import json
import os
import socket
import sys
import threading
import time
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(
    os.path.abspath(__file__))))

import backend
import cloud
from cloud import CloudError, CloudManager, make_envelope


class FakeClient:
    """A phone-side fake: captures server envelopes, sends its own."""

    def __init__(self, manager, peer="10.0.0.9:5000",
                 auth_tokens=("secret",)):
        self.inbox = []
        self.closed_reason = None
        self.conn = manager.connect(peer, self._send, self._close,
                                    auth_tokens=list(auth_tokens))

    def _send(self, envelope):
        self.inbox.append(envelope)
        return True

    def _close(self, reason):
        self.closed_reason = reason

    def send(self, msg_type, payload=None):
        self.conn.receive(make_envelope(msg_type, payload or {}))

    def register(self, device_id="dev-1", group="douyin-a",
                 capabilities=("ocr", "yolo", "hid", "cloud"),
                 **extra):
        payload = {
            "deviceId": device_id, "deviceName": "荣耀-01",
            "group": group, "capabilities": list(capabilities),
            "appVersion": "1.0", "model": "RMO-AN00",
            "androidVersion": "13",
            "screen": {"width": 1080, "height": 2400},
            "imeDefault": True}
        payload.update(extra)
        self.send("device.register", payload)
        return self.last("device.registered")

    def last(self, msg_type):
        for envelope in reversed(self.inbox):
            if envelope["type"] == msg_type:
                return envelope
        return None

    def of_type(self, msg_type):
        return [e for e in self.inbox if e["type"] == msg_type]


class CloudTestBase(unittest.TestCase):
    def setUp(self):
        self.clock = [1_800_000_000.0]
        self.events = []
        self.manager = CloudManager(
            token="secret", now_fn=lambda: self.clock[0],
            on_event=lambda e, d: self.events.append((e, d)))

    def advance(self, seconds):
        self.clock[0] += seconds


class TestRegisterAndHeartbeat(CloudTestBase):
    def test_register_reply_and_device_view(self):
        client = FakeClient(self.manager)
        registered = client.register()
        self.assertIsNotNone(registered)
        payload = registered["payload"]
        self.assertTrue(payload["sessionId"])
        self.assertEqual(payload["serverTime"],
                         int(self.clock[0] * 1000))
        self.assertEqual(payload["pendingTasks"], 0)
        self.assertEqual(registered["v"], 1)
        status = self.manager.status()
        self.assertEqual(status["counts"]["online"], 1)
        dev = status["devices"][0]
        self.assertEqual(dev["deviceName"], "荣耀-01")
        self.assertEqual(dev["group"], "douyin-a")
        self.assertEqual(dev["screen"]["width"], 1080)
        self.assertTrue(dev["imeDefault"])
        self.assertEqual(status["groups"],
                         [{"group": "douyin-a", "total": 1,
                           "online": 1}])

    def test_register_requires_device_id(self):
        client = FakeClient(self.manager)
        client.send("device.register", {"deviceName": "x"})
        error = client.last("error")
        self.assertEqual(error["payload"]["code"], "REGISTER_INVALID")
        self.assertEqual(self.manager.status()["counts"]["devices"], 0)

    def test_message_before_register_rejected(self):
        client = FakeClient(self.manager)
        client.send("ping", {})
        self.assertEqual(client.last("error")["payload"]["code"],
                         "NOT_REGISTERED")

    def test_unknown_type_and_bad_json_keep_connection(self):
        client = FakeClient(self.manager)
        client.register()
        client.send("schedule.sync", {})
        self.assertEqual(client.last("error")["payload"]["code"],
                         "UNKNOWN_TYPE")
        client.conn.receive("{not json")
        self.assertEqual(client.last("error")["payload"]["code"],
                         "BAD_MESSAGE")
        client.send("ping", {})
        self.assertIsNotNone(client.last("pong"))

    def test_ping_pong_both_directions(self):
        client = FakeClient(self.manager)
        client.register()
        client.send("ping", {"currentTaskId": "t-9",
                             "queueLength": 2})
        pong = client.last("pong")["payload"]
        self.assertEqual(pong, {"currentTaskId": "t-9",
                                "queueLength": 2})
        # Server-initiated ping; device pong updates the registry.
        self.assertEqual(self.manager.ping_devices(), 1)
        self.assertIsNotNone(client.last("ping"))
        client.send("pong", {"currentTaskId": None, "queueLength": 0})
        dev = self.manager.status()["devices"][0]
        self.assertIsNone(dev["currentTaskId"])
        self.assertEqual(dev["queueLength"], 0)

    def test_heartbeat_timeout_marks_offline_at_45s(self):
        client = FakeClient(self.manager)
        client.register()
        self.advance(44)
        self.assertEqual(self.manager.check_offline(), [])
        client.send("ping", {})          # any frame refreshes liveness
        self.advance(44)
        self.assertEqual(self.manager.check_offline(), [])
        self.advance(2)                  # 46s of silence
        self.assertEqual(self.manager.check_offline(), ["dev-1"])
        dev = self.manager.status()["devices"][0]
        self.assertFalse(dev["online"])
        self.assertEqual(dev["disconnectReason"], "heartbeat-timeout")
        self.assertIsNotNone(client.closed_reason)

    def test_same_device_reconnect_replaces_session(self):
        first = FakeClient(self.manager)
        first.register()
        second = FakeClient(self.manager, peer="10.0.0.9:5001")
        second.register()
        self.assertEqual(first.last("error")["payload"]["code"],
                         "SESSION_REPLACED")
        self.assertIsNotNone(first.closed_reason)
        self.assertEqual(self.manager.status()["counts"]["online"], 1)
        # The replaced connection is closed and can no longer act
        # for the device (its frames get no reply / no pong).
        before = len(first.inbox)
        first.send("ping", {})
        self.assertEqual(len(first.inbox), before)
        self.assertIsNone(first.last("pong"))


class TestDispatchFlow(CloudTestBase):
    def setUp(self):
        super().setUp()
        self.client = FakeClient(self.manager)
        self.client.register()

    def dispatch(self, **kwargs):
        kwargs.setdefault("name", "评论流程")
        kwargs.setdefault("source", "log('hi')")
        kwargs.setdefault("device_id", "dev-1")
        return self.manager.dispatch(**kwargs)

    def test_assign_ack_status_logs_lifecycle(self):
        result = self.dispatch(params={"keyword": "哈哈哈"},
                               requires=["ocr", "hid"],
                               timeout_ms=60000)
        task_id = result["taskId"]
        assign = self.client.last("task.assign")["payload"]
        self.assertEqual(assign["taskId"], task_id)
        self.assertEqual(assign["script"]["mode"], "inline")
        self.assertEqual(assign["script"]["source"], "log('hi')")
        self.assertEqual(
            assign["script"]["sha256"],
            hashlib.sha256("log('hi')".encode()).hexdigest())
        self.assertEqual(assign["params"], {"keyword": "哈哈哈"})
        self.assertEqual(assign["requires"], ["ocr", "hid"])
        self.assertEqual(assign["timeoutMs"], 60000)
        self.assertGreater(assign["expireAt"], self.clock[0] * 1000)
        self.assertEqual(result["tasks"][0]["status"], "queued")

        self.client.send("task.ack", {"taskId": task_id,
                                      "accepted": True})
        self.client.send("task.status", {
            "taskId": task_id, "status": "running", "progress": 0.5,
            "message": "已滑动 10 次"})
        dev = self.manager.status()["devices"][0]
        self.assertEqual(dev["currentTaskId"], task_id)
        self.client.send("log.batch", {"taskId": task_id, "lines": [
            {"ts": 1, "level": "info", "text": "line one"},
            {"level": "warn", "text": "line two"}]})
        self.client.send("task.status", {
            "taskId": task_id, "status": "succeeded",
            "result": {"count": 3}})
        task = self.manager.status()["tasks"][0]
        self.assertEqual(task["status"], "succeeded")
        self.assertEqual(task["progress"], 0.5)
        self.assertEqual(task["result"], {"count": 3})
        self.assertIsNone(
            self.manager.status()["devices"][0]["currentTaskId"])
        logs = self.manager.task_logs(task_id, device_id="dev-1")
        self.assertEqual([l["text"] for l in logs["lines"]],
                         ["line one", "line two"])
        self.assertEqual(logs["nextSeq"], 2)
        # 执行时间：上报 ts 保留，缺失时服务端接收时间兜底
        self.assertEqual(logs["lines"][0]["ts"], 1)
        self.assertTrue(logs["lines"][1]["ts"])
        self.assertTrue(logs["lines"][1]["receivedAt"])
        tail = self.manager.task_logs(task_id, device_id="dev-1",
                                      after_seq=1)
        self.assertEqual([l["text"] for l in tail["lines"]],
                         ["line two"])

    def test_ack_rejected_marks_task_rejected(self):
        result = self.dispatch()
        self.client.send("task.ack", {
            "taskId": result["taskId"], "accepted": False,
            "reason": "队列已满"})
        task = self.manager.status()["tasks"][0]
        self.assertEqual(task["status"], "rejected")
        self.assertEqual(task["ackReason"], "队列已满")

    def test_capability_precheck_rejects_without_sending(self):
        bare = FakeClient(self.manager, peer="10.0.0.10:5000")
        bare.register(device_id="dev-bare", capabilities=["cloud"])
        result = self.manager.dispatch(
            name="t", source="log(1)", requires=["yolo"],
            device_id="dev-bare")
        self.assertEqual(result["tasks"][0]["status"], "rejected")
        self.assertIn("yolo", result["tasks"][0]["ackReason"])
        self.assertEqual(bare.of_type("task.assign"), [])

    def test_task_id_idempotent_per_device(self):
        first = self.dispatch(task_id="fixed-1")
        second = self.dispatch(task_id="fixed-1")
        self.assertFalse(first["tasks"][0]["duplicate"])
        self.assertTrue(second["tasks"][0]["duplicate"])
        self.assertEqual(len(self.client.of_type("task.assign")), 1)
        self.assertEqual(self.manager.status()["counts"]["tasks"], 1)

    def test_terminal_status_does_not_regress(self):
        result = self.dispatch()
        task_id = result["taskId"]
        self.client.send("task.status", {"taskId": task_id,
                                         "status": "failed",
                                         "message": "boom"})
        self.client.send("task.status", {"taskId": task_id,
                                         "status": "running"})
        self.assertEqual(self.manager.status()["tasks"][0]["status"],
                         "failed")

    def test_unknown_task_status_creates_stub(self):
        self.client.send("task.status", {"taskId": "ghost",
                                         "status": "succeeded"})
        tasks = self.manager.status()["tasks"]
        self.assertEqual(tasks[0]["taskId"], "ghost")
        self.assertEqual(tasks[0]["status"], "succeeded")

    def test_dispatch_validation(self):
        with self.assertRaises(CloudError):
            self.manager.dispatch(name="t", source="  ",
                                  device_id="dev-1")
        with self.assertRaises(CloudError):
            self.manager.dispatch(name="t", source="log(1)",
                                  requires=["gps"], device_id="dev-1")
        with self.assertRaises(CloudError):
            self.manager.dispatch(name="t", source="log(1)")
        with self.assertRaises(CloudError):
            self.manager.dispatch(name="t", source="log(1)",
                                  group="no-such-group")
        with self.assertRaises(CloudError):
            self.manager.dispatch(name="t", source="log(1)",
                                  params=[1, 2], device_id="dev-1")


class TestGroupAndAllDispatch(CloudTestBase):
    def test_group_and_all_targets(self):
        a = FakeClient(self.manager)
        a.register(device_id="dev-a", group="g1")
        b = FakeClient(self.manager, peer="10.0.0.11:5000")
        b.register(device_id="dev-b", group="g1")
        c = FakeClient(self.manager, peer="10.0.0.12:5000")
        c.register(device_id="dev-c", group="g2")
        result = self.manager.dispatch(name="t", source="log(1)",
                                       group="g1")
        self.assertEqual(
            sorted(t["deviceId"] for t in result["tasks"]),
            ["dev-a", "dev-b"])
        self.assertEqual(len(a.of_type("task.assign")), 1)
        self.assertEqual(len(c.of_type("task.assign")), 0)
        # Same taskId fanned out to all: a/b are duplicates, c is new.
        result2 = self.manager.dispatch(
            name="t", source="log(1)", all_devices=True,
            task_id=result["taskId"])
        by_device = {t["deviceId"]: t for t in result2["tasks"]}
        self.assertTrue(by_device["dev-a"]["duplicate"])
        self.assertFalse(by_device["dev-c"]["duplicate"])
        self.assertEqual(len(a.of_type("task.assign")), 1)
        self.assertEqual(len(c.of_type("task.assign")), 1)
        # Logs need deviceId when a taskId spans devices.
        with self.assertRaises(CloudError):
            self.manager.task_logs(result["taskId"])


class TestOfflinePendingAndExpire(CloudTestBase):
    def test_offline_task_delivered_on_register(self):
        result = self.manager.dispatch(name="t", source="log(1)",
                                       device_id="dev-later")
        self.assertEqual(result["tasks"][0]["status"], "pending")
        client = FakeClient(self.manager)
        registered = client.register(device_id="dev-later")
        self.assertEqual(registered["payload"]["pendingTasks"], 1)
        types = [e["type"] for e in client.inbox]
        self.assertEqual(types, ["device.registered", "task.assign"])
        self.assertEqual(self.manager.status()["tasks"][0]["status"],
                         "queued")

    def test_known_offline_device_pending_then_redelivered(self):
        client = FakeClient(self.manager)
        client.register()
        client.conn.disconnected("cable pulled")
        result = self.manager.dispatch(name="t", source="log(1)",
                                       device_id="dev-1")
        self.assertEqual(result["tasks"][0]["status"], "pending")
        again = FakeClient(self.manager, peer="10.0.0.9:6000")
        again.register()
        self.assertEqual(len(again.of_type("task.assign")), 1)

    def test_expired_pending_task_voided_not_delivered(self):
        expire_at = int(self.clock[0] * 1000) + 60_000
        self.manager.dispatch(name="t", source="log(1)",
                              device_id="dev-later",
                              expire_at=expire_at)
        self.advance(61)
        self.assertEqual(self.manager.check_expired(), 1)
        self.assertEqual(self.manager.status()["tasks"][0]["status"],
                         "expired")
        client = FakeClient(self.manager)
        registered = client.register(device_id="dev-later")
        self.assertEqual(registered["payload"]["pendingTasks"], 0)
        self.assertEqual(client.of_type("task.assign"), [])

    def test_dispatch_already_expired(self):
        result = self.manager.dispatch(
            name="t", source="log(1)", device_id="dev-later",
            expire_at=int(self.clock[0] * 1000) - 1)
        self.assertEqual(result["tasks"][0]["status"], "expired")



class TestScriptLibrary(CloudTestBase):
    def test_crud_version_and_dispatch_by_script_id(self):
        created = self.manager.create_script("养号任务", "log('v1')")
        self.assertEqual(created["version"], 1)
        sid = created["scriptId"]
        listed = self.manager.list_scripts()
        self.assertEqual([x["name"] for x in listed], ["养号任务"])
        self.assertNotIn("source", listed[0])
        # Dispatch from the library to a registered device.
        client = FakeClient(self.manager)
        client.register()
        result = self.manager.dispatch(script_id=sid, device_id="dev-1",
                                       params={"n": 1})
        self.assertEqual(result["name"], "养号任务")
        task = result["tasks"][0]
        self.assertEqual(task["scriptId"], sid)
        self.assertEqual(task["scriptVersion"], 1)
        assign = client.last("task.assign")
        self.assertEqual(assign["payload"]["script"]["source"],
                         "log('v1')")
        self.assertEqual(assign["payload"]["script"]["scriptId"], sid)
        # Editing bumps the version; dispatched snapshot is unchanged.
        updated = self.manager.update_script(sid, source="log('v2')")
        self.assertEqual(updated["version"], 2)
        self.assertEqual(self.manager.get_script(sid)["source"],
                         "log('v2')")
        # State round-trip keeps the library (restart persistence).
        other = CloudManager()
        other.import_state(self.manager.export_state())
        self.assertEqual(other.get_script(sid)["version"], 2)
        self.assertEqual(other.status()["scripts"][0]["name"],
                         "养号任务")
        # Delete, then dispatch by the stale id fails clearly.
        self.manager.delete_script(sid)
        with self.assertRaises(CloudError):
            self.manager.dispatch(script_id=sid, device_id="dev-1")
        with self.assertRaises(CloudError):
            self.manager.create_script("", "log(1)")
        with self.assertRaises(CloudError):
            self.manager.create_script("空脚本", "  ")

class TestStopTask(CloudTestBase):
    def test_stop_pending_cancels_in_place(self):
        result = self.manager.dispatch(name="t", source="log(1)",
                                       device_id="dev-later")
        stopped = self.manager.stop_task(result["taskId"])
        self.assertEqual(stopped["tasks"][0]["status"], "stopped")
        client = FakeClient(self.manager)
        client.register(device_id="dev-later")
        self.assertEqual(client.of_type("task.assign"), [])

    def test_stop_running_sends_control_stop(self):
        client = FakeClient(self.manager)
        client.register()
        result = self.manager.dispatch(name="t", source="log(1)",
                                       device_id="dev-1")
        client.send("task.status", {"taskId": result["taskId"],
                                    "status": "running"})
        self.manager.stop_task(result["taskId"], device_id="dev-1")
        stop = client.last("control.stopTask")
        self.assertEqual(stop["payload"]["taskId"], result["taskId"])
        task = self.manager.status()["tasks"][0]
        self.assertEqual(task["status"], "running")  # until reported
        self.assertTrue(task["stopRequested"])
        client.send("task.status", {"taskId": result["taskId"],
                                    "status": "stopped"})
        self.assertEqual(self.manager.status()["tasks"][0]["status"],
                         "stopped")

    def test_stop_running_graceful_exit_reports_stopped(self):
        # 脚本收到取消后优雅退出上报 succeeded，面板须显示 stopped。
        client = FakeClient(self.manager)
        client.register()
        result = self.manager.dispatch(name="t", source="log(1)",
                                       device_id="dev-1")
        client.send("task.status", {"taskId": result["taskId"],
                                    "status": "running"})
        self.manager.stop_task(result["taskId"], device_id="dev-1")
        client.send("task.status", {"taskId": result["taskId"],
                                    "status": "succeeded"})
        tasks = self.manager.status()["tasks"]
        self.assertEqual(tasks[0]["status"], "stopped")

    def test_stop_while_offline_delivered_on_register(self):
        client = FakeClient(self.manager)
        client.register()
        result = self.manager.dispatch(name="t", source="log(1)",
                                       device_id="dev-1")
        client.conn.disconnected("network lost")
        self.manager.stop_task(result["taskId"], device_id="dev-1")
        again = FakeClient(self.manager, peer="10.0.0.9:6000")
        again.register()
        self.assertIsNotNone(again.last("control.stopTask"))

    def test_stop_unknown_task_raises(self):
        with self.assertRaises(CloudError):
            self.manager.stop_task("nope")


class TestToken(CloudTestBase):
    def test_check_token(self):
        self.assertTrue(self.manager.check_token("secret"))
        self.assertFalse(self.manager.check_token("wrong"))
        self.assertFalse(self.manager.check_token(None))
        self.assertFalse(self.manager.check_token(""))
        open_manager = CloudManager(no_token=True)
        self.assertTrue(open_manager.check_token(None))
        self.assertTrue(open_manager.check_token("anything"))


def _ws_client(port, token=None):
    sock = socket.create_connection(("127.0.0.1", port), timeout=5)
    key = base64.b64encode(os.urandom(16)).decode()
    path = "/" + ("?token=" + token if token else "")
    sock.sendall((
        "GET %s HTTP/1.1\r\nHost: 127.0.0.1\r\nUpgrade: websocket\r\n"
        "Connection: Upgrade\r\nSec-WebSocket-Key: %s\r\n"
        "Sec-WebSocket-Version: 13\r\n\r\n" % (path, key)).encode())
    data = b""
    while b"\r\n\r\n" not in data:
        chunk = sock.recv(4096)
        if not chunk:
            break
        data += chunk
    status_line = data.split(b"\r\n", 1)[0].decode()
    return sock, status_line


def _ws_send(sock, envelope):
    payload = json.dumps(envelope).encode()
    sock.sendall(cloud.encode_frame(payload, mask_key=b"\x01\x02\x03\x04"))


def _ws_recv(sock):
    buffer = b""
    while True:
        parsed = cloud._decode_frame_header(buffer)
        if parsed is not None:
            fin, opcode, masked, length, header_len = parsed
            if len(buffer) >= header_len + length:
                payload = buffer[header_len:header_len + length]
                return opcode, payload
        chunk = sock.recv(65536)
        if not chunk:
            raise ConnectionError("socket closed")
        buffer += chunk



class TestPairing(CloudTestBase):
    def test_pair_then_token_renew_and_revoke(self):
        created = self.manager.create_pairing_code(
            owner="alice", ttl_hours=24, max_uses=1)
        code = created["code"]
        self.assertTrue(6 <= len(code) <= 8)
        client = FakeClient(self.manager, auth_tokens=())
        registered = client.register(pairingCode=code)
        payload = registered["payload"]
        self.assertEqual(payload["authMode"], "paired")
        self.assertEqual(payload["owner"], "alice")
        device_token = payload["deviceToken"]
        self.assertTrue(device_token)
        # Code exhausted.
        other = FakeClient(self.manager, auth_tokens=())
        other.register(device_id="dev-2", pairingCode=code)
        self.assertEqual(other.last("error")["payload"]["code"],
                         "PAIRING_INVALID")
        # Reconnect with device token: renewed (different token).
        self.advance(3600)
        again = FakeClient(self.manager, auth_tokens=())
        reg2 = again.register(deviceToken=device_token)
        self.assertEqual(reg2["payload"]["authMode"], "device-token")
        self.assertNotEqual(reg2["payload"]["deviceToken"],
                            device_token)
        # Revoke: old/new tokens refused, must re-pair.
        self.manager.revoke_device("dev-1")
        third = FakeClient(self.manager, auth_tokens=())
        third.register(deviceToken=reg2["payload"]["deviceToken"])
        self.assertEqual(third.last("error")["payload"]["code"],
                         "TOKEN_REVOKED")

    def test_pairing_code_expiry_and_state_roundtrip(self):
        created = self.manager.create_pairing_code(
            owner="bob", ttl_hours=1, max_uses=5)
        state = self.manager.export_state()
        clone = CloudManager(token="secret",
                             now_fn=lambda: self.clock[0])
        clone.import_state(state)
        self.advance(2 * 3600)
        client = FakeClient(clone, auth_tokens=())
        client.register(pairingCode=created["code"])
        self.assertEqual(client.last("error")["payload"]["code"],
                         "PAIRING_INVALID")

    def test_token_rebinds_on_device_id_migration_and_views(self):
        created = self.manager.create_pairing_code(
            owner="biao", ttl_hours=24, max_uses=1)
        client = FakeClient(self.manager, auth_tokens=())
        reg = client.register(pairingCode=created["code"])
        token = reg["payload"]["deviceToken"]
        # Paired list carries name/group/owner/online for the panel.
        paired = self.manager.status()["pairedDevices"]
        self.assertEqual(len(paired), 1)
        self.assertEqual(paired[0]["deviceName"], "荣耀-01")
        self.assertEqual(paired[0]["group"], "douyin-a")
        self.assertEqual(paired[0]["owner"], "biao")
        self.assertTrue(paired[0]["online"])
        # Same token under a new deviceId (package-scoped id):
        # pairing rebinds, rename/regroup syncs, no re-pair needed.
        moved = FakeClient(self.manager, auth_tokens=())
        reg2 = moved.register(device_id="dev-1-pkg", group="kz",
                              deviceName="KZ-01", deviceToken=token)
        self.assertEqual(reg2["payload"]["authMode"], "device-token")
        self.assertEqual(reg2["payload"]["owner"], "biao")
        status = self.manager.status()
        paired = status["pairedDevices"]
        self.assertEqual([x["deviceId"] for x in paired],
                         ["dev-1-pkg"])
        self.assertEqual(paired[0]["deviceName"], "KZ-01")
        self.assertEqual(paired[0]["group"], "kz")
        # Devices are grouped by hardwareId (one physical phone);
        # the migrated connection lives under connections[].
        dev = [c for d in status["devices"]
               for c in d.get("connections", [d])
               if c["deviceId"] == "dev-1-pkg"][0]
        self.assertEqual(dev["owner"], "biao")
        self.assertEqual(dev["deviceName"], "KZ-01")
        self.assertEqual(dev["group"], "kz")

    def test_legacy_shared_token_migrates(self):
        client = FakeClient(self.manager)  # auth_tokens=("secret",)
        registered = client.register()
        self.assertEqual(registered["payload"]["authMode"],
                         "legacy-shared")
        self.assertTrue(registered["payload"]["deviceToken"])


class TestRealWebSocket(unittest.TestCase):
    def setUp(self):
        self.manager = CloudManager(token="secret")
        self.server = cloud.CloudWebSocketServer(
            ("127.0.0.1", 0), self.manager,
            ping_interval=60, sweep_interval=60)
        self.port = self.server.server_address[1]
        self.thread = threading.Thread(
            target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()

    def test_unauthenticated_register_refused(self):
        # Handshake upgrades (pairing needs it); register without a
        # pairing code / device token / shared token is refused.
        for token in (None, "wrong"):
            sock, status_line = _ws_client(self.port, token)
            self.assertIn("101", status_line)
            try:
                _ws_send(sock, make_envelope("device.register", {
                    "deviceId": "dev-noauth", "capabilities": ["cloud"]}))
                opcode, payload = _ws_recv(sock)
                frame = json.loads(payload)
                self.assertEqual(frame["type"], "error")
                self.assertEqual(frame["payload"]["code"],
                                 "AUTH_REQUIRED")
            finally:
                sock.close()

    def test_full_flow_over_socket(self):
        sock, status_line = _ws_client(self.port, "secret")
        self.assertIn("101", status_line)
        try:
            _ws_send(sock, make_envelope("device.register", {
                "deviceId": "dev-ws", "deviceName": "WS手机",
                "group": "g1", "capabilities": ["cloud"],
                "appVersion": "1", "model": "M",
                "androidVersion": "13",
                "screen": {"width": 1080, "height": 2400},
                "imeDefault": True}))
            opcode, payload = _ws_recv(sock)
            registered = json.loads(payload)
            self.assertEqual(registered["type"], "device.registered")
            result = self.manager.dispatch(
                name="t", source="log(1)", device_id="dev-ws")
            opcode, payload = _ws_recv(sock)
            assign = json.loads(payload)
            self.assertEqual(assign["type"], "task.assign")
            self.assertEqual(assign["payload"]["taskId"],
                             result["taskId"])
            _ws_send(sock, make_envelope("task.status", {
                "taskId": result["taskId"], "status": "succeeded"}))
            deadline = time.time() + 5
            while time.time() < deadline:
                if self.manager.status()["tasks"][0]["status"] \
                        == "succeeded":
                    break
                time.sleep(0.02)
            self.assertEqual(
                self.manager.status()["tasks"][0]["status"],
                "succeeded")
        finally:
            sock.close()


class TestBackendIntegration(unittest.TestCase):
    def test_cloud_row_status_and_dispatch(self):
        manager = backend.DeviceManager(
            dry_run=True, ws_enabled=False, cloud_port=0,
            cloud_token="cloud-secret")
        info = manager.start_cloud("127.0.0.1")
        try:
            self.assertTrue(info["running"])
            self.assertEqual(info["token"], "cloud-secret")
            client = FakeClient(manager.cloud, auth_tokens=("cloud-secret",))
            client.register(device_id="dev-panel")
            status = manager.status()
            self.assertEqual(status["cloud"]["counts"]["online"], 1)
            cloud_rows = [d for d in status["devices"]
                          if d.get("kind") == "cloud"]
            self.assertEqual(len(cloud_rows), 1)
            self.assertTrue(cloud_rows[0]["cloud"]["online"])
            result = manager.cloud_dispatch({
                "name": "面板任务", "source": "log(1)",
                "deviceId": "dev-panel", "params": {"a": 1},
                "requires": ["cloud"]})
            self.assertEqual(result["tasks"][0]["status"], "queued")
            self.assertIsNotNone(client.last("task.assign"))
            with self.assertRaises(backend.BackendError):
                manager.cloud_dispatch({"source": "",
                                        "deviceId": "dev-panel"})
            stopped = manager.cloud_stop_task(
                {"taskId": result["taskId"],
                 "deviceId": "dev-panel"})
            self.assertTrue(stopped["tasks"][0]["stopRequested"])
            self.assertIsNotNone(client.last("control.stopTask"))
        finally:
            manager.shutdown()

    def test_http_cloud_api_round_trip(self):
        import tempfile
        import urllib.error
        import urllib.request
        with tempfile.TemporaryDirectory() as tmp:
            old = os.environ.get("HID_HOST_STATE_FILE")
            os.environ["HID_HOST_STATE_FILE"] = os.path.join(
                tmp, "state.json")
            try:
                server, manager = backend.serve_backend(
                    "127.0.0.1", 0, dry_run=True, ws_port=0,
                    cloud_port=0, cloud_token="http-secret")
            finally:
                if old is None:
                    os.environ.pop("HID_HOST_STATE_FILE", None)
                else:
                    os.environ["HID_HOST_STATE_FILE"] = old
        port = server.server_address[1]
        thread = threading.Thread(target=server.serve_forever,
                                  daemon=True)
        thread.start()
        try:
            def call(path, payload=None):
                data = None if payload is None else json.dumps(
                    payload).encode()
                req = urllib.request.Request(
                    "http://127.0.0.1:%d%s" % (port, path), data=data,
                    headers={"Content-Type": "application/json"})
                try:
                    with urllib.request.urlopen(req, timeout=5) as resp:
                        return resp.status, resp.read().decode()
                except urllib.error.HTTPError as exc:
                    return exc.code, exc.read().decode()

            code, page = call("/")
            self.assertEqual(code, 200)
            for marker in ("云控（任务下发）", "cloudInfo",
                           "下发任务", "远程停止", "脚本库",
                           "上传到脚本库", "从脚本库选择"):
                self.assertIn(marker, page)
            code, body = call("/api/cloud/status")
            cloud_status = json.loads(body)
            self.assertTrue(cloud_status["ok"])
            self.assertTrue(cloud_status["running"])
            self.assertEqual(cloud_status["token"], "http-secret")
            # Script library: upload, list, dispatch by scriptId.
            code, body = call("/api/cloud/scripts", {
                "name": "库脚本", "source": "log('lib')",
                "filename": "库脚本.js"})
            created = json.loads(body)
            self.assertTrue(created["ok"])
            self.assertEqual(created["version"], 1)
            code, body = call("/api/cloud/scripts")
            self.assertEqual(
                json.loads(body)["scripts"][0]["name"], "库脚本")
            code, body = call(
                "/api/cloud/scripts/" + created["scriptId"])
            self.assertEqual(json.loads(body)["source"], "log('lib')")
            code, body = call("/api/cloud/task", {
                "scriptId": created["scriptId"],
                "deviceId": "dev-lib", "params": {},
                "requires": ["cloud"]})
            lib_task = json.loads(body)
            self.assertTrue(lib_task["ok"])
            self.assertEqual(lib_task["name"], "库脚本")
            self.assertEqual(lib_task["tasks"][0]["scriptVersion"], 1)
            code, body = call("/api/cloud/scripts/update", {
                "scriptId": created["scriptId"],
                "source": "log('lib2')"})
            self.assertEqual(json.loads(body)["version"], 2)
            code, body = call("/api/cloud/scripts/delete", {
                "scriptId": created["scriptId"]})
            self.assertTrue(json.loads(body)["ok"])
            # Dispatch to an offline device: pending queue.
            code, body = call("/api/cloud/task", {
                "name": "离线任务", "source": "log(1)",
                "deviceId": "dev-offline", "params": {},
                "requires": ["cloud"]})
            dispatched = json.loads(body)
            self.assertTrue(dispatched["ok"])
            self.assertEqual(dispatched["tasks"][0]["status"],
                             "pending")
            code, body = call("/api/cloud/task/stop", {
                "taskId": dispatched["taskId"],
                "deviceId": "dev-offline"})
            self.assertEqual(json.loads(body)["tasks"][0]["status"],
                             "stopped")
            code, body = call(
                "/api/cloud/logs?taskId=%s&deviceId=dev-offline"
                % dispatched["taskId"])
            self.assertEqual(json.loads(body)["lines"], [])
            code, body = call("/api/cloud/task", {
                "source": "log(1)", "group": "no-such"})
            self.assertEqual(code, 409)
            # Existing HID panel API still works alongside cloud.
            self.assertTrue(json.loads(call("/api/scan", {})[1])["ok"])
            status = json.loads(call("/api/status")[1])
            self.assertIn("cloud", status)
            self.assertIn("ws", status)
        finally:
            manager.shutdown()
            server.shutdown()
            server.server_close()


if __name__ == "__main__":
    unittest.main()
