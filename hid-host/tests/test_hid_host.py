"""Pure-logic unit tests: no phone, no pyusb, no network server needed
(one loopback WebSocket round-trip is included and skipped if sockets are
unavailable).  Run from the hid-host directory:

    python3 -m unittest discover -s tests -v
"""

import json
import os
import struct
import sys
import threading
import time
import unittest
import unittest.mock

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import aoa_hid
import backend
import channel_report
import commands
import server
import ble_channel
import usb_channel
from aoa_hid import RecordingDevice, TouchContact
from commands import CommandError, CommandExecutor


class TestAoaConstantsAndDescriptors(unittest.TestCase):
    def test_request_codes(self):
        self.assertEqual(aoa_hid.AOA_GET_PROTOCOL, 51)
        self.assertEqual(aoa_hid.AOA_START, 53)
        self.assertEqual(aoa_hid.AOA_REGISTER_HID, 54)
        self.assertEqual(aoa_hid.AOA_UNREGISTER_HID, 55)
        self.assertEqual(aoa_hid.AOA_SET_HID_REPORT_DESC, 56)
        self.assertEqual(aoa_hid.AOA_SEND_HID_EVENT, 57)

    def test_descriptors_nonempty_and_balanced_collections(self):
        for desc in (aoa_hid.KEYBOARD_REPORT_DESCRIPTOR,
                     aoa_hid.MOUSE_REPORT_DESCRIPTOR,
                     aoa_hid.TOUCH_REPORT_DESCRIPTOR):
            self.assertTrue(desc)
            # Collection (0xA1) count must match End Collection (0xC0).
            # (0xC0/0xA1 do not appear as operand bytes in these descriptors
            # except the touch logical-maximum which is <= 10.)
            self.assertEqual(desc.count(0xA1), desc.count(0xC0))

    def test_touch_descriptor_has_digitizer_usage(self):
        desc = aoa_hid.TOUCH_REPORT_DESCRIPTOR
        self.assertEqual(desc[:4], bytes([0x05, 0x0D, 0x09, 0x04]))
        self.assertEqual(aoa_hid.TOUCH_REPORT_SIZE, 61)


class TestReportPacking(unittest.TestCase):
    def test_keyboard_report(self):
        report = aoa_hid.pack_keyboard_report(0x01, [aoa_hid.key_code_for("a")])
        self.assertEqual(report, bytes([0x01, 0, 4, 0, 0, 0, 0, 0]))
        self.assertEqual(aoa_hid.pack_keyboard_report(), bytes(8))

    def test_keyboard_rejects_too_many_keys(self):
        with self.assertRaises(ValueError):
            aoa_hid.pack_keyboard_report(0, [4] * 7)

    def test_mouse_report_little_endian_abs(self):
        report = aoa_hid.pack_mouse_report(0x01, 32767, 0)
        self.assertEqual(report, struct.pack("<BHH", 1, 32767, 0))
        # Out-of-range coordinates clamp instead of wrapping.
        self.assertEqual(aoa_hid.pack_mouse_report(0, 99999, -5),
                         struct.pack("<BHH", 0, 32767, 0))

    def test_touch_report_layout(self):
        report = aoa_hid.pack_touch_report([
            TouchContact(0, 100, 200, tip=True),
            TouchContact(1, 300, 400, tip=True),
        ])
        self.assertEqual(len(report), aoa_hid.TOUCH_REPORT_SIZE)
        self.assertEqual(report[0:6], struct.pack("<BBHH", 0b111, 0, 100, 200))  # tip+in-range+confidence
        self.assertEqual(report[6:12], struct.pack("<BBHH", 0b111, 1, 300, 400))
        self.assertEqual(report[-1], 2)  # contact count

    def test_touch_report_tip_up_and_empty(self):
        report = aoa_hid.pack_touch_report([TouchContact(0, 5, 6, tip=False)])
        self.assertEqual(report[0], 0)
        self.assertEqual(report[-1], 0)
        empty = aoa_hid.empty_touch_report()
        self.assertEqual(len(empty), 61)
        self.assertEqual(empty[-1], 0)
        # Inactive slots carry unique slot ids, never a duplicate of a
        # live contact id (drivers keying by id could cancel a click).
        self.assertEqual([empty[i * 6 + 1] for i in range(10)],
                         list(range(10)))
        self.assertTrue(all(empty[i * 6] == 0 for i in range(10)))
        hover = aoa_hid.pack_touch_report(
            [TouchContact(0, 5, 6, tip=False, in_range=True)])
        self.assertEqual(hover[0], 0b010)  # in-range, tip up
        self.assertEqual(hover[-1], 0)

    def test_touch_report_rejects_duplicates_and_overflow(self):
        with self.assertRaises(ValueError):
            aoa_hid.pack_touch_report([TouchContact(0, 0, 0),
                                       TouchContact(0, 1, 1)])
        with self.assertRaises(ValueError):
            aoa_hid.pack_touch_report(
                [TouchContact(i, 0, 0) for i in range(11)])

    def test_key_names_and_modifiers(self):
        self.assertEqual(aoa_hid.key_code_for("Enter"), 40)
        self.assertEqual(aoa_hid.key_code_for("z"), 29)
        self.assertEqual(aoa_hid.modifier_mask(["ctrl", "shift"]), 0x03)
        with self.assertRaises(ValueError):
            aoa_hid.key_code_for("ctrl")       # modifier, not a key
        with self.assertRaises(ValueError):
            aoa_hid.key_code_for("no-such-key")
        with self.assertRaises(ValueError):
            aoa_hid.modifier_mask(["hyper"])


