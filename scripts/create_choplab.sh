#!/usr/bin/env bash
# Local by default. --github explicitly requests creation of a new private repository.
set -euo pipefail
cd "$(dirname "$0")"
target='dj-thank/choplab'
mode="${1:-}"
if [[ "$#" -gt 1 || ( -n "$mode" && "$mode" != "--github" ) ]]; then
  echo 'Usage: bash create-choplab.sh [--github]' >&2
  exit 2
fi
if [[ -n "${GIT_DIR:-}${GIT_INDEX_FILE:-}${GIT_WORK_TREE:-}${GIT_COMMON_DIR:-}${GIT_OBJECT_DIRECTORY:-}${GIT_ALTERNATE_OBJECT_DIRECTORIES:-}" ]]; then
  echo 'Gitの作業場所を指定する環境変数を解除して実行してください。' >&2
  exit 1
fi
if [[ -e ChopLab || -L ChopLab ]]; then
  echo 'ChopLab が既にあります。展開先を変えてください。既存ファイルはそのままです。' >&2
  exit 1
fi
if command -v shasum >/dev/null; then
  shasum -a 256 -c SHA256SUMS
else
  sha256sum -c SHA256SUMS
fi
if [[ "$mode" == "--github" ]]; then
  export GH_HOST=github.com
  if ! command -v gh >/dev/null || [[ "$(gh api user --jq .login)" != "dj-thank" ]]; then
    echo 'GitHub CLI (gh) を用意し、github.com の dj-thank としてログインしてください。' >&2
    exit 1
  fi
fi
git clone --quiet --no-tags ChopLab.bundle ChopLab
git -C ChopLab remote remove origin
git -C ChopLab fsck --full --strict
python3 - "$target" <<'PY'
import json
import subprocess
import sys
from pathlib import Path

def git(*args):
    return subprocess.check_output(["git", "-C", "ChopLab", *args], text=True).strip()

record = json.loads(Path("repository.json").read_text(encoding="utf-8"))
if (record["targetRepository"] != sys.argv[1] or git("symbolic-ref", "HEAD") != "refs/heads/main"
        or git("for-each-ref", "--format=%(refname)") != "refs/heads/main"
        or git("rev-list", "--parents", "--all") != record["commit"]
        or git("rev-parse", "HEAD^{tree}") != record["tree"]
        or git("status", "--porcelain") or git("remote")):
    raise SystemExit("復元したリポジトリを検証できませんでした。")
print("ChopLab の main を復元しました。", record["commit"])
PY
if [[ "$mode" == "--github" ]]; then
  gh repo create "$target" --private --description 'ChopLab · おとひろい / Earth Song'
  url="https://github.com/$target.git"
  git -C ChopLab remote add origin "$url"
  if [[ "$(git -C ChopLab remote get-url --push origin)" != "$url" ]]; then
    echo 'GitのURL書換え設定により、送信先を確認できません。' >&2
    exit 1
  fi
  # No mirroring, historical tags or forced updates. Limit the credential helper to this command.
  git -C ChopLab -c credential.helper= -c 'credential.helper=!gh auth git-credential' \
    push --no-follow-tags --set-upstream origin refs/heads/main:refs/heads/main
  test "$(gh api "repos/$target" --jq '[.visibility,.default_branch] | join(" ")')" = 'private main'
  test "$(gh api "repos/$target/branches" --jq '.[].commit.sha')" = "$(git -C ChopLab rev-parse HEAD)"
  printf 'https://github.com/%s\n' "$target"
fi
