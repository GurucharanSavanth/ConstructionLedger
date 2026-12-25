"""Tests of check.py itself: python -m unittest discover -s android-native/scripts -p "*_test.py" """
import argparse
import contextlib
import io
import json
from pathlib import Path
import sqlite3
import subprocess
import tempfile
import threading
import unittest
from unittest.mock import patch

import check


def status(code, name="com.example.OneTest", test="works", extra=""):
    return f"INSTRUMENTATION_STATUS: class={name}\nINSTRUMENTATION_STATUS: test={test}\n{extra}INSTRUMENTATION_STATUS_CODE: {code}\n"


def ledger(folder, amount=125_050, extra=False):
    (folder / "databases").mkdir(parents=True)
    (folder / "files/datastore").mkdir(parents=True)
    with contextlib.closing(sqlite3.connect(folder / "databases/ledger.db")) as database, database:
        database.execute("CREATE TABLE expenses (id TEXT PRIMARY KEY, amountPaise INTEGER)")
        database.execute("INSERT INTO expenses VALUES ('bill', ?)", (amount,))
        if extra: database.execute("INSERT INTO expenses VALUES ('second', 1)")
    (folder / "files/receipt.pdf").write_bytes(b"original")
    (folder / "files/profileInstalled").write_bytes(bytes([amount % 256]))
    entry = b"\x0a\x07project\x12\x07\x2a\x05house"
    (folder / "files/datastore/ledger_ui.preferences_pb").write_bytes(b"\x0a" + bytes([len(entry)]) + entry)
    return check.snapshot(folder)


