"""AOA 2.0 HID support for an Ubuntu host connected to an Android phone.

Pure standard library. ``pyusb`` is an *optional* dependency: it is only
needed when actually talking to a real USB device.  Importing this module,
building report descriptors and packing HID reports work without it.

AOA vendor control requests used here (Android Open Accessory protocol):

    51  ACCESSORY_GET_PROTOCOL          read 2-byte protocol version
    52  ACCESSORY_SEND_STRING           identify accessory (index 0..5)
    53  ACCESSORY_START                 switch device to accessory mode
    54  ACCESSORY_REGISTER_HID          wValue=HID id, wIndex=descriptor len
    55  ACCESSORY_UNREGISTER_HID        wValue=HID id
    56  ACCESSORY_SET_HID_REPORT_DESC   wValue=HID id, wIndex=offset, data=chunk
    57  ACCESSORY_SEND_HID_EVENT        wValue=HID id, data=report

Coordinates in mouse / touch reports are absolute, logical range 0..32767
on both axes.  ``commands.pixel_to_abs`` converts phone pixels to that range.
"""

from __future__ import annotations

import struct
from dataclasses import dataclass
from typing import Iterable, Optional, Sequence

# --------------------------------------------------------------------------
# AOA constants
# --------------------------------------------------------------------------

AOA_GET_PROTOCOL = 51
AOA_SEND_STRING = 52
AOA_START = 53
AOA_REGISTER_HID = 54
AOA_UNREGISTER_HID = 55
AOA_SET_HID_REPORT_DESC = 56
AOA_SEND_HID_EVENT = 57

# Google accessory-mode USB ids.  The phone re-enumerates with one of these
# after ACCESSORY_START (0x2D01 additionally exposes ADB).
ACCESSORY_VID = 0x18D1
ACCESSORY_PID = 0x2D00
ACCESSORY_PID_ADB = 0x2D01
ACCESSORY_PIDS = (ACCESSORY_PID, ACCESSORY_PID_ADB)

# ACCESSORY_SEND_STRING indices.
STRING_MANUFACTURER = 0
STRING_MODEL = 1
STRING_DESCRIPTION = 2
STRING_VERSION = 3
STRING_URI = 4
STRING_SERIAL = 5

# Accessory identity sent in ACCESSORY_SEND_STRING.  The Android side
# (UsbHidTransport.ACCESSORY_MANUFACTURER / ACCESSORY_MODEL) only opens
# the accessory stream for exactly this manufacturer/model pair.
ACCESSORY_MANUFACTURER = "hid-host"
ACCESSORY_MODEL = "aoa-hid"
ACCESSORY_DESCRIPTION = "AOA HID host"
ACCESSORY_VERSION = "1.0"
ACCESSORY_URI = ""
ACCESSORY_SERIAL = "0001"
# IMPORTANT: keep every identity string a fixed constant.  Android
# remembers the "use by default for this USB accessory" grant per
# accessory identity; a stable identity means ticking that box once
# makes re-plug popup-free.  Changing any string (or reinstalling /
# clearing the phone App data) forces one more manual grant.

# HID device ids registered with the phone (arbitrary, host-chosen).
HID_ID_KEYBOARD = 1
HID_ID_MOUSE = 2
HID_ID_TOUCH = 3

ABS_MAX = 32767
MAX_CONTACTS = 10

# Control transfer request types.
_RT_HOST_TO_DEVICE = 0x40  # vendor, device recipient, OUT
_RT_DEVICE_TO_HOST = 0xC0  # vendor, device recipient, IN


class AoaError(RuntimeError):
    """Raised for AOA/USB failures, including a missing optional pyusb."""


# --------------------------------------------------------------------------
# HID report descriptors
# --------------------------------------------------------------------------

