#!/usr/bin/env python3
"""Build the actual app, launch twice on the selected simulator, and bind package bytes to source."""
from __future__ import annotations

import argparse
import datetime
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import platform
import plistlib
import re
import subprocess
import tempfile
import time
import uuid
import zipfile

from app_version import verify_version

BUNDLE = "com.choplab.sampler.preview.ipad"
ROOT = Path(__file__).resolve().parents[2]

def run(*args: str, **kwargs):
    return subprocess.run(args, cwd=ROOT, check=True, text=True, **kwargs)

def read(*args: str) -> str:
    return run(*args, stdout=subprocess.PIPE).stdout.strip()

def digest(path: Path) -> str:
    result = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(64 * 1024), b""):
            result.update(block)
    return result.hexdigest()

def canonical_notices() -> dict:
    spec = importlib.util.spec_from_file_location("choplab_source_notices", ROOT / "scripts/prepare_source_notices.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module.create_files(ROOT, "all", require_committed=True)

def verify_notices(app: Path) -> dict:
    root = app / "source-notices"
    index_path = root / "SOURCE-INDEX.json"
    expected = canonical_notices()
    paths = list(root.rglob("*"))
    if root.is_symlink() or any(path.is_symlink() for path in paths):
        raise RuntimeError("App notices contain a symlink")
    actual = {path.relative_to(root).as_posix(): path for path in paths if path.is_file()}
    if set(actual) != set(expected) or any(actual[name].read_bytes() != data for name, data in expected.items()):
        raise RuntimeError("App notices differ from the canonical committed source")
    index = json.loads(index_path.read_text(encoding="utf-8"))
    if index.get("revision") != read("git", "rev-parse", "HEAD") or index.get("hasLocalChanges") is not False:
        raise RuntimeError("App notices do not match the committed source revision")
    if any(index.get(key) is not False for key in ("noticeCoverageComplete", "sourcePublicationVerified", "publicPass")):
        raise RuntimeError("App notices cannot assert unresolved distribution acceptance")
    files = index.get("files", [])
    if not files:
        raise RuntimeError("App notice inventory is empty")
    for row in files:
        target = root / row["path"]
        if not target.resolve().is_relative_to(root.resolve()) or target.is_symlink() or not target.is_file():
            raise RuntimeError("Invalid app notice path")
        if target.stat().st_size != row["bytes"] or digest(target) != row["sha256"]:
            raise RuntimeError("App notice bytes differ")
    return {"noticeFiles": len(files), "noticeIndexSha256": digest(index_path), "noticeCoverageComplete": False}

def verify_app(app: Path) -> dict:
    info = plistlib.loads((app / "Info.plist").read_bytes())
    if info["CFBundleIdentifier"] != BUNDLE or info.get("UIDeviceFamily") != [2]:
        raise RuntimeError("Unexpected iPad app identity")
    binary = app / info["CFBundleExecutable"]
    if read("xcrun", "lipo", "-archs", str(binary)) != "arm64":
        raise RuntimeError("Unexpected app architecture")
    if "IOSSIMULATOR" not in read("xcrun", "vtool", "-show-build", str(binary)):
        raise RuntimeError("App is not built for the simulator")
    resources = list(app.rglob("*.cvr"))
    if not resources:
        raise RuntimeError("Compose localized resources are absent from the app")
    return {"bundleId": BUNDLE, "binaryBytes": binary.stat().st_size, "binarySha256": digest(binary),
            "composeResourceFiles": len(resources), "platform": "iOS Simulator", "architecture": "arm64",
            **verify_version(info), **verify_notices(app)}

def launch_pid(output: str, previous: int | None = None) -> int:
    match = re.fullmatch(re.escape(BUNDLE) + r":\s+([1-9][0-9]{0,8})", output.strip())
    if match is None or int(match[1]) == previous:
        raise RuntimeError("Simulator did not report a new app process")
    return int(match[1])


def termination_summary(pid: int) -> dict:
    """Read only a matching CI app report. Never print crash logs, paths or process IDs."""
    if os.environ.get("GITHUB_ACTIONS") != "true":
        return {}
    folder = Path.home() / "Library/Logs/DiagnosticReports"
    try:
        candidates = sorted(folder.glob("ChopLab-*.ips"), reverse=True)[:6]
    except OSError:
        return {}
    for path in candidates:
        try:
            if path.is_symlink() or path.stat().st_size > 4 * 1024 * 1024:
                continue
            with path.open(encoding="utf-8") as stream:
                header = json.loads(stream.readline())
                report = json.load(stream)
            if (not isinstance(header, dict) or not isinstance(report, dict)
                    or report.get("pid") != pid or report.get("procName") != "ChopLab"
                    or header.get("bundleID") != BUNDLE):
                continue
            result = {}
            for group, key in (("termination", "namespace"), ("termination", "code"),
                               ("exception", "type"), ("exception", "signal")):
                section = report.get(group)
                value = section.get(key) if isinstance(section, dict) else None
                if type(value) is int or isinstance(value, str) and re.fullmatch(r"[A-Z0-9_ -]{1,48}", value):
                    result[key] = value
            return result
        except (OSError, ValueError):
            continue
    return {}


def observe_process(pid: int, phase: str) -> None:
    require_running(pid, phase)
    try:
        result = subprocess.run(["ps", "-p", str(pid), "-o", "rss=", "-o", "%cpu="], text=True,
                                stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=5)
        fields = result.stdout.strip().split()
        if result.returncode == 0 and len(fields) == 2:
            print(json.dumps({"phase": phase, "rssKiB": int(fields[0]), "cpuPercent": float(fields[1])}), flush=True)
    except (OSError, ValueError, subprocess.TimeoutExpired):
        pass  # Diagnostic only. The independent process and app checks remain mandatory.
    require_running(pid, phase)


def check_display(device: str) -> None:
    """Prime the CI simulator display separately, before launching the app under test."""
    start = time.monotonic()
    with tempfile.TemporaryDirectory() as folder:
        path = Path(folder) / "display.png"
        run("xcrun", "simctl", "io", device, "screenshot", str(path), timeout=120)
        with path.open("rb") as stream:
            if stream.read(8) != b"\x89PNG\r\n\x1a\n":
                raise RuntimeError("Simulator display did not produce a PNG")
    print(json.dumps({"displayReadySeconds": round(time.monotonic() - start, 2)}), flush=True)


def require_running(pid: int, phase: str) -> None:
    try:
        os.kill(pid, 0)  # Probe existence only. simctl owns the process lifecycle.
    except ProcessLookupError as error:
        print(json.dumps({"phase": phase, "termination": termination_summary(pid)}), flush=True)
        raise RuntimeError(f"Simulator app exited during {phase}") from error
    except OSError as error:
        raise RuntimeError(f"Could not check simulator app during {phase}") from error


def terminate_and_wait(device: str, pid: int, phase: str) -> None:
    # Finish terminating the exact previous instance before opening the same audio session again.
    require_running(pid, phase)
    run("xcrun", "simctl", "terminate", device, BUNDLE, timeout=60)
    deadline = time.monotonic() + 30
    while time.monotonic() < deadline:
        try:
            os.kill(pid, 0)
        except ProcessLookupError:
            return
        time.sleep(0.2)
    raise RuntimeError("Simulator did not release the previous app process")


def studio_progress(container: Path, token: str) -> str:
    path = container / "Documents" / ".simulator-progress.json"
    try:
        if not path.is_symlink() and path.stat().st_size <= 1024:
            record = json.loads(path.read_text(encoding="utf-8"))
            if isinstance(record, dict) and record.get("token") == token and record.get("stage") in (
                    "backend", "output", "import", "archive", "restore", "original-bytes",
                    "playback", "export", "autosave", "compose"):
                return record["stage"]
    except (OSError, ValueError):
        pass
    return "unknown"


def launch(device: str, container: Path, profile: str, phase: str,
           previous: int | None = None) -> tuple[dict, int]:
    token = str(uuid.uuid4())
    env = dict(os.environ, SIMCTL_CHILD_CHOPLAB_SIMULATOR_SMOKE_TOKEN=token,
               SIMCTL_CHILD_CHOPLAB_APP_ACCEPTANCE_PROFILE=profile,
               SIMCTL_CHILD_CHOPLAB_APP_ACCEPTANCE_PHASE=phase)
    if previous is not None:
        terminate_and_wait(device, previous, "pre-relaunch")
    start = time.monotonic()
    flags = ["--terminate-running-process"] if previous is None else []
    launched = run("xcrun", "simctl", "launch", *flags, device, BUNDLE,
                   env=env, stdout=subprocess.PIPE, timeout=90)
    pid = launch_pid(launched.stdout, previous)
    print(json.dumps({"phase": phase, "launchSeconds": round(time.monotonic() - start, 2)}), flush=True)
    receipt = container / "Documents" / ".simulator-smoke.json"
    # The host has a 60 s production check and up to 15 s for failure cleanup and its receipt.
    deadline = time.monotonic() + 90
    while time.monotonic() < deadline:
        failure = container / "Documents" / ".simulator-smoke-error.json"
        if failure.is_file():
            failed = json.loads(failure.read_text(encoding="utf-8"))
            if failed.get("token") == token:
                failed.pop("token", None)
                (ROOT / "dist/ipad-native-foundation-evidence/app-studio-failure.json").write_text(
                    json.dumps(failed, indent=2) + "\n", encoding="utf-8")
                raise RuntimeError("Production app studio acceptance failed during " + phase + ": " + failed.get("stage", "unknown"))
        try:
            require_running(pid, phase)
        except RuntimeError:
            print(json.dumps({"phase": phase, "lastStage": studio_progress(container, token),
                              "elapsedSeconds": round(time.monotonic() - start, 2)}), flush=True)
            raise
        if receipt.is_file():
            value = json.loads(receipt.read_text(encoding="utf-8"))
            if value.get("token") == token:
                if value.get("padCount") != 128 or value.get("stage") != "CAPTURE":
                    raise RuntimeError("Unexpected composed editor state")
                capability = value.get("audioCapability")
                if not isinstance(capability, dict) or not capability.get("stage"):
                    raise RuntimeError("The app did not record its actual audio capability")
                print(json.dumps({"phase": phase, "readySeconds": round(time.monotonic() - start, 2)}), flush=True)
                return {key: value[key] for key in ("padCount", "stage", "outputAttached", "schemaVersion",
                        "driverPhase", "driverFault", "audioCapability", "livePlayback", "physicalSoundVerified", "studioAcceptance")}, pid
        time.sleep(0.5)
    raise RuntimeError("The app did not compose a ready editor within its deadline at " + studio_progress(container, token))

def verify_capability(value: dict) -> None:
    capability = value.get("audioCapability")
    if (not isinstance(capability, dict) or capability.get("stage") != "READY"
            or capability.get("availableAtOpen") is not True or value.get("outputAttached") is not True
            or value.get("driverPhase") != "ATTACHED" or value.get("driverFault") != "NONE"):
        raise RuntimeError("The app does not have a verified live output route; see app-capabilities.json")


def verify_studio(value: dict, phase: str) -> None:
    acceptance = value.get("studioAcceptance", {})
    expected = {"phase": phase, "originalBytesPreserved": True, "songSourceHandIndependent": True,
                "exportBits": 24, "exportFrames": 96000, "autosaveFlushed": True, "archiveVerified": True,
                "newUndoRedoAfterRestart": phase == "relaunch", "livePlayback": "verified-real-output",
                "physicalSoundVerified": False}
    if not isinstance(acceptance, dict) or any(
            type(acceptance.get(key)) is not type(expected_value) or acceptance.get(key) != expected_value
            for key, expected_value in expected.items()):
        raise RuntimeError("Incomplete app studio acceptance")
    peak, limit = acceptance.get("pcmPeakBytes"), acceptance.get("pcmLimitBytes")
    if type(peak) is not int or type(limit) is not int or not 0 < peak <= limit <= 128 * 1024 * 1024:
        raise RuntimeError("Missing or out-of-bounds PCM memory accounting")
    delta = acceptance.get("consumedFramesDelta")
    original_hash = acceptance.get("originalHash")
    if not isinstance(original_hash, str) or re.fullmatch(r"[0-9a-f]{64}", original_hash) is None:
        raise RuntimeError("Original content hash is missing or invalid")
    if not isinstance(delta, int) or isinstance(delta, bool) or delta <= 1024:
        raise RuntimeError("Real AVAudioEngine buffer consumption was not observed")
    if value.get("livePlayback") != "verified-real-output" or value.get("physicalSoundVerified") is not False:
        raise RuntimeError("App playback receipt has an invalid evidence scope")

def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--device", required=True)
    parser.add_argument("--check-display", action="store_true", help="Check an isolated simulator display before app launch")
    args = parser.parse_args()
    if platform.system() != "Darwin" or platform.machine() != "arm64":
        raise SystemExit("An ARM64 Mac with Xcode is required")
    evidence = ROOT / "dist/ipad-native-foundation-evidence"
    evidence.mkdir(parents=True, exist_ok=True)
    derived = ROOT / "apple/build/xcode"
    run("xcodebuild", "-project", "apple/ChopLab.xcodeproj", "-scheme", "ChopLab", "-configuration", "Debug",
        "-sdk", "iphonesimulator", "-destination", "id=" + args.device,
        "-derivedDataPath", str(derived), "ARCHS=arm64", "ONLY_ACTIVE_ARCH=YES", "CODE_SIGNING_ALLOWED=NO", "build")
    app = derived / "Build/Products/Debug-iphonesimulator/ChopLab.app"
    report = verify_app(app)
    states = json.loads(read("xcrun", "simctl", "list", "--json", "devices"))["devices"]
    device = next(item for values in states.values() for item in values if item["udid"] == args.device)
    if device["state"] != "Booted":
        run("xcrun", "simctl", "boot", args.device)
    run("xcrun", "simctl", "bootstatus", args.device, "-b")
    if args.check_display:
        check_display(args.device)
    run("xcrun", "simctl", "install", args.device, str(app))
    container = Path(read("xcrun", "simctl", "get_app_container", args.device, BUNDLE, "data"))
    profile = uuid.uuid4().hex
    report["firstLaunch"], first_pid = launch(args.device, container, profile, "first")
    (evidence / "app-capabilities.json").write_text(json.dumps({"firstLaunch": report["firstLaunch"]}, indent=2) + "\n", encoding="utf-8")
    verify_capability(report["firstLaunch"])
    verify_studio(report["firstLaunch"], "first")
    observe_process(first_pid, "before-relaunch")
    report["relaunch"], second_pid = launch(args.device, container, profile, "relaunch", first_pid)
    report["distinctProcessesVerified"] = first_pid != second_pid
    (evidence / "app-capabilities.json").write_text(json.dumps({key: report[key] for key in ("firstLaunch", "relaunch")}, indent=2) + "\n", encoding="utf-8")
    verify_capability(report["relaunch"])
    verify_studio(report["relaunch"], "relaunch")
    if report["firstLaunch"]["studioAcceptance"]["originalHash"] != report["relaunch"]["studioAcceptance"]["originalHash"]:
        raise RuntimeError("Original bytes changed across actual app restart")
    # Capture the restored editor, after both real playback and persistence reports have passed.
    observe_process(second_pid, "before-editor-screenshot")
    screenshot = evidence / "ipad-editor.png"
    run("xcrun", "simctl", "io", args.device, "screenshot", str(screenshot), timeout=120)
    with screenshot.open("rb") as stream:
        if stream.read(8) != b"\x89PNG\r\n\x1a\n":
            raise RuntimeError("Missing restored editor screenshot")
    observe_process(second_pid, "after-editor-screenshot")
    terminate_and_wait(args.device, second_pid, "post-relaunch")
    report["editorScreenshot"] = {"phase": "relaunch", "sha256": digest(screenshot)}
    package = ROOT / "dist/ChopLab-iPad-Simulator.zip"
    with zipfile.ZipFile(package, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as archive:
        for path in sorted(app.rglob("*")):
            if path.is_symlink():
                raise RuntimeError("Unexpected app symlink")
            if path.is_file():
                archive.write(path, "ChopLab.app/" + path.relative_to(app).as_posix())
    report.update({"scope": "simulator-app-studio-playback-export-save-relaunch", "appBuilt": True,
                   "physicalDeviceTested": False, "appSigningPerformed": False,
                   "sourceRevision": read("git", "rev-parse", "HEAD"),
                   "observedAtUtc": datetime.datetime.now(datetime.timezone.utc).isoformat(),
                   "package": {"name": package.name, "bytes": package.stat().st_size, "sha256": digest(package)}})
    (evidence / "app-results.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    run("python3", "scripts/check_public_surface.py", "--archive", str(package))

if __name__ == "__main__":
    main()
