#!/usr/bin/env python3
"""
PiKVM's real server code with fake hardware behind it.

Everything the app talks to is upstream kvmd: HTTP routing, auth, validators, the WebSocket protocol,
GPIO, OCR and the media server. Only what needs a real board is replaced: USB gadgets, ATX wiring,
the capture chip and the PiKVM Switch. The virtual drive is PiKVM's own code too, on ordinary folders in
place of the kernel's. Whatever the "host" receives can be read from
GET /api/test/events, and cleared with DELETE /api/test/events.

Usage: kvmd_server.py <kvmd checkout> <run dir> <kvmd|media>
"""

import __future__
import asyncio
import contextlib
import dataclasses
import datetime
import importlib.machinery
import io
import subprocess
import json
import os
import sys
import time
import types

KVMD, RUN, WHAT = sys.argv[1], sys.argv[2], sys.argv[3]
sys.argv = [sys.argv[0]]
sys.path.insert(0, KVMD)

# kvmd targets Python 3.14, which does not evaluate annotations. Compile it the same way on older ones.
if sys.version_info < (3, 14):
    sys.dont_write_bytecode = True

    def _source_to_code(self, data, path, *, _optimize=-1):
        flags = __future__.annotations.compiler_flag if str(path).startswith(KVMD) else 0
        return compile(data, path, "exec", flags=flags, dont_inherit=True, optimize=_optimize)

    importlib.machinery.SourceFileLoader.source_to_code = _source_to_code
# Only the real capture client needs this C module, and we replace that client.
sys.modules.setdefault("ustreamer", types.ModuleType("ustreamer"))
sys.modules.setdefault("spidev", types.ModuleType("spidev"))  # The same for the keyboard of a V1
if "systemd" not in sys.modules:
    with contextlib.suppress(ImportError):
        import systemd.journal  # noqa
    if "systemd" not in sys.modules:
        systemd = types.ModuleType("systemd")
        systemd.journal = types.ModuleType("systemd.journal")
        sys.modules.update({"systemd": systemd, "systemd.journal": systemd.journal})

from kvmd.apps import init  # noqa: E402
from kvmd.apps.kvmd.auth import AuthManager  # noqa: E402
from kvmd.apps.kvmd.ocr import Ocr  # noqa: E402
from kvmd.apps.kvmd.server import KvmdServer  # noqa: E402
from kvmd.apps.kvmd.ugpio import UserGpio  # noqa: E402
from kvmd.apps.media.server import MediaServer  # noqa: E402
from kvmd.clients.streamer import BaseStreamerClient, StreamerFormats, StreamerSnapshot  # noqa: E402
from kvmd.htserver import exposed_http, make_json_response  # noqa: E402
from kvmd.keyboard.mappings import WEB_TO_EVDEV  # noqa: E402
from kvmd.mouse import MOUSE_TO_EVDEV  # noqa: E402
from kvmd.plugins.hid import BaseHid  # noqa: E402
from kvmd.plugins.ugpio.noop import Plugin as NoopGpio  # noqa: E402
from kvmd import env  # noqa: E402
from kvmd.nbd.types import NbdImage, NbdState, NbdStateBinding, NbdStateDevice  # noqa: E402
from kvmd.apps import otgconf  # noqa: E402
from kvmd.plugins.msd.disabled import Plugin as NoMsd  # noqa: E402
from kvmd.plugins.msd.otg import Plugin as OtgMsd, fs as msd_fs  # noqa: E402
from kvmd.plugins.msd.otg.drive import Drive  # noqa: E402

# One of the names in kvmd's configs/kvmd/main: which PiKVM this is, what captures the picture, and its Raspberry Pi
MODEL = os.environ.get("KVMD_TEST_MODEL") or "v4mini-hdmi-rpi4"
(MODEL_NAME, MODEL_VIDEO, MODEL_BOARD) = MODEL.split("-")