# Boot-style keyboard: 1 byte modifiers, 1 reserved byte, 6 keycodes.
KEYBOARD_REPORT_DESCRIPTOR = bytes([
    0x05, 0x01,        # Usage Page (Generic Desktop)
    0x09, 0x06,        # Usage (Keyboard)
    0xA1, 0x01,        # Collection (Application)
    0x05, 0x07,        #   Usage Page (Key Codes)
    0x19, 0xE0,        #   Usage Minimum (224)
    0x29, 0xE7,        #   Usage Maximum (231)
    0x15, 0x00,        #   Logical Minimum (0)
    0x25, 0x01,        #   Logical Maximum (1)
    0x75, 0x01,        #   Report Size (1)
    0x95, 0x08,        #   Report Count (8)
    0x81, 0x02,        #   Input (Data,Var,Abs)          -- modifiers
    0x95, 0x01,        #   Report Count (1)
    0x75, 0x08,        #   Report Size (8)
    0x81, 0x01,        #   Input (Const,Array,Abs)       -- reserved
    0x95, 0x06,        #   Report Count (6)
    0x75, 0x08,        #   Report Size (8)
    0x15, 0x00,        #   Logical Minimum (0)
    0x25, 0x65,        #   Logical Maximum (101)
    0x05, 0x07,        #   Usage Page (Key Codes)
    0x19, 0x00,        #   Usage Minimum (0)
    0x29, 0x65,        #   Usage Maximum (101)
    0x81, 0x00,        #   Input (Data,Array,Abs)        -- keycodes
    0xC0,              # End Collection
])
KEYBOARD_REPORT_SIZE = 8

# Absolute mouse: 3 buttons + 5 padding bits, X/Y as uint16 in 0..32767.
MOUSE_REPORT_DESCRIPTOR = bytes([
    0x05, 0x01,        # Usage Page (Generic Desktop)
    0x09, 0x02,        # Usage (Mouse)
    0xA1, 0x01,        # Collection (Application)
    0x09, 0x01,        #   Usage (Pointer)
    0xA1, 0x00,        #   Collection (Physical)
    0x05, 0x09,        #     Usage Page (Button)
    0x19, 0x01,        #     Usage Minimum (1)
    0x29, 0x03,        #     Usage Maximum (3)
    0x15, 0x00,        #     Logical Minimum (0)
    0x25, 0x01,        #     Logical Maximum (1)
    0x75, 0x01,        #     Report Size (1)
    0x95, 0x03,        #     Report Count (3)
    0x81, 0x02,        #     Input (Data,Var,Abs)        -- buttons
    0x75, 0x05,        #     Report Size (5)
    0x95, 0x01,        #     Report Count (1)
    0x81, 0x01,        #     Input (Const,Array,Abs)     -- padding
    0x05, 0x01,        #     Usage Page (Generic Desktop)
    0x09, 0x30,        #     Usage (X)
    0x09, 0x31,        #     Usage (Y)
    0x15, 0x00,        #     Logical Minimum (0)
    0x26, 0xFF, 0x7F,  #     Logical Maximum (32767)
    0x75, 0x10,        #     Report Size (16)
    0x95, 0x02,        #     Report Count (2)
    0x81, 0x02,        #     Input (Data,Var,Abs)        -- X, Y
    0xC0,              #   End Collection
    0xC0,              # End Collection
])
MOUSE_REPORT_SIZE = 5  # 1 button byte + X uint16 + Y uint16


