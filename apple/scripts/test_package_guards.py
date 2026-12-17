"""Local package guards only; these fixtures do not prove an Apple build or device run."""
import copy
import hashlib
import json
from pathlib import Path
import plistlib
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import app_version
import build_simulator as package

REVISION = "a" * 40


class VersionGuards(unittest.TestCase):
    def test_both_xcode_configurations_use_the_canonical_version(self):
        with tempfile.TemporaryDirectory() as temporary:
            path = Path(temporary) / "Derived Files/ChopLab-Info.plist"
            app_version.write_plist(path)
            info = plistlib.loads(path.read_bytes())
            self.assertEqual("$(PRODUCT_BUNDLE_IDENTIFIER)", info["CFBundleIdentifier"])
            release = app_version.load_release_metadata(package.ROOT / "gradle.properties")
            self.assertEqual({"version": release.version, "buildNumber": release.build_number},
                             app_version.verify_version(info))
            for key in ("CFBundleShortVersionString", "CFBundleVersion"):
                with self.assertRaisesRegex(RuntimeError, "version"):
                    app_version.verify_version({**info, key: "stale"})
        project = (package.ROOT / "apple/ChopLab.xcodeproj/project.pbxproj").read_text(encoding="utf-8")
        self.assertEqual(2, project.count('INFOPLIST_FILE = "$(DERIVED_FILE_DIR)/ChopLab-Info.plist";'))

    def test_both_app_products_require_the_boolean_compose_frame_duration_setting(self):
        field = "CADisableMinimumFrameDurationOnPhone"
        info = app_version.version_fields()
        with self.assertRaisesRegex(RuntimeError, field):
            app_version.verify_version(info)
        for invalid in (False, 1, "true", "YES", None):
            with self.subTest(value=invalid), self.assertRaisesRegex(RuntimeError, field):
                app_version.verify_version({**info, field: invalid})
        app_version.verify_version({**info, field: True})

    def test_generation_cannot_replace_the_source_template(self):
        with self.assertRaisesRegex(ValueError, "separate"):
            app_version.write_plist(package.ROOT / "apple/app/Info.plist")


class ArchiveGuards(unittest.TestCase):
    def test_transferred_app_preserves_executability_and_requires_the_build_digest(self):
        with tempfile.TemporaryDirectory() as root:
            folder = Path(root)
            archive = folder / "input.zip"
            with zipfile.ZipFile(archive, "w") as zipped:
                binary = zipfile.ZipInfo("ChopLab.app/ChopLab")
                binary.create_system = 3
                binary.external_attr = 0o100755 << 16
                zipped.writestr(binary, b"arm64")
            target = folder / "unpacked"
            with self.assertRaisesRegex(RuntimeError, "checksum"):
                package.restore_package(archive, "0" * 64, target)
            self.assertFalse(target.exists())
            app = package.restore_package(archive, package.digest(archive), target)
            self.assertEqual(b"arm64", (app / "ChopLab").read_bytes())
            if package.os.name == "posix":
                self.assertTrue(package.os.access(app / "ChopLab", package.os.X_OK))
            with self.assertRaises(FileExistsError):
                package.restore_package(archive, package.digest(archive), target)

    def test_invalid_app_archive_is_rejected_before_extraction(self):
        with tempfile.TemporaryDirectory() as root:
            folder = Path(root)
            archive = folder / "input.zip"
            target = folder / "unpacked"
            for name, mode in (("ChopLab.app/../other", 0o100755), ("Other.app/ChopLab", 0o100755),
                               (r"ChopLab.app/..\other", 0o100755), ("ChopLab.app/link", 0o120755),
                               ("ChopLab.app/choplab", 0o100755)):
                with self.subTest(name=name):
                    with zipfile.ZipFile(archive, "w") as zipped:
                        for filename, bits in (("ChopLab.app/ChopLab", 0o100755), (name, mode)):
                            info = zipfile.ZipInfo(filename)
                            info.create_system = 3
                            info.external_attr = bits << 16
                            zipped.writestr(info, b"data")
                    with self.assertRaisesRegex(RuntimeError, "archive member"):
                        package.restore_package(archive, package.digest(archive), target)
                    self.assertFalse(target.exists())


