#!/usr/bin/env bash
# Local by default. --github creates or resumes this exact private destination.
set -euo pipefail
cd "$(dirname "$0")"
exec python3 - "$@" <<'PY'
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys

TARGET = "dj-thank/choplab"
URL = f"https://github.com/{TARGET}.git"
WORK = Path("ChopLab")
RECEIPT = WORK / ".git" / "choplab-destination.json"
FILES = {"ChopLab.bundle", "ChopLab-source.zip", "repository.json", "README-ja.txt", "create-choplab.sh"}


def require(ok, message):
    if not ok:
        raise SystemExit(message)


def run(*args):
    return subprocess.check_output(args, text=True, stdin=subprocess.DEVNULL).strip()


def git(*args):
    return run("git", "-C", WORK, *args)


def remote(*args):
    return git("-c", "credential.helper=", "-c", "credential.helper=!gh auth git-credential",
               "-c", "credential.https://github.com.username=dj-thank",
               "-c", "remote.origin.mirror=false", "-c", "http.followRedirects=false", *args)


def api(*args):
    return json.loads(run("gh", "api", "--hostname", "github.com", *args))


def verify_files():
    for name in FILES | {"SHA256SUMS"}:
        path = Path(name)
        require(path.is_file() and not path.is_symlink(), f"配布ファイルが不正です。{name}")
    lines = Path("SHA256SUMS").read_text(encoding="utf-8").splitlines()
    expected = []
    for name in sorted(FILES):
        with Path(name).open("rb") as stream:
            digest = hashlib.sha256()
            for block in iter(lambda: stream.read(1024 * 1024), b""):
                digest.update(block)
            expected.append(f"{digest.hexdigest()}  {name}")
    require(sorted(lines) == sorted(expected), "SHA-256 または配布ファイル一覧が一致しません。")
    record = json.loads(Path("repository.json").read_text(encoding="utf-8"))
    require(record["targetRepository"] == TARGET and record["branch"] == "main"
            and record["commits"] == 1, "移行先の記録が一致しません。")
    return record


def restore(record, publish):
    if WORK.exists() or WORK.is_symlink():
        require(publish and WORK.is_dir() and not WORK.is_symlink()
                and (WORK / ".git").is_dir() and not (WORK / ".git").is_symlink(),
                "ChopLab が既にあります。既存ファイルは上書きしません。")
    else:
        run("git", "clone", "--quiet", "--no-tags", "--origin", "origin", "--branch", "main",
            "ChopLab.bundle", WORK)
        git("remote", "remove", "origin")
    git("fsck", "--full", "--strict")
    commit = record["commit"]
    refs = set(git("for-each-ref", "--format=%(refname)").splitlines())
    # Git 2.48+ may set the remote's HEAD during a background fetch after a successful push.
    if "refs/remotes/origin/HEAD" in refs:
        require(publish and RECEIPT.is_file() and "refs/remotes/origin/main" in refs and
                git("symbolic-ref", "--no-recurse", "refs/remotes/origin/HEAD") == "refs/remotes/origin/main",
                "追跡する既定ブランチが想定外です。")
        refs.remove("refs/remotes/origin/HEAD")
    require(Path(git("rev-parse", "--show-toplevel")).resolve() == WORK.resolve()
            and git("symbolic-ref", "HEAD") == "refs/heads/main"
            and "refs/heads/main" in refs
            and refs <= {"refs/heads/main", "refs/remotes/origin/main"}
            and git("rev-list", "--parents", "--all") == commit
            and git("rev-parse", "HEAD^{tree}") == record["tree"]
            and not git("status", "--porcelain", "--untracked-files=all"),
            "手元の履歴または作業内容が移行前から変わっています。上書きしません。")
    if git("remote"):
        require(publish and RECEIPT.is_file() and git("remote") == "origin",
                "既存のリモート設定があります。変更しません。")
    print("ChopLab の main を確認しました。", commit, flush=True)


def verify_destination(repo, known_id=None):
    require(type(repo.get("id")) is int and repo["id"] > 0
            and (known_id is None or repo["id"] == known_id)
            and repo.get("full_name") == TARGET and repo.get("owner", {}).get("login") == "dj-thank"
            and repo.get("private") is True
            and repo.get("visibility", "private" if known_id is None else None) == "private"
            and repo.get("fork") is False and repo.get("archived") is False,
            "作成先の所有者、ID または非公開設定が一致しないため送信しません。")
    return repo["id"]


