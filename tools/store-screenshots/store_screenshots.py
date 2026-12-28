#!/usr/bin/env python3
"""Generate Play Store screenshots by replaying a scripted UI flow over adb.

Standard library only. See README.md for the flow file format.

  store_screenshots.py run flows/default.json [--serial S] [--profile NAME] [--dry-run]
  store_screenshots.py emulators              # list AVDs a profile can name
  store_screenshots.py check [DIR]            # validate screenshots against Play rules
  store_screenshots.py check-graphics FILE... # validate icon / feature graphic sizes
"""
import argparse
import json
import re
import shutil
import struct
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

HERE = Path(__file__).resolve().parent

# Play Console screenshot rules (edit here if Google changes them).
SHOT_MIN_PX = 320
SHOT_MAX_PX = 3840
SHOT_MAX_RATIO = 2.0  # longer side may be at most 2x the shorter side
SHOT_MAX_BYTES = 8 * 1024 * 1024
SHOT_COUNT_RANGE = (2, 8)
GRAPHIC_SIZES = {"icon": (512, 512), "feature": (1024, 500)}

DEMO_CLOCK = "1200"


class FlowError(Exception):
    pass


# --------------------------------------------------------------------------
# adb
# --------------------------------------------------------------------------
def find_adb():
    found = shutil.which("adb")
    if found:
        return found
    sdk = Path.home() / "Library/Android/sdk/platform-tools/adb"
    if sdk.exists():
        return str(sdk)
    raise FlowError("adb not found on PATH")


class Adb:
    def __init__(self, serial=None, dry_run=False):
        self.dry_run = dry_run
        self.base = [find_adb() if not dry_run else "adb"]
        if serial:
            self.base += ["-s", serial]

    def run(self, *args, binary=False, check=True):
        cmd = self.base + list(args)
        if self.dry_run:
            print("   $", " ".join(cmd))
            return b"" if binary else ""
        proc = subprocess.run(cmd, capture_output=True)
        if check and proc.returncode != 0:
            raise FlowError(f"{' '.join(cmd)} failed: {proc.stderr.decode(errors='replace').strip()}")
        return proc.stdout if binary else proc.stdout.decode(errors="replace")

    def shell(self, *args, **kw):
        return self.run("shell", *args, **kw)

    def dump_ui(self):
        raw = self.run("exec-out", "uiautomator", "dump", "/dev/tty")
        start = raw.find("<?xml")
        end = raw.rfind("</hierarchy>")
        if start < 0 or end < 0:
            raise FlowError("uiautomator dump returned no hierarchy")
        return raw[start:end + len("</hierarchy>")]

    def screenshot(self):
        data = self.run("exec-out", "screencap", "-p", binary=True)
        if not self.dry_run and not data.startswith(b"\x89PNG"):
            raise FlowError("screencap returned no PNG data (is the screen off or the window FLAG_SECURE? "
                            "use a debug build)")
        return data


def pick_device(serial):
    if serial:
        return serial
    out = subprocess.run([find_adb(), "devices"], capture_output=True, text=True).stdout
    devices = [l.split()[0] for l in out.splitlines()[1:] if len(l.split()) == 2 and l.split()[1] == "device"]
    if not devices:
        raise FlowError("no adb device connected")
    if len(devices) > 1:
        raise FlowError(f"several devices connected, pass --serial: {', '.join(devices)}")
    return devices[0]


# --------------------------------------------------------------------------
# UI lookup
# --------------------------------------------------------------------------
BOUNDS_RE = re.compile(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]")
SELECTOR_KEYS = ("text", "text_contains", "desc", "desc_contains", "text_or_desc", "id", "class")


def parse_nodes(xml_text):
    nodes = []
    for el in ET.fromstring(xml_text).iter("node"):
        m = BOUNDS_RE.fullmatch(el.get("bounds", ""))
        if not m:
            continue
        l, t, r, b = map(int, m.groups())
        nodes.append({
            "text": el.get("text", ""),
            "desc": el.get("content-desc", ""),
            "id": el.get("resource-id", ""),
            "class": el.get("class", ""),
            "bounds": (l, t, r, b),
        })
    return nodes


