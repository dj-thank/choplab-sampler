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

    def add_components(self, payload: dict, *components: dict) -> None:
        refs = [f"dep-{index}" for index in range(len(components))]
        payload["components"] = [{**item, "bom-ref": ref} for item, ref in zip(components, refs)]
        payload["dependencies"] = [{"ref": "root", "dependsOn": refs}, *({"ref": ref} for ref in refs)]

    def valid_payload(self) -> dict:
        payload = {
            "bomFormat": "CycloneDX",
            "specVersion": "1.6",
            "metadata": {
                "component": {
                    "group": "com.choplab",
                    "name": "ChopLab",
                    "bom-ref": "root",
                    "version": "0.17.0",
                }
            },
        }
        self.add_components(payload, {"name": "kotlin-stdlib", "version": "2.4.10"})
        return payload

    def test_accepts_release_bound_dependency_graph(self) -> None:
        result = verify_sbom(
            self.write_sbom(self.valid_payload()),
            expected_group="com.choplab",
            expected_name="ChopLab",
            expected_version="0.17.0",
        )

        self.assertEqual(1, result["component_count"])
        self.assertEqual(2, result["dependency_count"])

    def test_rejects_invalid_metadata(self) -> None:
        for metadata in (None, [], {"component": "ChopLab"}):
            payload = self.valid_payload()
            payload["metadata"] = metadata
            with self.subTest(metadata=metadata), self.assertRaisesRegex(ValueError, "metadata.component"):
                verify_sbom(self.write_sbom(payload), expected_group="com.choplab",
                            expected_name="ChopLab", expected_version="0.17.0")

    def test_graph_rejects_incomplete_duplicate_and_orphaned_dependencies(self) -> None:
        entry = {"ref": "root", "dependsOn": ["dep-0"]}
        leaf = {"ref": "dep-0"}
        for dependencies in (
            [entry],
            [entry, leaf, leaf],
            [entry, {"ref": "unknown"}],
            [dict(entry, dependsOn=["missing"]), leaf],
            [dict(entry, dependsOn=["dep-0"] * 2), leaf],
            [dict(entry, dependsOn="dep-0"), leaf],
            [dict(entry, dependsOn=[{}]), leaf],
            [{"ref": "root"}, leaf],
        ):
            with self.subTest(dependencies=dependencies), self.assertRaises(ValueError):
                payload = self.valid_payload()
                payload["dependencies"] = dependencies
                verify_sbom(self.write_sbom(payload), expected_group="com.choplab",
                            expected_name="ChopLab", expected_version="0.17.0")

    def test_graph_requires_unique_nonempty_component_refs_and_allows_cycles(self) -> None:
        payload = self.valid_payload()
        payload["dependencies"][1]["dependsOn"] = ["root"]
        verify_sbom(self.write_sbom(payload), expected_group="com.choplab",
                    expected_name="ChopLab", expected_version="0.17.0")
        for ref in (None, " ", [], "root"):
            payload["components"][0]["bom-ref"] = ref
            with self.subTest(ref=ref), self.assertRaisesRegex(ValueError, "bom-ref"):
                verify_sbom(self.write_sbom(payload), expected_group="com.choplab",
                            expected_name="ChopLab", expected_version="0.17.0")

    def windows_component(self) -> dict:
        return {
            "group": "org.jetbrains.skiko",
            "name": "skiko-awt-runtime-windows-x64",
            "version": "0.156.1",
            "hashes": [{"alg": "SHA-256", "content": hashlib.sha256(b"graphics").hexdigest()}],
        }

    def test_windows_requires_one_version_and_digest_even_for_the_linux_inventory(self) -> None:
        win = self.windows_component()
        for components in ([], [win, win], [win, dict(win, version="0.144.6")],
                           [dict(win, name="skiko-awt-runtime-linux-x64")],
                           [dict(win, group="different")], [dict(win, version="")],
                           [dict(win, hashes=[])], [dict(win, hashes=win["hashes"] * 2)],
                           [dict(win, hashes=[{"alg": "SHA-256", "content": "a" * 63}])]):
            with self.subTest(components=components), self.assertRaises(ValueError):
                verify_windows_runtime(components, None)
        payload = self.valid_payload()
        with self.assertRaisesRegex(ValueError, "Windows Skiko"):
            verify_sbom(self.write_sbom(payload), expected_group="com.choplab", expected_name="ChopLab",
                        expected_version="0.17.0", require_windows_skiko=True)

    def test_only_packaged_dependencies_can_satisfy_the_desktop_inventory(self) -> None:
        win = self.windows_component()
        linux = dict(win, name="skiko-awt-runtime-linux-x64")
        payload = self.valid_payload()
        payload["metadata"]["component"]["name"] = "desktop"
        core = {"group": "com.choplab", "name": "core", "version": "0.17.0",
                "purl": "pkg:maven/com.choplab/core@0.17.0?project_path=%3Acore"}
        with tempfile.TemporaryDirectory() as directory:
            libs = Path(directory)
            (libs / "core-desktop-0.17.0.jar").write_bytes(b"built from source")
            native = libs / "skiko-awt-runtime-linux-x64-0.156.1.jar"
            native.write_bytes(b"graphics")

            def check(*components):
                self.add_components(payload, win, linux, *components)
                return verify_sbom(self.write_sbom(payload), expected_group="com.choplab",
                                   expected_name="desktop", expected_version="0.17.0", installed_libs=libs)

            self.assertEqual(check(core)["installed_count"], 1)
            with self.assertRaisesRegex(ValueError, "only the installed"):
                check(core, dict(linux, version="0.144.6"))
            with self.assertRaisesRegex(ValueError, "core-desktop"):
                check(dict(core, purl="pkg:maven/com.choplab/core@0.17.0"))
            jar = libs / "library-desktop.jar"
            external = {"name": "components-resources", "hashes": [
                {"alg": "SHA-256", "content": hashlib.sha256(b"resources").hexdigest()}]}
            with self.assertRaisesRegex(ValueError, "Missing installed libraries"):
                check(core, external)
            jar.write_bytes(b"resources")
            self.assertEqual(check(core, external)["installed_count"], 2)
            duplicate = libs / "other.jar"
            duplicate.write_bytes(jar.read_bytes())
            with self.assertRaisesRegex(ValueError, "duplicate"):
                check(core, external)
            duplicate.unlink()
            jar.unlink()
            with self.assertRaisesRegex(ValueError, "installed project jar"):
                check(core, dict(core, name="ui", purl="pkg:maven/com.choplab/ui@0.17.0?project_path=%3Aui"))
            with self.assertRaisesRegex(ValueError, "one SHA-256"):
                check(core, dict(external, purl="pkg:maven/example/components-resources@1?type=jar", hashes=[]))
            extra = libs / "loose.jar"
            extra.write_bytes(b"unlisted")
            with self.assertRaisesRegex(ValueError, "loose.jar"):
                check(core)
            extra.unlink()
            native.write_bytes(b"modified")
            with self.assertRaisesRegex(ValueError, "SHA-256"):
                check(core)
            native.unlink()
            with self.assertRaisesRegex(ValueError, "one installed"):
                check(core)

    def test_checks_packaged_windows_runtime_against_the_sbom_without_extracting(self) -> None:
        name = "skiko-awt-runtime-windows-x64-0.156.1.jar"
        target = f"ChopLab/app/{name}"
        win = self.windows_component()
        payload = self.valid_payload()
        self.add_components(payload, dict(win, name="skiko-awt-runtime-linux-x64"), win)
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