EVENTS: list = []
KEYS = {v: k for (k, v) in WEB_TO_EVDEV.items()}
BUTTONS = {v: k for (k, v) in MOUSE_TO_EVDEV.items()}


def log(*ev) -> None:
    EVENTS.append(list(ev))


class Sub:
    """State source in the shape kvmd expects: poll_state() yields a full state, then changed keys."""

    def __init__(self) -> None:
        self._ev = asyncio.Event()
        self._full = True

    def changed(self) -> None:
        self._ev.set()

    async def trigger_state(self) -> None:
        self._full = True
        self._ev.set()

    async def get_state(self) -> dict:
        raise NotImplementedError

    async def poll_state(self):
        prev: dict = {}
        while True:
            await self._ev.wait()
            self._ev.clear()
            new = await self.get_state()
            diff = new if self._full else {k: v for (k, v) in new.items() if prev.get(k) != v}
            self._full = False
            prev = new
            if diff:
                yield diff


class FakeHid(Sub, BaseHid):
    def __init__(self) -> None:
        Sub.__init__(self)
        BaseHid.__init__(self, HID_CONFIG)
        self.kbd = "usb"
        self.mouse = "usb"
        self.connected = True
        self.caps = False

    @classmethod
    def get_plugin_name(cls) -> str:
        return "fake"

    async def sysprep(self) -> None:
        pass

    async def get_state(self) -> dict:
        absolute = (self.mouse in ["usb", "usb_win98"])
        return {
            "enabled": True, "online": True, "busy": False, "connected": self.connected if MODEL_NAME not in ("v0", "v1") else None,
            "keyboard": {
                "online": self.connected, "leds": {"caps": self.caps, "scroll": False, "num": True},
                "outputs": {"available": ["usb", "disabled"], "active": self.kbd} if MODEL_NAME not in ("v2", "v3") else {"available": [], "active": ""},
            },
            "mouse": {
                "online": self.connected, "absolute": absolute,
                # Only the V4s have two mice from the start
                "outputs": {"available": ["usb", "usb_win98", "usb_rel", "disabled"], "active": self.mouse} if MODEL_NAME not in ("v2", "v3") else {"available": [], "active": ""},
            },
            **self._get_jiggler_state(),
        }

    trigger_state = Sub.trigger_state
    poll_state = Sub.poll_state

    async def reset(self) -> None:
        log("hid_reset")

    def set_params(self, keyboard_output=None, mouse_output=None, jiggler=None) -> None:
        self.kbd = (keyboard_output or self.kbd)
        self.mouse = (mouse_output or self.mouse)
        if jiggler is not None:
            self._set_jiggler_active(jiggler)
        self.changed()

    def set_connected(self, connected: bool) -> None:
        self.connected = connected
        self.changed()

    def _send_key_event(self, key: int, state: bool) -> None:
        log("key", KEYS[key], state)
        if KEYS[key] == "CapsLock" and state:
            self.caps = not self.caps
            self.changed()

    def _send_mouse_button_event(self, button: int, state: bool) -> None:
        log("button", BUTTONS[button], state)

    def _send_mouse_move_event(self, to_x: int, to_y: int) -> None:
        log("move", to_x, to_y)

    def _send_mouse_relative_event(self, delta_x: int, delta_y: int) -> None:
        log("rel", delta_x, delta_y)

    def _send_mouse_wheel_event(self, delta_x: int, delta_y: int) -> None:
        log("wheel", delta_x, delta_y)

    def _clear_events(self) -> None:
        pass


class FakeAtx(Sub):
    power = True

    async def get_state(self) -> dict:
        return {"enabled": True, "busy": False, "leds": {"power": self.power, "hdd": False}}

    async def _click(self, name: str) -> None:
        log("atx", name)
        self.power = (not self.power if name == "power" else self.power)
        self.changed()

    async def click_power(self, wait: bool) -> None:
        await self._click("power")

    async def click_power_long(self, wait: bool) -> None:
        await self._click("power_long")

    async def click_reset(self, wait: bool) -> None:
        await self._click("reset")

    power_on = power_off = power_off_hard = power_reset_hard = click_power