def _touch_descriptor(max_contacts: int = MAX_CONTACTS) -> bytes:
    """Digitizer / Touch Screen descriptor with ``max_contacts`` fingers.

    Per contact (6 report bytes): Tip Switch + In Range + Confidence
    (1 bit each) + padding (5 bits), Contact Identifier (8 bits),
    X (16 bits), Y (16 bits).  A trailing Contact Count byte reports
    how many contacts are currently down.  In Range / Confidence are
    the standard Digitizer usages (Win8-style reports): some Android
    kernels only start a contact when In Range is set together with
    Tip Switch, and only end it when both clear, so a tip-only report
    can leave a stuck / never-clicking contact on those devices while
    working fine on others.
    """
    desc = bytearray([
        0x05, 0x0D,    # Usage Page (Digitizer)
        0x09, 0x04,    # Usage (Touch Screen)
        0xA1, 0x01,    # Collection (Application)
    ])
    for _ in range(max_contacts):
        desc += bytes([
            0x09, 0x22,        #   Usage (Finger)
            0xA1, 0x02,        #   Collection (Logical)
            0x09, 0x42,        #     Usage (Tip Switch)
            0x09, 0x32,        #     Usage (In Range)
            0x09, 0x47,        #     Usage (Confidence)
            0x15, 0x00,        #     Logical Minimum (0)
            0x25, 0x01,        #     Logical Maximum (1)
            0x75, 0x01,        #     Report Size (1)
            0x95, 0x03,        #     Report Count (3)
            0x81, 0x02,        #     Input (Data,Var,Abs)
            0x75, 0x05,        #     Report Size (5)
            0x95, 0x01,        #     Report Count (1)
            0x81, 0x01,        #     Input (Const,Array,Abs)  -- padding
            0x09, 0x51,        #     Usage (Contact Identifier)
            0x15, 0x00,        #     Logical Minimum (0)
            0x25, 0x0F,        #     Logical Maximum (15)
            0x75, 0x08,        #     Report Size (8)
            0x95, 0x01,        #     Report Count (1)
            0x81, 0x02,        #     Input (Data,Var,Abs)
            0x05, 0x01,        #     Usage Page (Generic Desktop)
            0x09, 0x30,        #     Usage (X)
            0x09, 0x31,        #     Usage (Y)
            0x15, 0x00,        #     Logical Minimum (0)
            0x26, 0xFF, 0x7F,  #     Logical Maximum (32767)
            0x75, 0x10,        #     Report Size (16)
            0x95, 0x02,        #     Report Count (2)
            0x81, 0x02,        #     Input (Data,Var,Abs)
            0x05, 0x0D,        #     Usage Page (Digitizer)
            0xC0,              #   End Collection
        ])
    desc += bytes([
        0x09, 0x54,            #   Usage (Contact Count)
        0x15, 0x00,            #   Logical Minimum (0)
        0x25, max_contacts,    #   Logical Maximum (max_contacts)
        0x75, 0x08,            #   Report Size (8)
        0x95, 0x01,            #   Report Count (1)
        0x81, 0x02,            #   Input (Data,Var,Abs)
        0xC0,                  # End Collection
    ])
    return bytes(desc)


TOUCH_REPORT_DESCRIPTOR = _touch_descriptor(MAX_CONTACTS)
TOUCH_REPORT_SIZE = MAX_CONTACTS * 6 + 1  # 61 bytes for 10 contacts


# --------------------------------------------------------------------------
# Keyboard key codes (USB HID usage page 0x07)
# --------------------------------------------------------------------------

MODIFIER_BITS = {
    "ctrl": 0x01, "control": 0x01, "lctrl": 0x01,
    "shift": 0x02, "lshift": 0x02,
    "alt": 0x04, "lalt": 0x04,
    "meta": 0x08, "win": 0x08, "cmd": 0x08, "lgui": 0x08,
    "rctrl": 0x10, "rshift": 0x20, "ralt": 0x40, "rgui": 0x80,
}


def _build_key_codes() -> dict:
    codes = {}
    for i in range(26):                       # a..z -> 4..29
        codes[chr(ord("a") + i)] = 4 + i
    for i, ch in enumerate("123456789"):      # 1..9 -> 30..38
        codes[ch] = 30 + i
    codes["0"] = 39
    codes.update({
        "enter": 40, "return": 40, "esc": 41, "escape": 41,
        "backspace": 42, "tab": 43, "space": 44,
        "minus": 45, "-": 45, "equal": 46, "=": 46,
        "lbracket": 47, "[": 47, "rbracket": 48, "]": 48,
        "backslash": 49, "\\": 49, "semicolon": 51, ";": 51,
        "quote": 52, "'": 52, "grave": 53, "`": 53,
        "comma": 54, ",": 54, "period": 55, ".": 55,
        "slash": 56, "/": 56, "capslock": 57,
        "printscreen": 70, "scrolllock": 71, "pause": 72,
        "insert": 73, "home": 74, "pageup": 75,
        "delete": 76, "del": 76, "end": 77, "pagedown": 78,
        "right": 79, "left": 80, "down": 81, "up": 82,
        # Android-flavoured aliases (mapped to the closest HID usage;
        # whether the phone honours them must be checked on a real device).
        "back": 41, "menu": 101, "search": 102,
    })
    for i in range(1, 13):                    # f1..f12 -> 58..69
        codes["f%d" % i] = 57 + i
    return codes


KEY_CODES = _build_key_codes()


def key_code_for(name: str) -> int:
    """Return the HID usage code for a key name, or raise ``ValueError``."""
    if not isinstance(name, str) or not name.strip():
        raise ValueError("key name must be a non-empty string")
    key = name.strip().lower()
    if key in MODIFIER_BITS:
        raise ValueError("%r is a modifier; pass it in modifiers instead" % name)
    try:
        return KEY_CODES[key]
    except KeyError:
        raise ValueError("unknown key name: %r" % name) from None


