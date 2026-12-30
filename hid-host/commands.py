"""JSON command parsing/validation and execution for the HID host.

Wire format (one JSON object per WebSocket text frame / CLI invocation)::

    {"id": "c1", "type": "click",  "x": 540, "y": 1200,
     "screenWidth": 1080, "screenHeight": 2400, "durationMs": 80}
    {"id": "c2", "type": "swipe",  "x1": 540, "y1": 1800,
     "x2": 540, "y2": 600, "durationMs": 300}
    {"id": "c3", "type": "multiTouch", "contacts": [
        {"id": 0, "path": [{"x": 200, "y": 1000}, {"x": 400, "y": 1000}]},
        {"id": 1, "path": [{"x": 800, "y": 1000}, {"x": 600, "y": 1000}]}],
     "durationMs": 250}
    {"id": "c4", "type": "key", "key": "enter", "modifiers": ["ctrl"]}
    {"id": "c5", "type": "stopAll"}

Coordinates are phone pixels.  ``screenWidth``/``screenHeight`` may be sent
per command or configured once on the server/executor as defaults.
Auto-calibration: hello/screen carry the phone's REAL display size plus
densityDpi/statusBarHeight/navigationBarHeight/rotation; the executor
adopts them for pixel -> 0..32767 conversion unless the operator pinned
--screen-width/--screen-height (manual override).
Every command gets an ACK: ``{"id": ..., "ok": true}`` or
``{"id": ..., "ok": false, "error": "..."}`` (see :func:`make_ack`).
"""

from __future__ import annotations

import json
import threading
import time
from dataclasses import dataclass, field
from typing import Callable, List, Optional, Sequence, Tuple

from aoa_hid import ABS_MAX, MAX_CONTACTS, TouchContact, key_code_for, modifier_mask

COMMAND_TYPES = ("hello", "screen", "setOffset", "ping", "click", "doubleClick", "press",
                 "swipe", "multiTouch", "touchDown", "touchMove", "touchUp",
                 "key", "stopAll")

# Sanity bounds: reject absurd values instead of tying up the HID queue.
MAX_DURATION_MS = 60_000
MAX_PATH_POINTS = 1_000
MAX_COORD = 100_000
# Used only when neither the operator (--screen-width/height) nor the
# phone hello report provides a usable size; never a reason to reject
# hello, auto-calibration replaces it on the next valid report.
FALLBACK_SCREEN_W = 1080
FALLBACK_SCREEN_H = 2400


class CommandError(ValueError):
    """A command failed validation; message is safe to return in an ACK."""


# --------------------------------------------------------------------------
# Coordinate conversion and trajectory interpolation (pure, unit-tested)
# --------------------------------------------------------------------------

def pixel_to_abs(value: float, screen_size: int) -> int:
    """Convert one pixel coordinate to the HID absolute range 0..32767.

    Pixel 0 maps to 0 and pixel ``screen_size - 1`` maps to 32767.
    Out-of-range pixels are clamped.
    """
    if screen_size is None or int(screen_size) <= 1:
        raise CommandError("screen size must be > 1, got %r" % (screen_size,))
    ratio = float(value) / (float(screen_size) - 1.0)
    return max(0, min(ABS_MAX, round(ratio * ABS_MAX)))


def point_to_abs(x: float, y: float, screen_w: int, screen_h: int) -> Tuple[int, int]:
    return pixel_to_abs(x, screen_w), pixel_to_abs(y, screen_h)