def matches(node, sel):
    if "text" in sel and node["text"] != sel["text"]:
        return False
    if "text_contains" in sel and sel["text_contains"].lower() not in node["text"].lower():
        return False
    # Same label shown as text in a drawer, or only as a content description on an icon-only rail.
    if "text_or_desc" in sel and sel["text_or_desc"] not in (node["text"], node["desc"]):
        return False
    if "desc" in sel and node["desc"] != sel["desc"]:
        return False
    if "desc_contains" in sel and sel["desc_contains"].lower() not in node["desc"].lower():
        return False
    if "id" in sel and not node["id"].endswith(sel["id"]):
        return False
    if "class" in sel and node["class"] != sel["class"]:
        return False
    return True


def find_node(nodes, sel):
    found = [n for n in nodes if matches(n, sel)]
    index = sel.get("index", 0)
    return found[index] if index < len(found) else None


def center(node):
    l, t, r, b = node["bounds"]
    return (l + r) // 2, (t + b) // 2


# --------------------------------------------------------------------------
# flow execution
# --------------------------------------------------------------------------
KEYS = {"BACK": 4, "HOME": 3, "ENTER": 66, "TAB": 61, "DEL": 67, "APP_SWITCH": 187,
        "DPAD_DOWN": 20, "DPAD_UP": 19, "ESCAPE": 111}
ACTIONS = {"launch", "stop", "clear_data", "tap", "type", "key", "swipe", "wait", "wait_for",
           "screenshot", "grant_permission", "night_mode"}


def selector_of(step):
    return {k: step[k] for k in SELECTOR_KEYS + ("index",) if k in step}


def validate_config(cfg):
    errors = []
    if not cfg.get("package"):
        errors.append("missing 'package'")
    names = set()
    for p in cfg.get("profiles", [{"name": "phone"}]):
        if not p.get("name"):
            errors.append("profile without a name")
        elif p["name"] in names:
            errors.append(f"duplicate profile {p['name']}")
        names.add(p.get("name"))
        if ("size" in p) != ("density" in p):
            errors.append(f"profile {p.get('name')}: give both 'size' and 'density', or neither")
        if "size" in p and not re.fullmatch(r"\d+x\d+", p["size"]):
            errors.append(f"profile {p['name']}: size must look like 1080x1920")
    for section in ("setup", "flow"):
        for i, step in enumerate(cfg.get(section, [])):
            where = f"{section}[{i}]"
            action = step.get("action")
            if "profiles" in step and not (isinstance(step["profiles"], list) and
                                           all(p in names for p in step["profiles"])):
                errors.append(f"{where}: 'profiles' must list profile names from this file")
            if action not in ACTIONS:
                errors.append(f"{where}: unknown action {action!r}")
            elif action == "night_mode" and not isinstance(step.get("enabled"), bool):
                errors.append(f"{where}: night_mode needs 'enabled': true or false")
            elif action == "launch" and not isinstance(step.get("extras", {}), dict):
                errors.append(f"{where}: launch 'extras' must be an object")
            elif action == "tap" and not (selector_of(step).keys() - {"index"} or "xy" in step):
                errors.append(f"{where}: tap needs a selector or xy")
            elif action == "screenshot" and not re.fullmatch(r"[\w.-]+", step.get("name", "")):
                errors.append(f"{where}: screenshot needs a simple 'name'")
            elif action == "key" and str(step.get("key", "")).upper() not in KEYS:
                errors.append(f"{where}: key must be one of {sorted(KEYS)}")
            elif action == "swipe" and step.get("direction") not in ("up", "down", "left", "right"):
                errors.append(f"{where}: swipe needs direction up/down/left/right")
            elif action == "wait_for" and not selector_of(step):
                errors.append(f"{where}: wait_for needs a selector")
            elif action == "type" and "text" not in step:
                errors.append(f"{where}: type needs 'text'")
    shots = [s["name"] for s in cfg.get("flow", []) if s.get("action") == "screenshot" and "name" in s]
    for dup in {n for n in shots if shots.count(n) > 1}:
        errors.append(f"screenshot name used twice: {dup}")
    return errors