def modifier_mask(names: Iterable[str]) -> int:
    mask = 0
    for name in names or ():
        if not isinstance(name, str) or name.strip().lower() not in MODIFIER_BITS:
            raise ValueError("unknown modifier: %r" % (name,))
        mask |= MODIFIER_BITS[name.strip().lower()]
    return mask


# --------------------------------------------------------------------------
# Report packing (pure functions, unit-tested)
# --------------------------------------------------------------------------

def _clamp_abs(value: int) -> int:
    return max(0, min(ABS_MAX, int(value)))


def pack_keyboard_report(modifiers: int = 0,
                         keycodes: Sequence[int] = ()) -> bytes:
    """Pack an 8-byte boot keyboard report (max 6 simultaneous keycodes)."""
    keys = [int(k) for k in keycodes]
    if len(keys) > 6:
        raise ValueError("keyboard report holds at most 6 keycodes")
    for k in keys:
        if not 0 <= k <= 0x65:
            raise ValueError("keycode out of range 0..101: %r" % k)
    return bytes([int(modifiers) & 0xFF, 0] + keys + [0] * (6 - len(keys)))


def pack_mouse_report(buttons: int, x_abs: int, y_abs: int) -> bytes:
    """Pack a 5-byte absolute mouse report. Buttons: bit0=L, bit1=R, bit2=M."""
    return struct.pack("<BHH", int(buttons) & 0x07,
                       _clamp_abs(x_abs), _clamp_abs(y_abs))


@dataclass(frozen=True)
class TouchContact:
    contact_id: int
    x_abs: int
    y_abs: int
    tip: bool = True
    # In Range without Tip = hover / position priming report.  Defaults
    # to following tip so a plain down/up pair sets/clears both.
    in_range: bool = None

    @property
    def flags(self) -> int:
        in_range = self.tip if self.in_range is None else self.in_range
        return ((1 if self.tip else 0)
                | (2 if in_range else 0)
                | (4 if self.tip else 0))  # Confidence while down


def pack_touch_report(contacts: Sequence[TouchContact],
                      max_contacts: int = MAX_CONTACTS) -> bytes:
    """Pack a multitouch report with exactly ``max_contacts`` slots.

    Contacts are placed in slot order given; remaining slots are tip-up
    with their own slot id (never a duplicate of a live contact id:
    drivers that key contacts by id would otherwise see the same id
    down and up in one report and may cancel the click).  Contact
    Count is the number of contacts with tip down.
    """
    if len(contacts) > max_contacts:
        raise ValueError("at most %d contacts per report" % max_contacts)
    seen = set()
    out = bytearray()
    down = 0
    for c in contacts:
        cid = int(c.contact_id)
        if not 0 <= cid <= 15:
            raise ValueError("contact_id out of range 0..15: %r" % cid)
        if cid in seen:
            raise ValueError("duplicate contact_id: %r" % cid)
        seen.add(cid)
        if c.tip:
            down += 1
        out += struct.pack("<BBHH", c.flags, cid,
                           _clamp_abs(c.x_abs), _clamp_abs(c.y_abs))
    for slot in range(len(contacts), max_contacts):
        out += struct.pack("<BBHH", 0, slot, 0, 0)
    out.append(down)
    return bytes(out)


def empty_touch_report(max_contacts: int = MAX_CONTACTS) -> bytes:
    """All-fingers-up report (used by stopAll / release).

    Every slot tip-up / out-of-range with its slot id and count 0, so
    any contact a driver still holds (whatever id it tracked) is
    explicitly ended instead of relying on one slot clearing.
    """
    return pack_touch_report([], max_contacts=max_contacts)


# --------------------------------------------------------------------------
# USB device wrapper (optional pyusb)
# --------------------------------------------------------------------------

def _import_pyusb():
    try:
        import usb.core  # type: ignore
        import usb.util  # type: ignore
    except ImportError as exc:
        raise AoaError(
            "pyusb is not installed; it is required only for real-device "
            "USB access. Install it with: pip install pyusb  "
            "(plus a libusb backend, e.g. apt install libusb-1.0-0). "
            "Dry-run mode and the unit tests do not need it."
        ) from exc
    return usb.core, usb.util