PINS: dict = {}


async def _pin_read(_, pin: str) -> bool:
    return PINS.get(pin, False)


async def _pin_write(self, pin: str, state: bool) -> None:
    if pin == USB_CABLE and state and not PINS.get(pin):
        _usb_plugged_in()
    PINS[pin] = state
    self._notifier.notify()


def _pin_register(_, pin: str, initial) -> None:
    PINS[pin] = bool(initial)


(NoopGpio.read, NoopGpio.write, NoopGpio.register_output) = (_pin_read, _pin_write, _pin_register)


# ----- The virtual drive -----

env.SYSFS_PREFIX = RUN
env.ETC_PREFIX = RUN
USB_CABLE = "22"  # __v3_usb_breaker__
MSD = f"{RUN}/msd"
GADGET = f"{RUN}/sys/kernel/config/usb_gadget/kvmd"
LUN = f"{GADGET}/functions/mass_storage.usb0/lun.0"


def _usb_plugged_in() -> None:
    """Computers look at what kind of drive it is only when USB gets connected."""
    with open(f"{LUN}/cdrom") as file:
        log("usb", "cd" if file.read().strip() == "1" else "stick")


class FakeNbd:
    """KVMD-NBD, which attaches images from other servers."""

    def __init__(self) -> None:
        self.state = NbdState(time.time(), NbdStateDevice(f"{RUN}/nbd"), None)
        self.changed = asyncio.Event()
        self.changed.set()

    def _set(self, binding) -> NbdState:
        self.state = NbdState(time.time(), self.state.device, binding)
        self.changed.set()
        return self.state

    async def plan(self, url: str, params: dict) -> NbdState:
        log("msd_remote", url, params)
        image = NbdImage(url, url.split(":")[0], url.split("/")[-1], 10 ** 9, time.time(), False)
        return self._set(NbdStateBinding("1", image, "planned", None))

    async def unplan(self) -> NbdState:
        return self._set(None)

    async def bind(self) -> NbdState:
        return self._set(dataclasses.replace(self.state.binding, status="running"))

    async def unbind(self) -> NbdState:
        return self._set(self.state.binding and dataclasses.replace(self.state.binding, status="stopped"))

    async def poll_state(self):
        while True:
            await self.changed.wait()
            self.changed.clear()
            yield self.state


def make_folder() -> None:
    """What pikvm/kvmd-mtp leaves on a PiKVM whose USB port is full: the shared folder waits, everything else is plugged in."""
    for path in ("otg", "mtp/share", "mtp/tmp"):
        os.makedirs(f"{RUN}/{path}", exist_ok=True)
    for (func, desc, eps) in (
        ("hid.usb0", "Keyboard", 1), ("hid.usb1", "Absolute Mouse", 1), ("hid.usb2", "Relative Mouse", 1),
        ("mass_storage.usb0", "Mass Storage Drive", 2), ("uac2.usb0", "Microphone", 2), ("uvc.usb0", "Camera", 2),
        ("ffs.usb0", "Shared folder (MTP)", 3),
    ):
        if MODEL_NAME in ("v2", "v3") and func in ("hid.usb2", "uac2.usb0", "uvc.usb0"):
            continue
        os.makedirs(f"{GADGET}/functions/{func}", exist_ok=True)
        with open(f"{RUN}/otg/{func}@meta.json", "w") as file:
            json.dump({"function": func, "description": desc, "endpoints": eps, "starter": ["otg", "devices", "hid", "mouse_alt", "start"] if func == "hid.usb2" else ["otg", "devices"]}, file)
        if func not in ("ffs.usb0", "mass_storage.usb0"):
            os.symlink(f"{GADGET}/functions/{func}", f"{GADGET}/configs/c.1/{func}")
    # The list comes from PiKVM's own tool, as on a real one
    said = io.StringIO()
    with contextlib.redirect_stdout(said):
        otgconf._GadgetControl(f"{RUN}/otg", "", 9, 0).list_functions()  # pylint: disable=protected-access
    with open(f"{RUN}/mtp/info.json", "w") as file:
        subprocess.run([sys.executable, f"{os.path.dirname(__file__)}/../pikvm/kvmd-mtp/kvmd-mtp-web", "--info"], input=said.getvalue().encode(), stdout=file, check=True)