class PureTest(unittest.TestCase):
    def test_runner_output_keeps_passed_failed_skipped_and_lost_apart(self):
        text = (status(1) + status(0) + status(1, test="breaks") + status(-2, test="breaks", extra="INSTRUMENTATION_STATUS: stack=Expected 1\n  at line 2\n") +
                status(1, test="assumes") + status(-4, test="assumes") + status(1, test="hangs"))
        self.assertEqual({"com.example.OneTest#works": ("passed", ""), "com.example.OneTest#breaks": ("failed", "Expected 1\n  at line 2"),
                          "com.example.OneTest#assumes": ("skipped", ""), "com.example.OneTest#hangs": ("lost", "")}, check.parse(text.replace("\n", "\r\n")))

    def test_a_crashed_run_is_not_finished(self):
        self.assertTrue(check.finished("INSTRUMENTATION_CODE: -1\r\n"))
        self.assertFalse(check.finished(""))
        self.assertFalse(check.finished("INSTRUMENTATION_RESULT: shortMsg=Process crashed.\nINSTRUMENTATION_CODE: 0\n"))

    def test_every_class_lands_in_exactly_one_batch(self):
        names = [f"com.example.T{number}#a" for number in range(30)] + ["com.example.T3#b[size=1, wide]"]
        parts = check.batches(names)
        self.assertEqual(sorted({name.partition("#")[0] for name in names}), sorted(one for part in parts for one in part))

    def test_a_selector_cannot_carry_a_command(self):
        for good in ("com.example.OneTest", "com.example._Outer$InnerTest#case_a$b"):
            self.assertEqual(good, check.selector(good))
        for bad in ("com.example.OneTest&ver", "com.example.OneTest;ver", "com.example.OneTest|ver", "com.example.OneTest`ver", "com.example.OneTest$(ver)",
                    "com.example.OneTest%PATH%", "com.example.One Test", "com.example.OneTest\n", "com.example.OneTest#a\n", "com.example.OneTest#a#b",
                    "com.example.A,com.example.B", "OneTest", "com..OneTest", "com.example.1Test", ""):
            with self.subTest(bad), self.assertRaises(argparse.ArgumentTypeError):
                check.selector(bad)

    def test_only_a_verification_apk_that_exists_is_accepted(self):
        with tempfile.TemporaryDirectory() as temporary:
            folder = Path(temporary)
            (folder / "app.apk").write_bytes(b"apk")
            def names(**metadata):
                (folder / "output-metadata.json").write_text(json.dumps(metadata))
            names(applicationId=check.PACKAGE, elements=[dict(outputFile="app.apk")])
            self.assertEqual((folder / "app.apk").resolve(), check.verification_apk(folder))
            for application, files in ((check.BASE, ["app.apk"]), (check.PACKAGE, []), (check.PACKAGE, ["app.apk"] * 2), (check.PACKAGE, ["gone.apk"]), (check.PACKAGE, ["../app.apk"])):
                names(applicationId=application, elements=[dict(outputFile=file) for file in files])
                with self.subTest(application=application, files=files), self.assertRaises(ValueError):
                    check.verification_apk(folder)

    def test_an_update_may_change_nothing_that_was_entered(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            before = ledger(root / "before")
            self.assertEqual(125_050, before["databases/ledger.db expenses bill amountPaise"])
            self.assertIn("files/datastore/ledger_ui.preferences_pb project", before)
            self.assertEqual([], check.differences(before, ledger(root / "same")))
            self.assertIn("125051", "".join(check.differences(before, ledger(root / "amount", 125_051))))
            self.assertIn("missing", "".join(check.differences(before, ledger(root / "row", extra=True))))
            self.assertIn("missing", "".join(check.differences(ledger(root / "row2", extra=True), before)))
            ledger(root / "file")
            (root / "file/files/receipt.pdf").write_bytes(b"Original")
            self.assertEqual(1, len(check.differences(before, check.snapshot(root / "file"))))
            ledger(root / "setting")
            setting = root / "setting/files/datastore/ledger_ui.preferences_pb"
            setting.write_bytes(setting.read_bytes().replace(b"house", b"mouse"))
            self.assertEqual(1, len(check.differences(before, check.snapshot(root / "setting"))))

    def test_what_is_on_screen_is_read_with_its_place(self):
        xml = 'noise<?xml version="1.0"?><hierarchy><node text="Ledger" content-desc="" bounds="[0,10][100,30]"><node text="" content-desc="Add Entry" bounds="[2,2][4,4]"/></node></hierarchy>UI dumped'
        self.assertEqual([("Ledger", "", (50, 20)), ("", "Add Entry", (3, 3))], check.nodes(xml))


class SafetyTest(unittest.TestCase):
    def refuses(self, *argv):
        with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as refused:
            check.arguments(argv)
        self.assertEqual(2, refused.exception.code)

    def test_a_running_device_is_used_only_when_it_is_an_emulator_named_disposable(self):
        self.refuses("--serial", "emulator-5554")
        self.refuses("--serial", "R5CT1234", "--disposable")
        self.assertEqual(1, check.arguments(["--serial", "emulator-5554", "--disposable"]).parallel)

    def test_wrong_stages_versions_and_classes_are_refused(self):
        self.refuses("--only", "publish")
        self.refuses("--android", "sixteen")
        self.refuses("--class", "com.example.OneTest")
        self.assertEqual([26, 36], check.arguments(["--android", "36,26"]).android)

    def test_a_real_phone_is_refused_before_anything_is_installed(self):
        said = {"getprop sys.boot_completed": "1", "pm path android": "package:x"}
        device = check.Device("emulator-5554", Path("."))
        with patch.object(device, "shell", side_effect=lambda command, timeout=0: said.get(command, "")), patch.object(device, "adb") as adb:
            with self.assertRaises(SystemExit): device.ready()
            adb.assert_not_called()

    def test_gradle_is_always_asked_for_the_verification_app(self):
        with tempfile.TemporaryDirectory() as temporary, patch.object(check.subprocess, "run", return_value=subprocess.CompletedProcess([], 0)) as run, \
                patch.dict(check.os.environ, {"ORG_GRADLE_PROJECT_verificationApplication": "false"}):
            check.gradle(Path(temporary), (":app:assembleRelease",), Path(temporary) / "log")
        self.assertIn("-PverificationApplication=true", run.call_args.args[0])
        self.assertFalse(any("verificationapplication" in key.casefold() for key in run.call_args.kwargs["env"]))

    def test_every_guarded_class_has_a_stage(self):
        self.assertEqual(sorted(check.GUARDED), check.guarded_classes(check.APP / "src/androidTest"))
        self.assertLessEqual(set(check.GUARDED.values()), set(check.STAGES))


class FakeDevice(check.Device):
    """Runs nothing. [plan] gives each selector's runs in order; unnamed tests pass."""
    def __init__(self, log, plan):
        super().__init__("emulator-test", log)
        self.api, self.plan, self.calls = 36, plan, []

    def adb(self, *command, **_):
        self.calls.append(" ".join(command))
        return "Success"

    def dismiss_boxes(self): return []
    def picture(self, name): pass

    def instrument(self, name, *arguments, seconds=0, stall=0):
        chosen = dict(zip(arguments[0::2], arguments[1::2]))
        self.calls.append(name)
        if "log" in chosen: return "".join(status(1, test=test) + status(0, test=test) for test in ("works", "breaks", "wobbles")) + self.plan.get("inventory end", "INSTRUMENTATION_CODE: -1\n")
        planned = self.plan.get(chosen["class"], [])
        return planned.pop(0) if planned else status(1) + status(0) + "INSTRUMENTATION_CODE: -1\n"


class FlowTest(unittest.TestCase):
    def checking(self, plan, *argv):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        run = Path(temporary.name)
        with contextlib.redirect_stdout(io.StringIO()):
            one = check.Check(run, check.arguments(argv))
        return one, FakeDevice(run, plan)

    def test_a_test_that_fails_twice_fails_and_one_that_fails_once_is_named_not_hidden(self):
        name, end = "com.example.OneTest", "INSTRUMENTATION_CODE: -1\n"
        wrong = status(-2, test="breaks", extra="INSTRUMENTATION_STATUS: stack=Wrong total\n")
        one, device = self.checking({name: [status(0) + wrong + status(1, test="wobbles") + end, status(0) + wrong + status(0, test="wobbles") + end]})
        with contextlib.redirect_stdout(io.StringIO()):
            one.suite(device)
            self.assertEqual({name + "#works": "passed", name + "#breaks": "failed", name + "#wobbles": "unsteady"}, {row["name"]: row["status"] for row in one.results})
            self.assertEqual(1, one.report())
        report = (one.run / "report.md").read_text(encoding="utf-8")
        self.assertIn("Wrong total", report)
        self.assertIn("Failed once", report)

    def test_a_skipped_test_is_named_as_skipped(self):
        one, device = self.checking({"com.example.OneTest": [status(0) + status(0, test="breaks") + status(-4, test="wobbles") + "INSTRUMENTATION_CODE: -1\n"]})
        with contextlib.redirect_stdout(io.StringIO()):
            one.suite(device)
            self.assertEqual(0, one.report())
        self.assertEqual("skipped", one.results[-1]["status"])

    def test_a_crash_after_the_last_test_of_a_group_is_not_lost(self):
        passed = "".join(status(0, test=test) for test in ("works", "breaks", "wobbles"))
        crash = passed + "INSTRUMENTATION_RESULT: shortMsg=Process crashed.\nINSTRUMENTATION_CODE: 0\n"
        for second, expected in ((crash, "failed"), (passed + "INSTRUMENTATION_CODE: -1\n", "unsteady")):
            one, device = self.checking({"com.example.OneTest": [crash, second]})
            with self.subTest(expected), contextlib.redirect_stdout(io.StringIO()): one.suite(device)
            self.assertEqual([expected], [row["status"] for row in one.results if row["status"] != "passed"])

    def test_half_a_list_of_tests_is_not_taken_for_all_of_them(self):
        one, device = self.checking({"inventory end": ""})
        with contextlib.redirect_stdout(io.StringIO()): one.suite(device)
        self.assertEqual(["failed"], [row["status"] for row in one.results])

    def test_an_app_that_does_not_start_is_a_failure_with_a_report(self):
        one, device = self.checking({})
        with self.assertRaisesRegex(RuntimeError, "did not start"), patch.object(device, "adb", return_value="Status: timeout"):
            one.open_app(device)

    def test_two_devices_that_both_rerun_alone_do_not_wait_for_each_other_forever(self):
        name = "com.example.OneTest"
        one, first = self.checking({name: [status(-2)]}, "--parallel", "2")
        second = FakeDevice(one.run, {name: [status(-2)]})
        with contextlib.redirect_stdout(io.StringIO()):
            threads = [threading.Thread(target=one.suite, args=(device,), daemon=True) for device in (first, second)]
            for thread in threads: thread.start()
            for thread in threads: thread.join(20)
        self.assertFalse(any(thread.is_alive() for thread in threads))

    def test_a_guarded_run_that_ran_nothing_or_ended_early_does_not_pass(self):
        for output in ("", status(1) + "INSTRUMENTATION_RESULT: shortMsg=Process crashed.\nINSTRUMENTATION_CODE: 0\n", status(1) + status(-3) + "INSTRUMENTATION_CODE: -1\n"):
            one, device = self.checking({"com.example.OneTest": [output]})
            with self.subTest(output), contextlib.redirect_stdout(io.StringIO()):
                self.assertFalse(one.one("guarded", device, "com.example.OneTest"))

    def test_only_the_verification_package_is_ever_removed_or_stopped(self):
        one, device = self.checking({})
        with contextlib.redirect_stdout(io.StringIO()):
            device.fresh(Path("app.apk")); one.guarded(device); one.suite(device)
        named = [call for call in device.calls if check.BASE in call]
        self.assertTrue(any(call.startswith("uninstall") for call in named))
        self.assertTrue(all(check.PACKAGE in call for call in named), named)

    def test_a_borrowed_emulator_gets_its_own_settings_back_and_a_refused_device_is_not_changed(self):
        for emulator in (True, False):
            one, _ = self.checking({}, "--serial", "emulator-5554", "--disposable")
            answers = {"getprop sys.boot_completed": "1", "pm path android": "package:/system/framework.apk", "getprop ro.kernel.qemu": "1" if emulator else "",
                       "getprop ro.build.version.sdk": "36", "settings get system font_scale": "1.3", "settings get global animator_duration_scale": "0",
                       "settings get global wifi_on": "1", "settings get global mobile_data": "0"}
            asked = []
            def shell(_, command, *rest): asked.append(command); return answers.get(command, "null" if command.startswith("settings get") else "")
            with self.subTest(emulator), patch.object(check.Device, "shell", shell), patch("time.sleep"), contextlib.redirect_stdout(io.StringIO()):
                if emulator: one.on(None, [], None)
                else: self.assertRaises(SystemExit, one.on, None, [], None)
            changes = [command for command in asked if not command.startswith(("getprop", "pm path", "ls ", "settings get"))]
            if not emulator: self.assertEqual([], changes); continue
            for last in ("settings put system font_scale 1.3", "settings put global animator_duration_scale 0", "settings delete global hide_error_dialogs", "svc wifi enable"):
                self.assertIn(last, changes[-9:])
            self.assertNotIn("svc data enable", changes)

    def test_an_empty_run_does_not_pass(self):
        one, _ = self.checking({})
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(1, one.report())


if __name__ == "__main__":
    unittest.main()
