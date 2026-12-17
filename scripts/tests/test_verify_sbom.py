from __future__ import annotations

import hashlib
import json
import tempfile
import unittest
import zipfile
from pathlib import Path

from scripts.verify_sbom import verify_sbom, verify_windows_runtime


class VerifySbomTest(unittest.TestCase):
    def write_sbom(self, payload: dict[str, object]) -> Path:
        handle = tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", delete=False)
        with handle:
            json.dump(payload, handle)
        path = Path(handle.name)
        self.addCleanup(path.unlink)
        return path

    def valid_payload(self) -> dict[str, object]:
        return {
            "bomFormat": "CycloneDX",
            "specVersion": "1.6",
            "metadata": {
                "component": {
                    "group": "com.choplab",
                    "name": "ChopLab",
                    "version": "0.17.0",
                }
            },
            "components": [{"name": "kotlin-stdlib", "version": "2.4.10"}],
            "dependencies": [{"ref": "pkg:maven/com.choplab/ChopLab@0.17.0"}],
        }

    def test_accepts_release_bound_dependency_graph(self) -> None:
        result = verify_sbom(
            self.write_sbom(self.valid_payload()),
            expected_group="com.choplab",
            expected_name="ChopLab",
            expected_version="0.17.0",
        )

        self.assertEqual(1, result["component_count"])
        self.assertEqual(1, result["dependency_count"])

    def windows_component(self) -> dict:
        return {
            "group": "org.jetbrains.skiko",
            "name": "skiko-awt-runtime-windows-x64",
            "version": "0.156.1",
            "hashes": [{"alg": "SHA-256", "content": hashlib.sha256(b"graphics").hexdigest()}],
        }

    def test_windows_requires_one_version_and_digest_even_for_the_linux_inventory(self) -> None:
        win = self.windows_component()
        for components in ([], [win, win], [dict(win, name="skiko-awt-runtime-linux-x64")],
                           [dict(win, group="different")], [dict(win, version="")],
                           [dict(win, hashes=[])], [dict(win, hashes=win["hashes"] * 2)],
                           [dict(win, hashes=[{"alg": "SHA-256", "content": "a" * 63}])]):
            with self.subTest(components=components), self.assertRaises(ValueError):
                verify_windows_runtime(components, None)
        payload = self.valid_payload()
        with self.assertRaisesRegex(ValueError, "Windows Skiko"):
            verify_sbom(self.write_sbom(payload), expected_group="com.choplab", expected_name="ChopLab",
                        expected_version="0.17.0", require_windows_skiko=True)

    def test_checks_packaged_windows_runtime_against_the_sbom_without_extracting(self) -> None:
        name = "skiko-awt-runtime-windows-x64-0.156.1.jar"
        target = f"ChopLab/app/{name}"
        win = self.windows_component()
        payload = self.valid_payload()
        payload["components"] = [dict(win, name="skiko-awt-runtime-linux-x64"), win]
        sbom = self.write_sbom(payload)
        with tempfile.TemporaryDirectory() as temporary:
            package = Path(temporary) / "app.zip"

            def verify(*entries):
                with zipfile.ZipFile(package, "w", zipfile.ZIP_DEFLATED) as output:
                    output.writestr("ChopLab/app/desktop.jar", b"other")
                    for path, content in entries:
                        output.writestr(path, content)
                return verify_sbom(sbom, expected_group="com.choplab", expected_name="ChopLab",
                                   expected_version="0.17.0", windows_zip=package)

            self.assertEqual(verify((target, b"graphics"))["windows_jar"], name)
            self.assertEqual(verify((target.replace("/", "\\"), b"graphics"))["windows_sha256"],
                             win["hashes"][0]["content"])
            for entries in ([], [(target, b"modified")], [(name, b"graphics")],
                            [(target.replace("0.156.1", "0.155.1"), b"graphics")],
                            [(target, b"graphics"), (target.replace("windows", "linux"), b"graphics")],
                            [(target, b"graphics"), (target.upper(), b"graphics")]):
                with self.subTest(entries=entries), self.assertRaises(ValueError):
                    verify(*entries)

    def test_rejects_unspecified_release_identity(self) -> None:
        payload = self.valid_payload()
        payload["metadata"] = {
            "component": {"group": "", "name": "ChopLab", "version": "unspecified"}
        }

        with self.assertRaisesRegex(ValueError, "component.group mismatch"):
            verify_sbom(
                self.write_sbom(payload),
                expected_group="com.choplab",
                expected_name="ChopLab",
                expected_version="0.17.0",
            )

    def test_rejects_empty_component_or_dependency_sets(self) -> None:
        payload = self.valid_payload()
        payload["components"] = []
        with self.assertRaisesRegex(ValueError, "resolved component"):
            verify_sbom(
                self.write_sbom(payload),
                expected_group="com.choplab",
                expected_name="ChopLab",
                expected_version="0.17.0",
            )

        payload = self.valid_payload()
        payload["dependencies"] = []
        with self.assertRaisesRegex(ValueError, "dependency graph"):
            verify_sbom(
                self.write_sbom(payload),
                expected_group="com.choplab",
                expected_name="ChopLab",
                expected_version="0.17.0",
            )