def make_msd() -> OtgMsd:
    """PiKVM's own virtual drive. Of the kernel's half only what a file can't do by itself is added."""
    for path in (MSD, LUN, f"{RUN}/etc", f"{GADGET}/configs/c.1", f"{RUN}/sys/class/udc/test.usb"):
        os.makedirs(path, exist_ok=True)
    os.symlink(f"{GADGET}/functions/mass_storage.usb0", f"{GADGET}/configs/c.1/mass_storage.usb0")
    with open(f"{GADGET}/UDC", "w") as file:
        file.write("test.usb\n")
    make_folder()
    for (param, value) in {"file": "", "cdrom": "1", "ro": "1", "forced_eject": ""}.items():
        with open(f"{LUN}/{param}", "w") as file:
            file.write(value + "\n")
    with open(f"{RUN}/etc/fstab", "w") as file:
        file.write(f"LABEL=PIMSD {MSD} ext4 nofail,ro,X-kvmd.otgmsd-root={MSD} 0 0\n")
    for (name, size) in {
        "debian-13.2.0-amd64-netinst.iso": 790 * 1024 ** 2, "memtest86-usb.img": 512 * 1024 ** 2,
        "Win11_25H2_English_x64.iso": 7300 * 1024 ** 2,
    }.items():
        with open(f"{MSD}/{name}", "wb") as file:
            file.truncate(size)

    # Two storages: the card, and the place in memory from the guide. Mounting them for real would need root
    if os.environ.get("KVMD_TEST_ADDON") != "no":
        os.makedirs(f"{MSD}/memory", exist_ok=True)
    is_mount = os.path.ismount
    os.path.ismount = (lambda path: path in (MSD, f"{MSD}/memory") or is_mount(path))

    set_image_path = Drive.set_image_path

    def set_and_eject(self, path: str) -> None:
        set_image_path(self, path)
        if not path:
            with open(f"{LUN}/file", "w") as file:
                file.write("\n")
        log("msd_connected", bool(path))

    Drive.set_image_path = set_and_eject
    return OtgMsd(types.SimpleNamespace(remount_cmd=["/bin/true", "{mode}"]), FakeNbd())