def publish_main(commit):
    require(not RECEIPT.is_symlink(), "移行記録がシンボリックリンクです。")
    def check_url():
        require(git("remote", "get-url", "--all", "origin") == URL
                and git("remote", "get-url", "--push", "--all", "origin") == URL,
                "Git の送信先が書き換えられています。url.*.insteadOf と pushInsteadOf を確認してください。送信しません。")

    # Git may ignore a command-line-only remote in get-url. Inspect a real, local remote
    # and remove just that entry before the API call, so creation can be retried safely.
    if git("remote"):
        check_url()
    else:
        git("remote", "add", "origin", URL)
        try:
            check_url()
        finally:
            git("remote", "remove", "origin")
    if RECEIPT.exists():
        receipt = json.loads(RECEIPT.read_text(encoding="utf-8"))
        require(receipt["target"] == TARGET and receipt["commit"] == commit
                and type(receipt["id"]) is int, "移行記録が一致しません。")
        identifier = receipt["id"]
    else:
        # Never adopt an existing repository when creation fails, even if it looks empty.
        try:
            created = api("user/repos", "--method", "POST", "-f", "name=" + TARGET.split("/")[1],
                          "-f", "description=ChopLab · おとひろい / Earth Song",
                          "-F", "private=true", "-F", "auto_init=false", "-F", "delete_branch_on_merge=true")
            identifier = verify_destination(created)
            with RECEIPT.open("x", encoding="utf-8") as stream:
                json.dump({"target": TARGET, "commit": commit, "id": identifier}, stream)
                stream.flush()
                os.fsync(stream.fileno())
        except (OSError, ValueError, subprocess.CalledProcessError) as error:
            raise SystemExit(f"新規作成または移行記録の保存を確認できません。GitHub で {TARGET} を確認してください。"
                             "作成元を確認できないリポジトリには送信しません。") from error
    path = f"repos/{TARGET}"
    verify_destination(api(path), identifier)
    if not git("remote"):
        git("remote", "add", "origin", URL)
    check_url()
    expected = commit + "\trefs/heads/main"
    refs = remote("ls-remote", "--refs", "origin").splitlines()
    if not refs:
        remote("push", "--no-follow-tags", "--set-upstream", "origin", "refs/heads/main:refs/heads/main")
        refs = remote("ls-remote", "--refs", "origin").splitlines()
    # Dependabot can open a pull request between the push and a retry. A matching
    # main in this exact repository needs only read-back, never another push.
    require(expected in refs, "送信先の main を確認できません。既存の履歴には送信しません。")
    if len(refs) > 1:
        print("main は送信済みです。追加のブランチや参照があるため、GitHub で確認してください。", file=sys.stderr)
    result = api(path)
    verify_destination(result, identifier)
    require(result.get("default_branch") == "main", "既定ブランチが main ではありません。")
    if "refs/remotes/origin/main" not in git("for-each-ref", "--format=%(refname)").splitlines():
        remote("fetch", "--no-tags", "origin", "refs/heads/main:refs/remotes/origin/main")
    require(git("rev-parse", "refs/remotes/origin/main") == commit, "追跡する main が一致しません。")
    git("branch", "--set-upstream-to=origin/main", "main")
    print(f"https://github.com/{TARGET}")


def main():
    require(sys.version_info >= (3, 9), "Python 3.9 以降を用意してください。")
    require(sys.argv[1:] in ([], ["--github"]), "Usage: bash create-choplab.sh [--github]")
    require(not any(os.environ.get(key) for key in ("GIT_DIR", "GIT_INDEX_FILE", "GIT_WORK_TREE",
            "GIT_COMMON_DIR", "GIT_OBJECT_DIRECTORY", "GIT_ALTERNATE_OBJECT_DIRECTORIES")),
            "Git の作業場所を指定する環境変数を解除してください。")
    record = verify_files()
    publish = bool(sys.argv[1:])
    if publish:
        os.environ["GH_HOST"] = "github.com"
        os.environ["NO_COLOR"] = "1"
        os.environ.pop("GH_FORCE_TTY", None)
        os.environ.pop("CLICOLOR_FORCE", None)
        require(api("user").get("login") == "dj-thank", "GitHub CLI で dj-thank にログインしてください。")
    restore(record, publish)
    if publish:
        publish_main(record["commit"])


try:
    main()
except subprocess.CalledProcessError as error:
    raise SystemExit(f"{error.cmd[0]} の操作に失敗しました。通信と権限を確認して再実行してください。") from None
except (OSError, KeyError, ValueError, TypeError) as error:
    raise SystemExit(f"移行を停止しました。{error}") from None
PY
