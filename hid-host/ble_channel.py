"""BLE command channel: NDJSON over a GATT "serial" service.

This is the Bluetooth twin of the WebSocket server in ``server.py`` and
the USB channel in ``usb_channel.py``.  The phone script
(``BleHidTransport`` in modules/feature-hid) is the GATT client; this
host (or an ESP32-S3-style HID box with the same service) is the GATT
server.  Commands arrive as GATT writes chunked to the negotiated MTU,
are reassembled into the same NDJSON lines, feed the *same*
``CommandExecutor``, and ACKs go back as chunked notifications.
Protocol, validation, coordinate conversion and stopAll semantics are
therefore identical on ble/usb/network -- only the framing differs.

Service: the Nordic UART Service (NUS) UUIDs, matching
``BleHidProtocol`` on the Android side.  Write commands to RX, receive
ACK notifications on TX.  Advertised name: ``autojs-hid-ble`` unless
overridden, which is what ``hidEvent.init({transport:"ble"})`` scans
for by default (a MAC address in deviceName skips the scan).

The real GATT server needs the optional ``bless`` package (BlueZ on
Linux): ``pip install bless``.  It is imported lazily so dry-run and
the unit tests need no extra packages and no Bluetooth hardware.
Pairing/bonding with a real phone still needs the user present to
confirm the system dialog; nothing here forces bonding.

Safety: when the link drops, ``executor.stop_all()`` runs so no
finger/key stays down, mirroring the USB/WebSocket disconnect paths.
"""

from __future__ import annotations

import asyncio
from typing import Callable, List, Optional

from commands import CommandExecutor
from usb_channel import NdjsonDecoder, encode_message, handle_line

# Nordic UART Service -- must match BleHidProtocol in
# modules/feature-hid/.../BleHidTransport.kt.
SERVICE_UUID = "6e400001-b5a3-f393-e0a9-e50e24dcca9e"
RX_UUID = "6e400002-b5a3-f393-e0a9-e50e24dcca9e"  # phone -> host, write
TX_UUID = "6e400003-b5a3-f393-e0a9-e50e24dcca9e"  # host -> phone, notify
DEFAULT_DEVICE_NAME = "autojs-hid-ble"

# Default ATT payload at the minimum MTU (23 - 3).  Negotiated larger
# MTUs just mean fewer, bigger chunks; correctness never depends on it.
DEFAULT_CHUNK_BYTES = 20


def chunk_bytes(data: bytes, size: int = DEFAULT_CHUNK_BYTES) -> List[bytes]:
    """Split ``data`` into GATT-sized packets (20-byte floor)."""
    size = max(20, min(int(size), 512))
    if not data:
        return [b""]
    return [data[i:i + size] for i in range(0, len(data), size)]


class BleSession:
    """One BLE link: chunked writes in, chunked ACK notifications out.

    ``notify`` is called once per ACK packet.  Pure logic (no Bluetooth
    stack) so tests and ``serve-ble --dry-run`` drive it directly.
    """

    def __init__(self, executor: CommandExecutor,
                 notify: Callable[[bytes], None],
                 chunk_size: int = DEFAULT_CHUNK_BYTES,
                 log: Optional[Callable[[str], None]] = None):
        self.executor = executor
        self.notify = notify
        self.chunk_size = chunk_size
        self.log = log
        self.handled = 0
        self._decoder = NdjsonDecoder()
        self._closed = False

    def feed_write(self, packet: bytes) -> int:
        """Feed one GATT write packet; returns commands handled."""
        if self._closed:
            return 0
        try:
            lines = self._decoder.feed(packet)
        except ValueError as exc:
            if self.log:
                self.log("ble channel protocol error: %s" % exc)
            self.close()
            return 0
        for line in lines:
            ack = handle_line(self.executor, line)
            self.handled += 1
            for chunk in chunk_bytes(encode_message(ack), self.chunk_size):
                self.notify(chunk)
        return len(lines)

    def close(self) -> None:
        """Link dropped / server stopping: release everything, once."""
        if self._closed:
            return
        self._closed = True
        try:
            self.executor.stop_all()
        except Exception:
            pass


def serve_ble(executor: CommandExecutor,
              device_name: str = DEFAULT_DEVICE_NAME,
              log: Optional[Callable[[str], None]] = None) -> int:
    """Run the real GATT server until interrupted (needs ``bless``).

    Raises RuntimeError with install guidance when bless/BlueZ is not
    available, instead of failing with an import traceback.  Returns
    commands handled.  Hardware/pairing behaviour is unverified until
    tested with the user and a real phone present.
    """
    try:
        from bless import (BlessGATTCharacteristic, BlessServer,
                           GATTAttributePermissions, GATTCharacteristicProperties)
    except ImportError as exc:
        raise RuntimeError(
            "BLE serving needs the optional 'bless' package "
            "(pip install bless) and a BlueZ Bluetooth adapter; "
            "use serve-ble --dry-run to test the protocol without "
            "hardware (%s)" % exc)

    handled = {"count": 0}

    async def run() -> None:
        server = BlessServer(name=device_name)
        session_holder = {}

        def notify(packet: bytes) -> None:
            characteristic = server.get_characteristic(TX_UUID)
            characteristic.value = bytearray(packet)
            server.update_value(SERVICE_UUID, TX_UUID)

        session = BleSession(executor, notify, log=log)
        session_holder["session"] = session

        def on_write(characteristic: BlessGATTCharacteristic, value: bytearray):
            handled["count"] += session.feed_write(bytes(value))

        server.write_request_func = on_write
        await server.add_new_service(SERVICE_UUID)
        await server.add_new_characteristic(
            SERVICE_UUID, RX_UUID,
            GATTCharacteristicProperties.write
            | GATTCharacteristicProperties.write_without_response,
            None,
            GATTAttributePermissions.writeable)
        await server.add_new_characteristic(
            SERVICE_UUID, TX_UUID,
            GATTCharacteristicProperties.notify,
            None,
            GATTAttributePermissions.readable)
        await server.start()
        if log:
            log("ble GATT server advertising as %r (service %s); phone "
                "script: hidEvent.init({transport:\"ble\", "
                "deviceName:\"%s\"})" % (device_name, SERVICE_UUID,
                                          device_name))
        try:
            while True:
                await asyncio.sleep(3600)
        finally:
            session.close()
            await server.stop()

    try:
        asyncio.run(run())
    except KeyboardInterrupt:
        pass
    return handled["count"]