class FakeStreamer(Sub):
    def __init__(self) -> None:
        super().__init__()
        self.params = {"quality": 80, "desired_fps": 60, "h264_bitrate": 5000, "h264_gop": 30}
        if MODEL_VIDEO == "hdmiusb":
            self.params = {"desired_fps": 30, "resolution": "1920x1080"}

    async def get_state(self) -> dict:
        p = self.params
        if MODEL_VIDEO == "hdmiusb":  # Cheap capture sticks send finished JPEGs, in sizes to choose from
            return {
                "features": {"quality": False, "resolution": True, "h264": False},
                "limits": {"desired_fps": {"min": 0, "max": 70}, "available_resolutions": ["1920x1080", "1280x720", "640x480"]},
                "params": dict(p), "applied": dict(p),
                "streamer": {
                    "encoder": {"type": "HW", "quality": 0}, "sinks": {},
                    "source": {"resolution": {"width": 1280, "height": 720}, "online": True, "desired_fps": p["desired_fps"], "captured_fps": 30},
                    "stream": {"queued_fps": 0, "clients": 0, "clients_stat": {}},
                },
                "snapshot": {"saved": None},
            }
        return {
            "features": {"quality": True, "resolution": False, "h264": True},
            "limits": {
                "desired_fps": {"min": 0, "max": 70}, "h264_bitrate": {"min": 25, "max": 20000},
                "h264_gop": {"min": 0, "max": 60},
            },
            "params": dict(p), "applied": dict(p),
            "streamer": {
                "encoder": {"type": "M2M-IMAGE", "quality": p["quality"]},
                "h264": {"bitrate": p["h264_bitrate"], "gop": p["h264_gop"], "online": True, "fps": 30},
                "sinks": {}, "source": {
                    "resolution": {"width": 1280, "height": 720}, "online": True,
                    "desired_fps": p["desired_fps"], "captured_fps": 30,
                },
                "stream": {"queued_fps": 0, "clients": 0, "clients_stat": {}},
            },
            "snapshot": {"saved": None},
        }

    def get_params(self) -> dict:
        return dict(self.params)

    def set_params(self, params: dict) -> None:
        self.params.update(params)
        self.changed()

    async def ensure_start(self) -> None:
        pass

    async def ensure_stop(self) -> None:
        pass

    async def ensure_restart(self) -> None:
        log("streamer_restart")

    async def take_snapshot(self, save: bool, load: bool, allow_offline: bool) -> StreamerSnapshot:
        with open(f"{RUN}/desktop.jpg", "rb") as file:
            return StreamerSnapshot(online=True, width=1280, height=720, headers=(), data=file.read())

    def remove_snapshot(self) -> None:
        pass


class FakeSnapshoter:
    def snapshoting(self) -> bool:
        return False

    async def run(self, is_live, notifier) -> None:
        await asyncio.Event().wait()


class FakeInfo(Sub):
    def get_subs(self) -> set:
        return {"node", "system", "health", "fan", "extras", "meta", "auth", "uptime"}

    async def get_state(self, fields=None) -> dict:
        never = {"now": False, "past": False}
        state = {
            "node": {"host": "pikvm"},
            "system": {
                "kvmd": {"version": "4.246"},
                "streamer": {"app": "ustreamer", "version": "6.60", "features": {"HAS_PDEATHSIG": True, "WITH_JANUS": True}},
                "kernel": {"system": "Linux", "release": "6.12.61-rpi", "version": "#1 SMP PREEMPT", "machine": "aarch64"},
                "platform": {
                    "type": "rpi", "base": "Raspberry Pi Compute Module 4 Rev 1.1", "serial": "0000000000000000",
                    "model": MODEL_NAME, "video": MODEL_VIDEO, "board": MODEL_BOARD,
                },
            },
            "health": {
                "temp": {"cpu": 47.7}, "cpu": {"percent": 12}, "mem": {"percent": 21.4, "total": 10 ** 9, "available": 10 ** 8},
                "throttling": {
                    "raw_flags": 0, "ignore_past": True,
                    "parsed_flags": {"undervoltage": never, "freq_capped": never, "throttled": never},
                },
            },
            "fan": {"monitored": False, "state": None},
            "extras": {
                "webterm": {"name": "Terminal", "path": "extras/webterm/ttyd", "enabled": True, "started": True, "place": 10},
                "vnc": {"name": "VNC", "path": "vnc", "enabled": False, "started": False, "port": 5900, "place": 20},
            },
            "meta": {"server": {"host": "@auto"}},
            "auth": {"enabled": True},
        }
        return {k: v for (k, v) in state.items() if fields is None or k in fields}


