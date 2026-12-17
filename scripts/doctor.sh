#!/usr/bin/env bash
set -u

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

ok() { printf 'OK   %s\n' "$*"; }
warn() { printf 'WARN %s\n' "$*"; }
info() { printf 'INFO %s\n' "$*"; }

info "workspace: $ROOT"

if command -v git >/dev/null 2>&1; then
  ok "git: $(git --version)"
else
  warn "git is not installed"
fi

host="$(uname -s)"
java_home="${JAVA_HOME:-}"
if [[ "$host" == Darwin && -z "$java_home" ]]; then
  java_home="$(/usr/libexec/java_home -v 21 2>/dev/null || true)"
fi
java_bin="${java_home:+$java_home/bin/}java"
if command -v "$java_bin" >/dev/null 2>&1; then
  java_line="$("$java_bin" -version 2>&1 | head -n 1)"
  if [[ "$java_line" == *'version "21.'* || "$java_line" == *'version "21"'* ]]; then
    ok "java: $java_line"
  else
    warn "Select JDK 21 in JAVA_HOME. Found: $java_line"
  fi
else
  warn "Set JAVA_HOME to JDK 21"
fi
if [[ "$host" == Darwin ]]; then
  if xcrun --find swiftc >/dev/null 2>&1; then ok "Swift compiler available"; else warn "Install Xcode Command Line Tools"; fi
fi

SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
if [[ -z "$SDK_ROOT" && -f local.properties ]]; then
  SDK_ROOT="$(sed -n 's/^sdk.dir=//p' local.properties | head -n 1 | sed 's#\\:#:#g; s#\\\\#\\#g')"
fi

if [[ -n "$SDK_ROOT" && -d "$SDK_ROOT" ]]; then
  ok "Android SDK: $SDK_ROOT"
  for pkg in \
    "platforms/android-37.1" \
    "build-tools/36.0.0" \
    "platform-tools"; do
    if [[ -e "$SDK_ROOT/$pkg" ]]; then ok "SDK component: $pkg"; else warn "missing SDK component: $pkg"; fi
  done
else
  warn "ANDROID_HOME/ANDROID_SDK_ROOT or local.properties is not configured"
fi

if command -v adb >/dev/null 2>&1; then
  ok "adb: $(adb version 2>/dev/null | head -n 1)"
else
  warn "adb is not on PATH"
fi

if [[ -x ./gradlew ]]; then
  ok "Gradle wrapper is executable"
else
  warn "Gradle wrapper is not executable; run chmod +x gradlew scripts/*.sh"
fi

if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  BRANCH="$(git branch --show-current 2>/dev/null || true)"
  ok "Git repository${BRANCH:+ on branch $BRANCH}"
  if [[ -n "$(git status --porcelain 2>/dev/null)" ]]; then warn "working tree has uncommitted changes"; else ok "working tree is clean"; fi
else
  warn "not a Git repository"
fi

case "$host/$(uname -m)" in
  Darwin/*) info "Launch NEXT with ./scripts/run_mac_next.sh. See desktop/README.md for Mac setup." ;;
  Linux/x86_64) info "Run ./scripts/dev-setup.sh, then ./scripts/verify.sh when the Android SDK is ready." ;;
  *) info "See CONTRIBUTING.md for platform setup and checks." ;;
esac
