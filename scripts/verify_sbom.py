#!/usr/bin/env python3
"""Verify that a CycloneDX SBOM is release-bound and structurally useful."""

from __future__ import annotations

import argparse
import hashlib
import json
import re
import zipfile
from collections import Counter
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


def verify_installed_libraries(root: dict[str, Any], components: list[dict[str, Any]], directory: Path) -> int:
    """Check installDist against the desktop direct BOM before running the restored app."""
    jars = sorted(directory.glob("*.jar"))
    natives = [jar for jar in jars if jar.name.startswith("skiko-awt-runtime-")]
    if len(natives) != 1:
        raise ValueError("Expected one installed Skiko runtime")
    # Project outputs are recorded by Gradle path, not by a binary hash. Match
    # both the project identity and its versioned file name before excluding it.
    projects = set()
    digests: Counter[str] = Counter()
    installed = {jar.name for jar in jars}
    listed_natives = []
    native_hashes = []
    for item in [root, *components]:
        group, name, version = item.get("group"), item.get("name", ""), item.get("version")
        if group == "com.choplab" and version == root["version"] and item.get("purl") == (
            f"pkg:maven/com.choplab/{name}@{version}?project_path=%3A{name}"
        ):
            outputs = installed & {f"{name}-{version}.jar", f"{name}-desktop-{version}.jar"}
            if len(outputs) != 1:
                raise ValueError(f"Expected one installed project jar for {name}")
            projects.update(outputs)
            continue
        hashes = [h["content"].lower() for h in item.get("hashes", []) if h.get("alg") == "SHA-256"]
        if group == "org.jetbrains.skiko" and name.startswith("skiko-awt-runtime-"):
            filename = f"{name}-{version}.jar"
            listed_natives.append(filename)
            if filename == natives[0].name:
                native_hashes.extend(hashes)
        elif hashes or "type=jar" in item.get("purl", ""):
            if len(hashes) != 1:
                raise ValueError(f"Expected one SHA-256 for {name}")
            digests.update(hashes)

    windows, _ = verify_windows_runtime(components, None)
    if sorted(listed_natives) != sorted({natives[0].name, windows}):
        raise ValueError("Desktop SBOM must describe only the installed and Windows Skiko runtimes")
    checked = 0
    for jar in jars:
        if jar.name in projects:
            continue
        digest = hashlib.sha256()
        with jar.open("rb") as stream:
            for block in iter(lambda: stream.read(1024 * 1024), b""):
                digest.update(block)
        if jar == natives[0]:
            if native_hashes != [digest.hexdigest()]:
                raise ValueError(f"Installed Skiko SHA-256 mismatch for {jar.name}")
        else:
            # A Maven component's published file name can differ from its module name.
            # Consume each recorded hash once so a duplicate cannot replace a missing jar.
            value = digest.hexdigest()
            if not digests[value]:
                raise ValueError(f"Unexpected installed library SHA-256 or duplicate: {jar.name}")
            digests[value] -= 1
        checked += 1
    if any(digests.values()):
        raise ValueError(f"Missing installed libraries from desktop SBOM: {sum(digests.values())}")
    return checked


def verify_dependency_graph(root: dict[str, Any], components: list, dependencies: list) -> None:
    """Require a complete graph for the Gradle-generated direct and aggregate BOMs."""
    refs: set[str] = set()
    for item in [root, *components]:
        ref = item.get("bom-ref") if isinstance(item, dict) else None
        if not isinstance(ref, str) or not ref.strip() or ref in refs:
            raise ValueError("Expected a unique, non-empty bom-ref for each component")
        refs.add(ref)

    graph: dict[str, list[str]] = {}
    for item in dependencies:
        ref = item.get("ref") if isinstance(item, dict) else None
        if not isinstance(ref, str) or ref not in refs or ref in graph:
            raise ValueError("Expected one dependency entry per component")
        targets = item.get("dependsOn", [])
        if not isinstance(targets, list) or any(not isinstance(t, str) or t not in refs for t in targets):
            raise ValueError(f"Invalid dependency targets for {ref}")
        if len(targets) != len(set(targets)):
            raise ValueError(f"Duplicate dependency target for {ref}")
        graph[ref] = targets
    if graph.keys() != refs:
        raise ValueError("Missing dependency entries for components")

    visited: set[str] = set()
    pending = [root["bom-ref"]]
    while pending:
        ref = pending.pop()
        if ref not in visited:
            visited.add(ref)
            pending.extend(graph[ref])
    if visited != refs:
        raise ValueError(f"{len(refs - visited)} components are unreachable from the release")


def verify_sbom(
    path: Path,
    *,
    expected_group: str,
    expected_name: str,
    expected_version: str,
    require_windows_skiko: bool = False,
    windows_zip: Path | None = None,
    installed_libs: Path | None = None,
) -> dict[str, int | str]:
    data: dict[str, Any] = json.loads(path.read_text(encoding="utf-8"))
    if not isinstance(data, dict) or data.get("bomFormat") != "CycloneDX":
        raise ValueError("SBOM format must be CycloneDX")
    if data.get("specVersion") not in {"1.6", "1.7"}:
        raise ValueError(f"Unsupported CycloneDX specVersion: {data.get('specVersion')!r}")

    metadata = data.get("metadata")
    component = metadata.get("component") if isinstance(metadata, dict) else None
    if not isinstance(component, dict):
        raise ValueError("Expected an SBOM metadata.component object")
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

    verify_dependency_graph(component, components, dependencies)
    result: dict[str, int | str] = {
        "spec_version": str(data["specVersion"]),
        "component_count": len(components),
        "dependency_count": len(dependencies),
    }
    if require_windows_skiko or windows_zip is not None:
        result["windows_jar"], result["windows_sha256"] = verify_windows_runtime(components, windows_zip)
    if installed_libs is not None:
        result["installed_count"] = verify_installed_libraries(component, components, installed_libs)
    return result


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser()
    parser.add_argument("--sbom", type=Path, required=True)
    parser.add_argument("--group", required=True)
    parser.add_argument("--name", required=True)
    parser.add_argument("--version", required=True)
    parser.add_argument("--require-windows-skiko", action="store_true")
    parser.add_argument("--windows-zip", type=Path)
    parser.add_argument("--installed-libs", type=Path)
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
        installed_libs=args.installed_libs,
    )
    if "installed_count" in result:
        print(f"Verified {result['installed_count']} installed external libraries against desktop SBOM")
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