def generate_swipe_points(x1: float, y1: float, x2: float, y2: float,
                          duration_ms: int, step_ms: int = 16,
                          easing: str = "linear") -> List[Tuple[float, float, int]]:
    """Interpolate a swipe into ``(x, y, t_ms)`` points, endpoints included.

    ``duration_ms == 0`` yields just the two endpoints at t=0.  Easing is
    ``"linear"`` or ``"easeInOut"`` (smoothstep).
    """
    if duration_ms < 0:
        raise CommandError("durationMs must be >= 0")
    if step_ms <= 0:
        raise CommandError("step_ms must be > 0")
    if easing not in ("linear", "easeInOut"):
        raise CommandError("unknown easing: %r" % easing)
    if duration_ms == 0:
        return [(float(x1), float(y1), 0), (float(x2), float(y2), 0)]
    steps = max(1, int(round(duration_ms / step_ms)))
    points = []
    for i in range(steps + 1):
        t = i / steps
        k = t * t * (3 - 2 * t) if easing == "easeInOut" else t
        points.append((x1 + (x2 - x1) * k,
                       y1 + (y2 - y1) * k,
                       round(t * duration_ms)))
    # Pin exact endpoints regardless of float rounding.
    points[0] = (float(x1), float(y1), 0)
    points[-1] = (float(x2), float(y2), int(duration_ms))
    return points


# --------------------------------------------------------------------------
# Parsed command model
# --------------------------------------------------------------------------

@dataclass
class ContactPath:
    contact_id: int
    path: List[Tuple[float, float]]  # pixel points


@dataclass
class Command:
    id: object                      # str/int echoed back in the ACK
    type: str
    screen_w: Optional[int] = None
    screen_h: Optional[int] = None
    # Auto-calibration geometry from hello/screen (phone-reported).
    density_dpi: Optional[int] = None
    status_bar_h: int = 0
    nav_bar_h: int = 0
    rotation: int = 0
    screen_real: bool = False
    offset_x: float = 0
    offset_y: float = 0
    duration_ms: int = 0
    # click
    x: Optional[float] = None
    y: Optional[float] = None
    # swipe
    x1: Optional[float] = None
    y1: Optional[float] = None
    x2: Optional[float] = None
    y2: Optional[float] = None
    easing: str = "linear"
    # multiTouch
    contacts: List[ContactPath] = field(default_factory=list)
    # key
    key: Optional[str] = None
    keys: List[str] = field(default_factory=list)
    modifiers: List[str] = field(default_factory=list)
    # Phone identity from hello (WS routing / panel device merging).
    device_id: Optional[str] = None
    device_name: Optional[str] = None
    model: Optional[str] = None
    manufacturer: Optional[str] = None
    serial: Optional[str] = None
    hardware_id: Optional[str] = None


def make_ack(cmd_id, ok: bool, error: Optional[str] = None,
             result: Optional[dict] = None) -> dict:
    ack = {"id": cmd_id, "ok": bool(ok)}
    if error is not None:
        ack["error"] = str(error)
    if result is not None:
        ack["result"] = result
    return ack


# --------------------------------------------------------------------------
# Validation helpers
# --------------------------------------------------------------------------

def _num(obj: dict, name: str, required: bool = True,
         default=None) -> Optional[float]:
    value = obj.get(name, default)
    if value is None:
        if required:
            raise CommandError("missing field: %s" % name)
        return None
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        raise CommandError("field %s must be a number" % name)
    if abs(value) > MAX_COORD:
        raise CommandError("field %s out of range" % name)
    return float(value)


def _int(obj: dict, name: str, required: bool = True,
         default=None) -> Optional[int]:
    value = _num(obj, name, required=required, default=default)
    return None if value is None else int(value)


def _duration(obj: dict, default: int) -> int:
    if "durationMs" not in obj and "duration" in obj:
        obj = dict(obj, durationMs=obj["duration"])
    duration = _int(obj, "durationMs", required=False, default=default)
    if duration < 0 or duration > MAX_DURATION_MS:
        raise CommandError("durationMs must be 0..%d" % MAX_DURATION_MS)
    return duration


def _screen(obj: dict, default_w, default_h, required: bool):
    w = _int(obj, "screenWidth", required=False, default=default_w)
    h = _int(obj, "screenHeight", required=False, default=default_h)
    # A missing/invalid size (e.g. phone hello reporting 0 when its
    # display-geometry read failed) must not reject the command: treat
    # it as "no report" and fall back, a later valid hello recalibrates.
    if w is not None and w <= 1:
        w = None
    if h is not None and h <= 1:
        h = None
    if required:
        if w is None:
            w = FALLBACK_SCREEN_W
        if h is None:
            h = FALLBACK_SCREEN_H
    return w, h


