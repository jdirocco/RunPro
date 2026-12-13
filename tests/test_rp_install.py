"""Install command tests: no physical device or Android SDK required."""

import contextlib
import importlib.machinery
import importlib.util
import io
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch


loader = importlib.machinery.SourceFileLoader("rp", str(Path(__file__).resolve().parents[1] / "rp"))
spec = importlib.util.spec_from_loader(loader.name, loader)
rp = importlib.util.module_from_spec(spec)
loader.exec_module(rp)

WATCH = "192.0.2.10:39517"
PHONE = "phone-serial"


class InstallTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        (self.root / "gradlew").touch()
        self.apk = self.root / "wear/build/outputs/apk/fieldtest/wear-fieldtest.apk"
        self.apk.parent.mkdir(parents=True)
        self.apk.touch()
        self.devices = f"List of devices attached\n{WATCH}\tdevice product:watch model:Galaxy_Watch5_Pro\n"
        self.characteristics = "nosdcard,watch\n"
        self.journals = ""
        self.services = "ACTIVITY MANAGER SERVICES\n  (nothing)\n"
        self.package = "  lastUpdateTime=2026-12-12 14:02:00\n"
        self.journal_error = ""
        self.journals_after_build = None
        self.failures = {}
        self.calls = []
        self.output = io.StringIO()
        for patcher in (
            patch.object(rp, "ROOT", str(self.root)),
            patch.dict(os.environ, {}, clear=True),
            patch.object(rp.subprocess, "run", side_effect=self.run_command),
        ):
            patcher.start()
            self.addCleanup(patcher.stop)

    def run_command(self, command, **kwargs):
        self.calls.append(command)
        self.assertEqual(str(self.root), kwargs["cwd"])
        if command[0] == "adb" and not self.adb_available:
            raise FileNotFoundError("adb")
        stdout = ""
        if command == ["adb", "devices", "-l"]:
            stdout = self.devices
        elif command[-3:] == ["shell", "getprop", "ro.build.characteristics"]:
            stdout = self.characteristics
        elif command[-5:] == ["run-as", "com.runpro.wear", "ls", "-1", "files/journals"]:
            stdout = self.journals
            if self.journal_error:
                return subprocess.CompletedProcess(command, 1, "", self.journal_error)
        elif command[-5:] == ["shell", "dumpsys", "activity", "services", "com.runpro.wear"]:
            stdout = self.services
        elif command[-4:] == ["shell", "dumpsys", "package", "com.runpro.wear"]:
            stdout = self.package
        elif command == ["./gradlew", ":wear:assembleFieldtest"] and self.journals_after_build is not None:
            self.journals = self.journals_after_build
        status = self.failures.get(tuple(command), 0)
        return subprocess.CompletedProcess(command, status, stdout, "test command failure" if status else "")

    adb_available = True

    def test_serial_with_spaces_is_recognised(self):
        serial = "adb-RFAW60DL36L-mdIM3P (2)._adb-tls-connect._tcp"
        self.devices = f"List of devices attached\n{serial}\tdevice product:watch model:Galaxy_Watch5_Pro\n"
        self.assertEqual(0, self.install(serial))
        self.assertIn(["adb", "-s", serial, "install", "-r", str(self.apk)], self.calls)

    def install(self, *args):
        with contextlib.redirect_stdout(self.output):
            with self.assertRaises(SystemExit) as result:
                rp.cmd_install(list(args))
        return result.exception.code

    def assert_no_build_or_install(self):
        self.assertFalse(any(command[0] == "./gradlew" or "install" in command for command in self.calls))

    def test_single_watch_builds_then_reinstalls_only_that_serial(self):
        self.assertEqual(0, self.install())
        self.assertEqual([
            ["adb", "devices", "-l"],
            ["adb", "-s", WATCH, "shell", "getprop", "ro.build.characteristics"],
            self.journal_command(),
            self.service_command(),
            ["./gradlew", ":wear:assembleFieldtest"],
            self.journal_command(),
            self.service_command(),
            ["adb", "-s", WATCH, "install", "-r", str(self.apk)],
            ["adb", "-s", WATCH, "shell", "dumpsys", "package", "com.runpro.wear"],
        ], self.calls)
        self.assertIn("lastUpdateTime=2026-12-12 14:02:00", self.output.getvalue())

    def journal_command(self):
        return ["adb", "-s", WATCH, "shell", "run-as", "com.runpro.wear", "ls", "-1", "files/journals"]

    def service_command(self):
        return ["adb", "-s", WATCH, "shell", "dumpsys", "activity", "services", "com.runpro.wear"]

    def test_journals_refuse_install_and_report_run_ids(self):
        self.journals = "run-one.journal\nrun-two.journal\n"
        message = self.install()
        for expected in ("run-one", "run-two", "stop or save the run first", "--force"):
            self.assertIn(expected, message)
        self.assert_no_build_or_install()

    def test_foreground_recording_service_refuses_without_journals(self):
        self.services = "  * ServiceRecord{abc u0 com.runpro.wear/.RecordingService}\n    isForeground=true\n"
        self.assertIn("RecordingService", self.install())
        self.assert_no_build_or_install()

    def test_background_recording_service_does_not_block_install(self):
        self.services = "  * ServiceRecord{abc u0 com.runpro.wear/.RecordingService}\n    isForeground=false\n"
        self.assertEqual(0, self.install())

    def test_another_foreground_service_does_not_make_recorder_foreground(self):
        self.services = (
            "  * ServiceRecord{abc u0 com.runpro.wear/.RecordingService}\n    isForeground=false\n"
            "  * ServiceRecord{def u0 com.runpro.wear/.SyncService}\n    isForeground=true\n"
        )
        self.assertEqual(0, self.install())

    def test_force_overrides_both_run_signals_with_explicit_serial_in_either_order(self):
        self.journals = "active-run.journal\n"
        self.services = "  * ServiceRecord{abc u0 com.runpro.wear/.RecordingService}\n    isForeground=true\n"
        for args in (("--force", WATCH), (WATCH, "--force")):
            with self.subTest(args=args):
                self.calls.clear()
                self.assertEqual(0, self.install(*args))
                self.assertIn(["adb", "-s", WATCH, "install", "-r", str(self.apk)], self.calls)
        self.assertIn("WARNING", self.output.getvalue())

    def test_force_uses_default_serial_but_still_rejects_non_watch(self):
        self.journals = "active-run.journal\n"
        self.assertEqual(0, self.install("--force"))
        self.calls.clear()
        self.characteristics = "phone\n"
        self.assertIn("watch", self.install("--force"))
        self.assert_no_build_or_install()

    def test_run_started_during_build_is_caught_before_install(self):
        trace = Path(__file__).resolve().parents[1] / "testdata/traces/2026-12-12-install-during-run.json"
        fixture = json.loads(trace.read_text())
        self.journals_after_build = fixture["syntheticJournalListing"]
        self.assertIn(self.journals_after_build.strip(), self.install())
        self.assertIn(["./gradlew", ":wear:assembleFieldtest"], self.calls)
        self.assertFalse(any("install" in command for command in self.calls))

    def test_first_install_missing_directory_and_non_debug_build_use_service_check(self):
        for error in (
            "run-as: unknown package: com.runpro.wear",
            "run-as: package not debuggable: com.runpro.wear",
            "ls: files/journals: No such file or directory",
        ):
            with self.subTest(error=error):
                self.calls.clear()
                self.journal_error = error
                self.assertEqual(0, self.install())
                self.assertIn(self.service_command(), self.calls)

    def test_foreground_service_still_blocks_when_journals_unavailable(self):
        self.journal_error = "run-as: package not debuggable: com.runpro.wear"
        self.services = "  * ServiceRecord{abc u0 com.runpro.wear/.RecordingService}\n    isForeground=true\n"
        self.assertIn("RecordingService", self.install())
        self.assert_no_build_or_install()

    def test_failed_safety_queries_refuse_install(self):
        for command in (self.journal_command(), self.service_command()):
            with self.subTest(command=command):
                self.calls.clear()
                self.failures = {tuple(command): 1}
                self.assertIn("test command failure", self.install())
                self.assert_no_build_or_install()

    def test_service_dump_permission_denial_refuses_install_even_with_zero_exit(self):
        self.services = "Permission Denial: can't dump ActivityManager from pid=123 without permission android.permission.DUMP"
        self.assertIn("Cannot check", self.install())
        self.assert_no_build_or_install()

    def test_missing_update_time_is_reported_after_successful_install(self):
        self.package = ""
        self.assertEqual(0, self.install())
        self.assertIn("lastUpdateTime unavailable", self.output.getvalue())

    def test_failed_update_time_query_reports_install_succeeded(self):
        command = ["adb", "-s", WATCH, "shell", "dumpsys", "package", "com.runpro.wear"]
        self.failures[tuple(command)] = 1
        self.assertEqual(0, self.install())
        self.assertIn("lastUpdateTime unavailable", self.output.getvalue())

    def test_android_serial_selects_watch_with_phone_also_connected(self):
        os.environ["ANDROID_SERIAL"] = WATCH
        self.devices += f"{PHONE}\tdevice model:Phone\n"
        self.assertEqual(0, self.install())
        self.assertIn(["adb", "-s", WATCH, "install", "-r", str(self.apk)], self.calls)

    def test_argument_takes_precedence_over_environment(self):
        os.environ["ANDROID_SERIAL"] = PHONE
        self.devices += f"{PHONE}\tdevice model:Phone\n"
        self.assertEqual(0, self.install(WATCH))
        self.assertIn(["adb", "-s", WATCH, "install", "-r", str(self.apk)], self.calls)

    def test_no_devices_explains_connection_setup_without_building(self):
        self.devices = "List of devices attached\n\n"
        self.assertIn("docs/WATCH_SETUP.md", self.install())
        self.assert_no_build_or_install()

    def test_multiple_devices_require_serial_without_building(self):
        self.devices += f"{PHONE}\tdevice\n"
        self.assertIn("ANDROID_SERIAL", self.install())
        self.assert_no_build_or_install()

    def test_requested_serial_must_exist_even_when_another_device_is_ready(self):
        os.environ["ANDROID_SERIAL"] = "missing"
        self.assertIn("missing", self.install())
        self.assert_no_build_or_install()

    def test_offline_and_unauthorized_devices_are_not_install_targets(self):
        for state in ("offline", "unauthorized"):
            with self.subTest(state=state):
                self.calls.clear()
                self.devices = f"List of devices attached\n{WATCH}\t{state}\n"
                self.assertIn(state, self.install())
                self.assert_no_build_or_install()

    def test_single_phone_is_rejected_without_building(self):
        self.characteristics = "nosdcard\n"
        self.assertIn("watch", self.install())
        self.assert_no_build_or_install()

    def test_missing_adb_explains_platform_tools_setup(self):
        self.adb_available = False
        self.assertIn("platform-tools", self.install())
        self.assert_no_build_or_install()

    def test_missing_gradle_wrapper_fails_before_adb(self):
        (self.root / "gradlew").unlink()
        self.assertIn("Gradle", self.install())
        self.assertEqual([], self.calls)

    def test_unexpected_arguments_are_rejected(self):
        self.assertIn("usage:", self.install(WATCH, PHONE))
        self.assertEqual([], self.calls)

    def test_device_query_failure_does_not_build(self):
        self.failures[("adb", "devices", "-l")] = 1
        self.assertIn("test command failure", self.install())
        self.assert_no_build_or_install()

    def test_watch_property_query_failure_does_not_build(self):
        self.failures[("adb", "-s", WATCH, "shell", "getprop", "ro.build.characteristics")] = 1
        self.assertIn("test command failure", self.install())
        self.assert_no_build_or_install()

    def test_failed_build_preserves_exit_code_and_does_not_install_stale_apk(self):
        self.failures[("./gradlew", ":wear:assembleFieldtest")] = 7
        self.assertEqual(7, self.install())
        self.assertFalse(any("install" in command for command in self.calls))

    def test_missing_apk_after_build_is_reported(self):
        self.apk.unlink()
        self.assertIn("wear-fieldtest.apk", self.install())
        self.assertFalse(any("install" in command for command in self.calls))

    def test_debug_flag_builds_and_installs_the_debuggable_apk(self):
        debug = self.root / "wear/build/outputs/apk/debug/wear-debug.apk"
        debug.parent.mkdir(parents=True)
        debug.touch()
        for args in (("--debug",), (WATCH, "--debug"), ("--debug", "--force")):
            with self.subTest(args=args):
                self.calls.clear()
                self.assertEqual(0, self.install(*args))
                self.assertIn(["./gradlew", ":wear:assembleDebug"], self.calls)
                self.assertIn(["adb", "-s", WATCH, "install", "-r", str(debug)], self.calls)
                self.assertNotIn(["./gradlew", ":wear:assembleFieldtest"], self.calls)

    def test_repeated_debug_flag_is_rejected(self):
        self.assertIn("usage:", self.install("--debug", "--debug"))

    def test_failed_install_preserves_exit_code(self):
        self.failures[("adb", "-s", WATCH, "install", "-r", str(self.apk))] = 9
        self.assertEqual(9, self.install())
        self.assertFalse(any("package" in command for command in self.calls))


if __name__ == "__main__":
    unittest.main()
