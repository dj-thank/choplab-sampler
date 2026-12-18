"""Build the Xcode input plist and check the version embedded in both app products."""
from __future__ import annotations

import argparse
from pathlib import Path
import plistlib
import sys

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT))
from scripts.release_metadata import load_release_metadata


def version_fields() -> dict[str, str]:
    release = load_release_metadata(ROOT / "gradle.properties")
    return {"CFBundleShortVersionString": release.version, "CFBundleVersion": str(release.build_number)}


def write_plist(output: Path) -> None:
    template = ROOT / "apple/app/Info.plist"
    if output.resolve() == template.resolve():
        raise ValueError("Use a separate derived plist")
    info = plistlib.loads(template.read_bytes())
    if (info.get("CFBundleShortVersionString") != "$(MARKETING_VERSION)" or
            info.get("CFBundleVersion") != "$(CURRENT_PROJECT_VERSION)"):
        raise ValueError("Unexpected iPad version template")
    info.update(version_fields())
    verify_version(info)
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_bytes(plistlib.dumps(info, sort_keys=False))


def verify_version(info: dict) -> dict:
    expected = version_fields()
    if any(info.get(key) != value for key, value in expected.items()):
        raise RuntimeError("iPad package version differs from gradle.properties")
    # Compose 1.13.0 performs this check asynchronously even on iPad. A missing key
    # can abort the app after the first editor frame, long after a successful launch.
    if info.get("CADisableMinimumFrameDurationOnPhone") is not True:
        raise RuntimeError("Compose requires CADisableMinimumFrameDurationOnPhone to be the Boolean true")
    return {"version": expected["CFBundleShortVersionString"], "buildNumber": int(expected["CFBundleVersion"])}


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path, required=True)
    write_plist(parser.parse_args().output)