def parse_command(raw, default_screen_w: Optional[int] = None,
                  default_screen_h: Optional[int] = None) -> Command:
    """Parse and validate one command (dict or JSON string) -> Command.

    Raises :class:`CommandError` with a client-safe message on any problem.
    """
    if isinstance(raw, (str, bytes)):
        try:
            raw = json.loads(raw)
        except (ValueError, UnicodeDecodeError) as exc:
            raise CommandError("invalid JSON: %s" % exc) from exc
    if not isinstance(raw, dict):
        raise CommandError("command must be a JSON object")

    cmd_id = raw.get("id")
    if cmd_id is None or isinstance(cmd_id, (dict, list)):
        raise CommandError("command id is required (string or number)")
    ctype = raw.get("cmd") or raw.get("type")
    if ctype not in COMMAND_TYPES:
        raise CommandError("unknown command type: %r (expected one of %s)"
                           % (ctype, ", ".join(COMMAND_TYPES)))

    cmd = Command(id=cmd_id, type=ctype)
    for attr, names in (("device_id", ("deviceId", "device_id")),
                        ("device_name", ("deviceName", "name")),
                        ("model", ("model",)),
                        ("manufacturer", ("manufacturer",)),
                        ("serial", ("serial",)),
                        ("hardware_id", ("hardwareId",))):
        for name in names:
            value = raw.get(name)
            if isinstance(value, str) and value.strip():
                setattr(cmd, attr, value.strip()[:128])
                break
    needs_screen = ctype in ("click", "doubleClick", "press", "swipe",
                             "multiTouch", "touchDown", "touchMove", "touchUp")
    # hello/screen carry the phone's own report only: do not substitute
    # executor defaults, or a report-less hello would look like a valid
    # phone calibration and pin the fallback size.
    if ctype in ("hello", "screen"):
        cmd.screen_w, cmd.screen_h = _screen(raw, None, None, required=False)
    else:
        cmd.screen_w, cmd.screen_h = _screen(
            raw, default_screen_w, default_screen_h, required=needs_screen)
    if ctype in ("hello", "screen"):
        cmd.density_dpi = _int(raw, "densityDpi", required=False)
        cmd.status_bar_h = _int(raw, "statusBarHeight", required=False,
                                default=0) or 0
        cmd.nav_bar_h = _int(raw, "navigationBarHeight", required=False,
                             default=0) or 0
        cmd.rotation = _int(raw, "rotation", required=False,
                            default=_int(raw, "orientation",
                                         required=False, default=0)) or 0
        cmd.screen_real = raw.get("screenReal") is True
        cmd.offset_x = _num(raw, "offsetX", required=False, default=0) or 0
        cmd.offset_y = _num(raw, "offsetY", required=False, default=0) or 0
    elif ctype == "setOffset":
        cmd.offset_x = _num(raw, "offsetX", required=False, default=0) or 0
        cmd.offset_y = _num(raw, "offsetY", required=False, default=0) or 0

    if ctype in ("hello", "screen", "ping"):
        cmd.duration_ms = 0
    elif ctype in ("click", "doubleClick", "press",
                   "touchDown", "touchMove", "touchUp"):
        cmd.x = _num(raw, "x")
        cmd.y = _num(raw, "y")
        cmd.duration_ms = _duration(
            raw, default=500 if ctype == "press" else 80)
    elif ctype == "click_old":
        cmd.x = _num(raw, "x")
        cmd.y = _num(raw, "y")
        cmd.duration_ms = _duration(raw, default=80)
    elif ctype == "swipe":
        cmd.x1, cmd.y1 = _num(raw, "x1"), _num(raw, "y1")
        cmd.x2, cmd.y2 = _num(raw, "x2"), _num(raw, "y2")
        cmd.duration_ms = _duration(raw, default=300)
        easing = raw.get("easing", "linear")
        if easing not in ("linear", "easeInOut"):
            raise CommandError("unknown easing: %r" % easing)
        cmd.easing = easing
    elif ctype == "multiTouch":
        cmd.duration_ms = _duration(raw, default=250)
        contacts = raw.get("contacts")
        if contacts is None and isinstance(raw.get("points"), list):
            # Android hidEvent format: [{action,x,y,pointer,delay}]
            grouped = {}
            total_delay = 0
            for pt in raw["points"]:
                if not isinstance(pt, dict):
                    raise CommandError("multiTouch points must be objects")
                pointer = int(pt.get("pointer", 1))
                grouped.setdefault(pointer, []).append(
                    {"x": pt.get("x"), "y": pt.get("y")})
                total_delay += int(pt.get("delay", 0) or 0)
            contacts = [{"id": max(0, ptr - 1), "path": path}
                        for ptr, path in sorted(grouped.items())]
            if total_delay:
                cmd.duration_ms = min(total_delay, MAX_DURATION_MS)
        if not isinstance(contacts, list) or not contacts:
            raise CommandError("multiTouch requires a non-empty contacts list")
        if len(contacts) > MAX_CONTACTS:
            raise CommandError("at most %d contacts" % MAX_CONTACTS)
        seen = set()
        for entry in contacts:
            if not isinstance(entry, dict):
                raise CommandError("each contact must be an object")
            cid = _int(entry, "id")
            if not 0 <= cid <= 15:
                raise CommandError("contact id must be 0..15")
            if cid in seen:
                raise CommandError("duplicate contact id: %d" % cid)
            seen.add(cid)
            path = entry.get("path")
            if not isinstance(path, list) or not path:
                raise CommandError("contact %d requires a non-empty path" % cid)
            if len(path) > MAX_PATH_POINTS:
                raise CommandError("contact path too long (max %d points)"
                                   % MAX_PATH_POINTS)
            points = []
            for p in path:
                if not isinstance(p, dict):
                    raise CommandError("path points must be {x, y} objects")
                points.append((_num(p, "x"), _num(p, "y")))
            cmd.contacts.append(ContactPath(contact_id=cid, path=points))
    elif ctype == "key":
        cmd.duration_ms = _duration(raw, default=50)
        keys = raw.get("keys")
        if keys is None and raw.get("key") is not None:
            keys = [raw["key"]]
        if keys is None and raw.get("char") is not None:
            keys = [str(raw["char"]).lower()]
        if keys is None and raw.get("keyCode") is not None:
            keys = [int(raw["keyCode"])]
        if not isinstance(keys, list) or not keys:
            raise CommandError("key command requires 'key' or non-empty 'keys'")
        if len(keys) > 6:
            raise CommandError("at most 6 simultaneous keys")
        for k in keys:  # validate names now so bad keys fail before queueing
            if isinstance(k, int):
                if not 0 <= k <= 255:
                    raise CommandError("keyCode must be 0..255")
                continue
            try:
                key_code_for(k)
            except ValueError as exc:
                raise CommandError(str(exc)) from exc
        cmd.keys = list(keys)
        cmd.key = keys[0]
        modifiers = raw.get("modifiers", [])
        if isinstance(raw.get("modifier"), str) and raw["modifier"]:
            modifiers = [m for m in raw["modifier"].replace("+", " ").split()
                         if m]
        if not isinstance(modifiers, list):
            raise CommandError("modifiers must be a list")
        try:
            modifier_mask(modifiers)
        except ValueError as exc:
            raise CommandError(str(exc)) from exc
        cmd.modifiers = list(modifiers)
    elif ctype == "stopAll":
        cmd.duration_ms = 0
    return cmd