class FakeSwitch(Sub):
    def __init__(self, ports: int) -> None:
        super().__init__()
        self.n = ports
        self.active = 0
        self.names = ["Desktop", "Laptop", "", "Lab box"][:ports]
        self.beacons = [False] * ports
        self.uplinks = [False]

        def color(red: int, green: int, blue: int, blink: int=0) -> dict:
            return {"red": red, "green": green, "blue": blue, "brightness": 191, "blink_ms": blink}

        self.colors = {
            "inactive": color(255, 0, 0), "active": color(0, 255, 0), "flashing": color(0, 170, 255),
            "beacon": color(228, 44, 156, 250), "bootloader": color(255, 170, 0),
        }
        info = {
            "mfc_id": "LNX", "product_id": 0x7773, "serial": 1, "monitor_name": "PiKVM", "monitor_serial": None, "audio": True,
        }
        self.edids = {"default": {"name": "Default", "data": "00FFFFFFFFFFFF00" * 32, "parsed": info}}

    async def get_state(self) -> dict:
        n = self.n
        delays = {"power": 0.5, "power_long": 5.5, "reset": 0.5}
        return {
            "model": {
                "firmware": {"version": 8}, "units": ([{"firmware": {"version": 8, "devbuild": False}}] if n else []),
                "ports": [{
                    "unit": 0, "channel": i, "name": self.names[i], "id": str(i + 1),
                    "atx": {"click_delays": delays}, "video": {"dummy": False},
                } for i in range(n)],
                "limits": {"atx": {"click_delays": {k: {"default": v, "min": 0, "max": 10} for (k, v) in delays.items()}}},
            },
            "summary": {"active_port": self.active if n else -1, "active_id": str(self.active + 1), "synced": True},
            "edids": {"all": dict(self.edids), "used": ["default"] * n},
            "colors": dict(self.colors),
            "video": {"links": [i < 2 for i in range(n)]}, "usb": {"links": [i < 2 for i in range(n)]},
            "beacons": {"uplinks": self.uplinks[:n and 1], "downlinks": [False][:n and 1], "ports": list(self.beacons)},
            "atx": {"busy": [False] * n, "leds": {"power": [i < 2 for i in range(n)], "hdd": [False] * n}},
        }

    async def set_active_port(self, port: float) -> None:
        log("switch_port", int(port))
        self.active = int(port)
        self.changed()

    async def set_port_beacon(self, port: float, on: bool) -> None:
        self.beacons[int(port)] = on
        self.changed()

    async def set_uplink_beacon(self, unit: int, on: bool) -> None:
        self.uplinks[unit] = on
        self.changed()

    async def set_port_params(self, port: float, **params) -> None:
        log("switch_params", int(port), {k: str(v) for (k, v) in params.items()})
        self.names[int(port)] = params.get("name", self.names[int(port)])
        self._full = True
        self.changed()

    async def set_colors(self, **params) -> None:
        log("switch_colors", params)

    async def create_edid(self, name: str, data_hex: str) -> str:
        self.edids["00000000-1111-2222-3333-444444444444"] = {"name": name, "data": data_hex, "parsed": None}
        self.changed()
        return "00000000-1111-2222-3333-444444444444"

    async def remove_edid(self, edid_id: str) -> None:
        self.edids.pop(edid_id, None)
        self.changed()

    async def atx_click_power(self, port: float) -> None:
        log("switch_atx", int(port), "power")

    async def atx_click_power_long(self, port: float) -> None:
        log("switch_atx", int(port), "power_long")

    async def atx_click_reset(self, port: float) -> None:
        log("switch_atx", int(port), "reset")

    atx_power_on = atx_power_off = atx_power_off_hard = atx_power_reset_hard = atx_click_power


class FakeAlerts(Sub):
    acked = False

    async def get_state(self) -> dict:
        return {"active": {"donate": False}}

    async def ack(self, alerts: list) -> None:
        log("ack", alerts)