class TestCoordinatesAndInterpolation(unittest.TestCase):
    def test_pixel_to_abs_endpoints_and_midpoint(self):
        self.assertEqual(commands.pixel_to_abs(0, 1080), 0)
        self.assertEqual(commands.pixel_to_abs(1079, 1080), 32767)
        self.assertAlmostEqual(commands.pixel_to_abs(539.5, 1080), 16384,
                               delta=1)

    def test_pixel_to_abs_clamps(self):
        self.assertEqual(commands.pixel_to_abs(-100, 1080), 0)
        self.assertEqual(commands.pixel_to_abs(99999, 1080), 32767)

    def test_pixel_to_abs_rejects_bad_screen(self):
        with self.assertRaises(CommandError):
            commands.pixel_to_abs(10, 1)
        with self.assertRaises(CommandError):
            commands.pixel_to_abs(10, None)

    def test_swipe_points_endpoints_and_monotonic_time(self):
        pts = commands.generate_swipe_points(0, 100, 200, 300, 160, step_ms=16)
        self.assertEqual(pts[0], (0.0, 100.0, 0))
        self.assertEqual(pts[-1], (200.0, 300.0, 160))
        times = [t for _, _, t in pts]
        self.assertEqual(times, sorted(times))
        xs = [x for x, _, _ in pts]
        self.assertEqual(xs, sorted(xs))

    def test_swipe_zero_duration_and_easing(self):
        self.assertEqual(commands.generate_swipe_points(1, 2, 3, 4, 0),
                         [(1.0, 2.0, 0), (3.0, 4.0, 0)])
        pts = commands.generate_swipe_points(0, 0, 100, 0, 100,
                                             easing="easeInOut")
        self.assertAlmostEqual(pts[len(pts) // 2][0], 50, delta=2)
        with self.assertRaises(CommandError):
            commands.generate_swipe_points(0, 0, 1, 1, 100, easing="bounce")


class TestCommandParsing(unittest.TestCase):
    def test_parse_click_with_defaults(self):
        cmd = commands.parse_command(
            {"id": "c1", "type": "click", "x": 10, "y": 20},
            default_screen_w=1080, default_screen_h=2400)
        self.assertEqual((cmd.id, cmd.type, cmd.x, cmd.y), ("c1", "click", 10, 20))
        self.assertEqual(cmd.screen_w, 1080)
        self.assertEqual(cmd.duration_ms, 80)

    def test_parse_json_string_and_swipe(self):
        cmd = commands.parse_command(json.dumps({
            "id": 2, "type": "swipe", "x1": 1, "y1": 2, "x2": 3, "y2": 4,
            "screenWidth": 100, "screenHeight": 200, "durationMs": 500}))
        self.assertEqual(cmd.duration_ms, 500)

    def test_parse_multi_touch_and_key(self):
        cmd = commands.parse_command({
            "id": "m", "type": "multiTouch", "screenWidth": 100,
            "screenHeight": 100,
            "contacts": [{"id": 0, "path": [{"x": 1, "y": 2}]},
                         {"id": 1, "path": [{"x": 3, "y": 4}, {"x": 5, "y": 6}]}]})
        self.assertEqual(len(cmd.contacts), 2)
        cmd = commands.parse_command({"id": "k", "type": "key", "key": "enter",
                                      "modifiers": ["ctrl"]})
        self.assertEqual(cmd.keys, ["enter"])

    def test_parse_stop_all_needs_no_screen(self):
        cmd = commands.parse_command({"id": "s", "type": "stopAll"})
        self.assertEqual(cmd.type, "stopAll")

    def test_rejects_invalid_commands(self):
        bad = [
            "not json",
            {"type": "click", "x": 1, "y": 2},                       # no id
            {"id": "1", "type": "teleport"},                         # bad type
            {"id": "1", "type": "click", "x": 1},                    # missing y
            # no screen size is NOT invalid: falls back to 1080x2400
            # until a valid hello report recalibrates (see hello tests).
            {"id": "1", "type": "click", "x": "a", "y": 2,
             "screenWidth": 100, "screenHeight": 100},
            {"id": "1", "type": "swipe", "x1": 0, "y1": 0, "x2": 1, "y2": 1,
             "screenWidth": 100, "screenHeight": 100, "durationMs": -5},
            {"id": "1", "type": "key", "key": "no-such-key"},
            {"id": "1", "type": "key", "key": "a", "modifiers": ["hyper"]},
            {"id": "1", "type": "multiTouch", "screenWidth": 100,
             "screenHeight": 100, "contacts": []},
            {"id": "1", "type": "multiTouch", "screenWidth": 100,
             "screenHeight": 100,
             "contacts": [{"id": 0, "path": [{"x": 1, "y": 1}]},
                          {"id": 0, "path": [{"x": 2, "y": 2}]}]},
        ]
        for raw in bad:
            with self.assertRaises(CommandError, msg=repr(raw)):
                commands.parse_command(raw)


class TestExecutorAndStopAll(unittest.TestCase):
    def setUp(self):
        self.device = RecordingDevice()
        self.executor = CommandExecutor(
            self.device, default_screen_w=1080, default_screen_h=2400,
            sleep_fn=lambda s: None)

    def test_click_sends_down_then_up(self):
        cmd = self.executor.parse({"id": "1", "type": "click",
                                   "x": 1079, "y": 0, "durationMs": 10})
        result = self.executor.execute(cmd)
        self.assertEqual(result["xAbs"], 32767)
        kinds = [k for k, _ in self.device.events]
        # hover prime -> down -> up -> empty (no stuck contact)
        self.assertEqual(kinds, ["touch", "touch", "touch", "touch"])
        prime, down, up, empty = [e[1] for e in self.device.events]
        self.assertEqual(prime[0], 0b010)  # in-range, tip up
        self.assertEqual(down[0], 0b111)   # tip+in-range+confidence
        self.assertEqual(up[0], 0)         # tip up, out of range
        self.assertEqual(empty[-1], 0)
        self.assertEqual(down[-1], 1)  # contact count

    def test_key_command_rejected_keyboard_removed(self):
        # HID keyboard interface removed (touch-only enumeration);
        # keys go through the phone-side ime channel instead.
        cmd = self.executor.parse({"id": "1", "type": "key", "key": "a",
                                   "modifiers": ["shift"], "durationMs": 0})
        with self.assertRaises(commands.CommandError):
            self.executor.execute(cmd)
        self.assertEqual(self.device.events, [])

    def test_swipe_and_multi_touch(self):
        cmd = self.executor.parse({"id": "1", "type": "swipe", "x1": 0,
                                   "y1": 0, "x2": 100, "y2": 100,
                                   "durationMs": 32})
        result = self.executor.execute(cmd)
        self.assertGreaterEqual(result["points"], 2)
        self.assertEqual(self.device.events[-1][1][0], 0)  # final tip up

        self.device.events.clear()
        cmd = self.executor.parse({
            "id": "2", "type": "multiTouch", "durationMs": 32,
            "contacts": [{"id": 0, "path": [{"x": 0, "y": 0}, {"x": 100, "y": 0}]},
                         {"id": 1, "path": [{"x": 200, "y": 0}, {"x": 100, "y": 0}]}]})
        result = self.executor.execute(cmd)
        self.assertEqual(result["contacts"], 2)
        first = self.device.events[0][1]
        self.assertEqual(first[-1], 2)  # two contacts down

    def test_stop_all_cancels_queued_generation(self):
        generation = self.executor.state.generation
        info = self.executor.stop_all()
        self.assertEqual(info["generation"], generation + 1)
        self.assertIn(("release_all", None), self.device.events)
        # A command captured before stopAll must not run.
        cmd = self.executor.parse({"id": "old", "type": "click",
                                   "x": 1, "y": 1})
        with self.assertRaises(CommandError):
            self.executor.execute(cmd, generation=generation)
        # But stopAll is not a latch: new commands run normally.
        self.executor.execute(cmd)

    def test_stop_all_interrupts_running_swipe(self):
        # sleep_fn triggers stopAll mid-swipe; executor must abort + lift.
        holder = {}

        def interrupting_sleep(_seconds):
            holder["executor"].stop_all()
        executor = CommandExecutor(self.device, default_screen_w=100,
                                   default_screen_h=100,
                                   sleep_fn=interrupting_sleep)
        holder["executor"] = executor
        cmd = executor.parse({"id": "1", "type": "swipe", "x1": 0, "y1": 0,
                              "x2": 90, "y2": 90, "durationMs": 1000})
        with self.assertRaises(CommandError):
            executor.execute(cmd)
        self.assertEqual(self.device.events[-1][1][0], 0)  # finger lifted


    def test_hello_auto_calibrates_from_phone_report(self):
        executor = CommandExecutor(self.device, sleep_fn=lambda s: None)
        hello = executor.parse({
            "id": "h", "cmd": "hello", "screenWidth": 1080,
            "screenHeight": 2400, "screenReal": True, "densityDpi": 480,
            "statusBarHeight": 80, "navigationBarHeight": 132,
            "rotation": 0})
        result = executor.execute(hello)
        self.assertEqual(result["source"], "phone")
        self.assertEqual((executor.default_screen_w,
                          executor.default_screen_h), (1080, 2400))
        # Bottom-right pixel maps to the logical max on both axes.
        click = executor.parse({"id": "c", "type": "click", "x": 1079,
                                "y": 2399, "durationMs": 0})
        out = executor.execute(click)
        self.assertEqual((out["xAbs"], out["yAbs"]), (32767, 32767))

    def test_hello_legacy_usable_area_adds_bars_back(self):
        executor = CommandExecutor(self.device, sleep_fn=lambda s: None)
        hello = executor.parse({
            "id": "h", "cmd": "hello", "screenWidth": 1080,
            "screenHeight": 2188, "statusBarHeight": 80,
            "navigationBarHeight": 132, "rotation": 0})
        executor.execute(hello)
        self.assertEqual(executor.default_screen_h, 2400)

    def test_hello_rotation_swaps_axes(self):
        executor = CommandExecutor(self.device, sleep_fn=lambda s: None)
        hello = executor.parse({
            "id": "h", "cmd": "hello", "screenWidth": 1080,
            "screenHeight": 2400, "screenReal": True, "rotation": 1})
        executor.execute(hello)
        self.assertEqual((executor.default_screen_w,
                          executor.default_screen_h), (2400, 1080))

    def test_manual_screen_override_wins_over_phone_report(self):
        executor = CommandExecutor(
            self.device, default_screen_w=720, default_screen_h=1600,
            sleep_fn=lambda s: None, manual_screen=True)
        hello = executor.parse({
            "id": "h", "cmd": "hello", "screenWidth": 1080,
            "screenHeight": 2400, "screenReal": True})
        result = executor.execute(hello)
        self.assertEqual(result["source"], "manual")
        self.assertEqual((executor.default_screen_w,
                          executor.default_screen_h), (720, 1600))

    def test_hello_without_report_keeps_defaults(self):
        executor = CommandExecutor(
            self.device, default_screen_w=1080, default_screen_h=2400,
            sleep_fn=lambda s: None)
        hello = executor.parse({"id": "h", "cmd": "hello"})
        executor.execute(hello)
        self.assertEqual((executor.default_screen_w,
                          executor.default_screen_h), (1080, 2400))

    def test_hello_zero_report_no_manual_falls_back(self):
        # Real-device regression: phone geometry read failed, hello
        # reported 0x0 and host without --screen-width rejected init
        # with "screenWidth must be > 1".
        executor = CommandExecutor(self.device, sleep_fn=lambda s: None)
        result = executor.execute(executor.parse({
            "id": "h", "cmd": "hello", "screenWidth": 0,
            "screenHeight": 0, "screenReal": True}))
        self.assertEqual(result["source"], "default")
        self.assertEqual((executor.default_screen_w,
                          executor.default_screen_h), (1080, 2400))
        click = executor.parse({"id": "c", "type": "click", "x": 540,
                                "y": 1200, "durationMs": 0})
        out = executor.execute(click)
        self.assertAlmostEqual(out["xAbs"], 16384, delta=16)

    def test_hello_no_report_no_manual_falls_back(self):
        executor = CommandExecutor(self.device, sleep_fn=lambda s: None)
        result = executor.execute(
            executor.parse({"id": "h", "cmd": "hello"}))
        self.assertEqual(result["source"], "default")
        self.assertEqual((result["screenWidth"], result["screenHeight"]),
                         (1080, 2400))

    def test_hello_zero_report_manual_override_kept(self):
        executor = CommandExecutor(
            self.device, default_screen_w=720, default_screen_h=1600,
            sleep_fn=lambda s: None, manual_screen=True)
        result = executor.execute(executor.parse({
            "id": "h", "cmd": "hello", "screenWidth": 0,
            "screenHeight": 0, "screenReal": True}))
        self.assertEqual(result["source"], "manual")
        self.assertEqual((executor.default_screen_w,
                          executor.default_screen_h), (720, 1600))

    def test_valid_report_after_fallback_recalibrates(self):
        executor = CommandExecutor(self.device, sleep_fn=lambda s: None)
        executor.execute(executor.parse({
            "id": "h1", "cmd": "hello", "screenWidth": 0,
            "screenHeight": 0}))
        result = executor.execute(executor.parse({
            "id": "h2", "cmd": "hello", "screenWidth": 1440,
            "screenHeight": 3200, "screenReal": True}))
        self.assertEqual(result["source"], "phone")
        self.assertEqual((executor.default_screen_w,
                          executor.default_screen_h), (1440, 3200))

    def test_different_resolution_click_mapping(self):
        executor = CommandExecutor(self.device, sleep_fn=lambda s: None)
        executor.execute(executor.parse({
            "id": "h", "cmd": "hello", "screenWidth": 1440,
            "screenHeight": 3200, "screenReal": True, "densityDpi": 560}))
        click = executor.parse({"id": "c", "type": "click", "x": 720,
                                "y": 1600, "durationMs": 0})
        out = executor.execute(click)
        self.assertAlmostEqual(out["xAbs"], 16384, delta=16)
        self.assertAlmostEqual(out["yAbs"], 16384, delta=16)


    def test_set_offset_shifts_click(self):
        executor = CommandExecutor(
            self.device, default_screen_w=1080, default_screen_h=2400,
            sleep_fn=lambda s: None)
        executor.execute(executor.parse(
            {"id": "o", "cmd": "setOffset", "offsetX": 10, "offsetY": -20}))
        click = executor.parse({"id": "c", "type": "click", "x": 100,
                                "y": 100, "durationMs": 0})
        out = executor.execute(click)
        self.assertEqual(out["xAbs"], commands.pixel_to_abs(110, 1080))
        self.assertEqual(out["yAbs"], commands.pixel_to_abs(80, 2400))

    def test_hello_carries_offset(self):
        executor = CommandExecutor(self.device, sleep_fn=lambda s: None)
        result = executor.execute(executor.parse({
            "id": "h", "cmd": "hello", "screenWidth": 1080,
            "screenHeight": 2400, "screenReal": True,
            "offsetX": 5, "offsetY": 7}))
        self.assertEqual((result["offsetX"], result["offsetY"]), (5, 7))
        self.assertEqual((executor.offset_x, executor.offset_y), (5, 7))

    def test_ack_shape(self):
        self.assertEqual(commands.make_ack("1", True),
                         {"id": "1", "ok": True})
        self.assertEqual(commands.make_ack("1", False, error="x"),
                         {"id": "1", "ok": False, "error": "x"})


class TestWebSocketCodec(unittest.TestCase):
    def test_accept_key_rfc6455_example(self):
        # Example from RFC 6455 section 1.3.
        self.assertEqual(
            server.websocket_accept_key("dGhlIHNhbXBsZSBub25jZQ=="),
            "s3pPLMBiTxaQ9kYGzzhZRbK+xOo=")

    def test_frame_roundtrip_unmasked_and_masked(self):
        for payload in (b"hi", b"x" * 200, b"y" * 70000):
            for mask in (None, b"\x01\x02\x03\x04"):
                frame = server.encode_frame(payload, opcode=1, mask_key=mask)
                fin, opcode, masked, length, header_len = \
                    server.decode_frame_header(frame)
                self.assertTrue(fin)
                self.assertEqual(opcode, 1)
                self.assertEqual(masked, mask is not None)
                self.assertEqual(length, len(payload))
                body = frame[header_len:header_len + length]
                if masked:
                    body = server.unmask_payload(
                        body, frame[header_len - 4:header_len])
                self.assertEqual(body, payload)

    def test_incomplete_header_returns_none(self):
        self.assertIsNone(server.decode_frame_header(b"\x81"))
        self.assertIsNone(server.decode_frame_header(b"\x81\xfe\x01"))


class TestLoopbackServer(unittest.TestCase):
    """End-to-end over loopback with a recording device (no phone)."""

    def test_click_ack_and_bad_token_rejected(self):
        import cli  # local import: cli imports server/commands
        device = RecordingDevice()
        executor = CommandExecutor(device, default_screen_w=1080,
                                   default_screen_h=2400,
                                   sleep_fn=lambda s: None)
        srv = server.serve("127.0.0.1", 0, executor, token="secret",
                           heartbeat_interval=3600)
        port = srv.server_address[1]
        thread = threading.Thread(target=srv.serve_forever, daemon=True)
        thread.start()
        try:
            with self.assertRaises(Exception):
                cli.WsClient("127.0.0.1", port, token="wrong", timeout=5)
            client = cli.WsClient("127.0.0.1", port, token="secret", timeout=5)
            try:
                client.send_json({"id": "a", "type": "click", "x": 10,
                                  "y": 20, "durationMs": 0})
                ack = client.recv_json()
                self.assertEqual(ack["id"], "a")
                self.assertTrue(ack["ok"])
                client.send_json({"id": "b", "type": "nope"})
                ack = client.recv_json()
                self.assertFalse(ack["ok"])
                client.send_json({"id": "c", "type": "stopAll"})
                ack = client.recv_json()
                self.assertTrue(ack["ok"])
            finally:
                client.close()
        finally:
            srv.shutdown()
            srv.server_close()



class TestBindSecurity(unittest.TestCase):
    def test_loopback_detection(self):
        for host in ("127.0.0.1", "127.5.0.9", "::1", "localhost"):
            self.assertTrue(server.is_loopback_host(host), host)
        for host in ("0.0.0.0", "::", "192.168.1.10", "", "example.com"):
            self.assertFalse(server.is_loopback_host(host), host)

    def test_non_loopback_requires_token_and_tls(self):
        ctx = object()  # any non-None context stands in for TLS here
        with self.assertRaises(ValueError):
            server.validate_bind_security("0.0.0.0", None, ctx)
        with self.assertRaises(ValueError):
            server.validate_bind_security("0.0.0.0", "s3cret", None)
        server.validate_bind_security("0.0.0.0", "s3cret", ctx)
        server.validate_bind_security("127.0.0.1", None, None)
        server.validate_bind_security("0.0.0.0", None, None,
                                      allow_insecure=True)

    def test_serve_refuses_insecure_non_loopback(self):
        executor = CommandExecutor(RecordingDevice(),
                                   sleep_fn=lambda s: None)
        with self.assertRaises(ValueError):
            server.serve("0.0.0.0", 0, executor)

    def test_tls_context_requires_both_files(self):
        with self.assertRaises(ValueError):
            server.make_server_ssl_context("cert.pem", "")
        with self.assertRaises((OSError, Exception)):
            server.make_server_ssl_context("/nonexistent/cert.pem",
                                           "/nonexistent/key.pem")

    def test_android_token_header_accepted(self):
        handler = object.__new__(server._Handler)
        handler.server = type("S", (), {"token": "s3cret"})()
        self.assertTrue(handler._authorized(
            "GET / HTTP/1.1", {"x-hid-token": "s3cret"}))
        self.assertTrue(handler._authorized(
            "GET / HTTP/1.1", {"x-auth-token": "s3cret"}))
        self.assertFalse(handler._authorized(
            "GET / HTTP/1.1", {"x-hid-token": "wrong"}))


class _FakeBulkChannel:
    """In-memory NDJSON channel; serves preset chunks then EOF."""

    def __init__(self, chunks):
        self._chunks = list(chunks)
        self.written = bytearray()
        self.closed = False

    def read(self, size):
        return self._chunks.pop(0) if self._chunks else b""

    def write(self, data):
        self.written += data

    def close(self):
        self.closed = True


class TestUsbChannel(unittest.TestCase):
    def _executor(self):
        device = RecordingDevice()
        return device, CommandExecutor(device, sleep_fn=lambda s: None)

    def test_accessory_identity_matches_android(self):
        # UsbHidTransport.ACCESSORY_MANUFACTURER / ACCESSORY_MODEL
        self.assertEqual(aoa_hid.ACCESSORY_MANUFACTURER, "hid-host")
        self.assertEqual(aoa_hid.ACCESSORY_MODEL, "aoa-hid")

    def test_ndjson_decoder_split_and_coalesced(self):
        decoder = usb_channel.NdjsonDecoder()
        self.assertEqual(decoder.feed(b'{"id":1'), [])
        self.assertEqual(
            decoder.feed(b',"ok":true}\r\n{"id":2}\n\n'),
            ['{"id":1,"ok":true}', '{"id":2}'])

    def test_ndjson_decoder_rejects_unbounded_line(self):
        decoder = usb_channel.NdjsonDecoder(max_line_bytes=8)
        with self.assertRaises(ValueError):
            decoder.feed(b"123456789")

    def test_serve_usb_channel_round_trip_and_stop_all_on_eof(self):
        device, executor = self._executor()
        payload = b"".join(usb_channel.encode_message(cmd) for cmd in (
            {"id": 1, "cmd": "hello", "screenWidth": 1080,
             "screenHeight": 2400},
            {"id": 2, "cmd": "click", "x": 500, "y": 800},
            {"id": 3, "cmd": "key", "modifier": "", "key": "home"},
        ))
        # Split mid-line: bulk chunking must not matter.
        channel = _FakeBulkChannel([payload[:17], payload[17:]])
        handled = usb_channel.serve_usb_channel(channel, executor)
        self.assertEqual(handled, 3)
        acks = [json.loads(line) for line in
                channel.written.decode().splitlines()]
        self.assertEqual([ack["id"] for ack in acks], [1, 2, 3])
        self.assertTrue(acks[0]["ok"] and acks[1]["ok"])
        self.assertFalse(acks[2]["ok"])  # key: keyboard interface removed
        kinds = [kind for kind, _ in device.events]
        self.assertIn("touch", kinds)
        self.assertNotIn("keyboard", kinds)
        # EOF must release everything (cable-pulled safety).
        self.assertEqual(kinds[-1], "release_all")

    def test_bad_line_gets_error_ack_and_channel_continues(self):
        device, executor = self._executor()
        channel = _FakeBulkChannel([
            b"not json\n",
            usb_channel.encode_message({"id": 9, "cmd": "ping"}),
            usb_channel.encode_message({"id": 10, "cmd": "nope"}),
        ])
        handled = usb_channel.serve_usb_channel(channel, executor)
        self.assertEqual(handled, 3)
        acks = [json.loads(line) for line in
                channel.written.decode().splitlines()]
        self.assertFalse(acks[0]["ok"])
        self.assertEqual(acks[1], {"id": 9, "ok": True,
                                   "result": {"pong": True}})
        self.assertFalse(acks[2]["ok"])
        self.assertIn("unknown command", acks[2]["error"])


class _FakeUsbDev:
    """pyusb-shaped fake for BulkChannel / open_bulk_channel tests."""

    def __init__(self, reads=(), interfaces=()):
        self._reads = list(reads)
        self._interfaces = list(interfaces)
        self.claimed = []
        self.writes = []

    def read(self, ep, size, timeout=None):
        item = self._reads.pop(0)
        if isinstance(item, Exception):
            raise item
        return item

    def write(self, ep, data, timeout=None):
        self.writes.append((ep, bytes(data), timeout))
        return len(data)

    def get_active_configuration(self):
        return self._interfaces

    def is_kernel_driver_active(self, number):
        return False


class _FakeEndpoint:
    def __init__(self, address):
        self.bEndpointAddress = address
        self.bmAttributes = 2  # bulk


class _FakeInterface:
    def __init__(self, number, addresses):
        self.bInterfaceNumber = number
        self._eps = [_FakeEndpoint(a) for a in addresses]

    def __iter__(self):
        return iter(self._eps)


class TestBulkChannelPolling(unittest.TestCase):
    """Regression: panel bulk poll timeout must not close/reopen the
    channel (claim/release churn broke phone openAccessory, hello
    never arrived, settings page stuck on 连接中)."""

    def test_read_timeout_exception_is_timeout_not_eof(self):
        err = OSError(110, "Operation timed out")
        dev = _FakeUsbDev(reads=[err])
        channel = aoa_hid.BulkChannel(dev, 0x81, 0x01, 0, timeout_ms=500)
        with self.assertRaises(TimeoutError):
            channel.read(4096)

    def test_read_empty_poll_is_timeout_not_eof(self):
        dev = _FakeUsbDev(reads=[b""])
        channel = aoa_hid.BulkChannel(dev, 0x81, 0x01, 0, timeout_ms=500)
        with self.assertRaises(TimeoutError):
            channel.read(4096)

    def test_read_real_error_is_aoa_error(self):
        dev = _FakeUsbDev(reads=[OSError(19, "No such device")])
        channel = aoa_hid.BulkChannel(dev, 0x81, 0x01, 0, timeout_ms=500)
        with self.assertRaises(aoa_hid.AoaError):
            channel.read(4096)

    def test_open_bulk_prefers_accessory_interface_over_adb(self):
        # ADB interface listed first (0x82/0x02): must not claim it.
        dev = _FakeUsbDev(interfaces=[
            _FakeInterface(0, [0x82, 0x02]),
            _FakeInterface(1, [0x81, 0x01]),
        ])
        claimed = []
        fake_util = unittest.mock.Mock()
        fake_util.ENDPOINT_IN = 0x80
        fake_util.ENDPOINT_OUT = 0x00
        fake_util.ENDPOINT_TYPE_BULK = 2
        fake_util.endpoint_direction = lambda a: a & 0x80
        fake_util.endpoint_type = lambda a: a & 0x03
        fake_util.claim_interface = (
            lambda d, n: claimed.append(n))
        with unittest.mock.patch.object(
                aoa_hid, "_import_pyusb",
                return_value=(None, fake_util)):
            channel = aoa_hid.AoaDevice(dev).open_bulk_channel(
                timeout_ms=500)
        self.assertEqual(claimed, [1])
        self.assertEqual(channel._ep_in, 0x81)
        self.assertEqual(channel._ep_out, 0x01)


class TestBackendPanel(unittest.TestCase):
    def _manager(self):
        return backend.DeviceManager(dry_run=True, screen_w=1080,
                                     screen_h=2400)

    def test_scan_activate_inject_reset_flow(self):
        manager = self._manager()
        self.assertEqual(manager.status()["state"], "idle")
        with self.assertRaises(backend.BackendError):
            manager.inject({"type": "click", "x": 1, "y": 2})
        scanned = manager.scan()
        self.assertTrue(scanned["devices"][0]["accessory"])
        # Activation without explicit confirm is refused (ADB-drop guard).
        with self.assertRaises(backend.BackendError):
            manager.activate()
        self.assertEqual(manager.activate(confirm=True)["state"], "active")
        ack = manager.inject({"type": "click", "x": 540, "y": 1200})
        self.assertTrue(ack["ok"])
        with self.assertRaises(backend.BackendError):
            manager.inject({"type": "key", "key": "home"})
        with self.assertRaises(backend.BackendError):
            manager.inject({"type": "nope"})
        reset = manager.reset()
        self.assertEqual(reset["state"], "scanned")
        with self.assertRaises(backend.BackendError):
            manager.inject({"type": "stopAll"})

    def test_http_panel_and_api_round_trip(self):
        import urllib.request
        server, _manager = backend.serve_backend(
            "127.0.0.1", 0, dry_run=True, screen_w=1080, screen_h=2400)
        port = server.server_address[1]
        thread = threading.Thread(target=server.serve_forever, daemon=True)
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
            status, page = call("/")
            self.assertEqual(status, 200)
            self.assertIn("主控后台", page)
            self.assertEqual(json.loads(call("/api/scan", {})[1])["ok"], True)
            code, body = call("/api/activate", {})
            self.assertEqual(code, 409)  # confirm required
            code, body = call("/api/activate", {"confirm": True})
            self.assertEqual(json.loads(body)["state"], "active")
            code, body = call("/api/inject", {"command": {
                "type": "swipe", "x1": 540, "y1": 1800,
                "x2": 540, "y2": 600, "durationMs": 50}})
            self.assertTrue(json.loads(body)["ok"])
            code, body = call("/api/reset", {})
            self.assertEqual(json.loads(body)["state"], "scanned")
            code, body = call("/api/logs?limit=50")
            events = [e["event"] for e in json.loads(body)["logs"]]
            self.assertIn("scan", events)
            self.assertIn("activate", events)
            self.assertIn("inject", events)
            self.assertIn("reset", events)
        finally:
            server.shutdown()
            server.server_close()


    def test_status_modes_and_log_ring(self):
        manager = self._manager()
        scanned = manager.scan()
        dev = scanned["devices"][0]
        self.assertEqual(dev["mode"], "accessory")
        self.assertTrue(dev["adbInterface"])  # dry-run pid 2d01
        self.assertFalse(dev["hidRegistered"])
        manager.activate(confirm=True)
        status = manager.status()
        self.assertEqual(status["modes"]["usb"], "accessory")
        self.assertEqual(status["modes"]["hid"], "registered")
        self.assertEqual(status["modes"]["adb"], "accessory+adb")
        self.assertIn("built-in", status["modes"]["ws"])
        self.assertTrue(status["devices"][0]["hidRegistered"])
        manager.inject({"type": "click", "x": 1, "y": 2})
        logs = manager.logs(limit=2)["logs"]
        self.assertEqual(len(logs), 2)
        self.assertEqual(logs[-1]["event"], "inject")
        self.assertEqual(manager.logs(limit=0)["logs"], [])


    def test_connection_duration_and_disconnect_visibility(self):
        manager = self._manager()
        conn = manager.status()["connection"]
        self.assertFalse(conn["connected"])
        self.assertIsNone(conn["durationSeconds"])
        self.assertIsNone(conn["lastDisconnect"])
        manager.scan()
        manager.activate(confirm=True)
        conn = manager.status()["connection"]
        self.assertTrue(conn["connected"])
        self.assertIsNotNone(conn["connectedSince"])
        self.assertGreaterEqual(conn["durationSeconds"], 0)
        # Reset records the drop with reason + session duration, in
        # status and in the log ring.
        manager.reset()
        conn = manager.status()["connection"]
        self.assertFalse(conn["connected"])
        self.assertEqual(conn["disconnectCount"], 1)
        self.assertEqual(conn["lastDisconnect"]["reason"], "reset")
        self.assertGreaterEqual(
            conn["lastDisconnect"]["durationSeconds"], 0)
        events = [e["event"] for e in manager.logs(limit=50)["logs"]]
        self.assertIn("disconnect", events)

    def test_channels_usb_network_ble_visibility(self):
        manager = self._manager()
        channels = manager.status()["channels"]
        self.assertEqual(set(channels), {"usb", "network", "ble"})
        # Never-reported channels are honest, not fake-connected.
        self.assertFalse(channels["network"]["reported"])
        self.assertFalse(channels["network"]["connected"])
        manager.scan()
        manager.activate(confirm=True)
        self.assertTrue(manager.status()["channels"]["usb"]["connected"])
        manager.report_channel("network", "connected", peer="172.16.0.5:9")
        manager.report_channel("ble", "connected", peer="autojs-hid-ble")
        channels = manager.status()["channels"]
        for name in ("network", "ble"):
            self.assertTrue(channels[name]["connected"], name)
            self.assertIsNotNone(channels[name]["connectedSince"], name)
            self.assertGreaterEqual(channels[name]["durationSeconds"], 0)
            self.assertIsNotNone(channels[name]["heartbeatAgeSeconds"])
        manager.report_channel("ble", "inject-failed", reason="gatt write")
        self.assertTrue(manager.status()["channels"]["ble"]["connected"])
        manager.report_channel("network", "disconnected",
                               reason="ws client closed")
        net = manager.status()["channels"]["network"]
        self.assertFalse(net["connected"])
        self.assertEqual(net["disconnectCount"], 1)
        self.assertEqual(net["lastDisconnect"]["reason"],
                         "ws client closed")
        events = [e["event"] for e in manager.logs(limit=50)["logs"]]
        for event in ("channel-connected", "channel-disconnect",
                      "channel-inject-failed"):
            self.assertIn(event, events)
        with self.assertRaises(backend.BackendError):
            manager.report_channel("wifi", "connected")
        with self.assertRaises(backend.BackendError):
            manager.report_channel("ble", "exploded")

    def test_channel_heartbeat_timeout_marks_drop(self):
        manager = self._manager()
        manager.report_channel("network", "connected", peer="phone")
        # Backdate the last heartbeat past the timeout: next status
        # read must surface a heartbeat-timeout disconnect, logged.
        manager._channels["network"]["last_seen_at"] -= (
            manager.heartbeat_timeout + 5)
        net = manager.status()["channels"]["network"]
        self.assertFalse(net["connected"])
        self.assertIn("heartbeat timeout",
                      net["lastDisconnect"]["reason"])
        self.assertEqual(net["disconnectCount"], 1)
        # A fresh heartbeat reconnects (reporter restart path).
        manager.report_channel("network", "heartbeat", peer="phone")
        self.assertTrue(manager.status()["channels"]["network"]
                        ["connected"])

    def test_backend_reporter_round_trip(self):
        server, manager = backend.serve_backend(
            "127.0.0.1", 0, dry_run=True, screen_w=1080, screen_h=2400)
        port = server.server_address[1]
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            reporter = channel_report.make_reporter(
                "http://127.0.0.1:%d" % port, "ble", peer="autojs-hid-ble")
            reporter.connected()
            ble = manager.status()["channels"]["ble"]
            self.assertTrue(ble["connected"])
            self.assertEqual(ble["peer"], "autojs-hid-ble")
            reporter.disconnected("gatt link lost")
            reporter.close()
            ble = manager.status()["channels"]["ble"]
            self.assertFalse(ble["connected"])
            self.assertEqual(ble["lastDisconnect"]["reason"],
                             "gatt link lost")
            # Reporter to a dead panel never raises.
            dead = channel_report.make_reporter(
                "http://127.0.0.1:1", "network")
            dead.connected()
            dead.close()
            self.assertIsNone(channel_report.make_reporter(None, "usb"))
        finally:
            server.shutdown()
            server.server_close()

    def test_inject_transport_failure_marks_disconnect(self):
        manager = self._manager()
        manager.scan()
        manager.activate(confirm=True)

        def boom(cmd, generation=None):
            raise OSError("usb write failed")
        manager._executor.execute = boom
        with self.assertRaises(backend.BackendError):
            manager.inject({"type": "click", "x": 1, "y": 2})
        conn = manager.status()["connection"]
        self.assertFalse(conn["connected"])
        self.assertIn("inject transport failure",
                      conn["lastDisconnect"]["reason"])
        self.assertNotEqual(manager.status()["state"], "active")


class TestBackendPanelUpgrade(unittest.TestCase):
    """Overview/calibration/logs/convenience inject (panel upgrade)."""

    def _manager(self):
        return backend.DeviceManager(dry_run=True, screen_w=1080,
                                     screen_h=2400)

    def _active(self):
        manager = self._manager()
        manager.scan()
        manager.activate(confirm=True)
        return manager

    def test_status_overview_and_screen_source(self):
        manager = self._active()
        status = manager.status()
        self.assertEqual(status["overview"]["deviceCount"], 1)
        self.assertEqual(status["overview"]["usbOnline"], 1)
        self.assertGreaterEqual(status["overview"]["channelsOnline"], 1)
        self.assertEqual(status["screen"]["width"], 1080)
        self.assertEqual(status["screen"]["source"], "manual")
        self.assertEqual(status["screen"]["offsetX"], 0)
        self.assertTrue(manager.health()["ok"])

    def test_logs_incremental_since_and_clear(self):
        manager = self._active()
        first = manager.logs(limit=50)
        seqs = [e["seq"] for e in first["logs"]]
        self.assertEqual(seqs, sorted(seqs))
        manager.inject({"type": "click", "x": 1, "y": 2})
        newer = manager.logs(limit=50, since=first["nextSeq"])
        events = [e["event"] for e in newer["logs"]
                  if e["event"] != "usb-channel-open"]
        self.assertEqual(events, ["inject"])
        self.assertGreater(newer["nextSeq"], first["nextSeq"])
        cleared = manager.clear_logs()
        self.assertGreater(cleared["cleared"], 0)
        events = [e["event"] for e in manager.logs(limit=50)["logs"]]
        self.assertEqual(events, ["logs-cleared"])

    def test_set_offset_validation_and_live_apply(self):
        manager = self._manager()
        stored = manager.set_offset(3, -4)
        self.assertFalse(stored["appliedLive"])
        manager.scan()
        manager.activate(confirm=True)
        self.assertEqual(manager._executor.offset_x, 3)
        live = manager.set_offset(0, 0)
        self.assertTrue(live["appliedLive"])
        self.assertEqual(manager.status()["screen"]["offsetY"], 0)
        with self.assertRaises(backend.BackendError):
            manager.set_offset(9999, 0)
        with self.assertRaises(backend.BackendError):
            manager.set_offset("x", 0)

    def test_convenience_inject_home_back_text_paste(self):
        manager = self._active()
        # openNotification is a touch swipe, still works.  Key-based
        # conveniences (home/back/recents/paste/text) now error clearly:
        # HID keyboard interface removed, keys go via phone ime channel.
        self.assertTrue(manager.inject(
            {"type": "openNotification"})["ok"])
        for command in ({"type": "home"}, {"type": "back"},
                        {"type": "recents"}, {"type": "paste"},
                        {"type": "text", "text": "Hi 1"}):
            with self.assertRaises(backend.BackendError, msg=str(command)):
                manager.inject(command)
        with self.assertRaises(backend.BackendError):
            manager.inject({"type": "text", "text": "哈哈哈"})
        with self.assertRaises(backend.BackendError):
            manager.inject({"type": "text", "text": ""})
        with self.assertRaises(backend.BackendError):
            manager.inject("click")

    def test_five_point_test_points_and_validation(self):
        manager = self._active()
        result = manager.five_point_test(hold_ms=200)
        self.assertEqual(len(result["points"]), 5)
        self.assertEqual(result["points"][2], {"x": 540, "y": 1200,
                                               "ok": True})
        with self.assertRaises(backend.BackendError):
            manager.five_point_test(hold_ms=10)

    def test_external_serve_usb_is_banner_not_page_disable(self):
        # Panel has the USB channel built in now; a legacy serve-usb
        # reporting in is surfaced, but does not disable the page.
        manager = backend.DeviceManager(dry_run=False, screen_w=1080,
                                        screen_h=2400)
        manager.report_channel("usb", "connected", peer="aoa-bulk")
        self.assertTrue(manager.status()["overview"]["usbExternal"])
        with self.assertRaises(backend.BackendError) as ctx:
            manager.inject({"type": "click", "x": 1, "y": 2})
        self.assertIn("activate", str(ctx.exception))
        manager.report_channel("usb", "disconnected",
                               reason="serve-usb stopped")
        self.assertFalse(manager.status()["overview"]["usbExternal"])

    def test_channel_calibration_report_surfaces_in_status(self):
        manager = self._manager()
        manager.report_channel(
            "network", "connected", peer="phone",
            calibration={"screenWidth": 1080, "screenHeight": 2400,
                         "source": "phone", "offsetX": 1, "offsetY": 2})
        status = manager.status()
        self.assertEqual(
            status["channels"]["network"]["calibration"]["source"],
            "phone")
        self.assertEqual(status["screen"]["source"], "phone")

    def test_http_new_routes(self):
        import urllib.request
        server, _manager = backend.serve_backend(
            "127.0.0.1", 0, dry_run=True, screen_w=1080, screen_h=2400)
        port = server.server_address[1]
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            def call(path, payload=None):
                data = None if payload is None else json.dumps(
                    payload).encode()
                req = urllib.request.Request(
                    "http://127.0.0.1:%d%s" % (port, path), data=data,
                    headers={"Content-Type": "application/json"})
                try:
                    with urllib.request.urlopen(req, timeout=10) as resp:
                        return resp.status, resp.read().decode()
                except urllib.error.HTTPError as exc:
                    return exc.code, exc.read().decode()
            code, page = call("/")
            self.assertEqual(code, 200)
            for marker in ("坐标校准", "五点落点测试", "跟随最新",
                           "手动操作"):
                self.assertIn(marker, page)
            self.assertNotIn("http://cdn", page)
            self.assertNotIn("https://cdn", page)
            self.assertTrue(json.loads(call("/api/health")[1])["ok"])
            call("/api/scan", {})
            call("/api/activate", {"confirm": True})
            code, body = call("/api/offset",
                              {"offsetX": 2, "offsetY": -3})
            self.assertTrue(json.loads(body)["appliedLive"])
            code, body = call("/api/inject",
                              {"command": {"type": "home"}})
            self.assertFalse(json.loads(body)["ok"])  # keyboard removed
            code, body = call("/api/calibrate/five-point",
                              {"holdMs": 200})
            self.assertEqual(len(json.loads(body)["points"]), 5)
            logs = json.loads(call("/api/logs?limit=5&since=0")[1])
            self.assertIn("nextSeq", logs)
            code, body = call("/api/logs/clear", {})
            self.assertTrue(json.loads(body)["ok"])
            code, _body = call("/api/nope", {})
            self.assertEqual(code, 404)
        finally:
            server.shutdown()
            server.server_close()


class TestBleChannel(unittest.TestCase):
    def _session(self):
        device = RecordingDevice()
        executor = CommandExecutor(device, sleep_fn=lambda s: None)
        packets = []
        session = ble_channel.BleSession(executor, packets.append)
        return device, session, packets

    def test_nus_uuids_match_android(self):
        # BleHidProtocol in modules/feature-hid/.../BleHidTransport.kt
        self.assertEqual(ble_channel.SERVICE_UUID,
                         "6e400001-b5a3-f393-e0a9-e50e24dcca9e")
        self.assertEqual(ble_channel.RX_UUID,
                         "6e400002-b5a3-f393-e0a9-e50e24dcca9e")
        self.assertEqual(ble_channel.TX_UUID,
                         "6e400003-b5a3-f393-e0a9-e50e24dcca9e")
        self.assertEqual(ble_channel.DEFAULT_DEVICE_NAME, "autojs-hid-ble")

    def test_chunk_bytes_floor_and_reassembly(self):
        data = bytes(range(45))
        packets = ble_channel.chunk_bytes(data, 20)
        self.assertEqual([len(p) for p in packets], [20, 20, 5])
        self.assertEqual([len(p) for p in ble_channel.chunk_bytes(data, 1)],
                         [20, 20, 5])
        self.assertEqual(b"".join(packets), data)

    def test_session_round_trip_chunked_and_stop_all_on_close(self):
        device, session, packets = self._session()
        payload = b"".join(usb_channel.encode_message(cmd) for cmd in (
            {"id": 1, "cmd": "hello", "screenWidth": 1080,
             "screenHeight": 2400},
            {"id": 2, "cmd": "click", "x": 500, "y": 800},
            {"id": 3, "cmd": "key", "modifier": "", "key": "home"},
        ))
        # GATT writes arrive in 20-byte packets, split mid-line.
        for packet in ble_channel.chunk_bytes(payload, 20):
            session.feed_write(packet)
        self.assertEqual(session.handled, 3)
        self.assertTrue(all(len(p) <= 20 for p in packets))
        acks = [json.loads(line) for line in
                b"".join(packets).decode().splitlines()]
        self.assertEqual([ack["id"] for ack in acks], [1, 2, 3])
        self.assertTrue(acks[0]["ok"] and acks[1]["ok"])
        self.assertFalse(acks[2]["ok"])  # key: keyboard interface removed
        kinds = [kind for kind, _ in device.events]
        self.assertIn("touch", kinds)
        self.assertNotIn("keyboard", kinds)
        # Link drop must release everything, exactly once.
        session.close()
        session.close()
        kinds = [kind for kind, _ in device.events]
        self.assertEqual(kinds[-1], "release_all")
        self.assertEqual(kinds.count("release_all"), 1)
        # Writes after close are ignored, never queued.
        self.assertEqual(session.feed_write(
            usb_channel.encode_message({"id": 4, "cmd": "ping"})), 0)

    def test_bad_line_gets_error_ack_and_session_continues(self):
        device, session, packets = self._session()
        session.feed_write(b"not json\n")
        for packet in ble_channel.chunk_bytes(
                usb_channel.encode_message({"id": 9, "cmd": "ping"}), 20):
            session.feed_write(packet)
        acks = [json.loads(line) for line in
                b"".join(packets).decode().splitlines()]
        self.assertFalse(acks[0]["ok"])
        self.assertEqual(acks[1], {"id": 9, "ok": True,
                                   "result": {"pong": True}})

    def test_serve_ble_without_bless_is_readable_error(self):
        # bless is optional; when absent the error must say how to fix
        # it instead of raising an import traceback.  When present we
        # cannot start a real GATT server in a unit test, so skip.
        try:
            import bless  # noqa: F401
        except ImportError:
            pass
        else:
            self.skipTest("bless installed; real GATT server not started")
        executor = CommandExecutor(RecordingDevice(),
                                   sleep_fn=lambda s: None)
        with self.assertRaises(RuntimeError) as ctx:
            ble_channel.serve_ble(executor)
        self.assertIn("pip install bless", str(ctx.exception))


if __name__ == "__main__":
    unittest.main()


class TestBackendRowActionsAndSelection(unittest.TestCase):
    """Row activate/register/reset + checked-device target (biao:
    设备列表后面直接点击激活/注册，勾选设备再操作)."""

    def _manager_with(self, devices, dry_run=False):
        manager = backend.DeviceManager(dry_run=dry_run, screen_w=1080,
                                        screen_h=2400)
        manager._devices = devices
        manager._scanned = True
        manager._state = "scanned"
        return manager

    _PHONE = {"vid": "339b", "pid": "107d", "accessory": False,
              "manufacturer": "HONOR", "product": "RMO-AN00",
              "serial": "S1", "deviceClass": "00",
              "interfaceClasses": ["ff", "06"]}
    _ACCESSORY = {"vid": "18d1", "pid": "2d01", "accessory": True,
                  "manufacturer": "Google", "product": "Android",
                  "serial": "S1", "deviceClass": "00",
                  "interfaceClasses": ["ff"]}
    _HUB = {"vid": "05e3", "pid": "0610", "accessory": False,
            "manufacturer": "Genesys", "product": "USB Hub",
            "serial": None, "deviceClass": "09",
            "interfaceClasses": ["09"]}

    def test_row_actions_by_kind(self):
        manager = self._manager_with(
            [dict(self._PHONE), dict(self._ACCESSORY), dict(self._HUB)])
        status = manager.status()
        rows = {r["vid"]: r for r in status["devices"]}
        self.assertNotIn("05e3", rows)  # hub folded out of main list
        rows.update({r["vid"]: r for r in status["otherDevices"]})
        self.assertEqual(status["otherCount"], 1)
        self.assertEqual(status["overview"]["deviceCount"], 2)
        self.assertEqual(status["overview"]["otherCount"], 1)
        phone = rows["339b"]
        self.assertEqual(phone["kind"], "phone")
        self.assertEqual(phone["id"], "339b:107d:S1::")
        self.assertEqual(phone["action"]["type"], "activate")
        self.assertTrue(phone["action"]["enabled"])
        self.assertTrue(phone["activatable"])
        acc = rows["18d1"]
        self.assertEqual(acc["kind"], "accessory")
        self.assertEqual(acc["action"]["type"], "register")
        self.assertTrue(acc["action"]["enabled"])
        hub = rows["05e3"]
        self.assertEqual(hub["kind"], "other")
        self.assertEqual(hub["action"]["type"], "none")
        self.assertFalse(hub["action"]["enabled"])
        self.assertIn("非手机", hub["action"]["reason"])
        self.assertFalse(hub["activatable"])

    def test_registered_row_offers_reset(self):
        manager = backend.DeviceManager(dry_run=True, screen_w=1080,
                                        screen_h=2400)
        manager.scan()
        manager.activate(confirm=True,
                         device={"vid": "18d1", "pid": "2d01",
                                 "serial": "0001"})
        row = manager.status()["devices"][0]
        self.assertTrue(row["hidRegistered"])
        self.assertEqual(row["action"]["type"], "reset")
        self.assertTrue(row["action"]["enabled"])

    def test_external_serve_usb_row_action_is_takeover(self):
        manager = self._manager_with([dict(self._ACCESSORY)])
        manager.report_channel("usb", "connected", peer="aoa-bulk")
        status = manager.status()
        self.assertTrue(status["usbExternal"])
        row = status["devices"][0]
        # Not a dead page: row stays usable as a take-over attempt.
        self.assertTrue(row["action"]["enabled"])
        self.assertIn("接管", row["action"]["label"])
        self.assertIn("serve-usb", row["action"]["reason"])

    def test_activate_with_row_vid_pid_and_device_target(self):
        # Bare hex row ids parse; non-phone target is refused before
        # any USB switch is attempted.
        manager = self._manager_with([dict(self._HUB)])
        with self.assertRaises(backend.BackendError) as ctx:
            manager.activate(confirm=True,
                             device={"vid": "05e3", "pid": "0610"})
        self.assertIn("非手机", str(ctx.exception))
        with self.assertRaises(backend.BackendError) as ctx:
            manager.activate(confirm=True,
                             device={"vid": "339b", "pid": "107d"})
        self.assertIn("不在最近扫描列表", str(ctx.exception))
        dry = backend.DeviceManager(dry_run=True, screen_w=1080,
                                    screen_h=2400)
        dry.scan()
        result = dry.activate(vid="18d1", pid="2d01", confirm=True)
        self.assertEqual(result["state"], "active")

    def test_selected_target_validation_for_ops(self):
        manager = backend.DeviceManager(dry_run=True, screen_w=1080,
                                        screen_h=2400)
        manager.scan()
        target = {"vid": "18d1", "pid": "2d01", "serial": "0001"}
        # Offset can be stored for the checked device pre-activation.
        self.assertEqual(
            manager.set_offset(1, 2, device=target)["offsetX"], 1)
        with self.assertRaises(backend.BackendError):
            manager.set_offset(1, 2, device={"vid": "339b",
                                             "pid": "107d"})
        manager.activate(confirm=True, device=target)
        self.assertTrue(manager.inject(
            {"type": "click", "x": 1, "y": 2}, device=target)["ok"])
        self.assertEqual(manager.reset(device=target)["state"],
                         "scanned")
        # Normal-mode checked device: inject explains activate first.
        phone_mgr = self._manager_with([dict(self._PHONE)])
        with self.assertRaises(backend.BackendError) as ctx:
            phone_mgr.inject({"type": "click", "x": 1, "y": 2},
                             device={"vid": "339b", "pid": "107d",
                                     "serial": "S1"})
        self.assertIn("尚未激活", str(ctx.exception))

    def test_panel_has_selection_batch_and_row_actions(self):
        page = backend._PANEL_HTML
        for marker in ("已选", "batchActivate", "rowHid",
                       "toggleAll", "need-active", "need-selected",
                       "检测到外部 serve-usb", "其他 USB 设备（",
                       "单进程内置 USB 通道",
                       "正在自动扫描", "autoScanned",
                       "高级：手动填写 VID/PID"):
            self.assertIn(marker, page)
        self.assertNotIn("http://cdn", page)
        self.assertNotIn("https://cdn", page)


class TestPerDeviceChannels(unittest.TestCase):
    """通道列：per-row usb/network/ble, never borrowed across devices."""

    def _manager_with(self, devices):
        manager = backend.DeviceManager(dry_run=False, screen_w=1080,
                                        screen_h=2400)
        manager._devices = devices
        manager._scanned = True
        manager._state = "scanned"
        return manager

    _A = {"vid": "18d1", "pid": "2d01", "accessory": True,
          "product": "PhoneA", "serial": "AAA",
          "interfaceClasses": ["ff"]}
    _B = {"vid": "339b", "pid": "107d", "accessory": False,
          "product": "PhoneB", "serial": "BBB",
          "interfaceClasses": ["ff"]}

    def test_single_device_gets_all_channels(self):
        manager = self._manager_with([dict(self._A)])
        manager.report_channel("usb", "connected", peer="aoa-bulk")
        manager.report_channel("network", "connected", peer="phone")
        manager.report_channel("network", "disconnected",
                               reason="ws closed")
        row = manager.status()["devices"][0]
        self.assertTrue(row["channels"]["usb"]["connected"])
        self.assertIsNotNone(
            row["channels"]["usb"]["durationSeconds"])
        self.assertTrue(row["channels"]["network"]["reported"])
        self.assertFalse(row["channels"]["network"]["connected"])
        self.assertEqual(
            row["channels"]["network"]["lastDisconnect"]["reason"],
            "ws closed")
        self.assertFalse(row["channels"]["ble"]["reported"])

    def test_multi_device_no_borrowing(self):
        manager = self._manager_with([dict(self._A), dict(self._B)])
        # Identity-less report with two candidates: attributed to none.
        manager.report_channel("network", "connected", peer="phone")
        # Identified report lands only on its own row.
        manager.report_channel(
            "usb", "connected", peer="aoa-bulk",
            device={"vid": "18d1", "pid": "2d01", "serial": "AAA"})
        rows = {r["serial"]: r for r in manager.status()["devices"]}
        self.assertTrue(rows["AAA"]["channels"]["usb"]["connected"])
        self.assertFalse(rows["BBB"]["channels"]["usb"]["reported"])
        self.assertFalse(rows["AAA"]["channels"]["network"]["reported"])
        self.assertFalse(rows["BBB"]["channels"]["network"]["reported"])
        # Global channel state still visible in overview cards.
        self.assertTrue(
            manager.status()["channels"]["network"]["connected"])

    def _built_in_session(self, manager, ident=None):
        # Real per-device session (dry-run recording device) for the
        # accessory row ident points at (default: sole accessory).
        manager.dry_run = True
        rows = [d for d in manager._devices if d.get("accessory")]
        row = rows[0]
        if ident and ident.get("serial"):
            row = next(d for d in rows
                       if d.get("serial") == ident["serial"])
        manager.activate(confirm=True, device={
            "vid": row["vid"], "pid": row["pid"],
            "serial": row.get("serial"), "bus": row.get("bus"),
            "address": row.get("address")})

    def test_built_in_usb_lands_on_accessory_row(self):
        # Regression: panel session activated from the normal-mode
        # row; after the switch the phone is 18d1:2d01 and the row
        # channel column must show connected (not the normal row,
        # not nobody).
        manager = self._manager_with([dict(self._A), dict(self._B)])
        self._built_in_session(manager)
        status = manager.status()
        self.assertTrue(status["channels"]["usb"]["connected"])
        rows = {r["serial"]: r for r in status["devices"]}
        self.assertTrue(rows["AAA"]["channels"]["usb"]["connected"])
        self.assertEqual(rows["AAA"]["channels"]["usb"]["peer"],
                         "aoa-bulk (built-in)")
        self.assertFalse(rows["BBB"]["channels"]["usb"]["reported"])

    def test_built_in_usb_serial_picks_own_accessory(self):
        acc_b = dict(self._A, serial="BBB", product="PhoneB")
        manager = self._manager_with([dict(self._A), acc_b])
        self._built_in_session(
            manager, {"vid": "18d1", "pid": "2d01", "serial": "BBB"})
        rows = {r["serial"]: r for r in manager.status()["devices"]}
        self.assertTrue(rows["BBB"]["channels"]["usb"]["connected"])
        self.assertFalse(rows["AAA"]["channels"]["usb"]["reported"])

    def test_built_in_usb_ambiguous_accessory_no_borrowing(self):
        # Two accessory phones: activating one shows USB connected
        # on its row only, never borrowed by the other.
        acc_b = dict(self._A, serial="BBB", product="PhoneB")
        manager = self._manager_with([dict(self._A), acc_b])
        self._built_in_session(manager)
        rows = {r["serial"]: r for r in manager.status()["devices"]}
        self.assertTrue(rows["AAA"]["channels"]["usb"]["connected"])
        self.assertFalse(rows["BBB"]["channels"]["usb"]["reported"])

    def test_panel_has_channel_column(self):
        page = backend._PANEL_HTML
        for marker in ("<th>云控</th>", "<th>WS 远程</th>", "<th>USB 配件 / App 通道</th>", "<th>蓝牙</th>", "chanCell", "未上报",
                       "已连接", "断过"):
            self.assertIn(marker, page)


class TestSingleProcessPanel(unittest.TestCase):
    """One process: panel + built-in USB channel + auto-takeover."""

    _PHONE = {"vid": "339b", "pid": "107d", "accessory": False,
              "product": "Phone", "serial": "S1",
              "interfaceClasses": ["ff"]}
    _ACCESSORY = {"vid": "18d1", "pid": "2d01", "accessory": True,
                  "product": "Phone", "serial": "S1",
                  "interfaceClasses": ["ff"]}
    _HUB = {"vid": "05e3", "pid": "0610", "accessory": False,
            "product": "USB Hub", "serial": None,
            "deviceClass": "09", "interfaceClasses": ["09"]}

    def _wait(self, predicate, timeout=3.0):
        deadline = time.time() + timeout
        while time.time() < deadline:
            if predicate():
                return True
            time.sleep(0.05)
        return predicate()

    def test_builtin_channel_shares_executor_with_panel(self):
        manager = backend.DeviceManager(dry_run=True, screen_w=1080,
                                        screen_h=2400)
        manager.scan()
        result = manager.activate(confirm=True)
        self.assertEqual(result["usbChannel"], "built-in")
        self.assertTrue(self._wait(
            lambda: manager._usb_channel_obj is not None))
        channel = manager._usb_channel_obj
        # Phone script hello + click over the built-in bulk channel.
        channel.feed(json.dumps(
            {"id": "1", "type": "hello", "screenWidth": 1080,
             "screenHeight": 2400, "screenReal": True}).encode()
            + b"\n")
        channel.feed(json.dumps(
            {"id": "2", "type": "click", "x": 540, "y": 1200}).encode()
            + b"\n")
        self.assertTrue(self._wait(lambda: len(channel.outbox) >= 2))
        acks = [json.loads(b) for b in channel.outbox[:2]]
        self.assertTrue(all(a["ok"] for a in acks), acks)
        # Panel inject uses the very same executor/session.
        self.assertTrue(manager.inject(
            {"type": "click", "x": 100, "y": 200})["ok"])
        status = manager.status()
        self.assertTrue(status["channels"]["usb"]["connected"])
        self.assertTrue(status["channels"]["usb"]["builtIn"])
        self.assertEqual(status["channels"]["usb"]["peer"],
                         "aoa-bulk (built-in)")
        manager.shutdown()

    def test_device_filter_phones_only_main_list(self):
        manager = backend.DeviceManager(dry_run=False, screen_w=1080,
                                        screen_h=2400)
        manager._devices = [dict(self._HUB), dict(self._PHONE),
                            dict(self._HUB, vid="1d6b", pid="0003")]
        manager._scanned = True
        manager._state = "scanned"
        status = manager.status()
        self.assertEqual([d["vid"] for d in status["devices"]],
                         ["339b"])
        self.assertEqual(status["otherCount"], 2)
        self.assertEqual(status["overview"]["deviceCount"], 1)
        self.assertEqual(status["overview"]["otherCount"], 2)

    def test_auto_takeover_accessory_on_start(self):
        manager = backend.DeviceManager(dry_run=True, screen_w=1080,
                                        screen_h=2400)
        manager.start()
        try:
            # Dry-run scan yields an accessory phone: panel start
            # takes it over, manual ops usable immediately.
            self.assertEqual(manager.status()["state"], "active")
            self.assertTrue(manager.inject(
                {"type": "click", "x": 1, "y": 2})["ok"])
            # Manual reset disarms takeover: no instant re-activate.
            manager.reset()
            time.sleep(0.3)
            self.assertNotEqual(manager.status()["state"], "active")
            # ...but manual re-activate works.
            manager.activate(confirm=True)
            self.assertEqual(manager.status()["state"], "active")
        finally:
            manager.shutdown()

    def test_no_auto_switch_normal_mode_phone(self):
        manager = backend.DeviceManager(dry_run=False, screen_w=1080,
                                        screen_h=2400)
        manager._devices = [dict(self._PHONE), dict(self._HUB)]
        manager._scanned = True
        manager._state = "scanned"
        # Watcher path: normal-mode phone must never be switched
        # without the operator's activate click + confirm.
        with unittest.mock.patch.object(
                backend, "scan_usb_devices",
                return_value=[dict(self._PHONE), dict(self._HUB)]):
            manager._maybe_auto_takeover()
        self.assertNotEqual(manager.status()["state"], "active")
        self.assertIsNone(manager._executor)
        # Row action is ready for the one-click manual path.
        row = manager.status()["devices"][0]
        self.assertEqual(row["action"]["type"], "activate")
        self.assertTrue(row["action"]["enabled"])

    def test_no_auto_activate_flag(self):
        manager = backend.DeviceManager(dry_run=True, screen_w=1080,
                                        screen_h=2400,
                                        auto_activate=False)
        manager.start()
        try:
            self.assertNotEqual(manager.status()["state"], "active")
        finally:
            manager.shutdown()


class TestMultiDeviceSessions(unittest.TestCase):
    """每台手机独立 HID 会话：同时激活/注入/重置互不干扰。"""

    _A = {"vid": "18d1", "pid": "2d01", "accessory": True,
          "product": "PhoneA", "serial": "AAA", "bus": 1, "address": 5,
          "interfaceClasses": ["ff"]}
    _B = {"vid": "18d1", "pid": "2d01", "accessory": True,
          "product": "PhoneB", "serial": "BBB", "bus": 1, "address": 6,
          "interfaceClasses": ["ff"]}
    _C = {"vid": "339b", "pid": "107d", "accessory": False,
          "product": "PhoneC", "serial": "CCC", "bus": 1, "address": 7,
          "interfaceClasses": ["ff", "06"]}

    def _manager(self, devices):
        manager = backend.DeviceManager(dry_run=True, screen_w=1080,
                                        screen_h=2400)
        manager._devices = [dict(d) for d in devices]
        manager._scanned = True
        manager._state = "scanned"
        return manager

    @staticmethod
    def _target(row):
        return {"vid": row["vid"], "pid": row["pid"],
                "serial": row.get("serial"), "bus": row.get("bus"),
                "address": row.get("address")}

    def test_two_sessions_independent_inject_and_reset(self):
        manager = self._manager([self._A, self._B, self._C])
        ra = manager.activate(confirm=True, device=self._target(self._A))
        rb = manager.activate(confirm=True, device=self._target(self._B))
        self.assertEqual(ra["sessionCount"], 1)
        self.assertEqual(rb["sessionCount"], 2)
        # Normal-mode third phone is not blocked by existing sessions.
        rows = {r["serial"]: r for r in manager.status()["devices"]}
        self.assertTrue(rows["AAA"]["sessionActive"])
        self.assertTrue(rows["BBB"]["sessionActive"])
        self.assertEqual(rows["CCC"]["action"]["type"], "activate")
        self.assertTrue(rows["CCC"]["action"]["enabled"])
        self.assertIn("普通 USB 模式不能直接注册 HID",
                      rows["CCC"]["action"]["reason"])
        # Inject routes to each own executor/device.
        manager.inject({"type": "click", "x": 10, "y": 20},
                       device=self._target(self._A))
        manager.inject({"type": "click", "x": 30, "y": 40},
                       device=self._target(self._B))
        sessions = manager._sessions
        dev_a = sessions["serial:AAA"].device
        dev_b = sessions["serial:BBB"].device
        self.assertIsNot(dev_a, dev_b)
        # hover prime + down + up + empty per click
        self.assertEqual(len([e for e in dev_a.events
                              if e[0] == "touch"]), 4)
        self.assertEqual(len([e for e in dev_b.events
                              if e[0] == "touch"]), 4)
        # Ambiguous no-target inject asks to check a device.
        with self.assertRaises(backend.BackendError) as ctx:
            manager.inject({"type": "click", "x": 1, "y": 2})
        self.assertIn("勾选", str(ctx.exception))
        # Per-device offset.
        manager.set_offset(5, -3, device=self._target(self._A))
        self.assertEqual(sessions["serial:AAA"].executor.offset_x, 5)
        self.assertEqual(sessions["serial:BBB"].executor.offset_x, 0)
        # Reset A only; B keeps injecting.
        result = manager.reset(device=self._target(self._A))
        self.assertEqual(result["sessionCount"], 1)
        self.assertTrue(manager.inject(
            {"type": "click", "x": 1, "y": 2},
            device=self._target(self._B))["ok"])
        with self.assertRaises(backend.BackendError):
            manager.inject({"type": "click", "x": 1, "y": 2},
                           device=self._target(self._A))
        manager.shutdown()

    def test_batch_activate_each_and_channel_attribution(self):
        manager = self._manager([self._A, self._B])
        for row in (self._A, self._B):  # panel batch = per-device calls
            self.assertTrue(manager.activate(
                confirm=True, device=self._target(row))["device"])
        status = manager.status()
        self.assertEqual(status["sessionCount"], 2)
        rows = {r["serial"]: r for r in status["devices"]}
        for serial in ("AAA", "BBB"):
            self.assertTrue(rows[serial]["channels"]["usb"]["connected"])
            self.assertEqual(
                rows[serial]["channels"]["usb"]["device"]["serial"],
                serial)
        # WS report with identity lands only on its row.
        manager.report_channel(
            "network", "connected", peer="ws-b",
            device={"vid": "18d1", "pid": "2d01", "serial": "BBB"})
        rows = {r["serial"]: r for r in manager.status()["devices"]}
        self.assertTrue(rows["BBB"]["channels"]["network"]["connected"])
        self.assertFalse(rows["AAA"]["channels"]["network"]["reported"])
        manager.shutdown()

    def test_auto_takeover_all_accessory_reset_suppresses_one(self):
        manager = self._manager([self._A, self._B, self._C])
        manager.auto_stable_seconds = 0
        manager._maybe_auto_takeover()
        # Both accessory phones taken over; normal C auto-activated
        # too (insert-to-activate default on).
        self.assertEqual(manager.status()["sessionCount"], 3)
        manager.reset(device=self._target(self._A))
        manager._maybe_auto_takeover()
        # A stays down (manual reset), B and C untouched.
        self.assertEqual(manager.status()["sessionCount"], 2)
        self.assertIn("serial:BBB", manager._sessions)
        manager.shutdown()

    def test_find_accessory_by_serial_and_bus_address(self):
        class FakeDev:
            def __init__(self, serial, bus, address):
                self.idVendor = 0x18D1
                self.idProduct = 0x2D01
                self.iSerialNumber = 3
                self._serial = serial
                self.bus = bus
                self.address = address
        devs = [FakeDev("AAA", 1, 5), FakeDev("BBB", 1, 6)]

        class FakeCore:
            @staticmethod
            def find(find_all=False, idVendor=None, idProduct=None):
                return [d for d in devs
                        if idVendor in (None, d.idVendor)
                        and idProduct in (None, d.idProduct)]

        class FakeUtil:
            @staticmethod
            def get_string(dev, index):
                return dev._serial
        with unittest.mock.patch.object(
                aoa_hid, "_import_pyusb",
                return_value=(FakeCore, FakeUtil)):
            by_serial = aoa_hid.AoaDevice.find_accessory(serial="BBB")
            self.assertEqual(by_serial._dev.address, 6)
            by_addr = aoa_hid.AoaDevice.find_accessory(bus=1, address=5)
            self.assertEqual(by_addr._dev._serial, "AAA")
            with self.assertRaises(aoa_hid.AoaError):
                aoa_hid.AoaDevice.find_accessory(serial="ZZZ")


class TestUsbTwoSwitches(unittest.TestCase):
    def _manager(self):
        manager = backend.DeviceManager(dry_run=True, screen_w=1080,
                                        screen_h=2400)
        manager.scan()
        return manager

    def _usb(self, manager):
        return manager.status()["devices"][0]["channels"]["usb"]

    def test_activate_both_on_bulk_waiting_until_hello(self):
        manager = self._manager()
        manager.activate(confirm=True)
        usb = self._usb(manager)
        self.assertTrue(usb["hidRegistered"])
        self.assertTrue(usb["appListening"])
        self.assertTrue(usb["bulkWaiting"])
        self.assertFalse(usb["bulkConnected"])
        session = manager._first_session()
        manager._note_usb_command(session, '{"type":"hello"}')
        usb = self._usb(manager)
        self.assertTrue(usb["bulkConnected"])
        self.assertFalse(usb["bulkWaiting"])
        self.assertIsNotNone(usb["lastHelloAt"])
        overview = manager.status()["overview"]
        self.assertEqual(overview["hidRegisteredCount"], 1)
        self.assertEqual(overview["bulkConnectedCount"], 1)

    def test_phone_cmd_hello_marks_bulk_connected(self):
        # Regression (real device 2026-12-22): phone HidJson.hello
        # frames use "cmd":"hello", not "type". The host ACKed hello
        # (phone showed connected) but _note_usb_command only checked
        # "type", so bulkConnected/lastHelloAt never set. Feed the
        # exact phone frame through the built-in bulk channel.
        manager = self._manager()
        manager.activate(confirm=True)
        session = manager._first_session()
        deadline = time.time() + 5
        while session.usb_channel_obj is None and time.time() < deadline:
            time.sleep(0.05)
        channel = session.usb_channel_obj
        self.assertIsNotNone(channel)
        channel.feed(json.dumps({
            "id": 1, "cmd": "hello", "protocol": 1,
            "screenWidth": 1080, "screenHeight": 2400,
            "screenReal": True, "densityDpi": 480,
            "statusBarHeight": 100, "navigationBarHeight": 120,
            "rotation": 0, "orientation": 0,
            "offsetX": 0, "offsetY": 0,
            "deviceId": "RMO-AN00-abc123"}).encode() + b"\n")
        deadline = time.time() + 5
        usb = self._usb(manager)
        while not usb["bulkConnected"] and time.time() < deadline:
            time.sleep(0.05)
            usb = self._usb(manager)
        self.assertTrue(usb["bulkConnected"], usb)
        self.assertFalse(usb["bulkWaiting"])
        self.assertIsNotNone(usb["lastHelloAt"])
        self.assertIsNotNone(usb["bulkConnectedSince"])
        acks = [json.loads(b) for b in channel.outbox]
        self.assertTrue(any(a["id"] == 1 and a["ok"] for a in acks), acks)
        logs = manager.logs(50)["logs"]
        self.assertTrue(any(e["event"] == "usb-hello" for e in logs))
        manager.shutdown()

    def test_app_channel_only_no_hid_inject_blocked(self):
        manager = self._manager()
        manager.set_app_channel(True, confirm=True)
        usb = self._usb(manager)
        self.assertFalse(usb["hidRegistered"])
        self.assertTrue(usb["appListening"])
        self.assertTrue(usb["bulkWaiting"])
        with self.assertRaises(backend.BackendError):
            manager.inject({"type": "click", "x": 1, "y": 2})
        # Registering HID later keeps listening state.
        manager.register_hid(confirm=True)
        self.assertTrue(self._usb(manager)["hidRegistered"])
        self.assertTrue(manager.inject(
            {"type": "click", "x": 1, "y": 2})["ok"])

    def test_unregister_hid_keeps_app_channel(self):
        manager = self._manager()
        manager.activate(confirm=True)
        manager.unregister_hid()
        usb = self._usb(manager)
        self.assertFalse(usb["hidRegistered"])
        self.assertTrue(usb["appListening"])
        self.assertEqual(manager.status()["sessionCount"], 1)

    def test_close_app_channel_keeps_hid(self):
        manager = self._manager()
        manager.activate(confirm=True)
        manager.set_app_channel(False)
        usb = self._usb(manager)
        self.assertTrue(usb["hidRegistered"])
        self.assertFalse(usb["appListening"])
        self.assertFalse(usb["bulkWaiting"])
        self.assertTrue(manager.inject(
            {"type": "click", "x": 1, "y": 2})["ok"])

    def test_panel_two_switch_markers(self):
        html = backend._PANEL_HTML
        for marker in ("注册 HID", "开启 App 通道", "HID 注入 已注册",
                       "App 通道 等待连接", "pill blue",
                       "后台不能替手机点弹窗", "批量注册 HID",
                       "/api/register-hid", "/api/app-channel"):
            self.assertIn(marker, html)


class TestDisconnectVisibility(unittest.TestCase):
    def test_usb_disappear_ghost_row_and_reconnect_log(self):
        manager = backend.DeviceManager(dry_run=True, screen_w=1080,
                                        screen_h=2400)
        manager.scan()
        manager.activate(confirm=True)
        session = manager._first_session()
        manager._note_usb_command(
            session, '{"type":"hello","model":"RMO-AN00",'
                     '"serial":"ABC123"}')
        row = manager.status()["devices"][0]
        self.assertIn("RMO-AN00", row["displayName"])
        self.assertIn("ABC123", row["displayName"])
        with manager._lock:
            manager._teardown_locked(
                session, "usb device disappeared on scan")
            manager._devices = []
        status = manager.status()
        self.assertEqual(len(status["devices"]), 1)  # ghost row
        ghost = status["devices"][0]
        self.assertTrue(ghost["disconnected"])
        self.assertEqual(ghost["lastDisconnect"]["reason"],
                         "usb-disappeared")
        self.assertIn("线材", ghost["lastDisconnect"]["reasonLabel"])
        self.assertTrue(status["recentDisconnects"])
        logs = manager.logs(50)["logs"]
        self.assertTrue(any(
            e["event"] == "device-disconnect"
            and "RMO-AN00" in str(e["detail"]) for e in logs))

    def test_reason_codes_distinguished(self):
        code = backend.DeviceManager._reason_code
        self.assertEqual(code("heartbeat timeout", "network"),
                         "ws-heartbeat-timeout")
        self.assertEqual(code("reported disconnect", "ble"),
                         "ble-disconnected")
        self.assertEqual(code("bulk channel closed", "usb"),
                         "app-channel-closed")
        self.assertEqual(code("usb device disappeared", "usb"),
                         "usb-disappeared")


class TestAccessoryIdentityStable(unittest.TestCase):
    def test_identity_strings_are_fixed_constants(self):
        import inspect
        self.assertEqual(aoa_hid.ACCESSORY_MANUFACTURER, "hid-host")
        self.assertEqual(aoa_hid.ACCESSORY_MODEL, "aoa-hid")
        self.assertEqual(aoa_hid.ACCESSORY_SERIAL, "0001")
        params = inspect.signature(
            aoa_hid.AoaDevice.start_accessory).parameters
        self.assertEqual(params["manufacturer"].default, "hid-host")
        self.assertEqual(params["model"].default, "aoa-hid")
        self.assertEqual(params["serial"].default, "0001")
        self.assertEqual(params["uri"].default, "")


class TestAppChannelRequest(unittest.TestCase):
    def test_request_state_flow_until_hello(self):
        manager = backend.DeviceManager(dry_run=True, screen_w=1080,
                                        screen_h=2400)
        manager.scan()
        manager.register_hid(confirm=True)
        manager.set_app_channel(False)
        result = manager.request_app_channel()
        self.assertTrue(result["requested"])
        usb = manager.status()["devices"][0]["channels"]["usb"]
        self.assertTrue(usb["appRequested"])
        self.assertTrue(usb["appListening"])
        self.assertTrue(usb["hidRegistered"])  # HID untouched
        session = manager._first_session()
        manager._note_usb_command(session, '{"type":"hello"}')
        usb = manager.status()["devices"][0]["channels"]["usb"]
        self.assertTrue(usb["bulkConnected"])
        self.assertFalse(usb["appRequested"])
        again = manager.request_app_channel()
        self.assertTrue(again["alreadyConnected"])


class TestAutoInsertActivate(unittest.TestCase):
    def _manager(self):
        manager = backend.DeviceManager(dry_run=True, screen_w=1080,
                                        screen_h=2400)
        manager._devices = [{
            "vid": "339b", "pid": "107d", "accessory": False,
            "manufacturer": "HONOR", "product": "RMO-AN00",
            "serial": "ABC123", "bus": 1, "address": 3,
            "interfaceClasses": ["ff"]}]
        return manager

    def test_normal_phone_auto_activates_after_stable(self):
        manager = self._manager()
        manager.auto_stable_seconds = 60
        manager._maybe_auto_takeover()
        self.assertEqual(manager.status()["sessionCount"], 0)
        manager.auto_stable_seconds = 0
        manager._maybe_auto_takeover()
        status = manager.status()
        self.assertEqual(status["sessionCount"], 1)
        row = status["devices"][0]
        self.assertTrue(row["hidRegistered"])
        self.assertEqual(row["activationSource"], "auto")
        self.assertTrue(row["channels"]["usb"]["appListening"])

    def test_manual_reset_suppresses_until_replug(self):
        manager = self._manager()
        manager.auto_stable_seconds = 0
        manager._maybe_auto_takeover()
        manager.reset()
        manager._maybe_auto_takeover()
        self.assertEqual(manager.status()["sessionCount"], 0)
        # Unplug (device vanishes) then re-insert: auto again.
        manager._devices = [{"vid": "1a40", "pid": "0101",
                             "accessory": False, "product": "Hub",
                             "serial": None, "bus": 1, "address": 1,
                             "interfaceClasses": ["09"]}]
        manager._maybe_auto_takeover()
        manager._devices = [{
            "vid": "339b", "pid": "107d", "accessory": False,
            "manufacturer": "HONOR", "product": "RMO-AN00",
            "serial": "ABC123", "bus": 1, "address": 4,
            "interfaceClasses": ["ff"]}]
        manager._maybe_auto_takeover()
        self.assertEqual(manager.status()["sessionCount"], 1)

    def test_auto_insert_off_manual_only(self):
        manager = self._manager()
        manager.auto_stable_seconds = 0
        manager.set_auto_insert(auto_hid=False, auto_app=False)
        manager._maybe_auto_takeover()
        self.assertEqual(manager.status()["sessionCount"], 0)
        self.assertFalse(manager.status()["autoInsert"])


class TestTwoAutoSwitches(unittest.TestCase):
    def _run(self, auto_hid, auto_app):
        manager = backend.DeviceManager(dry_run=True, screen_w=1080,
                                        screen_h=2400)
        manager._devices = [{
            "vid": "339b", "pid": "107d", "accessory": False,
            "manufacturer": "HONOR", "product": "RMO-AN00",
            "serial": "ABC123", "bus": 1, "address": 3,
            "interfaceClasses": ["ff"]}]
        manager.auto_stable_seconds = 0
        manager.set_auto_insert(auto_hid=auto_hid, auto_app=auto_app)
        manager._maybe_auto_takeover()
        return manager

    def test_both_on(self):
        m = self._run(True, True)
        usb = m.status()["devices"][0]["channels"]["usb"]
        self.assertTrue(usb["hidRegistered"])
        self.assertTrue(usb["appListening"])

    def test_hid_only(self):
        m = self._run(True, False)
        usb = m.status()["devices"][0]["channels"]["usb"]
        self.assertTrue(usb["hidRegistered"])
        self.assertFalse(usb["appListening"])

    def test_app_only_no_hid(self):
        m = self._run(False, True)
        usb = m.status()["devices"][0]["channels"]["usb"]
        self.assertFalse(usb["hidRegistered"])
        self.assertTrue(usb["appListening"])
        self.assertTrue(usb["appRequested"])

    def test_both_off_manual(self):
        m = self._run(False, False)
        self.assertEqual(m.status()["sessionCount"], 0)

    def test_persistence_round_trip(self):
        import os, tempfile
        with tempfile.TemporaryDirectory() as tmp:
            path = os.path.join(tmp, "state.json")
            os.environ["HID_HOST_STATE_FILE"] = path
            try:
                m = backend.DeviceManager(dry_run=True)
                m.set_auto_insert(auto_hid=False, auto_app=True)
                m2 = backend.DeviceManager(dry_run=True)
                self.assertFalse(m2.auto_hid)
                self.assertTrue(m2.auto_app)
            finally:
                del os.environ["HID_HOST_STATE_FILE"]

    def test_ws_token_persistence_round_trip(self):
        # Regression: the state loader ran before ws_token existed, its
        # AttributeError was swallowed, and every panel restart minted a
        # new WS token (phones with the old token got 401).
        import os, tempfile
        with tempfile.TemporaryDirectory() as tmp:
            path = os.path.join(tmp, "state.json")
            os.environ["HID_HOST_STATE_FILE"] = path
            try:
                m = backend.DeviceManager(dry_run=True, ws_enabled=False)
                generated = m._resolve_ws_token_locked()
                self.assertTrue(generated)
                m2 = backend.DeviceManager(dry_run=True, ws_enabled=False)
                self.assertEqual(m2.ws_token, generated)
                self.assertEqual(m2._resolve_ws_token_locked(), generated)
                # Explicitly set tokens persist too.
                m2.set_ws_token(token="panel-token-1")
                m3 = backend.DeviceManager(dry_run=True, ws_enabled=False)
                self.assertEqual(m3.ws_token, "panel-token-1")
                # Turning the token off persists across restarts.
                m3.set_ws_token(no_token=True)
                m4 = backend.DeviceManager(dry_run=True, ws_enabled=False)
                self.assertTrue(m4.ws_no_token)
                self.assertIsNone(m4._resolve_ws_token_locked())
                # A constructor token still wins over the persisted choice.
                m5 = backend.DeviceManager(dry_run=True, ws_enabled=False,
                                           ws_token="cli-token")
                self.assertEqual(m5._resolve_ws_token_locked(), "cli-token")
            finally:
                del os.environ["HID_HOST_STATE_FILE"]


class TestBuiltInWsPanel(unittest.TestCase):
    """WS 远程整合进面板：hello 归属/身份合并/注入路由/token。"""

    def _manager(self):
        return backend.DeviceManager(dry_run=True, screen_w=1080,
                                     screen_h=2400, ws_port=0,
                                     ws_token="test-token")

    def _send(self, manager, peer, obj):
        acks = []
        manager.ws_message(peer, json.dumps(obj), acks.append)
        return acks[-1]

    def test_ws_hello_merges_into_usb_row_and_routes_inject(self):
        manager = self._manager()
        manager.scan()
        manager.activate(confirm=True)
        ack = self._send(manager, "192.168.1.50:5000", {
            "id": "h1", "type": "hello", "deviceId": "RMO-AN00-abc123",
            "deviceName": "荣耀测试机", "model": "RMO-AN00",
            "serial": "0001", "screenWidth": 1080,
            "screenHeight": 2400, "screenReal": True})
        self.assertTrue(ack["ok"])
        self.assertTrue(ack["result"]["hidRegistered"])
        status = manager.status()
        self.assertEqual(len(status["devices"]), 1)  # merged, no dup row
        row = status["devices"][0]
        self.assertTrue(row["channels"]["network"]["connected"])
        self.assertTrue(row["channels"]["usb"]["hidRegistered"])
        self.assertEqual(status["overview"]["wsConnectedCount"], 1)
        self.assertTrue(status["channels"]["network"]["connected"])
        ack = self._send(manager, "192.168.1.50:5000", {
            "id": "c1", "type": "click", "x": 540, "y": 1200,
            "durationMs": 0, "serial": "0001"})
        self.assertTrue(ack["ok"])
        # Panel manual op selected on the merged row routes too.
        result = manager.inject(
            {"type": "click", "x": 100, "y": 200, "durationMs": 0},
            device={"key": row["key"], "serial": "0001"})
        self.assertTrue(result["ok"])
        manager.ws_disconnected("192.168.1.50:5000", "ws client closed")
        row = manager.status()["devices"][0]
        self.assertFalse(row["channels"]["network"]["connected"])
        self.assertEqual(
            row["channels"]["network"]["disconnectCount"], 1)

    def test_ws_only_row_and_unactivated_inject_error(self):
        manager = self._manager()
        manager.scan()
        ack = self._send(manager, "192.168.1.60:5000", {
            "id": "h1", "type": "hello", "deviceId": "Mi10S-xyz789",
            "model": "Mi 10S", "serial": "SN-OTHER",
            "screenWidth": 1080, "screenHeight": 2340,
            "screenReal": True})
        self.assertTrue(ack["ok"])
        self.assertFalse(ack["result"]["hidRegistered"])
        status = manager.status()
        ws_rows = [d for d in status["devices"] if d["kind"] == "ws"]
        self.assertEqual(len(ws_rows), 1)
        self.assertEqual(ws_rows[0]["product"], "Mi 10S")
        self.assertTrue(ws_rows[0]["channels"]["network"]["connected"])
        ack = self._send(manager, "192.168.1.60:5000", {
            "id": "c1", "type": "click", "x": 10, "y": 20,
            "durationMs": 0, "serial": "SN-OTHER"})
        self.assertFalse(ack["ok"])
        self.assertIn("尚未激活 HID", ack["error"])
        with self.assertRaises(backend.BackendError):
            manager.inject({"type": "click", "x": 1, "y": 2},
                           device={"key": ws_rows[0]["key"],
                                   "serial": "SN-OTHER"})

    def test_ws_server_token_auth_and_status_info(self):
        import cli
        manager = self._manager()
        info = manager.start_ws("127.0.0.1")
        try:
            self.assertTrue(info["running"])
            self.assertTrue(info["tokenSet"])
            self.assertEqual(info["token"], "test-token")
            port = info["port"]
            self.assertGreater(port, 0)
            with self.assertRaises(Exception):
                cli.WsClient("127.0.0.1", port, token="wrong",
                             timeout=5)
            client = cli.WsClient("127.0.0.1", port,
                                  token="test-token", timeout=5)
            try:
                client.send_json({
                    "id": "h1", "type": "hello",
                    "deviceId": "Phone-1", "model": "TestPhone",
                    "screenWidth": 1080, "screenHeight": 2400,
                    "screenReal": True})
                ack = client.recv_json()
                self.assertTrue(ack["ok"])
            finally:
                client.close()
            status = manager.status()
            self.assertIn("built-in", status["modes"]["ws"])
            self.assertEqual(status["ws"]["token"], "test-token")
        finally:
            manager.stop_ws()

    def test_ws_no_token_warning_and_panel_markers(self):
        manager = backend.DeviceManager(dry_run=True, ws_port=0,
                                        ws_no_token=True)
        info = manager.start_ws("127.0.0.1")
        try:
            self.assertFalse(info["tokenSet"])
            self.assertIn("仅可信局域网", info["warning"])
        finally:
            manager.stop_ws()
        page = backend._PANEL_HTML
        for marker in ("WS 远程连接（内置）", "wsInfo",
                       "生成新 token", "WS 远程",
                       "HID 连接」选"):
            self.assertIn(marker, page)
