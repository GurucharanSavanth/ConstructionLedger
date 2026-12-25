"""Every check BuildLedger needs before a release, in one command. Nothing is published and no release number is used.

  python android-native/scripts/check.py                          everything, on Android 8, 13 and 16
  python android-native/scripts/check.py --only build             build, JVM tests and lint
  python android-native/scripts/check.py --only suite --android 33 --class com.constructioncost.nativeapp.data.backup.BackupServiceTest
  python android-native/scripts/check.py --serial emulator-5554 --disposable     on an emulator that already runs

Stages, in order:
  build    debug, test and shrunk release APKs, JVM tests, lint; the APKs are set aside so later edits cannot mix in
  suite    every ordinary device test, in groups of classes; a group with a failure runs again with nothing beside it,
           and a test that failed only once is named in the report
  guarded  the classes marked @SeparateVerification that need a fresh installation each
  restart  tests in phases, with the app stopped, killed or the phone restarted between them
  release  the shrunk APK as a person gets it: size, start time, every tab, one entry saved and still there after a restart
  update   the last published version with data in it, updated to this one: every row, file and setting compared
  speed    ledgers of 10,000 and 100,000 expenses, on the newest Android only

Without the build stage the APKs are still brought up to date first, so an old one is never tested.

Only emulators, and only the verification package, which it removes and installs again: never the real app. Without
--serial it makes its own emulators and deletes them afterwards; the system images must be installed in the SDK.
Results: .tools/device-runs/<time>-check/report.md. Exit code 0 only if nothing failed twice.
"""
import argparse
import concurrent.futures
import ctypes
import hashlib
import io
import json
import os
from pathlib import Path
import queue
import re
import shutil
import socket
import sqlite3
import statistics
import subprocess
import sys
import tarfile
import threading
import time
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
APP = ROOT / "android-native/app"
BASE = "com.constructioncost.nativeapp"
PACKAGE = BASE + ".verification"
RUNNER = PACKAGE + ".test/androidx.test.runner.AndroidJUnitRunner"
STAGES = ("build", "suite", "guarded", "restart", "release", "update", "speed")
GRADLE = (":app:assembleDebug", ":app:assembleDebugAndroidTest", ":app:assembleRelease", ":app:bundleRelease",
          ":app:testDebugUnitTest", ":app:lintDebug", ":app:lintRelease")
SIZE_LIMIT = 10_000_000
OLD_HOME = "com.google.android.apps.nexuslauncher"
ANIMATIONS = ("window_animation_scale", "transition_animation_scale", "animator_duration_scale")
NETWORK = {"global wifi_on": "svc wifi enable", "global mobile_data": "svc data enable"}
SETTINGS = ("system font_scale", "global hide_error_dialogs", "secure show_ime_with_hard_keyboard", "global stay_on_while_plugged_in",
            *(f"global {one}" for one in ANIMATIONS), *NETWORK)   # what ready() changes, and so what is put back
STALL = 420   # seconds without a word from the runner before a batch counts as stuck

# Every class marked @SeparateVerification and the stage that runs it. One that is not here fails the run.
GUARDED = {
    BASE + ".LedgerRestoreRecreationTest": "guarded", BASE + ".EmptyLedgerBackupTest": "guarded",
    BASE + ".ReminderBackgroundTest": "guarded", BASE + ".ScheduleVolumeTest": "guarded",
    BASE + ".ui.RecoveryV7ActivityTest": "guarded", BASE + ".ui.UpdatePackageTest": "guarded",
    BASE + ".WorkflowRestartTest": "restart", BASE + ".ReminderOverflowProcessTest": "restart",
    BASE + ".ProcessDeathIntegrityTest": "restart", BASE + ".ReminderProcessTest": "restart",
    BASE + ".SafV7FixtureTest": "update", BASE + ".LedgerPerformanceTest": "speed",
}
PUBLIC_APK = "/data/local/tmp/buildledger-updater-V23.apk"   # where UpdatePackageTest looks for it


# ---------------------------------------------------------------- pure helpers, covered by check_test.py

def selector(value):
    """One class or class#method. Anything a shell could read as a command is refused."""
    if not re.fullmatch(r"(?:[A-Za-z_$][A-Za-z0-9_$]*\.)+[A-Za-z_$][A-Za-z0-9_$]*(?:#[A-Za-z_$][A-Za-z0-9_$]*)?", value):
        raise argparse.ArgumentTypeError("Name one full class or class#method, letters and digits only")
    return value


def guarded_classes(source):
    found = []
    for path in source.rglob("*.kt"):
        text = path.read_text(encoding="utf-8")
        if re.search(r"^@(?:com\.constructioncost\.nativeapp\.)?SeparateVerification\b", text, re.MULTILINE):
            found.append(re.search(r"^package\s+(\S+)", text, re.MULTILINE).group(1) + "." + path.stem)
    return sorted(found)


def verification_apk(folder, expected=PACKAGE):
    """The one APK Gradle wrote in [folder], if it is the verification app and nothing else."""
    metadata = json.loads((folder / "output-metadata.json").read_text(encoding="utf-8"))
    if metadata.get("applicationId") != expected or len(metadata.get("elements", [])) != 1:
        raise ValueError(f"{folder}: not exactly one {expected} APK")
    apk = (folder / metadata["elements"][0]["outputFile"]).resolve()
    if apk.parent != folder.resolve() or apk.suffix != ".apk" or not apk.is_file():
        raise ValueError(f"{folder}: the APK it names is not there")
    return apk