class FakeLog:
    async def poll_log(self, seek: int, follow: bool):
        lines = [
            ("kvmd.service", "INFO", "Started kvmd 4.246"), ("kvmd-janus.service", "INFO", "Janus WebRTC server is ready"),
            ("kvmd.service", "INFO", "Authorized user 'admin'"), ("kvmd-otg.service", "WARNING", "UDC reattached"),
        ]
        base = datetime.datetime(2026, 12, 21, 18, 0, 0)
        for (i, (service, level, msg)) in enumerate(lines * 5):
            yield {"dt": base + datetime.timedelta(seconds=i), "service": service, "msg": f"kvmd.apps {level} --- {msg}"}
        i = 0
        while follow:
            await asyncio.sleep(1)
            i += 1
            yield {"dt": base + datetime.timedelta(seconds=60 + i), "service": "kvmd.service", "msg": f"tick {i}"}


class TestApi:
    server = None

    @exposed_http("POST", "/test/drop", auth_required=False)
    async def drop(self, _):
        await self.server._close_all_wss()
        return make_json_response()

    @exposed_http("GET", "/test/events", auth_required=False)
    async def get(self, _):
        return make_json_response({"events": list(EVENTS)})

    @exposed_http("DELETE", "/test/events", auth_required=False)
    async def clear(self, _):
        EVENTS.clear()
        return make_json_response()


class FileH264(BaseStreamerClient):
    """Loops an Annex B file whose frames start with an access unit delimiter."""

    def get_format(self) -> int:
        return StreamerFormats.H264

    @contextlib.asynccontextmanager
    async def reading(self):
        with open(f"{RUN}/desktop.h264", "rb") as file:
            aud = b"\x00\x00\x00\x01\x09"
            frames = [aud + part for part in file.read().split(aud)[1:]]
        i = 0

        async def read_frame(key_required: bool) -> dict:
            nonlocal i
            await asyncio.sleep(1 / 30)
            i = (0 if key_required else (i + 1) % len(frames))
            data = frames[i]
            return {"data": data, "key": b"\x00\x00\x01\x65" in data, "online": True, "width": 1280, "height": 720, "format": self.get_format()}

        yield read_frame


def main() -> None:
    global HID_CONFIG
    if WHAT == "media":
        MediaServer(h264_streamer=(FileH264() if MODEL_VIDEO == "hdmi" else None), jpeg_streamer=None).run(
            unix_path=f"{RUN}/media.sock", unix_rm=True, unix_mode=0o666, heartbeat=15.0, access_log_format="%r %s")
        return

    ia = init(
        prog="kvmd",
        test_args=[
            f"--main-config={KVMD}/configs/kvmd/main/{MODEL}.yaml", "--legacy-auth-config=/dev/null",
            f"--override-dir={RUN}/override.d", f"--override-config={RUN}/override.yaml",
        ],
        load_auth=True, load_hid=True, load_gpio=True,
    )
    config = ia.config.kvmd
    HID_CONFIG = config.hid
    (hid, streamer) = (FakeHid(), FakeStreamer())
    server = KvmdServer(
        auth=AuthManager(
            enabled=True, expire=0, extend=False, usc_users=[], usc_groups=[], unauth_paths=[],
            int_c=config.auth.internal, ext_c=config.auth.external, force_int_users=[],
            totp_secret_path=os.environ.get("KVMD_TEST_TOTP", ""),
        ),
        im=FakeInfo(), log_reader=FakeLog(), ugpio=UserGpio(config.gpio), ocr=Ocr(**config.ocr._unpack()),
        switch=FakeSwitch(int(os.environ.get("KVMD_TEST_PORTS", "0"))), alerts=FakeAlerts(),
        hid=hid, atx=FakeAtx(), msd=(make_msd() if config.msd.type == "otg" else NoMsd(types.SimpleNamespace(), FakeNbd())), streamer=streamer, snapshoter=FakeSnapshoter(),
        allow_redirects=[], keymap_path=f"{KVMD}/contrib/keymaps/en-us", stream_forever=False,
    )
    api = TestApi()
    api.server = server
    server._KvmdServer__apis.append(api)
    server.run(unix_path=f"{RUN}/kvmd.sock", unix_rm=True, unix_mode=0o666, heartbeat=15.0, access_log_format="%r %s")


if __name__ == "__main__":
    main()