def scan_usb_devices() -> list:
    """List USB devices for the host backend panel (scan step).

    Returns [{vid, pid, accessory, manufacturer, product, serial,
    deviceClass, interfaceClasses, bus, address}] with hex-string ids;
    string descriptors are best-effort (permission or no-string devices
    yield None).  The class fields let the panel tell a phone (ADB/MTP/
    vendor-specific interfaces) from a hub/keyboard/storage stick.
    Raises AoaError if pyusb is missing.
    """
    usb_core, usb_util = _import_pyusb()
    devices = []
    for dev in usb_core.find(find_all=True):
        def _string(index):
            if not index:
                return None
            try:
                return usb_util.get_string(dev, index)
            except Exception:
                return None
        interface_classes = []
        try:
            for cfg in dev:
                for intf in cfg:
                    interface_classes.append("%02x" % intf.bInterfaceClass)
        except Exception:
            interface_classes = []
        devices.append({
            "vid": "%04x" % dev.idVendor,
            "pid": "%04x" % dev.idProduct,
            "accessory": dev.idVendor == ACCESSORY_VID
            and dev.idProduct in ACCESSORY_PIDS,
            "manufacturer": _string(getattr(dev, "iManufacturer", 0)),
            "product": _string(getattr(dev, "iProduct", 0)),
            "serial": _string(getattr(dev, "iSerialNumber", 0)),
            "deviceClass": "%02x" % getattr(dev, "bDeviceClass", 0),
            "interfaceClasses": sorted(set(interface_classes)),
            "bus": getattr(dev, "bus", None),
            "address": getattr(dev, "address", None),
        })
    return devices


