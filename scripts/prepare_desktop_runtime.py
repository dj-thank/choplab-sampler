"""Derive a single-platform ONNX Runtime JAR from the pinned Maven artifact.

Keep every Java class, resource, notice and required native library byte for byte.
ZIP_STORED and fixed metadata keep the JAR reproducible across Python/zlib versions.
The outer distribution ZIP performs compression.
"""
import argparse
import hashlib
import json
from pathlib import Path
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
PINS = ROOT / "config/desktop-onnxruntime.json"
NATIVE = "ai/onnxruntime/native/"
MAC_LIBRARIES = frozenset({
    NATIVE + "osx-aarch64/libonnxruntime.dylib",
    NATIVE + "osx-aarch64/libonnxruntime4j_jni.dylib",
})


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def selected_entries(source, platform):
    if platform not in ("windows", "mac"):
        raise ValueError("Unsupported desktop runtime platform")
    rows = []
    with zipfile.ZipFile(source) as archive:
        names = archive.namelist()
        if len(names) != len(set(names)):
            raise ValueError("Duplicate runtime entry")
        for name in sorted(names):
            if name.endswith("/"):
                continue
            if name.startswith("/") or ".." in Path(name).parts or "\\" in name:
                raise ValueError("Unsafe runtime entry")
            if name.upper().endswith((".SF", ".RSA", ".DSA", ".EC")):
                raise ValueError("Signed JAR needs a separately reviewed derivation")
            if name.startswith(NATIVE):
                # The macOS subtree also contains dSYM bundles with similarly named files.
                if platform == "mac" and name not in MAC_LIBRARIES:
                    continue
                if platform == "windows" and not name.startswith(NATIVE + "win-x64/"):
                    continue
            data = archive.read(name)
            rows.append((name, data))
    if platform == "mac" and not MAC_LIBRARIES.issubset(name for name, _ in rows):
        raise ValueError("Mac native runtime is missing")
    if platform == "windows" and not any(name.startswith(NATIVE + "win-x64/") for name, _ in rows):
        raise ValueError("Windows native runtime is missing")
    if not any(name.endswith("OnnxTensor.class") for name, _ in rows) or not any(name == "ThirdPartyNotices.txt" for name, _ in rows):
        raise ValueError("Runtime API or notices are missing")
    return rows


def entry_manifest(rows):
    return [{"name": name, "bytes": len(data), "sha256": sha256(data)} for name, data in rows]


def entries_digest(entries):
    return sha256(json.dumps(entries, sort_keys=True, separators=(",", ":")).encode("utf-8"))


def write_jar(rows, output):
    with zipfile.ZipFile(output, "w", compression=zipfile.ZIP_STORED) as archive:
        for name, data in rows:
            info = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            info.create_system = 3
            info.external_attr = 0o100644 << 16
            archive.writestr(info, data)


def verify_receipt(raw, pins, platform):
    record = json.loads(raw)
    expected = pins[platform]
    if not isinstance(record, dict) or set(record) != {"schemaVersion", "upstream", "derived", "entries"}:
        raise ValueError("Invalid runtime derivation receipt")
    entries = record["entries"]
    if (type(record["schemaVersion"]) is not int or record["schemaVersion"] != 1 or record["upstream"] != pins["upstream"]
            or record["derived"] != expected or not isinstance(entries, list)
            or len(entries) != expected["entryCount"] or entries_digest(entries) != expected["entriesSha256"]):
        raise ValueError("Different runtime derivation receipt")


def derive(source, output, receipt, pins, platform):
    source, output, receipt = map(Path, (source, output, receipt))
    if source.resolve() in (output.resolve(), receipt.resolve()) or output.resolve() == receipt.resolve():
        raise ValueError("Upstream, derived JAR and receipt must be distinct")
    upstream = pins["upstream"]
    if source.stat().st_size != upstream["bytes"] or sha256(source.read_bytes()) != upstream["sha256"]:
        raise ValueError("ORT upstream artifact does not match its reviewed pin")
    rows = selected_entries(source, platform)
    entries = entry_manifest(rows)
    expected = pins[platform]
    if len(entries) != expected["entryCount"] or entries_digest(entries) != expected["entriesSha256"]:
        raise ValueError("Derived runtime entries changed")
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="ort-derive-", dir=output.parent) as temporary:
        candidate = Path(temporary) / output.name
        write_jar(rows, candidate)
        if candidate.stat().st_size != expected["bytes"] or sha256(candidate.read_bytes()) != expected["sha256"]:
            raise ValueError("Derived runtime bytes changed")
        candidate.replace(output)
    receipt.parent.mkdir(parents=True, exist_ok=True)
    receipt.write_text(json.dumps({"schemaVersion": 1, "upstream": upstream, "derived": expected,
                                   "entries": entries}, indent=2) + "\n", encoding="utf-8")


def verify_mac_runtime(application):
    """Check the installed copy as well as the image before signing."""
    pins = json.loads(PINS.read_text(encoding="utf-8"))
    expected = pins["mac"]
    jar = application / expected["filename"]
    receipt = application / "onnxruntime-mac.json"
    if (list(application.glob("onnxruntime-*.jar")) != [jar] or jar.is_symlink()
            or not jar.is_file() or jar.stat().st_size != expected["bytes"]
            or sha256(jar.read_bytes()) != expected["sha256"]):
        raise ValueError("Installed Mac ONNX Runtime does not match its pin")
    if receipt.is_symlink() or not receipt.is_file() or receipt.stat().st_size > 64 * 1024:
        raise ValueError("Missing or invalid Mac runtime derivation receipt")
    verify_receipt(receipt.read_bytes(), pins, "mac")
    return expected


def stage_mac_runtime(application):
    """Replace only jpackage's temporary copy. Leave installDist and the Gradle cache intact."""
    pins = json.loads(PINS.read_text(encoding="utf-8"))
    jar = application / pins["mac"]["filename"]
    receipt = application / "onnxruntime-mac.json"
    graphics = list(application.glob("skiko-awt-runtime-*.jar"))
    if (len(graphics) != 1 or graphics[0].is_symlink() or not graphics[0].is_file()
            or not graphics[0].name.startswith("skiko-awt-runtime-macos-arm64-")):
        raise ValueError("Mac NEXT requires the Apple Silicon graphics runtime")
    if (list(application.glob("onnxruntime-*.jar")) != [jar] or jar.is_symlink() or not jar.is_file()
            or receipt.exists() or receipt.is_symlink()):
        raise ValueError("Expected one upstream ONNX Runtime in the fresh Mac image")
    with tempfile.TemporaryDirectory(prefix="ort-mac-", dir=application) as temp:
        output = Path(temp) / jar.name
        record = Path(temp) / receipt.name
        derive(jar, output, record, pins, "mac")
        output.replace(jar)
        record.replace(receipt)
    verify_mac_runtime(application)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--platform", choices=("windows", "mac"), required=True)
    parser.add_argument("--input", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--receipt", type=Path, required=True)
    args = parser.parse_args()
    pins = json.loads(PINS.read_text(encoding="utf-8"))
    derive(args.input, args.output, args.receipt, pins, args.platform)
    pin = pins[args.platform]
    print(f"{pin['target']} ONNX Runtime verified: {pin['bytes']} bytes, {pin['entryCount']} unchanged entries")


if __name__ == "__main__":
    main()