# --------------------------------------------------------------------------
# stopAll state machine + executor
# --------------------------------------------------------------------------

class ExecutionState:
    """Generation-counter state machine behind stopAll.

    Every queued/running command captures the current generation.  stopAll
    bumps the generation, so anything captured earlier is cancelled: queued
    commands are dropped by the worker and a running trajectory aborts at
    its next step.  New commands after stopAll capture the new generation
    and run normally (stopAll is not a latch).
    """

    def __init__(self):
        self._lock = threading.Lock()
        self._generation = 0
        self._running_id = None
        self._stopped_count = 0

    @property
    def generation(self) -> int:
        with self._lock:
            return self._generation

    @property
    def running_id(self):
        with self._lock:
            return self._running_id

    def is_current(self, generation: int) -> bool:
        with self._lock:
            return generation == self._generation

    def begin(self, cmd_id, generation: int) -> bool:
        """Mark a command running; False if it was cancelled while queued."""
        with self._lock:
            if generation != self._generation:
                return False
            self._running_id = cmd_id
            return True

    def finish(self, cmd_id) -> None:
        with self._lock:
            if self._running_id == cmd_id:
                self._running_id = None

    def stop_all(self) -> dict:
        """Cancel queued + running work; returns what was interrupted."""
        with self._lock:
            interrupted = self._running_id
            self._generation += 1
            self._stopped_count += 1
            return {"generation": self._generation,
                    "interrupted": interrupted,
                    "stopCount": self._stopped_count}