class AoaDevice:
    """A phone in (or being switched into) AOA accessory mode.

    ``dev`` is a pyusb device object; tests / dry-run code should use a
    recording fake with the same ``send_*`` surface instead of this class.
    """

    def __init__(self, dev, timeout_ms: int = 1000):
        self._dev = dev
        self.timeout_ms = timeout_ms
        self._registered = set()

    # -- discovery ------------------------------------------------------
    @staticmethod
    def _matches(dev, usb_util, serial=None, bus=None, address=None):
        """Identity match for multi-device hosts: several phones in
        accessory mode share 18d1:2d01, so serial (preferred) or
        bus/address picks the intended one."""
        if bus is not None and getattr(dev, "bus", None) != bus:
            return False
        if address is not None and getattr(dev, "address", None) != address:
            return False
        if serial:
            index = getattr(dev, "iSerialNumber", 0)
            value = None
            if index:
                try:
                    value = usb_util.get_string(dev, index)
                except Exception:
                    value = None
            if str(value or "") != str(serial):
                return False
        return True

    @classmethod
    def find_accessory(cls, timeout_ms: int = 1000, serial=None,
                       bus=None, address=None) -> "AoaDevice":
        """Find a phone already in accessory mode (VID 0x18D1).

        With serial/bus/address given, open that specific phone --
        required when multiple accessory phones are attached."""
        usb_core, usb_util = _import_pyusb()
        for dev in usb_core.find(find_all=True, idVendor=ACCESSORY_VID):
            if dev.idProduct not in ACCESSORY_PIDS:
                continue
            if cls._matches(dev, usb_util, serial, bus, address):
                return cls(dev, timeout_ms=timeout_ms)
        raise AoaError(
            "no AOA accessory device found (VID 0x18D1, PID 0x2D00/0x2D01%s); "
            "check the USB cable, udev rules, and that start_accessory() "
            "has switched the phone into accessory mode"
            % ((" serial=%s bus=%s address=%s" % (serial, bus, address))
               if (serial or bus is not None or address is not None)
               else ""))

    @classmethod
    def find_by_ids(cls, vid: int, pid: int,
                    timeout_ms: int = 1000, serial=None,
                    bus=None, address=None) -> "AoaDevice":
        """Find a phone by normal-mode VID/PID (+ serial/bus/address
        to disambiguate identical models) before accessory switch."""
        usb_core, usb_util = _import_pyusb()
        for dev in usb_core.find(find_all=True, idVendor=vid,
                                 idProduct=pid):
            if cls._matches(dev, usb_util, serial, bus, address):
                return cls(dev, timeout_ms=timeout_ms)
        raise AoaError("no USB device %04x:%04x found%s"
                       % (vid, pid,
                          (" serial=%s bus=%s address=%s"
                           % (serial, bus, address))
                          if (serial or bus is not None
                              or address is not None) else ""))

    @property
    def identity(self) -> dict:
        """{vid, pid, serial, bus, address} of the opened device."""
        _, usb_util = _import_pyusb()
        serial = None
        index = getattr(self._dev, "iSerialNumber", 0)
        if index:
            try:
                serial = usb_util.get_string(self._dev, index)
            except Exception:
                serial = None
        return {"vid": "%04x" % self._dev.idVendor,
                "pid": "%04x" % self._dev.idProduct,
                "serial": serial,
                "bus": getattr(self._dev, "bus", None),
                "address": getattr(self._dev, "address", None)}

    # -- low-level control transfers ------------------------------------
    def _ctrl_out(self, request: int, value: int, index: int,
                  data: bytes = b"") -> int:
        try:
            return self._dev.ctrl_transfer(
                _RT_HOST_TO_DEVICE, request, value, index, data,
                timeout=self.timeout_ms)
        except Exception as exc:  # pyusb raises usb.core.USBError
            raise AoaError("AOA control request %d failed: %s"
                           % (request, exc)) from exc

    def _ctrl_in(self, request: int, value: int, index: int,
                 length: int) -> bytes:
        try:
            data = self._dev.ctrl_transfer(
                _RT_DEVICE_TO_HOST, request, value, index, length,
                timeout=self.timeout_ms)
        except Exception as exc:
            raise AoaError("AOA control request %d failed: %s"
                           % (request, exc)) from exc
        return bytes(data)

    # -- accessory handshake ---------------------------------------------
    def get_protocol(self) -> int:
        """Return the AOA protocol version (1 or 2); 0 means unsupported."""
        data = self._ctrl_in(AOA_GET_PROTOCOL, 0, 0, 2)
        if len(data) < 2:
            return 0
        return struct.unpack("<H", data[:2])[0]

    def send_string(self, index: int, text: str) -> None:
        if not 0 <= index <= 5:
            raise ValueError("string index must be 0..5")
        self._ctrl_out(AOA_SEND_STRING, 0, index,
                       text.encode("utf-8") + b"\x00")

    def start_accessory(self, manufacturer: str = ACCESSORY_MANUFACTURER,
                        model: str = ACCESSORY_MODEL,
                        description: str = ACCESSORY_DESCRIPTION,
                        version: str = ACCESSORY_VERSION,
                        uri: str = ACCESSORY_URI,
                        serial: str = ACCESSORY_SERIAL) -> None:
        """Identify as an accessory and ask the phone to switch modes.

        After this the phone disconnects and re-enumerates as 18d1:2d00
        (or 2d01); call :meth:`find_accessory` again for the new device.
        """
        proto = self.get_protocol()
        if proto < 1:
            raise AoaError("device does not support AOA (protocol=%d)" % proto)
        for index, text in ((STRING_MANUFACTURER, manufacturer),
                            (STRING_MODEL, model),
                            (STRING_DESCRIPTION, description),
                            (STRING_VERSION, version),
                            (STRING_URI, uri),
                            (STRING_SERIAL, serial)):
            self.send_string(index, text)
        self._ctrl_out(AOA_START, 0, 0)

    # -- HID registration --------------------------------------------------
    def register_hid(self, hid_id: int, descriptor: bytes) -> None:
        self._ctrl_out(AOA_REGISTER_HID, hid_id, len(descriptor))
        # Descriptor is sent in chunks; wIndex is the byte offset.
        offset = 0
        while offset < len(descriptor):
            chunk = descriptor[offset:offset + 64]
            self._ctrl_out(AOA_SET_HID_REPORT_DESC, hid_id, offset, chunk)
            offset += len(chunk)
        self._registered.add(hid_id)

    def unregister_hid(self, hid_id: int) -> None:
        self._ctrl_out(AOA_UNREGISTER_HID, hid_id, 0)
        self._registered.discard(hid_id)

    def register_all(self) -> None:
        """Register ONLY the multitouch digitizer.

        Keyboard/mouse descriptors are deliberately NOT registered:
        a HID keyboard makes Android treat the accessory as a hard
        keyboard, and hard-keyboard state changes (USB plug/unplug)
        trigger relaunchIME, which kills the default IME's whole
        package -- including the AutoJs6 host app sharing that
        package.  Touch-only enumeration never triggers the keyboard
        configuration change.  Key input goes through the phone-side
        ime channel instead (ime.pressKey/pressEnter/pressDelete,
        hidEvent key methods reroute there on the phone).
        """
        self.register_hid(HID_ID_TOUCH, TOUCH_REPORT_DESCRIPTOR)

    def unregister_all(self) -> None:
        for hid_id in sorted(self._registered):
            try:
                self.unregister_hid(hid_id)
            except AoaError:
                pass  # best effort on shutdown

    # -- HID events ---------------------------------------------------------
    def send_hid_event(self, hid_id: int, report: bytes) -> None:
        self._ctrl_out(AOA_SEND_HID_EVENT, hid_id, 0, report)

    def send_keyboard(self, modifiers: int = 0,
                      keycodes: Sequence[int] = ()) -> None:
        raise AoaError(
            "HID 键盘接口已移除（避免硬键盘状态变化触发系统杀默认输入法"
            "整个包）；按键请走手机端 ime 通道：ime.pressKey/"
            "pressEnter/pressDelete，hidEvent 按键方法已自动改道")

    def send_mouse(self, buttons: int, x_abs: int, y_abs: int) -> None:
        raise AoaError(
            "HID 鼠标接口已移除，只保留 Digitizer 触摸；"
            "点击/滑动请用触摸命令")

    def send_touch(self, contacts: Sequence[TouchContact]) -> None:
        self.send_hid_event(HID_ID_TOUCH, pack_touch_report(contacts))


    # -- accessory data channel (USB direct command transport) ----------
    def open_bulk_channel(self, timeout_ms: int = 0) -> "BulkChannel":
        """Claim the accessory interface and return its bulk stream.

        The phone in accessory mode exposes one interface with a bulk IN
        and a bulk OUT endpoint (plus an ADB interface on PID 0x2D01,
        which is left alone).  Commands from the phone script arrive on
        bulk IN as NDJSON and ACKs go back on bulk OUT; see
        usb_channel.py.  ``timeout_ms=0`` blocks indefinitely, which is
        what the serve loop wants (EOF/error ends it).
        """
        _, usb_util = _import_pyusb()
        cfg = self._dev.get_active_configuration()
        candidates = []
        for interface in cfg:
            endpoints = list(interface)
            bulk_in = [e for e in endpoints
                       if usb_util.endpoint_direction(e.bEndpointAddress)
                       == usb_util.ENDPOINT_IN
                       and usb_util.endpoint_type(e.bmAttributes)
                       == usb_util.ENDPOINT_TYPE_BULK]
            bulk_out = [e for e in endpoints
                        if usb_util.endpoint_direction(e.bEndpointAddress)
                        == usb_util.ENDPOINT_OUT
                        and usb_util.endpoint_type(e.bmAttributes)
                        == usb_util.ENDPOINT_TYPE_BULK]
            if not bulk_in or not bulk_out:
                continue
            ep_in = bulk_in[0].bEndpointAddress
            ep_out = bulk_out[0].bEndpointAddress
            # AOA accessory interface uses bulk 0x81/0x01; the ADB
            # interface on 2D01 uses 0x82/0x02 and must never be
            # claimed here (claiming it kills adb and the App hello
            # never arrives). Prefer the accessory pair explicitly,
            # then the lowest interface number.
            score = (0 if (ep_in, ep_out) == (0x81, 0x01) else
                     2 if (ep_in, ep_out) == (0x82, 0x02) else 1,
                     interface.bInterfaceNumber)
            candidates.append((score, interface, ep_in, ep_out))
        if not candidates:
            raise AoaError(
                "no bulk IN/OUT endpoint pair found; is the phone in AOA "
                "accessory mode (18d1:2d00/2d01)?")
        candidates.sort(key=lambda item: item[0])
        _, interface, ep_in, ep_out = candidates[0]
        try:
            if self._dev.is_kernel_driver_active(interface.bInterfaceNumber):
                self._dev.detach_kernel_driver(interface.bInterfaceNumber)
        except Exception:
            pass  # not all backends support this; claim may still work
        usb_util.claim_interface(self._dev, interface.bInterfaceNumber)
        return BulkChannel(self._dev, ep_in, ep_out,
                           interface.bInterfaceNumber,
                           timeout_ms=timeout_ms)

    def release_all(self) -> None:
        """Lift every finger (stopAll / disconnect). Touch-only now."""
        errors = []
        for hid_id, report in (
                (HID_ID_TOUCH, empty_touch_report()),):
            try:
                self.send_hid_event(hid_id, report)
            except AoaError as exc:
                errors.append(str(exc))
        if errors:
            raise AoaError("; ".join(errors))

    def close(self) -> None:
        self.unregister_all()
        _, usb_util = _import_pyusb()
        try:
            usb_util.dispose_resources(self._dev)
        except Exception:
            pass



