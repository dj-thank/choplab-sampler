"""Test a history-free export against a local fixture, without GitHub credentials or network."""
import hashlib
import json
import os
import shutil
import subprocess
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

    def test_export_advances_the_build_floor_and_preserves_unrelated_properties(self):
        source = (b"choplabVersion=1.2.0\r\nchoplabBuildNumber=48\r\n"
                  b"choplabPreviousVersion=1.1.0\r\nchoplabPreviousBuildNumber=47\r\n"
                  b"org.gradle.workers.max=1\r\n")
        updated, build = clean.next_build(source)
        self.assertEqual(49, build)
        self.assertIn(b"choplabPreviousVersion=1.2.0\r\nchoplabPreviousBuildNumber=48\r\n", updated)
        self.assertIn(b"choplabBuildNumber=49\r\n", updated)
        self.assertTrue(updated.endswith(b"org.gradle.workers.max=1\r\n"))
        for invalid in (source + b"choplabBuildNumber=51\n", source.replace(b"=48", b"=47"),
                        source.replace(b"=48", b"=2100000000"), source.replace(b"1.2.0", b"1.0.0")):
            with self.assertRaises(ValueError):
                clean.next_build(invalid)

    def test_missing_reference_fails_before_creating_an_ambiguous_export(self):
        with self.assertRaises(ValueError):
            clean.migrate("README.md", b"no destination here", clean.TARGET)
        with self.assertRaises(ValueError):
            clean.migrate(".github/workflows/ci.yml", clean.SOURCE.encode(), clean.TARGET)
        with self.assertRaises(ValueError):
            clean.migrate("README.md", (clean.SOURCE + "\n").encode() * 3, clean.TARGET)

    @unittest.skipUnless(os.name == "posix", "Mac setup uses bash")
    def test_private_setup_fails_closed_and_can_resume_without_a_second_create_or_push(self):
        with tempfile.TemporaryDirectory() as folder:
            parent = Path(folder).resolve()
            repo = parent / "source"
            out = parent / "distribution"
            remote = parent / "remote.git"
            commands = parent / "commands"
            repo.mkdir()
            commands.mkdir()
            clean.git(repo, "init", "--quiet", "--initial-branch=main")
            for name in clean.OMIT | clean.REWRITE.keys() | {"gradle.properties", "LICENSE", "NOTICE.md", "gradlew", "gradle/wrapper/gradle-wrapper.jar"}:
                path = repo / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes((clean.ROOT / name).read_bytes())
            clean.git(repo, "add", "-Af", ".")
            clean.git(repo, "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
                      "-c", "commit.gpgsign=false", "commit", "-qm", "Fixture")
            record = clean.export(repo, out, "dj-thank/example")
            clean.git(parent, "init", "-q", "--bare", "--initial-branch=main", str(remote))
            # No credentials or network. Only the remote transport is redirected to a local bare Git repository.
            def stub(name, code):
                path = commands / name
                path.write_text("#!/usr/bin/env python3\n" + code, encoding="utf-8")
                path.chmod(0o755)

            stub("git", r"""
import os, sys
from pathlib import Path
args = sys.argv[1:]
if "push" in args or "ls-remote" in args or "fetch" in args:
    if "push" in args:
        assert args[args.index("push"):] == ["push", "--no-follow-tags", "--set-upstream", "origin", "refs/heads/main:refs/heads/main"]
        with Path("pushes").open("a") as log:
            print("push", file=log)
        if os.environ.get("FAIL_PUSH"):
            raise SystemExit(1)
    args[:0] = ["-c", "url." + os.environ["OFFLINE_REMOTE"] + ".insteadOf=https://github.com/dj-thank/example.git"]
os.execv(os.environ["REAL_GIT"], ["git", *args])
""")
            stub("gh", r"""
import json, os, subprocess, sys
from pathlib import Path
args = sys.argv[1:]
assert args[:3] == ["api", "--hostname", "github.com"]
endpoint = args[3]
created = Path("created")
if endpoint == "user":
    result = {"login": os.environ.get("LOGIN", "dj-thank")}
else:
    if endpoint == "user/repos":
        assert args[4:6] == ["--method", "POST"]
        for field in ["private=true", "auto_init=false", "name=example", "delete_branch_on_merge=true"]:
            assert field in args
        if os.environ.get("ALREADY_EXISTS") or created.exists():
            raise SystemExit(1)
        created.touch()
    else:
        assert endpoint == "repos/dj-thank/example" and created.exists()
        if os.environ.get("FAIL_READBACK") and not subprocess.run([
            os.environ["REAL_GIT"], "-C", os.environ["OFFLINE_REMOTE"], "show-ref", "--quiet", "--verify",
            "refs/heads/main"
        ]).returncode:
            raise SystemExit(1)
    result = {"owner": {"login": "dj-thank"}, "id": int(os.environ.get("REPO_ID", "42")),
              "full_name": "dj-thank/example", "private": True, "archived": False, "fork": False,
              "visibility": os.environ.get("VISIBILITY", "private"), "default_branch": "main"}
    if endpoint == "user/repos":
        result.pop("visibility")  # Optional in GitHub's creation response, checked again by GET.
print(json.dumps(result))
""")
            env = {"PATH": str(commands) + os.pathsep + os.environ["PATH"], "HOME": str(parent),
                   "REAL_GIT": shutil.which("git"), "GIT_CONFIG_NOSYSTEM": "1",
                   "GIT_CONFIG_GLOBAL": os.devnull, "GIT_ALLOW_PROTOCOL": "file",
                   "OFFLINE_REMOTE": str(remote), "PYTHONDONTWRITEBYTECODE": "1"}

            def setup(*args, ok=False, **settings):
                result = subprocess.run(["bash", str(out / "create-choplab.sh"), *args], cwd=parent,
                                        env={**env, **settings}, text=True, capture_output=True, timeout=60)
                self.assertEqual(ok, result.returncode == 0, result.stdout + result.stderr)
                return result.stdout + result.stderr

            work = out / "ChopLab"
            guide = (out / "README-ja.txt").read_text(encoding="utf-8")
            self.assertIn("cd ChopLab && ./scripts/run_mac_next.sh", guide)
            self.assertIn("gh auth login -h github.com -p https -s workflow", guide)
            self.assertIn("git ls-remote --heads origin main", guide)
            self.assertIn("ChopLab/.git/choplab-destination.json", guide)
            setup("--github", LOGIN="someone-else")
            self.assertFalse(work.exists())
            sums = (out / "SHA256SUMS").read_bytes()
            (out / "SHA256SUMS").write_bytes(sums.split(b"\n", 1)[1])
            setup()
            self.assertFalse(work.exists())
            (out / "SHA256SUMS").write_bytes(sums)
            setup(ok=True)
            setup()
            for key in ("insteadOf", "pushInsteadOf"):
                failure = setup("--github", GIT_CONFIG_COUNT="1", GIT_CONFIG_KEY_0=f"url.git@github.com:.{key}",
                                GIT_CONFIG_VALUE_0="https://github.com/")
                self.assertIn("insteadOf", failure)
                self.assertFalse((out / "created").exists())
                self.assertEqual(b"", clean.git(work, "remote"))
            self.assertIn("作成元を確認できない", setup("--github", ALREADY_EXISTS="1"))
            self.assertFalse((out / "created").exists())
            (work / "local").write_text("local")
            setup("--github")
            self.assertFalse((out / "created").exists())
            (work / "local").unlink()
            failed_push = setup("--github", FAIL_PUSH="1")
            record_path = work / ".git" / "choplab-destination.json"
            self.assertTrue(record_path.exists(), failed_push)
            self.assertTrue((out / "pushes").exists(), failed_push)
            self.assertEqual(42, json.loads(record_path.read_text())["id"])
            self.assertEqual(b"", clean.git(remote, "for-each-ref"))
            setup("--github", REPO_ID="73")
            setup("--github", VISIBILITY="public")
            clean.git(work, "remote", "set-url", "--push", "--add", "origin", "https://github.com/dj-thank/example.git")
            clean.git(work, "remote", "set-url", "--push", "--add", "origin", "https://example.invalid/wrong")
            setup("--github")
            clean.git(work, "config", "--unset-all", "remote.origin.pushurl")
            self.assertEqual(["push"], (out / "pushes").read_text().splitlines())
            failed_readback = setup("--github", FAIL_READBACK="1")
            self.assertIn("gh の操作に失敗", failed_readback)
            self.assertEqual(["push", "push"], (out / "pushes").read_text().splitlines(), failed_readback)
            self.assertEqual(record["commit"].encode(), clean.git(remote, "rev-parse", "main").strip())
            clean.git(work, "symbolic-ref", "refs/remotes/origin/HEAD", "refs/heads/main")
            self.assertIn("既定ブランチ", setup("--github"))
            clean.git(work, "symbolic-ref", "refs/remotes/origin/HEAD", "refs/remotes/origin/main")
            setup("--github", ok=True)
            self.assertEqual(["push", "push"], (out / "pushes").read_text().splitlines())
            self.assertEqual(b"refs/heads/main", clean.git(remote, "for-each-ref", "--format=%(refname)").strip())
            self.assertEqual(b"origin/main", clean.git(work, "rev-parse", "--abbrev-ref", "@{upstream}").strip())
            clean.git(remote, "update-ref", "refs/heads/unrelated", record["commit"])
            clean.git(remote, "update-ref", "refs/pull/1/head", record["commit"])
            self.assertIn("main は送信済み", setup("--github", ok=True))
            clean.git(remote, "update-ref", "-d", "refs/heads/main")
            self.assertIn("main を確認できません", setup("--github"))
            self.assertEqual(["refs/heads/unrelated", "refs/pull/1/head"],
                             clean.git(remote, "for-each-ref", "--format=%(refname)").decode().splitlines())
            self.assertEqual(["push", "push"], (out / "pushes").read_text().splitlines())

    def test_history_dirty_files_and_old_tags_stay_out_and_executable_modes_survive(self):
        with tempfile.TemporaryDirectory() as folder:
            parent = Path(folder)
            # Git treats the path separator as a list delimiter even when there is just one path.
            root = parent / f"旧 repo{os.pathsep}ChopLab"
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
            for name in clean.OMIT | clean.REWRITE.keys() | {"gradle.properties", "LICENSE", "NOTICE.md", "gradlew", "gradle/wrapper/gradle-wrapper.jar"}:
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
            # Git for Windows may expand LF to CRLF when checking out text. Compare the stored bytes.
            self.assertEqual(b"committed\n", clean.git(clone, "show", "HEAD:unchanged.txt"))
            self.assertEqual("committed\n", (clone / "unchanged.txt").read_text(encoding="utf-8"))
            self.assertFalse((clone / "local.txt").exists())
            self.assertFalse((clone / "old").exists())
            self.assertEqual(b"", clean.git(clone, "tag"))
            self.assertEqual([record["commit"].encode()], clean.git(clone, "rev-list", "--parents", "--all").splitlines())
            self.assertEqual("100755", clean.entries(clone, "HEAD")["gradlew"][0])
            expected_properties, build = clean.next_build(clean.git(root, "show", "HEAD:gradle.properties"))
            self.assertEqual(expected_properties, clean.git(clone, "show", "HEAD:gradle.properties"))
            self.assertEqual(build, record["buildNumber"])
            self.assertEqual(build - 1, record["previousBuildNumber"])
            for name in clean.OMIT:
                self.assertFalse((clone / name).exists())
            for name in clean.REWRITE:
                self.assertIn(target, (clone / name).read_text(encoding="utf-8"))
            readme = (clone / "README.md").read_text(encoding="utf-8")
            self.assertNotIn("clean-repository.yml", readme)
            self.assertNotIn("create-choplab.sh", readme)
            self.assertNotIn(clean.SOURCE, readme)
            self.assertIn("## English", readme)
            self.assertLess(readme.index("GitHubへの登録は不要"), readme.index("[Mac用ビルド]"))
            self.assertIn("./scripts/run_mac_next.sh", readme)
            self.assertIn("work/desktop-development/data/ChopLab Preview", readme)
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