def parse(text):
    """Runner output (am instrument -r) as {class#method: (status, message)}. A test that started and never ended is 'lost'."""
    results = {}
    for body, code in re.findall(r"(.*?)INSTRUMENTATION_STATUS_CODE: (-?\d+)", text.replace("\r", ""), re.DOTALL):
        name = re.findall(r"^INSTRUMENTATION_STATUS: class=(.+)$", body, re.MULTILINE)
        test = re.findall(r"^INSTRUMENTATION_STATUS: test=(.+)$", body, re.MULTILINE)
        if not name or not test or code not in ("1", "0", "-1", "-2", "-3", "-4"):
            continue
        stack = re.search(r"^INSTRUMENTATION_STATUS: stack=(.*?)(?=^INSTRUMENTATION_|\Z)", body, re.MULTILINE | re.DOTALL)
        status = {"1": "lost", "0": "passed", "-3": "skipped", "-4": "skipped"}.get(code, "failed")
        results[f"{name[-1]}#{test[-1]}"] = (status, stack.group(1).strip() if stack else "")
    return results


def finished(text):
    return re.search(r"^INSTRUMENTATION_CODE: -1\s*$", text.replace("\r", ""), re.MULTILINE) is not None and "shortMsg=" not in text


def batches(names, size=12):
    """The classes of [names] in their order, [size] at a time, so that a crash or a stuck screen costs one batch."""
    classes = list(dict.fromkeys(name.partition("#")[0] for name in names))
    return [classes[start:start + size] for start in range(0, len(classes), size)]


def preferences(data):
    """A DataStore preferences file as {key: raw value}; it is a protobuf map of string to value."""
    def fields(raw):
        at = 0
        def number():
            nonlocal at
            shift = value = 0
            while True:
                byte = raw[at]; at += 1
                value |= (byte & 127) << shift; shift += 7
                if byte < 128: return value
        while at < len(raw):
            tag = number()
            if tag & 7 == 2:
                size = number(); yield tag >> 3, raw[at:at + size]; at += size
            elif tag & 7 == 0: yield tag >> 3, number()
            else:
                size = 8 if tag & 7 == 1 else 4; yield tag >> 3, raw[at:at + size]; at += size
    return {entry[1].decode(): entry.get(2) for entry in (dict(fields(value)) for _, value in fields(data))}


def snapshot(folder):
    """Everything the app keeps, as {place: value}: every row of every table, every setting, the hash of every other file."""
    out = {}
    for path in sorted(folder.rglob("*")):
        if not path.is_file():
            continue
        place = path.relative_to(folder).as_posix()
        if re.match(r"databases/[^/]+\.db$", place):
            with sqlite3.connect(path) as database:
                database.row_factory = sqlite3.Row
                for (table, sql) in database.execute("SELECT name, sql FROM sqlite_master WHERE type='table'").fetchall():
                    out[f"{place} table {table}"] = sql
                    keys = [row["name"] for row in database.execute(f'PRAGMA table_info("{table}")') if row["pk"]]
                    for number, row in enumerate(database.execute(f'SELECT * FROM "{table}"')):
                        key = "|".join(str(row[name]) for name in keys) or number
                        for column in row.keys():
                            out[f"{place} {table} {key} {column}"] = row[column]
            database.close()
        elif re.match(r"databases/", place):
            continue   # write-ahead files: their rows were read above
        elif place.endswith(".preferences_pb"):
            out.update({f"{place} {key}": value for key, value in preferences(path.read_bytes()).items()})
        else:
            out[place] = hashlib.sha256(path.read_bytes()).hexdigest()
    return out


# What an update may change: which reminders were already shown today, and Android's own notes about the installed APK.
MAY_CHANGE = re.compile(r"\.preferences_pb reminder_deliveries$|^files/profileInstalled$|^files/profileinstaller_profileWrittenFor_lastUpdateTime\.dat$"
                        r"|^databases/ledger\.db table (android_metadata|sqlite_)")


def differences(before, after):
    return [f"{place}: {before.get(place, 'missing')!r:.120} became {after.get(place, 'missing')!r:.120}"
            for place in sorted(before.keys() | after.keys())
            if before.get(place, KeyError) != after.get(place, KeyError) and not MAY_CHANGE.search(place)]