class Runner:
    def __init__(self, adb, cfg, out_dir, dry_run, profile_name=None):
        self.adb, self.cfg, self.out_dir, self.dry = adb, cfg, out_dir, dry_run
        self.profile_name = profile_name
        self.package = cfg["package"]
        self.shots = []
        self.screen = (1080, 1920)

    def refresh_screen_size(self):
        if self.dry:
            return
        m = re.search(r"(\d+)x(\d+)", self.adb.shell("wm", "size").splitlines()[-1])
        if m:
            self.screen = (int(m.group(1)), int(m.group(2)))

    def wait_node(self, sel, timeout):
        if self.dry:
            return {"bounds": (0, 0, 2, 2)}
        deadline = time.time() + timeout
        while True:
            node = find_node(parse_nodes(self.adb.dump_ui()), sel)
            if node or time.time() >= deadline:
                return node
            time.sleep(0.6)

    def step(self, step):
        action = step["action"]
        if "profiles" in step and self.profile_name not in step["profiles"]:
            return  # step is limited to other profiles
        timeout = step.get("timeout", self.cfg.get("defaultTimeout", 10))
        optional = step.get("optional", False)
        label = step.get("comment") or action
        print(f" - {label}")
        try:
            getattr(self, "do_" + action)(step, timeout)
        except FlowError as e:
            if optional:
                print(f"   (optional step skipped: {e})")
            else:
                raise FlowError(f"step '{label}' failed: {e}")
        delay = step.get("then_wait", self.cfg.get("stepDelay", 0.8))
        if not self.dry:
            time.sleep(delay)

    def do_launch(self, step, _):
        # `extras` become intent extras (bool -> --ez, int -> --ei, str -> --es); -S restarts
        # the app so a fresh process sees them. The automation build reads
        # automation_skip_onboarding / automation_seed (see AutomationBootstrap.kt).
        cmd = ["am", "start", "-S", "-W", "-n", f"{self.package}/{self.cfg.get('activity', 'com.pulse.rune.vault.MainActivity')}"]
        for key, value in step.get("extras", {}).items():
            flag = "--ez" if isinstance(value, bool) else "--ei" if isinstance(value, int) else "--es"
            cmd += [flag, key, str(value).lower() if isinstance(value, bool) else str(value)]
        self.adb.shell(*cmd)

    def do_stop(self, step, _):
        self.adb.shell("am", "force-stop", self.package)

    def do_clear_data(self, step, _):
        self.adb.shell("pm", "clear", self.package)

    def do_night_mode(self, step, _):
        # System-wide dark theme; the app follows it (theme preference defaults to "system").
        # run_profile restores the device's original setting afterwards.
        self.adb.shell("cmd", "uimode", "night", "yes" if step["enabled"] else "no")

    def do_grant_permission(self, step, _):
        self.adb.shell("pm", "grant", self.package, step["permission"])

    def do_tap(self, step, timeout):
        if "xy" in step:
            x, y = step["xy"]
        else:
            sel = selector_of(step)
            node = self.wait_node(sel, timeout)
            if not node:
                raise FlowError(f"nothing on screen matches {sel}")
            x, y = center(node)
        self.adb.shell("input", "tap", str(x), str(y))

    def do_type(self, step, timeout):
        sel = selector_of(step)
        if sel:
            self.do_tap(step, timeout)
            time.sleep(0.4)
        # `input text` takes %s for a space; quote everything else for the device shell.
        text = step["text"].replace("%", "%25").replace(" ", "%s")
        self.adb.shell("input", "text", "'" + text.replace("'", "'\\''") + "'")

    def do_key(self, step, _):
        self.adb.shell("input", "keyevent", str(KEYS[step["key"].upper()]))

    def do_swipe(self, step, _):
        w, h = self.screen
        d = step["direction"]
        cx, cy = w // 2, h // 2
        pts = {"up": (cx, int(h * .7), cx, int(h * .3)), "down": (cx, int(h * .3), cx, int(h * .7)),
               "left": (int(w * .8), cy, int(w * .2), cy), "right": (int(w * .2), cy, int(w * .8), cy)}[d]
        self.adb.shell("input", "swipe", *map(str, pts), str(step.get("duration_ms", 350)))

    def do_wait(self, step, _):
        if not self.dry:
            time.sleep(step.get("seconds", 1))

    def do_wait_for(self, step, timeout):
        if not self.wait_node(selector_of(step), timeout):
            raise FlowError(f"timed out waiting for {selector_of(step)}")

    def do_screenshot(self, step, _):
        path = self.out_dir / f"{len(self.shots) + 1:02d}_{step['name']}.png"
        data = self.adb.screenshot()
        if not self.dry:
            self.out_dir.mkdir(parents=True, exist_ok=True)
            path.write_bytes(data)
        self.shots.append(path)
        print(f"   {'would save' if self.dry else 'saved'} {path}")