class BulkChannel:
    """NDJSON byte stream over the accessory bulk endpoints.

    A read timeout (exception or empty transfer while a timeout is
    set) raises TimeoutError, never EOF: the panel serve loop polls
    with a short timeout and must keep the interface claimed while
    waiting for the phone App to connect. Treating a timeout as EOF
    closed/reopened the channel every poll interval, and the
    claim/release churn broke the phone-side openAccessory
    ("could not open /dev/usb_accessory") so hello never arrived.
    Real USB errors (cable pulled) raise AoaError = disconnect.
    """

    def __init__(self, dev, endpoint_in: int, endpoint_out: int,
                 interface_number: int, timeout_ms: int = 0):
        self._dev = dev
        self._ep_in = endpoint_in
        self._ep_out = endpoint_out
        self._interface = interface_number
        self.timeout_ms = timeout_ms

    def read(self, size: int) -> bytes:
        try:
            data = self._dev.read(self._ep_in, size,
                                  timeout=self.timeout_ms)  # 0 = libusb infinite; None uses pyusb default and kills the serve loop
        except Exception as exc:
            if self._is_timeout(exc):
                raise TimeoutError(
                    "accessory bulk read timed out") from exc
            raise AoaError("accessory bulk read failed: %s" % exc) from exc
        data = bytes(data)
        if not data and self.timeout_ms:
            # Empty transfer with a poll timeout set = no data yet,
            # not EOF. Keep the claim; the caller polls again.
            raise TimeoutError("accessory bulk read timed out (empty)")
        return data

    @staticmethod
    def _is_timeout(exc) -> bool:
        if getattr(exc, "errno", None) == 110:  # ETIMEDOUT (libusb)
            return True
        text = str(exc).lower()
        return "timed out" in text or "timeout" in text

    def write(self, data: bytes) -> None:
        # ACK writes get a real budget even when reads poll short.
        write_timeout = max(self.timeout_ms, 5000) if self.timeout_ms else 0
        try:
            self._dev.write(self._ep_out, data,
                            timeout=write_timeout)  # 0 = libusb infinite; None uses pyusb default and kills the serve loop
        except Exception as exc:
            raise AoaError("accessory bulk write failed: %s" % exc) from exc

    def close(self) -> None:
        _, usb_util = _import_pyusb()
        try:
            usb_util.release_interface(self._dev, self._interface)
        except Exception:
            pass


class RecordingDevice:
    """Dry-run device with the same send_* surface; records/prints reports.

    Used by ``cli.py --dry-run`` / ``server.py --dry-run`` and by tests, so
    the whole command pipeline can be exercised with no phone attached.
    """

    def __init__(self, echo: bool = False):
        self.echo = echo
        self.events = []  # list of (kind, payload) tuples

    def _record(self, kind, payload):
        self.events.append((kind, payload))
        if self.echo:
            print("[dry-run] %s %r" % (kind, payload))

    def send_keyboard(self, modifiers: int = 0,
                      keycodes: Sequence[int] = ()) -> None:
        self._record("keyboard", pack_keyboard_report(modifiers, keycodes))

    def send_mouse(self, buttons: int, x_abs: int, y_abs: int) -> None:
        self._record("mouse", pack_mouse_report(buttons, x_abs, y_abs))

    def send_touch(self, contacts: Sequence[TouchContact]) -> None:
        self._record("touch", pack_touch_report(contacts))

    def release_all(self) -> None:
        self._record("release_all", None)

    def close(self) -> None:
        self._record("close", None)