class CommandExecutor:
    """Executes parsed commands against a device (AoaDevice or fake).

    The device only needs ``send_touch(contacts)`` and
    ``release_all()``.  Key commands are rejected: the HID keyboard
    interface was removed so the accessory never enumerates as a hard
    keyboard (hard-keyboard changes trigger relaunchIME package
    kills); keys go through the phone-side ime channel instead.
    ``sleep_fn`` is injectable for tests.
    """

    def __init__(self, device, default_screen_w: Optional[int] = None,
                 default_screen_h: Optional[int] = None,
                 sleep_fn: Callable[[float], None] = time.sleep,
                 step_ms: int = 16,
                 manual_screen: bool = False):
        self.device = device
        self.default_screen_w = default_screen_w
        self.default_screen_h = default_screen_h
        # Operator pinned --screen-width/height: phone reports must not
        # override it. Without it, hello/screen auto-calibrate.
        self.manual_screen = bool(manual_screen and default_screen_w
                                  and default_screen_h)
        self.calibration: dict = {}
        # Fixed pixel offset micro-adjustment (AScript set_offset style),
        # applied to every coordinate before conversion. Set via the
        # setOffset command or carried in hello; persists for the
        # executor lifetime (phone side persists across scripts).
        self.offset_x = 0.0
        self.offset_y = 0.0
        self.sleep_fn = sleep_fn
        self.step_ms = step_ms
        self.state = ExecutionState()

    def parse(self, raw) -> Command:
        return parse_command(raw, self.default_screen_w, self.default_screen_h)

    def stop_all(self) -> dict:
        """Cancel everything and physically release fingers/keys/buttons."""
        info = self.state.stop_all()
        try:
            self.device.release_all()
        except Exception as exc:  # release is best-effort, still report state
            info["releaseError"] = str(exc)
        return info

    def execute(self, cmd: Command, generation: Optional[int] = None) -> dict:
        """Run one command synchronously; returns a result dict for the ACK.

        Raises CommandError if the command was cancelled by stopAll.
        """
        if generation is None:
            generation = self.state.generation
        if cmd.type == "stopAll":
            return self.stop_all()
        if not self.state.begin(cmd.id, generation):
            raise CommandError("cancelled by stopAll")
        try:
            handler = {
                "hello": self._hello,
                "screen": self._hello,
                "setOffset": self._set_offset,
                "ping": lambda c, g: {"pong": True},
                "click": self._click,
                "doubleClick": self._double_click,
                "press": self._click,
                "touchDown": self._touch_down,
                "touchMove": self._touch_down,
                "touchUp": self._touch_up,
                "swipe": self._swipe,
                "multiTouch": self._multi_touch,
                "key": self._key,
            }[cmd.type]
            return handler(cmd, generation)
        finally:
            self.state.finish(cmd.id)

    # -- helpers ---------------------------------------------------------
    def _check(self, generation: int) -> None:
        if not self.state.is_current(generation):
            raise CommandError("cancelled by stopAll")

    def _sleep_ms(self, ms: float, generation: int) -> None:
        # Sleep in small slices so stopAll interrupts long holds promptly.
        remaining = ms / 1000.0
        while remaining > 0:
            self._check(generation)
            chunk = min(remaining, 0.02)
            self.sleep_fn(chunk)
            remaining -= chunk

    def _abs(self, cmd: Command, x: float, y: float) -> Tuple[int, int]:
        return point_to_abs(x + self.offset_x, y + self.offset_y,
                            cmd.screen_w, cmd.screen_h)

    def _set_offset(self, cmd: Command, generation: int) -> dict:
        self.offset_x, self.offset_y = cmd.offset_x, cmd.offset_y
        return {"offsetX": self.offset_x, "offsetY": self.offset_y}

    # -- command handlers --------------------------------------------------
    def _hello(self, cmd: Command, generation: int) -> dict:
        adopted = False
        if cmd.screen_w and cmd.screen_h and cmd.screen_w > 1 \
                and cmd.screen_h > 1 and not self.manual_screen:
            w, h = cmd.screen_w, cmd.screen_h
            if not cmd.screen_real and (cmd.status_bar_h or cmd.nav_bar_h):
                # Legacy report of the usable app area: bars are part of
                # the real display screenshots/touch cover, add them back
                # or Y mapping overshoots towards the bottom edge.
                h = h + cmd.status_bar_h + cmd.nav_bar_h
            if cmd.rotation in (1, 3) and w < h:
                w, h = h, w
            elif cmd.rotation in (0, 2) and w > h:
                w, h = h, w
            self.default_screen_w, self.default_screen_h = w, h
            adopted = True
        if cmd.offset_x or cmd.offset_y:
            self.offset_x, self.offset_y = cmd.offset_x, cmd.offset_y
        if not self.default_screen_w or self.default_screen_w <= 1:
            self.default_screen_w = FALLBACK_SCREEN_W
        if not self.default_screen_h or self.default_screen_h <= 1:
            self.default_screen_h = FALLBACK_SCREEN_H
        self.calibration = {
            "screenWidth": self.default_screen_w,
            "screenHeight": self.default_screen_h,
            "densityDpi": cmd.density_dpi,
            "statusBarHeight": cmd.status_bar_h,
            "navigationBarHeight": cmd.nav_bar_h,
            "rotation": cmd.rotation,
            "offsetX": self.offset_x,
            "offsetY": self.offset_y,
            "source": "manual" if self.manual_screen else
                      ("phone" if adopted else "default"),
        }
        return dict(self.calibration)

    def _double_click(self, cmd: Command, generation: int) -> dict:
        result = self._click(cmd, generation)
        self._sleep_ms(90, generation)
        self._click(cmd, generation)
        return result

    def _touch_down(self, cmd: Command, generation: int) -> dict:
        ax, ay = self._abs(cmd, cmd.x, cmd.y)
        self.device.send_touch([TouchContact(0, ax, ay, tip=True)])
        return {"xAbs": ax, "yAbs": ay}

    def _touch_up(self, cmd: Command, generation: int) -> dict:
        ax, ay = self._abs(cmd, cmd.x, cmd.y)
        self.device.send_touch([TouchContact(0, ax, ay, tip=False)])
        return {"xAbs": ax, "yAbs": ay}

    # Some kernels drop a down report whose position equals the last
    # reported position (unchanged-axis suppression) or that arrives
    # without a preceding in-range position, so the UI never sees a
    # click even though the report was ACKed.  Prime with a hover
    # (in-range, tip-up) report, hold at least MIN_CLICK_MS, then send
    # tip-up plus a full empty report so no contact can stay stuck.
    MIN_CLICK_MS = 60
    PRIME_MS = 30

    def _click(self, cmd: Command, generation: int) -> dict:
        ax, ay = self._abs(cmd, cmd.x, cmd.y)
        self.device.send_touch(
            [TouchContact(0, ax, ay, tip=False, in_range=True)])
        self._sleep_ms(self.PRIME_MS, generation)
        self.device.send_touch([TouchContact(0, ax, ay, tip=True)])
        try:
            self._sleep_ms(max(cmd.duration_ms, self.MIN_CLICK_MS),
                           generation)
        finally:
            self.device.send_touch([TouchContact(0, ax, ay, tip=False)])
            self.device.send_touch([])
        return {"xAbs": ax, "yAbs": ay}

    def _swipe(self, cmd: Command, generation: int) -> dict:
        points = generate_swipe_points(cmd.x1, cmd.y1, cmd.x2, cmd.y2,
                                       cmd.duration_ms, self.step_ms,
                                       cmd.easing)
        prev_t = 0
        last_abs = None
        try:
            for x, y, t_ms in points:
                self._check(generation)
                if t_ms > prev_t:
                    self._sleep_ms(t_ms - prev_t, generation)
                    prev_t = t_ms
                last_abs = self._abs(cmd, x, y)
                self.device.send_touch(
                    [TouchContact(0, last_abs[0], last_abs[1], tip=True)])
        finally:
            if last_abs is not None:
                self.device.send_touch(
                    [TouchContact(0, last_abs[0], last_abs[1], tip=False)])
                self.device.send_touch([])
        return {"points": len(points)}

    def _multi_touch(self, cmd: Command, generation: int) -> dict:
        # Resample every contact path to a common step count so all fingers
        # move together over duration_ms; shorter paths hold their end point.
        steps = max(len(c.path) for c in cmd.contacts)
        if cmd.duration_ms > 0:
            steps = max(steps, int(round(cmd.duration_ms / self.step_ms)) + 1)
        steps = max(steps, 2) if cmd.duration_ms > 0 else steps
        resampled = []
        for contact in cmd.contacts:
            pts = []
            for i in range(steps):
                if steps == 1 or len(contact.path) == 1:
                    pts.append(contact.path[0])
                else:
                    pos = i * (len(contact.path) - 1) / (steps - 1)
                    lo = int(pos)
                    hi = min(lo + 1, len(contact.path) - 1)
                    frac = pos - lo
                    x = contact.path[lo][0] + (contact.path[hi][0] - contact.path[lo][0]) * frac
                    y = contact.path[lo][1] + (contact.path[hi][1] - contact.path[lo][1]) * frac
                    pts.append((x, y))
            resampled.append((contact.contact_id, pts))

        interval = (cmd.duration_ms / (steps - 1)) if steps > 1 else 0
        last = None
        try:
            for i in range(steps):
                self._check(generation)
                if i > 0 and interval:
                    self._sleep_ms(interval, generation)
                last = [TouchContact(cid, *self._abs(cmd, pts[i][0], pts[i][1]),
                                     tip=True)
                        for cid, pts in resampled]
                self.device.send_touch(last)
        finally:
            if last is not None:
                self.device.send_touch(
                    [TouchContact(c.contact_id, c.x_abs, c.y_abs, tip=False)
                     for c in last])
                self.device.send_touch([])
        return {"contacts": len(cmd.contacts), "steps": steps}

    def _key(self, cmd: Command, generation: int) -> dict:
        # HID keyboard interface removed (touch-only enumeration, see
        # aoa_hid.register_all).  Phone scripts never reach here for
        # keys: hidEvent key methods reroute to ime.pressKey locally.
        # Panel/manual key commands land here and get a clear error.
        raise CommandError(
            "HID 键盘接口已移除，按键请走手机端 ime 通道"
            "（ime.pressKey/pressEnter/pressDelete；"
            "脚本 hidEvent 按键方法已自动改道）")