# --------------------------------------------------------------------------
# emulators / install
# --------------------------------------------------------------------------
def sdk_tool(*rel):
    import os
    roots = [os.environ.get("ANDROID_HOME"), os.environ.get("ANDROID_SDK_ROOT"),
             str(Path.home() / "Library/Android/sdk"), str(Path.home() / "Android/Sdk")]
    for root in filter(None, roots):
        p = Path(root).joinpath(*rel)
        if p.exists():
            return str(p)
    raise FlowError(f"{'/'.join(rel)} not found in the Android SDK (set ANDROID_HOME)")


def list_avds():
    return subprocess.run([sdk_tool("emulator", "emulator"), "-list-avds"], capture_output=True, text=True
                          ).stdout.split()


def running_emulators():
    out = subprocess.run([find_adb(), "devices"], capture_output=True, text=True).stdout
    serials = [l.split()[0] for l in out.splitlines()[1:] if l.startswith("emulator-") and l.split()[1] == "device"]
    named = {}
    for serial in serials:
        name = subprocess.run([find_adb(), "-s", serial, "emu", "avd", "name"], capture_output=True, text=True
                              ).stdout.splitlines()
        if name:
            named[name[0].strip()] = serial
    return named


def boot_avd(avd, timeout=240):
    """Return (serial, process_or_None). The process is set only when we started the emulator."""
    if avd not in list_avds():
        raise FlowError(f"no AVD named {avd!r}; available: {', '.join(list_avds()) or 'none'}")
    already = running_emulators().get(avd)
    if already:
        print(f"using running emulator {already} ({avd})")
        return already, None
    before = set(running_emulators().values())
    print(f"starting emulator {avd} ...")
    proc = subprocess.Popen([sdk_tool("emulator", "emulator"), "-avd", avd, "-no-snapshot-save", "-no-audio",
                             "-no-boot-anim"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    deadline = time.time() + timeout
    try:
        while time.time() < deadline:
            time.sleep(3)
            if proc.poll() is not None:
                raise FlowError(f"emulator {avd} exited early")
            serial = running_emulators().get(avd)
            if serial and serial not in before:
                done = subprocess.run([find_adb(), "-s", serial, "shell", "getprop", "sys.boot_completed"],
                                      capture_output=True, text=True).stdout.strip()
                if done == "1":
                    return serial, proc
        raise FlowError(f"emulator {avd} did not finish booting within {timeout}s")
    except BaseException:
        proc.terminate()
        raise


def stop_emulator(serial, proc):
    if proc is None:
        return  # not ours - leave it running
    subprocess.run([find_adb(), "-s", serial, "emu", "kill"], capture_output=True)
    try:
        proc.wait(timeout=30)
    except subprocess.TimeoutExpired:
        proc.terminate()


_BUILT = set()


def build_and_install(adb, cfg, build, dry):
    apk = cfg.get("apk")
    if not apk:
        return
    apk_path = (HERE / ".." / ".." / apk).resolve()
    if build and apk not in _BUILT:
        _BUILT.add(apk)
        task = cfg.get("gradleTask", ":app:assembleAutomation")
        cmd = [str(HERE / ".." / ".." / "gradlew"), task, "-q"]
        print("building:", " ".join(cmd))
        if not dry and subprocess.run(cmd, cwd=HERE / ".." / "..").returncode != 0:
            raise FlowError("gradle build failed")
    if not dry and not apk_path.exists():
        raise FlowError(f"{apk_path} not found - run without --no-build")
    print(f"installing {apk_path.name}")
    adb.run("install", "-r", "-g", str(apk_path))


def set_demo_mode(adb, on):
    """Clean status bar (fixed clock, full battery, no notifications)."""
    if not on:
        adb.shell("am", "broadcast", "-a", "com.android.systemui.demo", "-e", "command", "exit", check=False)
        return
    adb.shell("settings", "put", "global", "sysui_demo_allowed", "1")
    def demo(*extra):
        adb.shell("am", "broadcast", "-a", "com.android.systemui.demo", *extra)
    demo("-e", "command", "enter")
    demo("-e", "command", "clock", "-e", "hhmm", DEMO_CLOCK)
    demo("-e", "command", "battery", "-e", "level", "100", "-e", "plugged", "false")
    demo("-e", "command", "network", "-e", "wifi", "show", "-e", "level", "4")
    demo("-e", "command", "network", "-e", "mobile", "show", "-e", "datatype", "none", "-e", "level", "4")
    demo("-e", "command", "notifications", "-e", "visible", "false")


def current_night_mode(adb):
    """'yes' / 'no' / 'auto' - what to restore once the flow is done."""
    out = adb.shell("cmd", "uimode", "night", check=False)
    m = re.search(r"(yes|no|auto)", out.lower())
    return m.group(1) if m else "auto"


def run_profile(adb, cfg, profile, base_out, dry):
    name = profile["name"]
    print(f"\n== profile: {name} ==")
    resized = False
    original_night = None if dry else current_night_mode(adb)
    try:
        if "size" in profile:
            adb.shell("wm", "size", profile["size"])
            adb.shell("wm", "density", str(profile["density"]))
            resized = True
            time.sleep(0 if dry else 2)
        if cfg.get("demoMode", True):
            set_demo_mode(adb, True)
        runner = Runner(adb, cfg, base_out / profile.get("folder", name), dry, name)
        runner.refresh_screen_size()
        for section in ("setup", "flow"):
            if cfg.get(section):
                print(f"[{section}]")
            for step in cfg.get(section, []):
                runner.step(step)
        return runner.shots
    finally:
        if cfg.get("demoMode", True):
            set_demo_mode(adb, False)
        if original_night:
            adb.shell("cmd", "uimode", "night", original_night, check=False)
        if resized:
            adb.shell("wm", "size", "reset", check=False)
            adb.shell("wm", "density", "reset", check=False)


# --------------------------------------------------------------------------
# validation of produced images
# --------------------------------------------------------------------------
def image_size(path):
    with open(path, "rb") as f:
        head = f.read(26)
        if head.startswith(b"\x89PNG\r\n\x1a\n"):
            return struct.unpack(">II", head[16:24])
        if head[:2] == b"\xff\xd8":  # JPEG: walk segments to the SOF marker
            f.seek(2)
            while True:
                b = f.read(1)
                while b and b != b"\xff":
                    b = f.read(1)
                marker = f.read(1)
                if not marker:
                    break
                if marker[0] in (0xC0, 0xC1, 0xC2):
                    f.read(3)
                    h, w = struct.unpack(">HH", f.read(4))
                    return w, h
                seg = struct.unpack(">H", f.read(2))[0]
                f.seek(seg - 2, 1)
    raise FlowError(f"{path}: not a PNG/JPEG")


def check_screenshot(path):
    problems = []
    w, h = image_size(path)
    if min(w, h) < SHOT_MIN_PX or max(w, h) > SHOT_MAX_PX:
        problems.append(f"{w}x{h}: sides must be {SHOT_MIN_PX}-{SHOT_MAX_PX}px")
    if max(w, h) > SHOT_MAX_RATIO * min(w, h):
        problems.append(f"{w}x{h}: longer side is more than {SHOT_MAX_RATIO:g}x the shorter")
    if Path(path).stat().st_size > SHOT_MAX_BYTES:
        problems.append("file is larger than 8 MB")
    return (w, h), problems


def cmd_check(directory):
    root = Path(directory)
    folders = [d for d in sorted(root.iterdir()) if d.is_dir()] if root.is_dir() else []
    if not folders:
        raise FlowError(f"no profile folders in {root}")
    bad = 0
    for folder in folders:
        files = sorted(p for p in folder.iterdir() if p.suffix.lower() in (".png", ".jpg", ".jpeg"))
        print(f"{folder.name}: {len(files)} screenshot(s)")
        lo, hi = SHOT_COUNT_RANGE
        if not lo <= len(files) <= hi:
            print(f"  WARN Play accepts {lo}-{hi} screenshots per device type")
        for f in files:
            size, problems = check_screenshot(f)
            print(f"  {'FAIL' if problems else 'ok  '} {f.name} {size[0]}x{size[1]}")
            for p in problems:
                print(f"       {p}")
            bad += bool(problems)
    return 1 if bad else 0


def cmd_check_graphics(files):
    bad = 0
    for f in files:
        w, h = image_size(f)
        kind = "icon" if (w, h) == GRAPHIC_SIZES["icon"] else "feature" if (w, h) == GRAPHIC_SIZES["feature"] else None
        print(f"{'ok  ' if kind else 'FAIL'} {f} {w}x{h}" + (f" ({kind})" if kind else
              f" - expected icon {GRAPHIC_SIZES['icon']} or feature graphic {GRAPHIC_SIZES['feature']}"))
        bad += kind is None
    return 1 if bad else 0


# --------------------------------------------------------------------------
def cmd_run(args):
    cfg = json.loads(Path(args.flow).read_text())
    errors = validate_config(cfg)
    if errors:
        raise FlowError("invalid flow file:\n  " + "\n  ".join(errors))
    profiles = cfg.get("profiles") or [{"name": "phone"}]
    if args.profile:
        profiles = [p for p in profiles if p["name"] in args.profile]
        if not profiles:
            raise FlowError("no profile matches --profile")
    out = Path(args.out or cfg.get("outputDir", "output"))
    if not out.is_absolute():
        out = HERE / out
    exit_code = 0
    default_serial = None
    booted = {}  # avd -> (serial, process); several profiles may share one emulator
    try:
        for profile in profiles:
            if args.dry_run:
                serial = None
            elif profile.get("avd") and not args.serial:
                if profile["avd"] not in booted:
                    booted[profile["avd"]] = boot_avd(profile["avd"])
                serial = booted[profile["avd"]][0]
            else:
                default_serial = default_serial or pick_device(args.serial)
                serial = default_serial
            adb = Adb(serial, args.dry_run)
            if not args.no_install:
                build_and_install(adb, cfg, not args.no_build, args.dry_run)
            shots = run_profile(adb, cfg, profile, out, args.dry_run)
            print(f"{len(shots)} screenshot(s) for {profile['name']}")
    finally:
        for serial, proc in booted.values():
            if not args.keep_emulator:
                stop_emulator(serial, proc)
    if not args.dry_run:
        print()
        exit_code = cmd_check(out)
    return exit_code


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    run = sub.add_parser("run", help="execute a flow file against a device")
    run.add_argument("flow")
    run.add_argument("--serial")
    run.add_argument("--profile", action="append", help="only this profile (repeatable)")
    run.add_argument("--out", help="output directory")
    run.add_argument("--no-build", action="store_true",
                     help="don't run gradle first (the apk on disk may be stale!)")
    run.add_argument("--no-install", action="store_true", help="skip installing the apk (already installed)")
    run.add_argument("--keep-emulator", action="store_true", help="leave emulators this tool started running")
    run.add_argument("--dry-run", action="store_true", help="validate and print adb commands, touch no device")
    chk = sub.add_parser("check", help="validate screenshots against Play rules")
    chk.add_argument("dir", nargs="?", default=str(HERE / "output"))
    sub.add_parser("emulators", help="list available AVDs")
    gr = sub.add_parser("check-graphics", help="validate icon (512x512) / feature graphic (1024x500)")
    gr.add_argument("files", nargs="+")
    args = ap.parse_args(argv)
    try:
        if args.cmd == "run":
            return cmd_run(args)
        if args.cmd == "emulators":
            print("\n".join(list_avds()) or "no AVDs")
            return 0
        if args.cmd == "check":
            return cmd_check(args.dir)
        return cmd_check_graphics(args.files)
    except FlowError as e:
        print(f"error: {e}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
