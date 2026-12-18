from io import BytesIO
import json
from pathlib import Path, PurePosixPath
import tempfile
import tomllib
import unittest
from unittest.mock import patch
import zipfile

from scripts import prepare_desktop_runtime as runtime
from scripts.check_public_surface import is_digest_verified_runtime_path, packaged_runtime_digest_findings


class DesktopRuntimeTest(unittest.TestCase):
    def fixture(self, directory, platform="windows"):
        source = directory / "upstream.jar"
        with zipfile.ZipFile(source, "w", compression=zipfile.ZIP_DEFLATED) as archive:
            for name, data in {
                "ai/onnxruntime/OnnxTensor.class": b"API unchanged",
                "META-INF/maven/pom.xml": b"provenance",
                "ThirdPartyNotices.txt": b"attribution unchanged",
                "ai/onnxruntime/native/win-x64/onnxruntime.dll": b"windows unchanged",
                "ai/onnxruntime/native/win-x64/onnxruntime4j_jni.dll": b"windows JNI",
                "ai/onnxruntime/native/win-x64/onnxruntime_providers_shared.dll": b"windows providers",
                "ai/onnxruntime/native/linux-x64/libonnxruntime.so": b"other platform",
                "ai/onnxruntime/native/osx-aarch64/libonnxruntime.dylib": b"Mac unchanged",
                "ai/onnxruntime/native/osx-aarch64/libonnxruntime4j_jni.dylib": b"JNI unchanged",
                "ai/onnxruntime/native/osx-aarch64/libonnxruntime.dylib.dSYM/Contents/Resources/DWARF/libonnxruntime.dylib": b"debug",
            }.items(): archive.writestr(name, data)
        derived = directory / "sample.jar"
        entries = runtime.write_jar(source, platform, derived)
        pins = {"upstream": {"bytes": source.stat().st_size, "sha256": runtime.sha256(source.read_bytes())},
                platform: {"filename": "onnxruntime-test.jar", "bytes": derived.stat().st_size,
                            "sha256": runtime.sha256(derived.read_bytes()), "entryCount": len(entries),
                            "entriesSha256": runtime.entries_digest(entries)}}
        return source, pins

    def test_keeps_all_java_metadata_notice_and_target_native_bytes_and_is_reproducible(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary); source, pins = self.fixture(directory)
            output = directory / "derived.jar"; receipt = directory / "receipt.json"
            runtime.derive(source, output, receipt, pins, "windows")
            with zipfile.ZipFile(source) as upstream, zipfile.ZipFile(output) as derived:
                expected = {name for name in upstream.namelist() if not name.startswith(runtime.NATIVE) or "/win-x64/" in name}
                self.assertEqual(expected, set(derived.namelist()))
                for name in expected: self.assertEqual(upstream.read(name), derived.read(name))
            before = output.read_bytes()
            runtime.derive(source, output, receipt, pins, "windows")
            self.assertEqual(before, output.read_bytes())
            source.write_bytes(source.read_bytes() + b"changed")
            with self.assertRaisesRegex(ValueError, "upstream artifact"):
                runtime.derive(source, output, receipt, pins, "windows")
            self.assertEqual(before, output.read_bytes(), "Refusal preserves the prior valid output")

    def test_derivation_streams_each_entry_and_preserves_output_on_bad_manifest(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            source, pins = self.fixture(directory)
            output, receipt = directory / "derived.jar", directory / "receipt.json"
            with patch.object(Path, "read_bytes", side_effect=AssertionError("whole JAR read")), \
                    patch.object(zipfile.ZipFile, "read", side_effect=AssertionError("whole entry read")):
                runtime.derive(source, output, receipt, pins, "windows")
            existing = output.read_bytes(), receipt.read_bytes()
            pins["windows"]["entriesSha256"] = "0" * 64
            with self.assertRaisesRegex(ValueError, "entries changed"):
                runtime.derive(source, output, receipt, pins, "windows")
            self.assertEqual(existing, (output.read_bytes(), receipt.read_bytes()))

    def test_runtime_scanner_binds_bytes_and_entry_receipt_to_the_repository_pin(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary); source, pins = self.fixture(directory)
            output = directory / pins["windows"]["filename"]; receipt = directory / "receipt.json"
            runtime.derive(source, output, receipt, pins, "windows")
            root = directory / "repo"; (root / "config").mkdir(parents=True)
            (root / "config/desktop-onnxruntime.json").write_text(json.dumps(pins))
            entry = PurePosixPath("ChopLab/app/") / output.name
            with patch("scripts.check_public_surface.REPOSITORY_ROOT", root), zipfile.ZipFile(BytesIO(), "w") as archive:
                self.assertTrue(packaged_runtime_digest_findings(archive, entry, output.read_bytes(), output.stat().st_size, "fixture"))
                archive.writestr("ChopLab/app/onnxruntime-windows.json", receipt.read_bytes())
                self.assertEqual([], packaged_runtime_digest_findings(archive, entry, output.read_bytes(), output.stat().st_size, "fixture"))
                changed = output.read_bytes()[:-1] + b"!"
                self.assertTrue(packaged_runtime_digest_findings(archive, entry, changed, len(changed), "fixture"))
                self.assertTrue(packaged_runtime_digest_findings(archive, entry.with_name("onnxruntime-other.jar"), output.read_bytes(), output.stat().st_size, "fixture"))

    def test_pins_match_the_gradle_artifact_and_redistributed_license(self):
        pins = json.loads(runtime.PINS.read_bytes())
        catalog = tomllib.loads((runtime.ROOT / "gradle/libs.versions.toml").read_text(encoding="utf-8"))
        library = catalog["libraries"]["onnxruntime-desktop"]
        version = catalog["versions"][library["version"]["ref"]]
        upstream = pins["upstream"]
        self.assertEqual(f'{library["module"]}:{version}', upstream["coordinate"])
        filename = f"onnxruntime-{version}.jar"
        for target in ("windows", "mac"):
            self.assertEqual(filename, pins[target]["filename"])
        maven = f"https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime/{version}"
        self.assertEqual(f"{maven}/{filename}", upstream["url"])
        self.assertEqual(f"{maven}/onnxruntime-{version}-sources.jar", upstream["sourceUrl"])
        self.assertEqual(f"https://github.com/microsoft/onnxruntime/blob/v{version}/LICENSE", upstream["licenseUrl"])
        license_text = (runtime.ROOT / "licenses/onnxruntime-LICENSE.txt").read_bytes()
        self.assertEqual(runtime.sha256(license_text), upstream["licenseSha256"])

    def test_windows_requires_the_core_jni_and_provider_libraries_without_extras(self):
        for library in runtime.WINDOWS_LIBRARIES | {runtime.NATIVE + "win-x64/unexpected.dll"}:
            with self.subTest(changed=library), tempfile.TemporaryDirectory() as temporary:
                path = Path(temporary) / "bad.jar"
                with zipfile.ZipFile(path, "w") as archive:
                    for name in runtime.WINDOWS_LIBRARIES ^ {library}:
                        archive.writestr(name, b"fixture")
                with self.assertRaisesRegex(ValueError, "Windows native"):
                    with zipfile.ZipFile(path) as archive:
                        runtime.selected_entries(archive, "windows")

    def test_missing_target_and_duplicate_or_signed_entries_fail(self):
        with tempfile.TemporaryDirectory() as temporary:
            path = Path(temporary) / "bad.jar"
            with zipfile.ZipFile(path, "w") as archive: archive.writestr("test.class", b"fixture")
            with self.assertRaisesRegex(ValueError, "Windows native"):
                with zipfile.ZipFile(path) as archive:
                    runtime.selected_entries(archive, "windows")
            with zipfile.ZipFile(path, "w") as archive: archive.writestr("META-INF/SIGNER.SF", b"fixture")
            with self.assertRaisesRegex(ValueError, "Signed JAR"):
                with zipfile.ZipFile(path) as archive:
                    runtime.selected_entries(archive, "windows")

    def mac_fixture(self, root):
        source, pins = self.fixture(root, "mac")
        pin_file = root / "config/desktop-onnxruntime.json"
        pin_file.parent.mkdir()
        pin_file.write_text(json.dumps(pins))
        self.enterContext(patch.object(runtime, "PINS", pin_file))
        self.enterContext(patch("scripts.check_public_surface.REPOSITORY_ROOT", root))
        app = root / "ChopLab NEXT.app/Contents/app"
        app.mkdir(parents=True)
        jar = app / pins["mac"]["filename"]
        jar.write_bytes(source.read_bytes())
        (app / "skiko-awt-runtime-macos-arm64-0.156.1.jar").touch()
        return app, source, jar

    def test_mac_keeps_both_arm_libraries_and_unchanged_java_and_notices_but_no_dsyms(self):
        with tempfile.TemporaryDirectory() as temporary:
            app, source, jar = self.mac_fixture(Path(temporary))
            original = source.read_bytes()
            runtime.stage_mac_runtime(app)
            self.assertEqual(original, source.read_bytes())
            with zipfile.ZipFile(source) as upstream, zipfile.ZipFile(jar) as image:
                expected = {n for n in upstream.namelist() if not n.startswith(runtime.NATIVE)}
                expected.update(runtime.MAC_LIBRARIES)
                self.assertEqual(expected, set(image.namelist()))
                for name in expected:
                    self.assertEqual(upstream.read(name), image.read(name))
            self.assertEqual(5, runtime.verify_mac_runtime(app)["entryCount"])
            self.assertLess((app / "onnxruntime-mac.json").stat().st_size, 64 * 1024)
            (app / "onnxruntime-stale.jar").write_bytes(original)
            with self.assertRaisesRegex(ValueError, "does not match"):
                runtime.verify_mac_runtime(app)

    def test_mac_refuses_wrong_architecture_extra_jar_or_new_upstream_before_replacement(self):
        with tempfile.TemporaryDirectory() as temporary:
            app, source, jar = self.mac_fixture(Path(temporary))
            arm = next(app.glob("skiko-*.jar"))
            intel = arm.rename(app / arm.name.replace("arm64", "x64"))
            with self.assertRaisesRegex(ValueError, "Apple Silicon"):
                runtime.stage_mac_runtime(app)
            intel.rename(arm)
            extra = app / "onnxruntime-stale.jar"
            extra.touch()
            with self.assertRaisesRegex(ValueError, "one upstream"):
                runtime.stage_mac_runtime(app)
            extra.unlink()
            self.assertEqual(source.read_bytes(), jar.read_bytes())
            jar.write_bytes(b"new upstream")
            with self.assertRaisesRegex(ValueError, "upstream artifact"):
                runtime.stage_mac_runtime(app)
            self.assertEqual(b"new upstream", jar.read_bytes())
            self.assertFalse((app / "onnxruntime-mac.json").exists())

    def test_mac_next_zip_binds_bytes_and_receipt_to_repo_not_self_reported_digests(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            app, source, jar = self.mac_fixture(root)
            runtime.stage_mac_runtime(app)
            entry = PurePosixPath(jar.relative_to(root).as_posix())
            self.assertTrue(is_digest_verified_runtime_path(entry))
            self.assertFalse(is_digest_verified_runtime_path(PurePosixPath("ChopLab Preview.app/Contents/app") / jar.name))
            receipt = app / "onnxruntime-mac.json"
            raw = receipt.read_bytes()
            data = jar.read_bytes()
            def findings(record, content=data):
                with zipfile.ZipFile(BytesIO(), "w") as archive:
                    if record is not None:
                        archive.writestr(str(entry.parent / receipt.name), record)
                    return packaged_runtime_digest_findings(archive, entry, content, len(content), "fixture")
            self.assertEqual([], findings(raw))
            self.assertTrue(findings(None))
            self.assertTrue(findings(raw, source.read_bytes()))
            self.assertTrue(findings(raw, data[:-1] + b"!"))
            changed = json.loads(raw)
            changed["entries"][0]["sha256"] = "0" * 64
            receipt.write_text(json.dumps(changed))
            self.assertTrue(findings(receipt.read_bytes()))
            with self.assertRaisesRegex(ValueError, "receipt"):
                runtime.verify_mac_runtime(app)
            receipt.unlink()
            with self.assertRaisesRegex(ValueError, "receipt"):
                runtime.verify_mac_runtime(app)

    def test_mac_needs_both_native_libraries_even_when_a_debug_copy_is_present(self):
        for missing in runtime.MAC_LIBRARIES:
            with self.subTest(missing=missing), tempfile.TemporaryDirectory() as temporary:
                path = Path(temporary) / "incomplete.jar"
                with zipfile.ZipFile(path, "w") as archive:
                    for name in runtime.MAC_LIBRARIES - {missing}:
                        archive.writestr(name, b"fixture")
                    archive.writestr(missing + ".dSYM/Contents/Resources/DWARF/" + Path(missing).name, b"debug")
                with self.assertRaisesRegex(ValueError, "Mac native"):
                    with zipfile.ZipFile(path) as archive:
                        runtime.selected_entries(archive, "mac")
