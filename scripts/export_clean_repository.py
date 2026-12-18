#!/usr/bin/env python3
"""Export only committed ChopLab files as a self-contained, one-commit Git repository.

No network, release, push, changes to the source checkout, or copy of its Git config.
The bundle has exactly one branch, with no dependency on a parent commit or old tags.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
SOURCE = "dj-thank/choplab-sampler"
TARGET = "dj-thank/choplab"
OMIT = {
    ".gitleaksignore",  # An exception for one historical commit, absent from this repository.
    ".github/workflows/clean-repository.yml",
    "scripts/export_clean_repository.py",
    "scripts/create_choplab.sh",
    "scripts/tests/test_clean_repository.py",
}
REWRITE = {
    "README.md": 3,
    ".github/ISSUE_TEMPLATE/config.yml": 1,
    ".github/workflows/ci.yml": 1,
    "scripts/prepare_source_notices.py": 1,
}


def git(root: Path, *args: str, data: bytes = b"", env: dict[str, str] | None = None) -> bytes:
    return subprocess.run(["git", "-C", str(root), *args], input=data, check=True,
                          stdout=subprocess.PIPE, env=env).stdout


def check_target(name: str) -> str:
    if (not re.fullmatch(r"dj-thank/[A-Za-z0-9][A-Za-z0-9_.-]{0,99}", name)
            or name.lower() == SOURCE or name.lower().endswith(".git") or name.endswith(".")):
        raise ValueError("Expected a new dj-thank repository, separate from the source")
    return name


def migrate(name: str, original: bytes, target: str) -> bytes:
    text = original.decode("utf-8")
    if text.count(SOURCE) != REWRITE[name]:
        raise ValueError(f"Review operational repository references in {name}")
    if name == "README.md":
        # Only the source has an exporter and a workflow for building the standalone copy.
        section = "### 履歴を分けて開発する\n"
        end = "## English\n"
        if text.count(section) != 1 or text.count(end) != 1 or text.index(section) >= text.index(end):
            raise ValueError("Review the source-only setup instructions")
        text = text[:text.index(section)] + text[text.index(end):]
        # The standalone checkout is useful before the first push or CI build on its destination.
        mac = "## Macで試す\n"
        if text.count(mac) != 1 or text.count("## ソースから起動\n") != 1:
            raise ValueError("Review the standalone Mac launch instructions")
        text = text.replace(mac, mac + (
            "\n**手元で始める場合**　ChopLabフォルダごと作業場所へ移し、[ソースから起動](#ソースから起動) へ進んでください。"
            "GitHubへの登録は不要です。以下のダウンロード手順は移行先でMacのビルドに成功してから使えます。\n"
        ))
        if text.count(SOURCE) != 2 or "export_clean_repository.py" in text or "clean-repository.yml" in text:
            raise ValueError("Check the standalone README links")
    if name == ".github/workflows/ci.yml":
        condition = f"github.repository == '{SOURCE}'"
        if text.count(condition) != 1:
            raise ValueError("Expected an explicit Preview signing repository")
        text = text.replace(condition, condition + " && vars.CHOPLAB_PREVIEW_SIGNING_ENABLED == 'true'")
    return text.replace(SOURCE, check_target(target)).encode("utf-8")


def next_build(original: bytes) -> tuple[bytes, int]:
    """Reserve the source build as the new floor even when the old tags are absent."""
    text = original.decode("utf-8")

    def value(key: str, pattern: str) -> str:
        matches = re.findall(rf"(?m)^{key}=({pattern})\r?$", text)
        if len(matches) != 1 or len(re.findall(rf"(?m)^[ \t]*{key}[ \t]*=", text)) != 1:
            raise ValueError(f"Expected one canonical {key} in gradle.properties")
        return matches[0]

    version = value("choplabVersion", r"\d+\.\d+\.\d+")
    build = int(value("choplabBuildNumber", r"[1-9][0-9]*"))
    previous = value("choplabPreviousVersion", r"\d+\.\d+\.\d+")
    floor = int(value("choplabPreviousBuildNumber", r"[1-9][0-9]*"))
    if tuple(map(int, version.split("."))) < tuple(map(int, previous.split("."))) or not floor < build < 2_100_000_000:
        raise ValueError("Invalid version or Android build number for the new repository")
    for key, replacement in (("choplabBuildNumber", build + 1), ("choplabPreviousVersion", version),
                             ("choplabPreviousBuildNumber", build)):
        text = re.sub(rf"(?m)^{key}=[^\r\n]+", f"{key}={replacement}", text)
    return text.encode("utf-8"), build + 1


def entries(root: Path, revision: str) -> dict[str, tuple[str, str]]:
    result = {}
    for item in git(root, "ls-tree", "-rz", revision).split(b"\0"):
        if item:
            info, name = item.decode("utf-8").split("\t", 1)
            mode, kind, oid = info.split()
            if kind != "blob" or mode not in {"100644", "100755"}:
                raise ValueError(f"Unsupported Git entry {name}")
            result[name] = (mode, oid)
    return result


def build(root: Path, temporary: Path, output: Path, target: str) -> dict:
    """Assemble an index from immutable Git blobs, preserving even CRLF checkout attributes."""
    check_target(target)
    revision = git(root, "rev-parse", "--verify", "HEAD^{commit}").decode().strip()
    source = entries(root, revision)
    required = OMIT | REWRITE.keys() | {"gradle.properties", "LICENSE", "NOTICE.md", "gradlew", "gradle/wrapper/gradle-wrapper.jar"}
    missing = required - source.keys()
    if missing:
        raise ValueError(f"Missing committed files: {sorted(missing)}")
    expected = {name: info for name, info in source.items() if name not in OMIT}
    scratch = temporary / "index"
    scratch.mkdir()
    git(scratch, "init", "--quiet", "--initial-branch=main", "--object-format=sha1")
    date = git(root, "show", "--no-show-signature", "-s", "--format=%cI", revision).decode().strip()
    objects = git(root, "rev-parse", "--path-format=absolute", "--git-path", "objects").decode().strip()
    # Git accepts a C-quoted entry here. Keep ':' (or ';' on Windows) inside
    # a folder name and pass UTF-8 literally instead of JSON's \u escapes.
    env = dict(os.environ, GIT_ALTERNATE_OBJECT_DIRECTORIES=json.dumps(objects, ensure_ascii=False),
               GIT_AUTHOR_NAME="ChopLab contributors", GIT_COMMITTER_NAME="ChopLab contributors",
               GIT_AUTHOR_EMAIL="choplab@example.invalid", GIT_COMMITTER_EMAIL="choplab@example.invalid",
               GIT_AUTHOR_DATE=date, GIT_COMMITTER_DATE=date)

    def stage(*args: str, data: bytes = b"") -> str:
        return git(scratch, *args, data=data, env=env).decode().strip()

    # The GitHub checkout can be shallow. Only its tree is required.
    stage("read-tree", revision + "^{tree}")
    stage("update-index", "--force-remove", "--", *sorted(OMIT))
    for name in (*REWRITE, "gradle.properties"):
        mode, original = source[name]
        original_bytes = git(root, "cat-file", "blob", original)
        if name == "gradle.properties":
            updated, build_number = next_build(original_bytes)
        else:
            updated = migrate(name, original_bytes, target)
        oid = stage("hash-object", "-w", "--stdin", data=updated)
        stage("update-index", "--cacheinfo", mode, oid, name)
        expected[name] = (mode, oid)
    tree = stage("write-tree")
    commit = stage("commit-tree", tree, "-m", "Initialize ChopLab with the four-stage editor and verified build tools")
    stage("update-ref", "refs/heads/main", commit)
    bundle = output / "ChopLab.bundle"
    stage("bundle", "create", str(bundle), "HEAD", "refs/heads/main")

    # Clone without the alternate object database or a copy of the previous history.
    restored = temporary / "restored"
    git(temporary, "clone", "--quiet", "--no-tags", "--origin", "origin", "--branch", "main", str(bundle), str(restored))
    git(restored, "remote", "remove", "origin")
    git(restored, "bundle", "verify", str(bundle))
    git(restored, "fsck", "--strict", "--full")
    objects_in_bundle = set(git(restored, "cat-file", "--batch-all-objects", "--batch-check=%(objectname)").splitlines())
    reachable = {line.split(b" ", 1)[0] for line in git(restored, "rev-list", "--objects", "--all").splitlines()}
    if (objects_in_bundle != reachable
            or git(restored, "symbolic-ref", "HEAD").strip() != b"refs/heads/main"
            or git(restored, "for-each-ref", "--format=%(refname)").splitlines() != [b"refs/heads/main"]
            or git(restored, "rev-list", "--parents", "--all").splitlines() != [commit.encode()]
            or git(restored, "status", "--porcelain")
            or entries(restored, "HEAD") != expected):
        raise ValueError("Restored tree, file modes, or history differ from the reviewed export")
    archive = output / "ChopLab-source.zip"
    git(restored, "archive", "--format=zip", "--output=" + str(archive), "HEAD")
    with zipfile.ZipFile(archive) as zipped:
        if zipped.testzip() or {i.filename for i in zipped.infolist() if not i.is_dir()} != expected.keys():
            raise ValueError("Source archive is incomplete or damaged")
    return {"sourceRepository": SOURCE, "sourceCommit": revision, "targetRepository": target,
            "branch": "main", "commit": commit, "tree": tree, "commits": 1, "files": len(expected),
            "buildNumber": build_number, "previousBuildNumber": build_number - 1,
            "executableFiles": sum(mode == "100755" for mode, _ in expected.values()),
            "omitted": sorted(OMIT), "retargeted": sorted(REWRITE)}


def export(root: Path, output: Path, target: str = TARGET) -> dict:
    check_target(target)
    if any(os.environ.get(key) for key in ("GIT_DIR", "GIT_INDEX_FILE", "GIT_WORK_TREE", "GIT_OBJECT_DIRECTORY",
                                            "GIT_ALTERNATE_OBJECT_DIRECTORIES", "GIT_COMMON_DIR")):
        raise ValueError("Run from a regular checkout without Git directory overrides")
    output = output.absolute()
    if output.exists() or output.is_symlink():
        raise FileExistsError("Choose a new output directory")
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output.parent, prefix=".choplab-export-") as work:
        temporary = Path(work)
        staged = temporary / "distribution"
        staged.mkdir()
        record = build(root, temporary, staged, target)
        (staged / "repository.json").write_text(json.dumps(record, indent=2) + "\n", encoding="utf-8")
        helper = git(root, "show", record["sourceCommit"] + ":scripts/create_choplab.sh").decode("utf-8")
        if helper.count(TARGET) != 1:
            raise ValueError("Review the destination of the GitHub setup helper")
        helper = helper.replace(TARGET, target)
        (staged / "create-choplab.sh").write_bytes(helper.encode())
        (staged / "README-ja.txt").write_text(
            "ChopLab を始める\n\n"
            "Mac で Git と Python 3.9 以降を使います。GitHub への移行には GitHub CLI (gh) も必要です。\n"
            "ダウンロードした ZIP の SHA-256 を GitHub Actions の表示と照合してから展開します。\n"
            "展開したフォルダをターミナルで開き、shasum -a 256 -c SHA256SUMS で内容を照合します。\n"
            "手元だけに作る場合は bash create-choplab.sh を実行します。\n"
            "Macで起動するには JDK 21 と Xcode Command Line Tools を用意し、(cd ChopLab && ./scripts/run_mac_next.sh) を実行します。\n"
            "初回のビルドにはインターネット接続が必要です。開発用の制作データは ChopLab/work 内に保存されます。\n\n"
            "GitHub を初めて設定する場合は gh auth login -h github.com -p https -s workflow で dj-thank にログインし、Git の認証設定も選びます。\n"
            "GitHub にも新規作成する場合は gh auth status でアカウントを確認し、bash create-choplab.sh --github を実行します。\n"
            "このコマンドがリポジトリを作るので、GitHub上で事前に作成する必要はありません。\n"
            f"作成先は非公開の {target} です。既存リポジトリや作業ファイルは上書きしません。\n"
            "手元に復元した直後も --github で移行できます。編集は移行完了後に始めてください。\n"
            "移行記録を保存した後の送信中断は、通信状況と gh auth status を確認し、同じ場所で同じコマンドを再実行します。\n"
            "作成要求の途中で中断し、GitHub に同名のリポジトリがあるのに ChopLab/.git/choplab-destination.json がない場合は、\n"
            "送信を止めます。GitHub で所有者・公開範囲・内容を確認し、移行記録を手作業で作ったり、同名のリポジトリを削除したりしないでください。\n"
            "gh に保存したログインでワークフローの送信権限が足りない場合は gh auth refresh -h github.com -s workflow で追加します。\n"
            "環境変数で認証中の場合は、使用中の認証情報の権限を確認してください。\n"
            "この手順で作成済みの ID が確認できる非公開リポジトリだけで再開します。既存の別リポジトリは変更しません。\n"
            "GitHub Actions の結果は作成先の Actions タブで確認します。\n"
            f"新しいビルド番号は {record['buildNumber']} です。Preview の署名は初期状態で無効です。\n"
            "署名鍵の設定と更新条件は docs/RELEASE.md で確認してください。\n"
            "作成後は ChopLab フォルダが作業場所です。cd ChopLab で移動し、git status を確認できます。\n"
            "GitHub へ移行した場合は git ls-remote --heads origin main で HTTPS 経由の読み取りを確認できます。\n"
            "依存関係の更新などで移行後に別のブランチができても削除しません。作成直後の main と異なる場合は再送しません。\n"
            "開発手順は復元した README.md にあります。ChopLab-source.zip は閲覧用です。\n"
            "配布用の署名鍵、端末上の制作データ、旧履歴は含みません。\n", encoding="utf-8")
        sums = "".join(f"{hashlib.sha256(p.read_bytes()).hexdigest()}  {p.name}\n" for p in sorted(staged.iterdir()))
        (staged / "SHA256SUMS").write_bytes(sums.encode())
        staged.rename(output)
    return record


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--repository", default=TARGET, type=check_target)
    args = parser.parse_args()
    print(json.dumps(export(ROOT, args.out, args.repository), sort_keys=True))


if __name__ == "__main__":
    main()