class StudioGuards(unittest.TestCase):
    def fixture(self, phase="first"):
        return {"livePlayback": "verified-real-output", "physicalSoundVerified": False,
                "studioAcceptance": {"phase": phase, "originalBytesPreserved": True,
                    "originalHash": "a" * 64, "pcmPeakBytes": 1024, "pcmLimitBytes": 4096,
                    "songSourceHandIndependent": True, "consumedFramesDelta": 2048, "exportBits": 24,
                    "exportFrames": 96000, "autosaveFlushed": True, "archiveVerified": True,
                    "newUndoRedoAfterRestart": phase == "relaunch", "livePlayback": "verified-real-output",
                    "physicalSoundVerified": False}}

    def test_relaunch_must_report_a_new_process_for_the_expected_app(self):
        self.assertEqual(456, package.launch_pid(package.BUNDLE + ": 456\n", previous=123))
        for output in ("", "other.app: 456", package.BUNDLE + ": 123", package.BUNDLE + ": 0",
                       package.BUNDLE + ": -1", package.BUNDLE + ": 456\nother: 123"):
            with self.subTest(output=output), self.assertRaises(RuntimeError):
                package.launch_pid(output, previous=123)

    def test_dead_first_process_cannot_be_hidden_by_a_successful_relaunch(self):
        with patch.object(package.os, "kill", side_effect=ProcessLookupError) as probe, patch.object(package, "run") as run:
            with self.assertRaisesRegex(RuntimeError, "exited during pre-relaunch"):
                package.launch("simulator", Path("."), "fixture", "relaunch", 123)
            probe.assert_called_once_with(123, 0)
            run.assert_not_called()

    def test_explicit_stop_waits_for_the_old_pid_and_never_retries_an_unexpected_death(self):
        with patch.object(package.os, "kill", side_effect=[None, None, ProcessLookupError]) as probe, \
                patch.object(package, "run") as run, patch.object(package.time, "sleep") as sleep:
            package.terminate_and_wait("simulator", 123, "pre-relaunch")
            run.assert_called_once_with("xcrun", "simctl", "terminate", "simulator", package.BUNDLE, timeout=180)
            self.assertEqual(3, probe.call_count)
            sleep.assert_called_once_with(0.2)
        with patch.object(package.os, "kill"), patch.object(package, "run"), \
                patch.object(package.time, "monotonic", side_effect=[0, 0, 31]):
            with self.assertRaisesRegex(RuntimeError, "release the previous"):
                package.terminate_and_wait("simulator", 123, "pre-relaunch")

    def test_terminate_timeout_is_reported_once_and_cannot_turn_into_a_second_launch(self):
        with tempfile.TemporaryDirectory() as root, patch.object(package.os, "kill") as probe, \
                patch.object(package, "run", side_effect=package.subprocess.TimeoutExpired("terminate", 180)) as run, \
                patch("builtins.print") as output:
            with self.assertRaises(package.subprocess.TimeoutExpired):
                package.launch("sim", Path(root), "fixture", "relaunch", 123)
            probe.assert_called_once_with(123, 0)
            run.assert_called_once_with("xcrun", "simctl", "terminate", "sim", package.BUNDLE, timeout=180)
            report = json.loads(output.call_args.args[0])
            self.assertEqual({"operation", "phase", "elapsedSeconds"}, set(report))
            self.assertEqual(("pre-relaunch", "terminate"), (report["phase"], report["operation"]))

    def test_stage_evidence_is_bound_to_the_current_launch_and_never_echoes_arbitrary_text(self):
        with tempfile.TemporaryDirectory() as root:
            folder = Path(root) / "Documents"
            folder.mkdir()
            progress = folder / ".simulator-progress.json"
            self.assertEqual("unknown", package.studio_progress(Path(root), "new"))
            for token, stage, expected in (("old", "output", "unknown"), ("new", "restore", "restore"),
                                           ("new", "arbitrary details", "unknown"),
                                           ("new", "recover", "recover"), ("new", "engine-init", "engine-init"),
                                           ("new", "studio-init", "studio-init")):
                progress.write_text(json.dumps({"token": token, "stage": stage}), encoding="utf-8")
                self.assertEqual(expected, package.studio_progress(Path(root), "new"))

    def test_only_known_failure_codes_and_current_phase_leave_the_simulator(self):
        failed = {"phase": "first", "stage": "output", "token": "nonce", "user": "private",
                  "errorType": "IllegalStateException", "driverPhase": "EDITING_ONLY", "driverFault": "NO_OUTPUT",
                  "audioStage": "SESSION_ACTIVATE", "pcmPeakBytes": 1234}
        self.assertEqual({"stage": "output", "phase": "relaunch", "failure": "studio-acceptance-failed",
                          "errorType": "IllegalStateException", "driverPhase": "EDITING_ONLY", "driverFault": "NO_OUTPUT",
                          "audioStage": "SESSION_ACTIVATE", "pcmPeakBytes": 1234}, package.failure_evidence(failed, "relaunch"))
        self.assertEqual({"stage": "unknown", "phase": "first", "failure": "studio-acceptance-failed"},
                         package.failure_evidence({"stage": "private", "driverFault": "private", "pcmPeakBytes": True}, "first"))

    def test_only_a_confirmed_ci_exit_waits_for_the_matching_os_report(self):
        details = {"signal": "SIGABRT"}
        with patch.dict(package.os.environ, GITHUB_ACTIONS="true"), patch.object(package.time, "sleep") as delay, \
                patch.object(package, "termination_summary", side_effect=[{}, {}, {}, details, {}, {}, {}, {}]) as lookup:
            self.assertEqual({}, package.exit_report(333, False))
            delay.assert_not_called()
            self.assertEqual(details, package.exit_report(333, True))
            self.assertEqual(2, delay.call_count)
            self.assertEqual({}, package.exit_report(333, True))
            self.assertEqual(5, delay.call_count)
            self.assertTrue(all(call.args == (333,) for call in lookup.call_args_list))

    def test_exit_signal_alone_is_not_a_memory_kill(self):
        self.assertEqual({}, package.exit_details(0, 9))
        self.assertEqual({"exitCodeOrNegativeSignal": -9}, package.exit_details(package.EXIT_STATUS, 9))
        details = package.exit_details(package.EXIT_STATUS | package.EXIT_DETAIL, package.EXIT_MEMORY | 9)
        self.assertTrue(details["memoryKill"])
        self.assertFalse(details["codeSigningKill"])
        self.assertEqual(-9, details["exitCodeOrNegativeSignal"])

    def test_pid_loss_reports_exit_details_before_the_editor_receipt(self):
        with tempfile.TemporaryDirectory() as root, patch.object(package, "run") as run, \
                patch.object(package.os, "kill", side_effect=ProcessLookupError), \
                patch.object(package, "host_pressure", return_value=1), \
                patch.object(package, "termination_summary", return_value={}), \
                patch.object(package.time, "sleep"), patch.object(package, "select") as selector, patch("builtins.print") as output:
            run.return_value.stdout = package.BUNDLE + ": 123\n"
            event = package.select.kevent.return_value
            event.fflags = package.EXIT_STATUS | package.EXIT_DETAIL
            event.data = 9
            watcher = selector.kqueue.return_value
            watcher.control.side_effect = [[], [event]]
            with self.assertRaisesRegex(RuntimeError, "exited during relaunch"):
                package.launch("sim", Path(root), "fixture", "relaunch")
            watcher.close.assert_called_once()
            report = json.loads(output.call_args.args[0])
            self.assertEqual("relaunch", report["phase"])
            self.assertEqual(-9, report["exitCodeOrNegativeSignal"])
            self.assertFalse(report["memoryKill"])
            self.assertNotIn("pid", report)
            run.assert_called_once()

    def test_launch_timeout_reports_only_its_own_stage_and_fails(self):
        with tempfile.TemporaryDirectory() as root, patch.object(package.uuid, "uuid4", return_value="nonce"), \
                patch.object(package, "run", side_effect=package.subprocess.TimeoutExpired("launch", 180)) as run, \
                patch("builtins.print") as output:
            folder = Path(root) / "Documents"
            folder.mkdir()
            (folder / ".simulator-progress.json").write_text('{"token":"nonce","stage":"reopen"}', encoding="utf-8")
            with self.assertRaises(package.subprocess.TimeoutExpired):
                package.launch("sim", Path(root), "fixture", "relaunch")
            report = json.loads(output.call_args.args[0])
            run.assert_called_once()
            self.assertEqual(180, run.call_args.kwargs["timeout"])
            self.assertEqual(("relaunch", "launch", "reopen"), (report["phase"], report["operation"], report["lastStage"]))

    def test_pid_loss_while_capturing_a_screenshot_fails_without_a_second_attempt(self):
        with patch.object(package, "observe_process"), patch.object(package, "host_pressure", return_value=None), \
                patch.object(package.os, "kill", side_effect=ProcessLookupError), \
                patch.object(package.select, "kqueue", create=True, side_effect=OSError), \
                patch.object(package, "termination_summary", return_value={}), patch.object(package.subprocess, "Popen") as popen:
            shot = popen.return_value.__enter__.return_value
            shot.poll.return_value = None
            with self.assertRaisesRegex(RuntimeError, "exited during editor-screenshot"):
                package.capture_editor("sim", 123, Path("unused"))
            popen.assert_called_once()
            shot.kill.assert_called_once()

    def test_an_asynchronous_exit_after_layout_fails_without_relaunching(self):
        with patch.object(package, "monitor_process"), patch.object(package.time, "sleep") as pause, \
                patch.object(package, "observe_process") as final, patch.object(package, "run") as relaunch, \
                patch.object(package, "require_running", side_effect=[None, None, RuntimeError("lost app")]):
            with self.assertRaisesRegex(RuntimeError, "lost app"):
                package.verify_stability(123, "restored-editor")
            self.assertEqual(2, pause.call_count)
            final.assert_not_called()
            relaunch.assert_not_called()
        with patch.object(package, "monitor_process"), patch.object(package.time, "sleep") as pause, \
                patch.object(package, "observe_process") as final, patch.object(package, "require_running") as probe:
            package.verify_stability(456, "first-editor")
            self.assertEqual(20, probe.call_count)
            self.assertEqual(10, sum(call.args[0] for call in pause.call_args_list))
            final.assert_called_once_with(456, "first-editor")

    def test_receipt_requires_a_laid_out_editor(self):
        with tempfile.TemporaryDirectory() as root, patch.object(package.uuid, "uuid4", return_value="nonce"), \
                patch.object(package, "run") as run, patch.object(package.os, "kill"), \
                patch.object(package, "host_pressure", return_value=1), \
                patch.object(package, "termination_summary", return_value={}), \
                patch.object(package.select, "kqueue", create=True, side_effect=OSError):
            run.return_value.stdout = package.BUNDLE + ": 123\n"
            folder = Path(root) / "Documents"
            folder.mkdir()
            receipt = {"token": "nonce", "stage": "CAPTURE", "padCount": 128, "editorLaidOut": 1}
            (folder / ".simulator-smoke.json").write_text(json.dumps(receipt), encoding="utf-8")
            with self.assertRaisesRegex(RuntimeError, "composed editor"):
                package.launch("sim", Path(root), "fixture", "first")

    def test_display_probe_checks_its_png_and_discards_it(self):
        paths = []

        def screenshot(*args, **kwargs):
            self.assertEqual(("xcrun", "simctl", "io", "simulator", "screenshot"), args[:-1])
            self.assertEqual(120, kwargs["timeout"])
            paths.append(Path(args[-1]))
            paths[-1].write_bytes(b"\x89PNG\r\n\x1a\n" if len(paths) == 1 else b"not an image")

        with patch.object(package, "run", side_effect=screenshot):
            package.check_display("simulator")
            with self.assertRaisesRegex(RuntimeError, "PNG"):
                package.check_display("simulator")
        self.assertTrue(all(not path.exists() for path in paths))

    def test_only_matching_process_diagnostics_and_fixed_fields_are_reported(self):
        with tempfile.TemporaryDirectory() as root, patch.object(Path, "home", return_value=Path(root)), \
                patch.dict(package.os.environ, {"GITHUB_ACTIONS": "true"}):
            folder = Path(root) / "Library/Logs/DiagnosticReports"
            folder.mkdir(parents=True)
            path = folder / "ChopLab-fixture.ips"
            report = {"pid": 123, "procName": "ChopLab", "procPath": "ignored",
                      "termination": {"namespace": "FRONTBOARD", "code": 12, "reason": "ignored"},
                      "exception": {"type": "EXC_CRASH", "signal": "SIGKILL"}}
            path.write_text(json.dumps({"bundleID": package.BUNDLE}) + "\n" + json.dumps(report), encoding="utf-8")
            self.assertEqual({}, package.termination_summary(456))
            self.assertEqual({"namespace": "FRONTBOARD", "code": 12, "type": "EXC_CRASH", "signal": "SIGKILL"},
                             package.termination_summary(123))
            path.write_text("unavailable", encoding="utf-8")
            self.assertEqual({}, package.termination_summary(123))

    def test_app_requires_a_ready_output_and_consistent_driver_state(self):
        ready = {"audioCapability": {"stage": "READY", "availableAtOpen": True},
                 "outputAttached": True, "driverPhase": "ATTACHED", "driverFault": "NONE"}
        package.verify_capability(ready)
        for update in ({"audioCapability": {"stage": "UNKNOWN"}, "outputAttached": False},
                       {"audioCapability": {"stage": "READY", "availableAtOpen": False}},
                       {"outputAttached": 1}, {"driverFault": "EVENT_LOSS"}, {"driverPhase": "EDITING_ONLY"}):
            with self.subTest(update=update), self.assertRaises(RuntimeError):
                package.verify_capability({**ready, **update})

    def test_dead_process_does_not_wait_out_the_readiness_deadline(self):
        # Isolate the readiness loop from sysctl's own subprocess polling and
        # from any real process that happens to own the fixture PID on the host.
        with tempfile.TemporaryDirectory() as root, patch.object(package, "run") as run, \
                patch.object(package, "host_pressure", return_value=1), \
                patch.object(package, "termination_summary", return_value={}), \
                patch.object(package.select, "kqueue", create=True, side_effect=OSError), \
                patch.object(package.os, "kill", side_effect=ProcessLookupError), patch.object(package.time, "sleep") as sleep:
            run.return_value.stdout = package.BUNDLE + ": 123\n"
            with self.assertRaisesRegex(RuntimeError, "exited during first"):
                package.launch("simulator", Path(root), "fixture", "first")
            sleep.assert_not_called()
        with patch.object(package.os, "kill", side_effect=PermissionError):
            with self.assertRaisesRegex(RuntimeError, "Could not check"):
                package.require_running(123, "first")

    def test_both_process_phases_require_actual_studio_results(self):
        for phase in ("first", "relaunch"):
            package.verify_studio(self.fixture(phase), phase)

    def test_missing_restore_consumption_and_false_human_claims_are_rejected(self):
        for changes in ({"consumedFramesDelta": 0}, {"consumedFramesDelta": True},
                        {"newUndoRedoAfterRestart": False}, {"phase": "first"},
                        {"physicalSoundVerified": True}, {"exportBits": 16}, {"archiveVerified": False},
                        {"originalHash": None}, {"originalHash": "bad"}, {"exportBits": 24.0},
                        {"archiveVerified": 1}, {"pcmPeakBytes": 0}, {"pcmPeakBytes": True},
                        {"pcmLimitBytes": 1023}, {"pcmLimitBytes": 128 * 1024 * 1024 + 1}):
            fixture = copy.deepcopy(self.fixture("relaunch"))
            fixture["studioAcceptance"].update(changes)
            with self.assertRaises(RuntimeError):
                package.verify_studio(fixture, "relaunch")
        with self.assertRaises(RuntimeError):
            package.verify_studio({}, "first")


