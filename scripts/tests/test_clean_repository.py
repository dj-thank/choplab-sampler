"""Test a history-free export against a local fixture, without GitHub credentials or network."""
import hashlib
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from scripts import export_clean_repository as clean


class CleanRepositoryTest(unittest.TestCase):
    def test_target_must_not_redirect_to_the_existing_repository_or_another_owner(self):
        for name in (clean.SOURCE, clean.SOURCE.upper(), "another/choplab", "dj-thank/../old",
                     "dj-thank/choplab.git", "dj-thank/choplab\n", "dj-thank/new' || true"):
            with self.subTest(name=name), self.assertRaises(ValueError):
                clean.check_target(name)
        self.assertEqual("dj-thank/new-name", clean.check_target("dj-thank/new-name"))

    def test_missing_reference_fails_before_creating_an_ambiguous_export(self):
        with self.assertRaises(ValueError):
            clean.migrate("README.md", b"no destination here", clean.TARGET)
        with self.assertRaises(ValueError):
            clean.migrate(".github/workflows/ci.yml", clean.SOURCE.encode(), clean.TARGET)

    def test_history_dirty_files_and_old_tags_stay_out_and_executable_modes_survive(self):
        with tempfile.TemporaryDirectory() as folder:
            parent = Path(folder)
            root = parent / "old repo"
            root.mkdir()
            def git(*args):
                return clean.git(root, *args)

            git("init", "--quiet", "--initial-branch=main")
            git("config", "user.name", "Export fixture")
            git("config", "user.email", "fixture@example.invalid")
            git("config", "commit.gpgsign", "false")
            git("config", "tag.gpgsign", "false")
            git("config", "core.autocrlf", "false")
            git("config", "core.filemode", "false")
            (root / "old").write_text("previous data")
            git("add", ".")
            git("commit", "-qm", "Earlier history")
            git("tag", "historical")
            (root / "old").unlink()
            for name in clean.OMIT | clean.REWRITE.keys() | {"LICENSE", "NOTICE.md", "gradlew", "gradle/wrapper/gradle-wrapper.jar"}:
                path = root / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes((clean.ROOT / name).read_bytes())
            (root / "unchanged.txt").write_bytes(b"committed\n")
            git("add", "-Af", ".")
            git("update-index", "--chmod=+x", "gradlew")
            git("commit", "-qm", "Export fixture")
            (root / "unchanged.txt").write_bytes(b"dirty")
            (root / "local.txt").write_bytes(b"local")
            before = git("status", "--porcelain")
            target = "dj-thank/example"
            out = parent / "distribution"
            record = clean.export(root, out, target)
            again = clean.export(root, parent / "repeat", target)
            self.assertEqual(record, again)
            self.assertEqual(before, git("status", "--porcelain"))
            self.assertEqual(git("tag").strip(), b"historical")
            self.assertEqual(b"dirty", (root / "unchanged.txt").read_bytes())
            clone = parent / "new repo"
            clean.git(parent, "clone", "-q", str(out / "ChopLab.bundle"), str(clone))
            self.assertEqual(b"committed\n", (clone / "unchanged.txt").read_bytes())
            self.assertFalse((clone / "local.txt").exists())
            self.assertFalse((clone / "old").exists())
            self.assertEqual(b"", clean.git(clone, "tag"))
            self.assertEqual([record["commit"].encode()], clean.git(clone, "rev-list", "--parents", "--all").splitlines())
            self.assertEqual("100755", clean.entries(clone, "HEAD")["gradlew"][0])
            for name in clean.OMIT:
                self.assertFalse((clone / name).exists())
            for name in clean.REWRITE:
                self.assertIn(target, (clone / name).read_text(encoding="utf-8"))
            self.assertIn("vars.CHOPLAB_PREVIEW_SIGNING_ENABLED == 'true'",
                          (clone / ".github/workflows/ci.yml").read_text(encoding="utf-8"))
            for line in (out / "SHA256SUMS").read_text().splitlines():
                digest, name = line.split("  ", 1)
                self.assertEqual(digest, hashlib.sha256((out / name).read_bytes()).hexdigest())
            with self.assertRaises(FileExistsError):
                clean.export(root, out)
            with patch.dict(os.environ, {"GIT_INDEX_FILE": str(root / "custom")}):
                with self.assertRaises(ValueError):
                    clean.export(root, parent / "external-index")
            self.assertFalse((root / "custom").exists())


if __name__ == "__main__":
    unittest.main()
