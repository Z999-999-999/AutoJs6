#!/usr/bin/env python3
"""Report channel state to the hid-host backend panel.

The WS (``cli.py serve``), USB-direct (``serve-usb``) and BLE
(``serve-ble``) transports run in their own processes, so the backend
panel cannot observe them directly.  With ``--backend-url
http://127.0.0.1:8770`` each serve process reports connected /
heartbeat / disconnected / inject-failed here; the panel then shows
per-channel state, connection duration, last heartbeat, disconnect
time/reason/count, and marks a channel dropped when its heartbeat
goes stale (see backend.DeviceManager.report_channel).

Reporting is best-effort and never raises into the serve path: a
down panel must not break HID injection.
"""

from __future__ import annotations

import json
import threading
import urllib.request


class BackendReporter:
    def __init__(self, backend_url, channel, peer=None,
                 heartbeat_interval: float = 20.0, device=None):
        self.url = backend_url.rstrip("/") + "/api/channels/" + channel
        self.channel = channel
        self.peer = peer
        # {vid, pid, serial} of the phone this channel serves, when
        # known, so the panel attributes state to the right row.
        self.device = device
        self.heartbeat_interval = heartbeat_interval
        self._stop = threading.Event()
        self._thread = None
        self._connected = False

    def _post(self, event, reason=None):
        try:
            data = json.dumps({"event": event, "peer": self.peer,
                               "reason": reason,
                               "device": self.device}).encode()
            req = urllib.request.Request(
                self.url, data=data,
                headers={"Content-Type": "application/json"})
            with urllib.request.urlopen(req, timeout=2):
                pass
        except Exception:
            pass  # panel down/unreachable: injection continues

    def _heartbeat_loop(self):
        while not self._stop.wait(self.heartbeat_interval):
            if self._connected:
                self._post("heartbeat")

    def connected(self, peer=None):
        if peer:
            self.peer = peer
        self._connected = True
        self._post("connected")
        if self._thread is None:
            self._thread = threading.Thread(
                target=self._heartbeat_loop, daemon=True,
                name="backend-reporter-%s" % self.channel)
            self._thread.start()

    def disconnected(self, reason=None):
        self._connected = False
        self._post("disconnected", reason=reason)

    def inject_failed(self, reason=None):
        self._post("inject-failed", reason=reason)

    def close(self, reason=None):
        if self._connected:
            self.disconnected(reason or "serve process stopping")
        self._stop.set()


def make_reporter(backend_url, channel, peer=None, device=None):
    """None when no --backend-url was given (panel shows 未上报)."""
    if not backend_url:
        return None
    return BackendReporter(backend_url, channel, peer=peer,
                           device=device)