class NoticeGuards(unittest.TestCase):
    def setUp(self):
        parent = package.ROOT / "work"
        parent.mkdir(exist_ok=True)
        self.temp = tempfile.TemporaryDirectory(dir=parent)
        self.addCleanup(self.temp.cleanup)
        self.app = Path(self.temp.name) / "ChopLab.app"
        root = self.app / "source-notices"
        root.mkdir(parents=True)
        license_bytes = b"license fixture\n"
        self.index = {"revision": REVISION, "hasLocalChanges": False,
                      "noticeCoverageComplete": False, "sourcePublicationVerified": False, "publicPass": False,
                      "files": [{"path": "LICENSE", "bytes": len(license_bytes),
                                 "sha256": hashlib.sha256(license_bytes).hexdigest()}]}
        self.canonical = {"LICENSE": license_bytes, "SOURCE-INDEX.json": json.dumps(self.index).encode()}
        for name, data in self.canonical.items():
            (root / name).write_bytes(data)
        self.addCleanup(patch.stopall)
        patch.object(package, "canonical_notices", return_value=self.canonical).start()
        patch.object(package, "read", return_value=REVISION).start()

    def test_matches_actual_committed_source(self):
        self.assertEqual(1, package.verify_notices(self.app)["noticeFiles"])

    def test_modified_license_and_self_updated_index_are_rejected(self):
        root = self.app / "source-notices"
        data = b"replacement"
        (root / "LICENSE").write_bytes(data)
        self.index["files"][0].update(bytes=len(data), sha256=hashlib.sha256(data).hexdigest())
        (root / "SOURCE-INDEX.json").write_text(json.dumps(self.index), encoding="utf-8")
        with self.assertRaisesRegex(RuntimeError, "canonical"):
            package.verify_notices(self.app)

    def test_missing_notice_is_rejected(self):
        (self.app / "source-notices/LICENSE").unlink()
        with self.assertRaisesRegex(RuntimeError, "canonical"):
            package.verify_notices(self.app)

    def test_extra_notice_is_rejected(self):
        (self.app / "source-notices/unknown").write_text("unknown", encoding="utf-8")
        with self.assertRaisesRegex(RuntimeError, "canonical"):
            package.verify_notices(self.app)

    def test_another_source_revision_is_rejected(self):
        with patch.object(package, "read", return_value="b" * 40):
            with self.assertRaisesRegex(RuntimeError, "source revision"):
                package.verify_notices(self.app)


if __name__ == "__main__":
    unittest.main()
