#!/usr/bin/env python3
"""Verify that a CycloneDX SBOM is release-bound and structurally useful."""

from __future__ import annotations

import argparse
import hashlib
import json
import re
import zipfile
from pathlib import Path, PurePosixPath
from typing import Any


def verify_windows_runtime(components: list[dict[str, Any]], archive: Path | None) -> tuple[str, str]:
    """Bind the Windows jar in the shipped image to the aggregate SBOM generated on Linux."""
    module = "skiko-awt-runtime-windows-x64"
    matches = [item for item in components if item.get("group") == "org.jetbrains.skiko"
               and item.get("name") == module]
    if len(matches) != 1:
        raise ValueError(f"Expected one Windows Skiko component, found {len(matches)}")
    component = matches[0]
    version = component.get("version")
    if not isinstance(version, str) or not re.fullmatch(r"[0-9]+(?:\.[0-9]+)+", version):
        raise ValueError("Expected the resolved Windows Skiko version")
    hashes = [entry.get("content") for entry in component.get("hashes", []) if entry.get("alg") == "SHA-256"]
    if len(hashes) != 1 or not isinstance(hashes[0], str) or not re.fullmatch(r"[0-9a-fA-F]{64}", hashes[0]):
        raise ValueError("Expected one Windows Skiko SHA-256")
    expected = hashes[0].lower()
    name = f"{module}-{version}.jar"
    if archive is not None:
        with zipfile.ZipFile(archive) as package:
            candidates = []
            for entry in package.infolist():
                path = entry.filename.replace("\\", "/")
                if re.fullmatch(r"skiko-awt-runtime-.*\.jar", PurePosixPath(path).name, re.IGNORECASE):
                    candidates.append((path, entry))
            if len(candidates) != 1 or candidates[0][0] != f"ChopLab/app/{name}":
                raise ValueError(f"Expected only {name} under ChopLab/app in the Windows ZIP")
            digest = hashlib.sha256()
            with package.open(candidates[0][1]) as data:
                for block in iter(lambda: data.read(1024 * 1024), b""):
                    digest.update(block)
            if digest.hexdigest() != expected:
                raise ValueError(f"Packaged Windows Skiko SHA-256 mismatch for {name}")
    return name, expected


def verify_sbom(
    path: Path,
    *,
    expected_group: str,
    expected_name: str,
    expected_version: str,
    require_windows_skiko: bool = False,
    windows_zip: Path | None = None,
) -> dict[str, int | str]:
    data: dict[str, Any] = json.loads(path.read_text(encoding="utf-8"))
    if data.get("bomFormat") != "CycloneDX":
        raise ValueError("SBOM format must be CycloneDX")
    if data.get("specVersion") not in {"1.6", "1.7"}:
        raise ValueError(f"Unsupported CycloneDX specVersion: {data.get('specVersion')!r}")

    component = data.get("metadata", {}).get("component", {})
    expected = {
        "group": expected_group,
        "name": expected_name,
        "version": expected_version,
    }
    for field, value in expected.items():
        if component.get(field) != value:
            raise ValueError(
                f"SBOM metadata.component.{field} mismatch: "
                f"expected {value!r}, found {component.get(field)!r}"
            )

    components = data.get("components")
    dependencies = data.get("dependencies")
    if not isinstance(components, list) or not components:
        raise ValueError("SBOM must contain at least one resolved component")
    if not isinstance(dependencies, list) or not dependencies:
        raise ValueError("SBOM must contain a dependency graph")

    result: dict[str, int | str] = {
        "spec_version": str(data["specVersion"]),
        "component_count": len(components),
        "dependency_count": len(dependencies),
    }
    if require_windows_skiko or windows_zip is not None:
        result["windows_jar"], result["windows_sha256"] = verify_windows_runtime(components, windows_zip)
    return result


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser()
    parser.add_argument("--sbom", type=Path, required=True)
    parser.add_argument("--group", required=True)
    parser.add_argument("--name", required=True)
    parser.add_argument("--version", required=True)
    parser.add_argument("--require-windows-skiko", action="store_true")
    parser.add_argument("--windows-zip", type=Path)
    return parser.parse_args()


def main() -> int:
    args = parse_args()
    result = verify_sbom(
        args.sbom,
        expected_group=args.group,
        expected_name=args.name,
        expected_version=args.version,
        require_windows_skiko=args.require_windows_skiko,
        windows_zip=args.windows_zip,
    )
    if "windows_jar" in result:
        where = "packaged ZIP" if args.windows_zip else "inventory"
        print(f"Verified Windows graphics runtime ({where}) {result['windows_jar']} sha256={result['windows_sha256']}")
    print(
        "Verified CycloneDX SBOM: "
        f"{args.group}:{args.name}:{args.version} "
        f"spec={result['spec_version']} "
        f"components={result['component_count']} "
        f"dependencies={result['dependency_count']}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
