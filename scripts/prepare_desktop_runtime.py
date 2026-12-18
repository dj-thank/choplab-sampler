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
WINDOWS_LIBRARIES = frozenset({
    NATIVE + "win-x64/onnxruntime.dll",
    NATIVE + "win-x64/onnxruntime4j_jni.dll",
    NATIVE + "win-x64/onnxruntime_providers_shared.dll",
})
MAC_LIBRARIES = frozenset({
    NATIVE + "osx-aarch64/libonnxruntime.dylib",
    NATIVE + "osx-aarch64/libonnxruntime4j_jni.dylib",
})


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def file_sha256(path):
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def selected_entries(archive, platform):
    if platform not in ("windows", "mac"):
        raise ValueError("Unsupported desktop runtime platform")
    names = archive.namelist()
    if len(names) != len(set(names)):
        raise ValueError("Duplicate runtime entry")
    selected = []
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
        selected.append(name)
    if platform == "mac" and not MAC_LIBRARIES.issubset(selected):
        raise ValueError("Mac native runtime is missing")
    if platform == "windows" and {name for name in selected if name.startswith(NATIVE)} != WINDOWS_LIBRARIES:
        raise ValueError("Windows native runtime libraries are missing or unexpected")
    if "ai/onnxruntime/OnnxTensor.class" not in selected or "ThirdPartyNotices.txt" not in selected:
        raise ValueError("Runtime API or notices are missing")
    return selected


def entries_digest(entries):
    return sha256(json.dumps(entries, sort_keys=True, separators=(",", ":")).encode("utf-8"))


def write_jar(source, platform, output):
    """Hash each entry while copying it. Never materialize a native library or a full JAR in memory."""
    entries = []
    with zipfile.ZipFile(source) as upstream, zipfile.ZipFile(output, "w", compression=zipfile.ZIP_STORED) as archive:
        for name in selected_entries(upstream, platform):
            info = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            info.create_system = 3
            info.external_attr = 0o100644 << 16
            digest = hashlib.sha256()
            with upstream.open(name) as reader, archive.open(info, "w") as writer:
                while chunk := reader.read(256 * 1024):
                    digest.update(chunk)
                    writer.write(chunk)
            entries.append({"name": name, "bytes": info.file_size, "sha256": digest.hexdigest()})
    return entries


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
    if source.stat().st_size != upstream["bytes"] or file_sha256(source) != upstream["sha256"]:
        raise ValueError("ORT upstream artifact does not match its reviewed pin")
    expected = pins[platform]
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="ort-derive-", dir=output.parent) as temporary:
        candidate = Path(temporary) / output.name
        entries = write_jar(source, platform, candidate)
        if len(entries) != expected["entryCount"] or entries_digest(entries) != expected["entriesSha256"]:
            raise ValueError("Derived runtime entries changed")
        if candidate.stat().st_size != expected["bytes"] or file_sha256(candidate) != expected["sha256"]:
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
            or file_sha256(jar) != expected["sha256"]):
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