def nodes(xml):
    """(text, description, centre) of everything on screen."""
    out = []
    for node in ET.fromstring(xml[xml.index("<"):xml.rindex(">") + 1]).iter("node"):
        left, top, right, bottom = map(int, re.findall(r"-?\d+", node.get("bounds", "0,0,0,0")))
        out.append((node.get("text", ""), node.get("content-desc", ""), ((left + right) // 2, (top + bottom) // 2)))
    return out


# ---------------------------------------------------------------- the machine

def sdk():
    return Path(os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or
                Path(os.environ.get("LOCALAPPDATA", Path.home())) / "Android/Sdk")


def tool(folder, name):
    return str(sdk() / folder / (name + (".exe" if os.name == "nt" else "")))


def free_memory():
    if os.name == "nt":
        class Status(ctypes.Structure):
            _fields_ = [("length", ctypes.c_ulong), ("load", ctypes.c_ulong)] + [(name, ctypes.c_ulonglong) for name in "abcdefg"]
        status = Status(); status.length = ctypes.sizeof(Status)
        ctypes.windll.kernel32.GlobalMemoryStatusEx(ctypes.byref(status))
        return status.b / 2 ** 30
    try:
        return int(re.search(r"MemAvailable:\s+(\d+)", Path("/proc/meminfo").read_text()).group(1)) / 2 ** 20
    except (OSError, AttributeError):
        return 16.0


def gradle(folder, tasks, log):
    """One Gradle run. The verification application is always asked for, whatever the environment says."""
    environment = {key: value for key, value in os.environ.items() if key.casefold() != "org_gradle_project_verificationapplication"}
    environment.setdefault("ANDROID_HOME", str(sdk()))
    studio = Path("C:/Program Files/Android/Android Studio/jbr")
    if not environment.get("JAVA_HOME") and studio.is_dir():
        environment["JAVA_HOME"] = str(studio)
    if os.name == "nt":   # Java's own sockets fail in a temporary folder with a shortened name, as C:\\Users\\LONGNA~1
        sockets = ROOT / ".tools/uds"
        sockets.mkdir(parents=True, exist_ok=True)
        environment.setdefault("JAVA_TOOL_OPTIONS", f'-Djdk.net.unixdomain.tmpdir="{sockets.as_posix()}"')
    command = [str(folder / "gradlew.bat")] if os.name == "nt" else ["bash", str(folder / "gradlew")]
    command += [*tasks, "-PverificationApplication=true", "--no-daemon", "--console=plain"]
    with log.open("w", encoding="utf-8") as out:
        code = subprocess.run(command, cwd=folder, env=environment, stdout=out, stderr=subprocess.STDOUT).returncode
    if code:
        raise RuntimeError(f"Gradle failed, see {log}")


class Device:
    def __init__(self, serial, log):
        self.serial, self.log = serial, log
        self.adb_path = shutil.which("adb") or tool("platform-tools", "adb")
        self.api, self.was, self.home_off = 0, {}, False

    def adb(self, *command, timeout=180, binary=False):
        done = subprocess.run([self.adb_path, "-s", self.serial, *command], capture_output=True, timeout=timeout)
        return done.stdout if binary else (done.stdout + done.stderr).decode("utf-8", "replace").replace("\r", "").strip()

    def shell(self, command, timeout=180):
        return self.adb("shell", command, timeout=timeout)

    def ready(self, seconds=600):
        until = time.time() + seconds
        while time.time() < until:
            try:
                if self.shell("getprop sys.boot_completed", 20) == "1" and "package:" in self.shell("pm path android", 20) \
                        and "No such file" not in self.shell("ls /sdcard/Download", 20):
                    break
            except subprocess.TimeoutExpired:
                pass
            time.sleep(4)
        else:
            raise RuntimeError(f"{self.serial} did not start")
        if self.shell("getprop ro.kernel.qemu") != "1" and self.shell("getprop ro.boot.qemu") != "1":
            raise SystemExit("Only an emulator may be used: this device is a real one")
        self.api = int(self.shell("getprop ro.build.version.sdk"))
        if not self.was:   # once: a restart of the phone comes here again
            self.was = {one: self.shell(f"settings get {one}") for one in SETTINGS}
            self.home_off = self.api < 28 and f"package:{OLD_HOME}" in self.shell("pm list packages -e").splitlines()
        # No system box over the app, no sleeping screen, no network: an update offer must not land on a screen under test.
        # The setting that hides the boxes counts only from the next configuration change.
        for command in ("settings put global hide_error_dialogs 1", "settings put secure show_ime_with_hard_keyboard 0", "svc power stayon true",
                        "svc wifi disable", "svc data disable", "settings put system font_scale 1.05"):
            self.shell(command)
        time.sleep(2)
        # The home screen of Android 8 crashes at a tablet's size, and its box covers the app under test.
        if self.home_off: self.shell(f"pm disable-user --user 0 {OLD_HOME}")
        for command in ("settings put system font_scale 1.0", "input keyevent KEYCODE_WAKEUP", "wm dismiss-keyguard"):
            self.shell(command)
        return self

    def give_back(self):
        """Undoes ready() on an emulator that is not ours. One that ready() refused was not changed, and is not changed here."""
        for command in (*(f"settings delete {one}" if old == "null" else f"settings put {one} {old}" for one, old in self.was.items() if one not in NETWORK),
                        *(command for one, command in NETWORK.items() if self.was.get(one, "0") != "0"), *([f"pm enable {OLD_HOME}"] if self.home_off else [])):
            try: self.shell(command, 20)
            except subprocess.TimeoutExpired: pass

    def install(self, *apks):
        for apk in apks:
            output = self.adb("install", "-r", "-t", str(apk), timeout=600)
            if not re.search(r"^Success$", output, re.MULTILINE):
                raise RuntimeError(f"Android refused {apk.name}: {output[-300:]}")

    def fresh(self, *apks):
        for package in (PACKAGE + ".test", PACKAGE):
            self.adb("uninstall", package)
        self.install(*apks)
        if self.api >= 33:
            self.shell(f"pm grant {PACKAGE} android.permission.POST_NOTIFICATIONS")

    def screen(self):
        for _ in range(4):
            try:
                return nodes(self.adb("exec-out", "uiautomator", "dump", "/dev/tty", timeout=60))
            except (ValueError, ET.ParseError, subprocess.TimeoutExpired):
                time.sleep(2)
        return []

    def shows(self, word, seconds=30):
        """The centre of the first thing on screen whose text or description is or contains [word]."""
        until = time.time() + seconds
        while True:
            seen = self.screen()
            for match in (lambda one: word in one[:2], lambda one: any(word in part for part in one[:2])):
                for one in seen:
                    if match(one): return one[2]
            if time.time() > until: return None
            time.sleep(1)

    def tap(self, word, seconds=30):
        at = self.shows(word, 15)
        if not at:   # below the edge of a short screen, or late
            width, height = map(int, re.findall(r"(\d+)x(\d+)", self.shell("wm size"))[-1])
            self.shell(f"input swipe {width // 2} {height * 6 // 10} {width // 2} {height * 3 // 10} 300")
            at = self.shows(word, seconds)
        if not at:
            raise RuntimeError(f"'{word}' is not on screen: {[one[0] or one[1] for one in self.screen() if one[0] or one[1]][:25]}")
        self.shell(f"input tap {at[0]} {at[1]}")

    def dismiss_boxes(self):
        """Android's own "isn't responding" box takes the focus from the app; it means a slow emulator, not a fault of the app."""
        named = re.findall(r"Application Not Responding: ([\w.]+)", self.shell("dumpsys window windows"))
        if named and (at := self.shows("Wait", 5)):
            self.shell(f"input tap {at[0]} {at[1]}")
        return sorted(set(named))

    def picture(self, name):
        (self.log / name).write_bytes(self.adb("exec-out", "screencap", "-p", binary=True))

    def crashes(self):
        """Crashes of the app itself since the last call."""
        text = self.adb("logcat", "-b", "crash", "-d")
        self.adb("logcat", "-b", "crash", "-c")
        return [block for block in re.split(r"(?=FATAL EXCEPTION|Fatal signal)", text) if PACKAGE in block and "FATAL" in block.upper()]

    def instrument(self, name, *arguments, seconds=3600, stall=STALL):
        """Runs tests and returns the runner's words. Gives up when it has said nothing for a while."""
        command = [self.adb_path, "-s", self.serial, "shell", "am", "instrument", "-w", "-r"]
        for key, value in zip(arguments[0::2], arguments[1::2]):
            command += ["-e", key, "'" + value + "'" if "$" in value else value]
        process = subprocess.Popen([*command, RUNNER], stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        lines = queue.Queue()
        threading.Thread(target=lambda: ([lines.put(line) for line in process.stdout], lines.put(None)), daemon=True).start()
        text, until = [], time.time() + seconds
        while True:
            try:
                line = lines.get(timeout=max(1, min(stall, until - time.time())))
            except queue.Empty:
                text.append(b"\nSTUCK: no word from the tests\n")
                process.kill()
                try:
                    self.picture(name + "-stuck.png")
                    self.shell(f"am force-stop {PACKAGE}")
                except subprocess.TimeoutExpired: pass   # the emulator itself is stuck; the words so far are still kept
                break
            if line is None: break
            text.append(line)
        out = b"".join(text).decode("utf-8", "replace")
        (self.log / (name + ".log")).write_text(out, encoding="utf-8")
        return out

    def pull(self, folder):
        raw = self.adb("exec-out", "run-as", PACKAGE, "tar", "-cf", "-", "databases", "files", binary=True, timeout=600)
        with tarfile.open(fileobj=io.BytesIO(raw)) as tar:
            tar.extractall(folder, filter="data")
        if not (folder / "databases/ledger.db").is_file():
            raise RuntimeError("The ledger could not be copied out")
        return snapshot(folder)


class Emulators:
    """Emulators of our own, in a folder of our own: the ones in Android Studio are never opened."""
    def __init__(self, home):
        self.home, self.running, self.lock = home, {}, threading.Lock()

    def start(self, api, log):
        images = sorted((sdk() / "system-images").glob(f"android-{api}*/*/x86_64"), key=lambda path: ("playstore" in path.parent.name, "ps16k" in path.parent.name, str(path)))
        if not images:
            raise RuntimeError(f"No x86_64 system image for Android API {api}: install one in Android Studio's SDK Manager")
        width, height, density, memory = (1080, 2160, 440, 3072) if api < 34 else (1344, 2992, 480, 4096)
        folder = self.home / f"api{api}.avd"
        folder.mkdir(parents=True)
        (self.home / f"api{api}.ini").write_text(f"avd.ini.encoding=UTF-8\npath={folder}\ntarget=android-{api}\n", encoding="utf-8")
        (folder / "config.ini").write_text("\n".join((
            "avd.ini.encoding=UTF-8", "abi.type=x86_64", "hw.cpu.arch=x86_64", "hw.cpu.ncore=4", f"hw.ramSize={memory}M", "vm.heapSize=256M",
            f"hw.lcd.width={width}", f"hw.lcd.height={height}", f"hw.lcd.density={density}", "hw.keyboard=no", "hw.mainKeys=no",
            "disk.dataPartition.size=8G", "PlayStore.enabled=no", f"tag.id={images[0].parent.name}",
            f"image.sysdir.1={images[0].relative_to(sdk()).as_posix()}/", "")), encoding="utf-8")
        with self.lock:   # one at a time: two started together can freeze, and each must see the memory the other took
            for _ in range(90):
                if free_memory() > 5.5: break
                time.sleep(10)
            port = next(port for port in range(5556, 5580, 2) if not self.busy(port) and port not in self.running)
            out = (log / "emulator.log").open("wb")
            self.running[port] = subprocess.Popen(
                [tool("emulator", "emulator"), "-avd", f"api{api}", "-port", str(port), "-no-snapshot", "-no-window", "-no-audio", "-no-boot-anim",
                 "-no-metrics", "-gpu", "swiftshader", "-camera-back", "none", "-memory", str(memory), "-cores", "4"],
                env={**os.environ, "ANDROID_AVD_HOME": str(self.home), "ANDROID_HOME": str(sdk())}, stdout=out, stderr=subprocess.STDOUT)
            time.sleep(15)
        threading.Thread(target=self.announce, args=(port,), daemon=True).start()
        return Device(f"emulator-{port}", log)

    @staticmethod
    def busy(port):
        with socket.socket() as probe:
            return probe.connect_ex(("127.0.0.1", port)) == 0

    @staticmethod
    def announce(port):
        """An emulator names itself to adb once, while it starts, and adb can miss it."""
        message = f"host:emulator:{port + 1}".encode()
        for _ in range(60):
            try:
                with socket.create_connection(("127.0.0.1", int(os.environ.get("ANDROID_ADB_SERVER_PORT", 5037))), 5) as server:
                    server.sendall(b"%04x" % len(message) + message)
            except OSError:
                pass
            time.sleep(5)

    def stop(self, port):
        process = self.running.pop(port, None)
        if not process: return
        try:
            subprocess.run([shutil.which("adb") or tool("platform-tools", "adb"), "-s", f"emulator-{port}", "emu", "kill"], capture_output=True, timeout=30)
            process.wait(30)
        except subprocess.TimeoutExpired:
            if os.name == "nt": subprocess.run(["taskkill", "/F", "/T", "/PID", str(process.pid)], capture_output=True)
            else: process.kill()

    def close(self):
        for port in list(self.running): self.stop(port)
        shutil.rmtree(self.home, ignore_errors=True)


# ---------------------------------------------------------------- the stages

class Check:
    def __init__(self, run, options):
        self.run, self.options = run, options
        self.results, self.lock = [], threading.Lock()
        self.seats = threading.Semaphore(options.parallel)   # a lone rerun takes them all, so nothing else slows it
        self.all_seats = threading.Lock()
        self.apk = run / "apk"

    def note(self, stage, device, name, status, message=""):
        with self.lock:
            self.results.append(dict(stage=stage, android=getattr(device, "api", None), name=name, status=status, message=message))
        if status != "passed":
            print(f"  {status}: {stage}{f' on API {device.api}' if device else ''}: {name} {message.splitlines()[0][:200] if message else ''}", flush=True)

    def one(self, stage, device, chosen, *arguments, label=None, stall=STALL):
        """One guarded test or class that must pass whole; True if it did."""
        with self.seats:
            out = device.instrument(re.sub(r"[^\w-]+", "-", (label or chosen).replace(BASE + ".", "")), "class", chosen, *arguments, stall=stall)
        found = parse(out)
        bad = {name: result for name, result in found.items() if result[0] != "passed"}
        passed = bool(found) and not bad and finished(out)
        message = next(iter(bad.values()))[1] if bad else "" if passed else "The run ended early or ran no test"
        self.note(stage, device, label or chosen, "passed" if passed else "failed", message)
        return passed

    # -- build
    def build(self):
        counter = ROOT / "android-native/release-version.txt"
        before = counter.read_bytes()
        started = time.time()
        try:
            gradle(ROOT, GRADLE, self.run / "gradle.log")
        except RuntimeError as failure:
            self.note("build", None, "Gradle", "failed", str(failure))
        if counter.read_bytes() != before:
            self.note("build", None, "release number", "failed", "The checks used up a release number")
        reports = list((APP / "build/test-results/testDebugUnitTest").glob("*.xml"))
        cases = [case for path in reports for case in ET.parse(path).getroot().iter("testcase")]
        for case in cases:
            bad = case.find("failure") if case.find("failure") is not None else case.find("error")
            state = "failed" if bad is not None else "skipped" if case.find("skipped") is not None else "passed"
            self.note("build", None, f"{case.get('classname')}#{case.get('name')}", state, bad.get("message", "") if bad is not None else "")
        if not cases:
            self.note("build", None, "JVM tests", "failed", "No test ran")
        for variant in ("debug", "release"):
            if not (APP / f"build/reports/lint-results-{variant}.xml").is_file(): continue   # Gradle stopped before it, noted above
            issues = [issue.get("severity") for issue in ET.parse(APP / f"build/reports/lint-results-{variant}.xml").getroot().iter("issue")]
            errors = sum(one in ("Error", "Fatal") for one in issues)
            self.note("build", None, f"lint {variant}", "failed" if errors else "passed", f"{errors} errors, {len(issues) - errors} warnings")
        print(f"  build: {len(cases)} JVM tests, {time.time() - started:.0f} s", flush=True)

    def set_aside(self):
        """Copies the APKs just built, after proving that each is the verification app."""
        self.apk.mkdir()
        for name, folder, expected in (("app", "debug", PACKAGE), ("test", "androidTest/debug", PACKAGE + ".test"), ("release", "release", PACKAGE)):
            shutil.copy2(verification_apk(APP / "build/outputs/apk" / folder, expected), self.apk / (name + ".apk"))

    # -- suite
    def suite(self, device):
        with self.seats: device.fresh(self.apk / "app.apk", self.apk / "test.apk")
        chosen = self.options.test_class
        listed = device.instrument("inventory", "log", "true", *(("class", chosen) if chosen else ("notAnnotation", BASE + ".SeparateVerification")))
        wanted = list(parse(listed))
        if not wanted or not finished(listed):
            return self.note("suite", device, "inventory", "failed", "The list of tests is empty or incomplete")
        def group(name, part):
            """Runs some classes; {test or 'the whole group': (status, message)} for every test they hold."""
            boxes = device.dismiss_boxes()
            out = device.instrument(name, "class", ",".join(part))
            found = parse(out)
            seen = {one: found.get(one, ("lost", "The app ended before this test")) for one in wanted if chosen or one.partition("#")[0] in part}
            if not finished(out): seen[f"group {name.rpartition('-')[2]} to its end"] = ("lost", (re.search(r"shortMsg=.*|STUCK.*", out) or ["It ended early"])[0])
            bad = any(status not in ("passed", "skipped") for status, _ in seen.values())
            if bad: device.picture(name + ".png")
            if not finished(out):   # LargeTextTabsTest puts the screen back itself, unless it is stopped half-way
                for command in ("wm size reset", "wm density reset", "settings put system font_scale 1.0"): device.shell(command)
            return {one: (status, f"[{', '.join(boxes)} was not responding] {message}" if boxes and status != "passed" else message) for one, (status, message) in seen.items()}, bad
        parts, again, done = [[chosen]] if chosen else batches(wanted), [], 0
        for number, part in enumerate(parts, 1):
            with self.seats: first, bad = group(f"suite-{number:02}", part)
            done += len(first)
            if bad: again.append((number, part, first))
            else:
                for name, (status, message) in first.items(): self.note("suite", device, name, status, message)
            print(f"  suite on API {device.api}: {done} of {len(wanted)}, {len(again)} of {number} groups to run again", flush=True)
        if not again: return
        with self.all_seats:   # nothing beside it, so what fails again is a fault and not the load
            for _ in range(self.options.parallel): self.seats.acquire()
            try:
                for number, part, first in again:
                    second, _ = group(f"again-{number:02}", part)
                    for name in dict.fromkeys((*first, *second)):
                        states = [run.get(name, ("passed", "")) for run in (first, second)]
                        bad = [one for one in states if one[0] not in ("passed", "skipped")]
                        self.note("suite", device, name, "failed" if len(bad) == 2 else "unsteady" if bad else states[0][0], bad[0][1] if bad else "")
            finally:
                for _ in range(self.options.parallel): self.seats.release()

    # -- guarded
    def guarded(self, device):
        for name, stage in GUARDED.items():
            if stage != "guarded": continue
            if name.endswith("UpdatePackageTest"):
                if not self.options.public_apk:
                    self.note("guarded", device, name, "not run", "Needs --public-apk with the published V23 APK")
                    continue
                device.adb("push", str(self.options.public_apk), PUBLIC_APK)
            with self.seats:
                device.dismiss_boxes()
                device.fresh(self.apk / "app.apk", self.apk / "test.apk")
            self.one("guarded", device, name)

    # -- restart
    def restart(self, device):
        with self.seats: device.fresh(self.apk / "app.apk", self.apk / "test.apk")
        flow = BASE + ".WorkflowRestartTest#"
        if self.one("restart", device, flow + "prepare"):
            device.shell(f"am force-stop {PACKAGE}")
            self.one("restart", device, flow + "verifyAfterRestart")
        flow, extra = BASE + ".ReminderOverflowProcessTest#", ("disposableReminder", "true")
        if self.one("restart", device, flow + "prepareOverflowForProcessRestart", *extra):
            device.shell(f"am kill {PACKAGE}")   # not force-stop: that takes the notifications away
            self.one("restart", device, flow + "verifyOverflowAfterProcessRestartAndRemoveFixture", *extra)
        self.power_cut(device)
        self.reboot(device)

    def power_cut(self, device):
        """Stops the app in the middle of a replacement, a backup and a restore; the ledger must be the old one each time."""
        name = BASE + ".ProcessDeathIntegrityTest#"
        if not self.one("restart", device, name + "prepare"): return
        for number, phase in enumerate(("Transaction", "Backup", "Restore")):
            running = threading.Thread(target=device.instrument, args=(f"interrupt{phase}", "class", name + "interrupt" + phase), kwargs=dict(seconds=240))
            running.start()
            for _ in range(180):
                if device.shell(f"run-as {PACKAGE} sh -c 'cat files/*/blocked.marker'").endswith(phase.lower()): break
                time.sleep(1)
            else:
                self.note("restart", device, name + "interrupt" + phase, "failed", "It never reached the point where it is to be stopped")
            device.shell(f"am force-stop {PACKAGE}")
            running.join()
            if not self.one("restart", device, name + ("verifyAfterRestartAndCleanup" if number == 2 else "verifyAfterRestart"), label=f"{name}verifyAfter{phase}"): return

    def reboot(self, device):
        """A reminder is delivered with the app killed, and again after the phone restarts."""
        name, extra = BASE + ".ReminderProcessTest#", ("disposableReminder", "true")
        with self.seats: device.fresh(self.apk / "app.apk", self.apk / "test.apk")
        def deliver(title):
            device.shell(f"cmd jobscheduler run -f {PACKAGE} 451021")
            for _ in range(90):
                if title in device.shell("dumpsys notification --noredact"): return self.note("restart", device, f"reminder '{title}' delivered", "passed")
                time.sleep(1)
            self.note("restart", device, f"reminder '{title}' delivered", "failed", "No notification within 90 seconds")
        if not self.one("restart", device, name + "prepareBackgroundFixture", *extra): return
        device.shell(f"am kill {PACKAGE}")
        deliver("Fresh process reminder")
        for phase in ("clearFirstDeliveryEvidence", "prepareRebootFixture"):
            if not self.one("restart", device, name + phase, *extra): return
        boot = lambda: device.shell("cat /proc/sys/kernel/random/boot_id", 20)
        before, until = boot(), time.time() + 180
        device.adb("reboot")
        while time.time() < until:   # until it is another start of the phone, not the old one still closing
            time.sleep(5)
            try:
                if re.fullmatch(r"[0-9a-f-]{36}", now := boot()) and now != before: break
            except subprocess.TimeoutExpired: pass
        else: raise RuntimeError("The phone did not restart")
        device.ready()
        deliver("Reboot only reminder")
        self.one("restart", device, name + "verifyDeliveryAndRemoveFixture", *extra)

    # -- release
    def open_app(self, device):
        device.shell(f"am force-stop {PACKAGE}")
        out = device.shell(f"am start -W -n {PACKAGE}/{BASE}.MainActivity")
        time_taken = re.search(r"TotalTime: (\d+)", out)
        if not time_taken: raise RuntimeError("The app did not start: " + out[-300:])
        return int(time_taken.group(1))

    def tabs(self, stage, device, words):
        """Opens every tab and looks for a word that only its own screen draws, not the bars around it."""
        for tab, word in words:
            device.tap(tab)
            seen = device.shows(word)
            self.note(stage, device, f"{tab} shows '{word}'", "passed" if seen else "failed", "" if seen else str([one[0] or one[1] for one in device.screen()][:30]))
            if not seen: device.picture(f"{stage}-{tab}.png")

    def release(self, device):
        apk = self.apk / "release.apk"
        size = apk.stat().st_size
        self.note("release", device, "size", "passed" if size <= SIZE_LIMIT else "failed", f"{size / 1e6:.1f} MB of {SIZE_LIMIT / 1e6:.0f} MB allowed")
        with self.seats:
            device.dismiss_boxes()
            device.fresh(apk)
            device.crashes()
            times = [self.open_app(device) for _ in range(5)]
            self.note("release", device, "start", "passed", f"cold start {statistics.median(times)} ms in the middle of {sorted(times)}")
            try:
                self.first_entry(device)
            except RuntimeError as failure:
                device.picture("release-entry.png")
                self.note("release", device, "first entry", "failed", str(failure))
            for crash in device.crashes() or [None]:
                self.note("release", device, "no crash", "failed" if crash else "passed", crash or "")

    def first_entry(self, device):
        """What a new owner does: name a project, save a bill, close the app and find both again, to the paisa."""
        def fill(field, words):
            device.tap(field)
            time.sleep(1)
            device.shell(f"input text '{words.replace(' ', '%s')}'")
            time.sleep(1)
            # The keyboard covers the button. With a hardware keyboard there is none on screen, and Back would leave the app.
            state = device.shell("dumpsys input_method")   # either flag alone can be left over
            if "mInputShown=true" in state and "mIsInputViewShown=true" in state: device.shell("input keyevent KEYCODE_BACK")
            time.sleep(1)
        fill("Project name", "Test house")
        for word in ("Create Project", "Add Entry", "Other expense"): device.tap(word)
        fill("0", "1234.50")
        fill("What was it for?", "Test hire")
        for word in ("Review", "Save entry"): device.tap(word)
        if not device.shows("Unpaid"): raise RuntimeError("The saved bill is not shown")
        self.open_app(device)
        self.tabs("release", device, (("Today", "Where the money stands"), ("Suppliers", "Billed \u20b91,234.50, paid \u20b90"), ("Files", "No files found"), ("Ledger", "Test hire")))

    # -- update
    def update(self, device):
        old = self.old_version()
        with self.seats:
            device.dismiss_boxes()
            device.fresh(old / "app.apk", old / "test.apk")
        if not self.one("update", device, BASE + ".SafV7FixtureTest#prepareRepresentativeDisposableLedger", "v7Saf", "prepare", label="data entered in the old version"):
            return
        with self.seats:
            device.shell(f"am force-stop {PACKAGE}")
            before = device.pull(self.run / f"before-{device.api}")
            device.crashes()
            device.install(self.apk / "release.apk")   # over it, as a phone does; nothing is cleared
            self.open_app(device)
            try:
                self.tabs("update", device, (("Today", "Where the money stands"), ("Ledger", "Concrete invoice"), ("Suppliers", "Billed \u20b91,250.50, paid \u20b9500.25"), ("Files", "v7-saf-")))
            except RuntimeError as failure:
                device.picture("update-tabs.png")
                self.note("update", device, "tabs", "failed", str(failure))
            for crash in device.crashes() or [None]:
                self.note("update", device, "no crash", "failed" if crash else "passed", crash or "")
            device.shell(f"am force-stop {PACKAGE}")
            device.install(self.apk / "app.apk")       # only this build lets its data be copied out; it is not opened
            changed = differences(before, device.pull(self.run / f"after-{device.api}"))
        self.note("update", device, f"{len(before)} saved values unchanged", "failed" if changed else "passed", "\n".join(changed))

    def old_version(self):
        """The APKs of the last published version, built once per commit."""
        with self.lock:
            git = lambda *command: subprocess.check_output(["git", *command], cwd=ROOT, text=True).strip()
            commit = git("rev-parse", (self.options.update_from or git("describe", "--tags", "--abbrev=0")) + "^{commit}")
            if commit == git("rev-parse", "HEAD") and not self.options.update_from:   # this commit is itself a release: take the one before
                commit = git("rev-parse", git("describe", "--tags", "--abbrev=0", "HEAD^") + "^{commit}")
            kept = ROOT / ".tools/check-old" / commit
            if (kept / "test.apk").is_file(): return kept
            tree = ROOT / ".tools/check-old" / ("source-" + commit)
            shutil.rmtree(tree, ignore_errors=True)   # left by a run that was stopped
            subprocess.run(["git", "worktree", "add", "--force", "--detach", str(tree), commit], cwd=ROOT, check=True, capture_output=True)
            try:
                gradle(tree, (":app:assembleDebug", ":app:assembleDebugAndroidTest"), self.run / "gradle-old.log")
                kept.mkdir(parents=True, exist_ok=True)
                outputs = tree / "android-native/app/build/outputs/apk"
                shutil.copy2(verification_apk(outputs / "debug"), kept / "app.apk")
                shutil.copy2(verification_apk(outputs / "androidTest/debug", PACKAGE + ".test"), kept / "test.apk")
            finally:
                shutil.rmtree(tree, ignore_errors=True)   # not git's own removal: it stops at Windows' path length
                subprocess.run(["git", "worktree", "remove", "--force", str(tree)], cwd=ROOT, capture_output=True)
            return kept

    # -- speed
    def speed(self, device):
        with self.seats: device.fresh(self.apk / "app.apk", self.apk / "test.apk")
        self.one("speed", device, BASE + ".LedgerPerformanceTest", stall=2700)   # 100,000 bills are one test, and it says nothing until its end
        lines = re.findall(r"BuildLedgerPerformance: (.+)", device.adb("logcat", "-d", "-s", "BuildLedgerPerformance:I"))
        self.note("speed", device, "times", "passed", "\n".join(lines))

    # -- all of it
    def on(self, api, stages, emulators):
        log = self.run / (f"api{api}" if api else "device")
        log.mkdir()
        device = None
        try:
            device = Device(self.options.serial, log) if self.options.serial else emulators.start(api, log)
            device.ready()
            print(f"  {device.serial} is Android API {device.api}", flush=True)
            for stage in stages:
                try:
                    # A slow Android 8 never comes to rest under a moving progress bar, and the test runner waits for that rest.
                    # The stages that use the app by hand keep the movement a user sees.
                    for one in ANIMATIONS: device.shell(f"settings put global {one} {0 if stage in ('suite', 'guarded', 'restart') else 1}")
                    getattr(self, stage)(device)
                except Exception as failure:   # whatever it is, the other stages run and the report is written
                    self.note(stage, device, stage, "failed", f"{type(failure).__name__}: {failure}")
        except Exception as failure:
            self.note("device", device, f"API {api}", "failed", str(failure))
        finally:
            if device and self.options.serial: device.give_back()
            elif device: emulators.stop(int(device.serial.rpartition("-")[2]))

    def everything(self):
        stages = [stage for stage in STAGES if stage in self.options.only]
        unknown = set(guarded_classes(APP / "src/androidTest")) ^ set(GUARDED)
        if unknown:
            self.note("coverage", None, ", ".join(sorted(unknown)), "failed", "GUARDED in check.py and the classes marked @SeparateVerification differ")
        (self.run / "identity.json").write_text(json.dumps(identity(self.options), indent=1), encoding="utf-8")
        if "build" in stages:
            self.build()
        rest = [stage for stage in stages if stage != "build"]
        if rest:
            try:
                if "build" not in stages: gradle(ROOT, GRADLE[:3], self.run / "gradle.log")
                self.set_aside()
            except (RuntimeError, ValueError, OSError) as failure:
                self.note("build", None, "APKs", "failed", str(failure))
                return self.report()
            if "update" in rest:   # built before any emulator needs the memory
                try: self.old_version()
                except (RuntimeError, ValueError, OSError, subprocess.SubprocessError) as failure:
                    self.note("update", None, "the last published version", "failed", str(failure))
                    rest.remove("update")
            emulators = Emulators(self.run / "avd")
            try:
                newest = max(self.options.android)
                jobs = [(None, rest)] if self.options.serial else [(api, [stage for stage in rest if stage != "speed" or api == newest]) for api in self.options.android]
                with concurrent.futures.ThreadPoolExecutor(self.options.parallel) as pool:
                    for job in [pool.submit(self.on, api, chosen, emulators) for api, chosen in jobs]: job.result()
            finally:
                emulators.close()
        return self.report()

    def report(self):
        order = ("failed", "unsteady", "not run", "skipped", "passed")
        lines = [f"# BuildLedger checks, {time.strftime('%Y-%m-%d %H:%M')}", "", "| Stage | Android API | " + " | ".join(order) + " |", "|---" * (len(order) + 2) + "|"]
        for stage, api in dict.fromkeys((one["stage"], one["android"]) for one in self.results):
            here = [one["status"] for one in self.results if (one["stage"], one["android"]) == (stage, api)]
            lines.append(f"| {stage} | {api or ''} | " + " | ".join(str(here.count(status)) for status in order) + " |")
        for status, title in (("failed", "Failed"), ("unsteady", "Failed once, passed when run again with nothing beside it"), ("not run", "Not run"), ("skipped", "Skipped")):
            chosen = [one for one in self.results if one["status"] == status]
            if chosen: lines += ["", f"## {title}", *(f"- {one['stage']} {one['android'] or ''}: `{one['name']}` {one['message'][:600]}" for one in chosen)]
        figures = [one for one in self.results if one["status"] == "passed" and one["message"]]
        if figures: lines += ["", "## Figures", *(f"- {one['stage']} {one['android'] or ''}: {one['name']}: {one['message']}" for one in figures)]
        (self.run / "report.md").write_text("\n".join(lines) + "\n", encoding="utf-8")
        (self.run / "summary.json").write_text(json.dumps(self.results, indent=1), encoding="utf-8")
        print("\n".join(lines[:4 + len({(one['stage'], one['android']) for one in self.results})]), flush=True)
        failed = sum(one["status"] == "failed" for one in self.results)
        print(f"{'FAILED: ' + str(failed) if failed else 'PASSED'}. {self.run / 'report.md'}", flush=True)
        return int(failed > 0 or not self.results)


def identity(options):
    """What was tested: the commit, and the hash of every source file, as edits may not be committed yet."""
    hashes = {}
    for base in ("android-native/app/src", "android-native/app/schemas", "android-native/gradle", "android-native/scripts", "gradle"):
        for path in sorted((ROOT / base).rglob("*")):
            if path.is_file() and "__pycache__" not in path.parts:
                hashes[path.relative_to(ROOT).as_posix()] = hashlib.sha256(path.read_bytes()).hexdigest()
    for name in ("settings.gradle.kts", "build.gradle.kts", "gradle.properties", "android-native/app/build.gradle.kts"):
        hashes[name] = hashlib.sha256((ROOT / name).read_bytes()).hexdigest()
    commit = subprocess.run(["git", "rev-parse", "HEAD"], cwd=ROOT, capture_output=True, text=True).stdout.strip()
    return dict(commit=commit, package=PACKAGE, stages=list(options.only), android=options.android, serial=options.serial, source_sha256=hashes)


def arguments(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--only", default=",".join(STAGES), help="stages, separated by commas")
    parser.add_argument("--android", default="33,36", help="API levels, separated by commas; 26 works too")
    parser.add_argument("--serial", help="use this running emulator instead of starting any")
    parser.add_argument("--disposable", action="store_true", help="with --serial: the verification app on it may be removed")
    parser.add_argument("--class", dest="test_class", type=selector, help="with --only suite: one class or class#method")
    parser.add_argument("--parallel", type=int, default=2, choices=range(1, 5), help="emulators at once (each takes about 5 GB)")
    parser.add_argument("--public-apk", type=Path, help="the published V23 APK, for UpdatePackageTest")
    parser.add_argument("--update-from", help="tag or commit to update from; the last tag otherwise")
    options = parser.parse_args(argv)
    options.only = options.only.split(",")
    if not set(options.only) <= set(STAGES): parser.error("Stages are " + ", ".join(STAGES))
    if options.test_class and options.only != ["suite"]: parser.error("--class goes with --only suite")
    if options.serial:
        if not options.disposable: parser.error("Pass --disposable only for an emulator whose verification app holds nothing to keep")
        if not re.fullmatch(r"emulator-\d+", options.serial): parser.error("--serial takes an emulator, such as emulator-5554")
        options.parallel = 1
    if options.public_apk and not options.public_apk.is_file(): parser.error("--public-apk: no such file")
    try:
        options.android = sorted({int(api) for api in options.android.split(",")})
    except ValueError:
        parser.error("--android takes numbers, such as 33,36")
    return options


def main(argv=None):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")   # Windows consoles have no rupee sign of their own
    options = arguments(argv)
    run = ROOT / ".tools/device-runs" / (time.strftime("%Y%m%d-%H%M%S") + "-check")
    run.mkdir(parents=True)
    print(f"Results: {run}", flush=True)
    return Check(run, options).everything()


if __name__ == "__main__":
    sys.exit(main())
