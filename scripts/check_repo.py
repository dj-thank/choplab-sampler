#!/usr/bin/env python3
"""Small repository entry point; archive/history policy remains in its tested scanner."""
from __future__ import annotations

import argparse
import hashlib
from pathlib import Path
import posixpath
import re
import subprocess
import sys
from urllib.parse import unquote
import xml.etree.ElementTree as ET

WRAPPER_SHA256 = "238e777fcddd7e34f9708186085def2abd6e08e658505b38718d79d74c21abd5"
PERSONAL_HOME = re.compile(r"(?i)(?:[A-Z]:[\\/]+Users[\\/]+|/home/)([A-Za-z0-9_.-]+)")
EXAMPLE_USERS = {"user", "username", "your-user", "example", "runner", "public", "default", "test", "fixture"}


def contains_personal_path(text: str) -> bool:
    for match in PERSONAL_HOME.finditer(text):
        if match[1].lower() in EXAMPLE_USERS:
            continue
        # JDK bundle Home/lib is a platform layout, not a person's home directory.
        if match[1] == "lib" and text[:match.start()].endswith((
            "ChopLab.app/Contents/runtime/Contents",
            "ChopLab Preview.app/Contents/runtime/Contents",
            "ChopLab NEXT.app/Contents/runtime/Contents",
        )):
            continue
        # Standard devcontainer Gradle volume only; other folders still fail.
        container_home = "/home/" + "vscode"
        if match[0] == container_home and re.match(r"/\.gradle(?:[/,\s\"\']|$)", text[match.end():]):
            continue
        return True
    return False


def structural_findings(root: Path) -> list[str]:
    findings = []
    wrapper = root / "gradle/wrapper/gradle-wrapper.jar"
    if not wrapper.is_file() or hashlib.sha256(wrapper.read_bytes()).hexdigest() != WRAPPER_SHA256:
        findings.append("Gradle wrapper JAR checksum mismatch or missing")
    for name in ("gradlew", "gradlew.bat"):
        path = root / name
        if not path.is_file() or "-Dfile.encoding=UTF-8" not in path.read_text(encoding="utf-8"):
            findings.append(f"Wrapper must force UTF-8: {name}")
    for path in sorted((root / "app/src").rglob("*.xml")):
        try:
            ET.parse(path)
        except (ET.ParseError, OSError) as error:
            findings.append(f"Invalid Android XML: {path.relative_to(root)} ({type(error).__name__})")
    for path in sorted((root / ".github/workflows").glob("*.yml")):
        for line in path.read_text(encoding="utf-8").splitlines():
            match = re.search(r"\buses:\s+([^\s#]+)", line)
            if match and not re.fullmatch(r"[^@\s]+@[0-9a-f]{40}", match[1]):
                findings.append(f"Action must be pinned to a full commit: {path.name}")
    return findings


def markdown_findings(documents: dict[str, str], files: set[str]) -> list[str]:
    """Check local inline links against the case-sensitive Git tree on every host."""
    anchors = {}
    links = []
    for name, content in documents.items():
        headings = anchors[name] = set()
        fence = None
        for number, line in enumerate(content.splitlines(), 1):
            marker = re.match(r"^\s*(`{3,}|~{3,})", line)
            if marker:
                if not fence:
                    fence = marker[1]
                elif marker[1].startswith(fence):
                    fence = None
                continue
            if fence:
                continue
            heading = re.match(r"^ {0,3}#{1,6}\s+(.+)", line)
            if heading:
                slug = re.sub(r"[^\w -]", "", heading[1].strip().lower()).replace(" ", "-")
                key, suffix = slug, 0
                while key in headings:
                    suffix += 1
                    key = f"{slug}-{suffix}"
                headings.add(key)
            for match in re.finditer(r"""\]\((<[^>]+>|[^()\s]+)(?:\s+["'][^)]*["'])?\)""", line):
                href = match[1].strip("<>")
                if re.match(r"^(?:[a-zA-Z][\w+.-]*:|//)", href):
                    continue
                raw, _, fragment = href.partition("#")
                path = unquote(raw.partition("?")[0])
                target = posixpath.normpath(posixpath.join(posixpath.dirname(name), path)) if path else name
                links.append((name, number, target, unquote(fragment)))
    findings = []
    for name, number, target, fragment in links:
        if target not in files and not any(path.startswith(target + "/") for path in files):
            findings.append(f"Missing local link in {name}:{number} -> {target}")
        elif fragment and target in anchors and fragment not in anchors[target]:
            findings.append(f"Missing heading in {name}:{number} -> {target}#{fragment}")
    return findings


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--history", action="store_true")
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[1]
    findings = structural_findings(root)
    staged = subprocess.run(["git", "ls-files", "--stage", "--", "gradlew", "scripts/*.sh"],
                            cwd=root, check=True, capture_output=True, text=True, encoding="utf-8")
    for line in staged.stdout.splitlines():
        metadata, name = line.split("\t", 1)
        if (root / name).exists() and metadata.split()[0] != "100755":
            findings.append(f"Tracked executable must use Git mode 100755: {name}")
    candidates = subprocess.run(["git", "ls-files", "-z", "--cached", "--others", "--exclude-standard"],
                                cwd=root, check=True, capture_output=True).stdout.split(b"\0")
    tracked = subprocess.run(["git", "ls-files", "-z", "--cached"], cwd=root, check=True, capture_output=True)
    files = {item.decode("utf-8") for item in tracked.stdout.split(b"\0") if item}
    documents = {}
    for raw_name in candidates:
        if not raw_name:
            continue
        path = root / raw_name.decode("utf-8")
        if path.is_symlink() or not path.is_file() or path.stat().st_size > 4 * 1024 * 1024:
            continue
        if path.suffix.lower() not in {".md", ".py", ".kt", ".kts", ".sh", ".ps1", ".yml", ".yaml", ".json", ".toml", ".properties", ".txt"}:
            continue
        text = path.read_text(encoding="utf-8", errors="replace")
        name = path.relative_to(root).as_posix()
        if path.suffix.lower() == ".md" and name in files:
            documents[name] = text
        if contains_personal_path(text):
            findings.append(f"Personal host path in public source: {path.relative_to(root).as_posix()}")
    findings.extend(markdown_findings(documents, {name for name in files if (root / name).is_file()}))
    for finding in findings:
        print(f"ERROR: {finding}", file=sys.stderr)
    if findings:
        return 1
    command = [sys.executable, str(root / "scripts/check_public_surface.py")]
    if args.history:
        command.append("--history")
    return subprocess.run(command, cwd=root, check=False).returncode


if __name__ == "__main__":
    raise SystemExit(main())
