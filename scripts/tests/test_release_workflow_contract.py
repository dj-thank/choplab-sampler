import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]
WORKFLOW = (ROOT / ".github" / "workflows" / "release.yml").read_text(encoding="utf-8")
DESKTOP_WORKFLOW = (ROOT / ".github" / "workflows" / "ci.yml").read_text(encoding="utf-8")


def job_body(name: str, next_name: str) -> str:
    start = WORKFLOW.index(f"  {name}:")
    end = WORKFLOW.index(f"  {next_name}:", start)
    return WORKFLOW[start:end]


class ReleaseWorkflowContractTest(unittest.TestCase):
    def test_dispatch_even_on_a_tag_is_verification_only(self):
        metadata = job_body("metadata", "build-android")
        self.assertEqual(2, metadata.count('if [[ "$GITHUB_EVENT_NAME" == push && "$GITHUB_REF" == refs/tags/v* ]]; then'))
        self.assertLess(metadata.index('"$GITHUB_REPOSITORY" != "$expected"'), metadata.index("is_tag_release=true"))
        self.assertIn("from scripts.prepare_source_notices import REPOSITORY", metadata)
        publish = WORKFLOW.split("  publish-release:", 1)[1]
        self.assertIn("if: github.event_name == 'push' && startsWith(github.ref, 'refs/tags/v') && "
                      "needs.metadata.outputs.is_tag_release == 'true'", publish)

    def test_android_signing_is_isolated_and_unsigned_candidates_are_labelled(self):
        policy = DESKTOP_WORKFLOW.split("id: preview_signing", 1)[1].split("shell: bash", 1)[0]
        self.assertIn("github.ref == 'refs/heads/main'", policy)
        self.assertIn("github.event_name != 'pull_request'", policy)
        self.assertIn("--require-signed", DESKTOP_WORKFLOW)
        self.assertIn("variant=unsigned", DESKTOP_WORKFLOW)
        self.assertIn("steps.preview_verify.outputs.variant", DESKTOP_WORKFLOW)

    def test_source_notice_sidecar_is_required_scanned_and_in_both_exact_allowlists(self):
        publish = WORKFLOW.split("  publish-release:", 1)[1]
        self.assertIn("scripts/prepare_source_notices.py --platform all --require-committed", publish)
        self.assertEqual(2, publish.count('            "ChopLab-${RELEASE_TAG}-source-notices.zip"\n'))
        self.assertEqual(2, publish.count('            "ChopLab-${RELEASE_TAG}-source-notices.zip.sha256"\n'))
        self.assertIn('--archive "dist/ChopLab-${RELEASE_TAG}-source-notices.zip"', publish)
        self.assertLess(publish.index("scripts/prepare_source_notices.py"), publish.index("Scan final public archives"))
        self.assertLess(publish.index("scripts/write_release_manifest.py"), publish.index("- name: Attest build provenance"))

    def test_packaged_graphics_runtime_is_bound_to_the_inventory_before_publication(self):
        android = job_body("build-android", "build-windows")
        self.assertIn("--require-windows-skiko", android)
        self.assertIn("--require-windows-skiko", DESKTOP_WORKFLOW)
        self.assertIn(":desktop:cyclonedxDirectBom", DESKTOP_WORKFLOW)
        self.assertIn("--windows-zip $zip --installed-libs desktop/build/install/desktop/lib", DESKTOP_WORKFLOW)
        publish = WORKFLOW.split("  publish-release:", 1)[1]
        check = publish.index('--windows-zip "dist/ChopLab-${RELEASE_TAG}-windows-app-image.zip"')
        self.assertLess(publish.index('--sbom "dist/ChopLab-${RELEASE_TAG}-sbom.cdx.json"'), check)
        self.assertLess(check, publish.index("- name: Attest build provenance"))

    def test_android_release_runs_shared_host_contract(self) -> None:
        android = job_body("build-android", "build-windows")

        self.assertIn(":shared:testAndroidHostTest", android)
        self.assertLess(
            android.index(":shared:testAndroidHostTest"),
            android.index(":app:assembleRelease"),
        )

    def test_windows_release_runs_shared_desktop_contract(self) -> None:
        windows = job_body("build-windows", "publish-release")

        self.assertIn(":shared:desktopTest", windows)
        self.assertLess(
            windows.index(":shared:desktopTest"),
            windows.index(":desktop:packageWindows"),
        )

    def test_windows_release_runs_h13_input_contract(self) -> None:
        windows = job_body("build-windows", "publish-release")

        self.assertIn(":desktop:desktopLongPressUiTest", windows)
        self.assertLess(
            windows.index(":desktop:desktopLongPressUiTest"),
            windows.index(":desktop:packageWindows"),
        )

    def test_desktop_pr_workflow_runs_h13_input_contract(self) -> None:
        self.assertIn(":desktop:desktopLongPressUiTest", DESKTOP_WORKFLOW)
        self.assertLess(
            DESKTOP_WORKFLOW.index(":desktop:desktopLongPressUiTest"),
            DESKTOP_WORKFLOW.index(":desktop:packageWindows"),
        )


if __name__ == "__main__":
    unittest.main()
