#!/usr/bin/env bash
set -euo pipefail

CHOPLAB_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
if [[ "$(uname -s)" != Darwin ]]; then
  printf 'This launcher requires macOS. Use :desktop:runLinkedPreview on other hosts.\n' >&2
  exit 2
fi

CHOPLAB_ARGS=(--console=plain :desktop:runLinkedPreview)
case "${1:-}" in
  "") ;;
  --debug)
    CHOPLAB_ARGS+=(--debug-jvm)
    printf 'Preparing and building NEXT. The debugger is not ready yet.\n'
    printf 'Connect to 127.0.0.1:5005 only after "Listening for transport dt_socket" appears below.\n'
    ;;
  --help|-h)
    printf 'Usage: %s [--debug]\n' "$0"
    printf 'Run the current NEXT source. --debug waits for a Remote JVM debugger on port 5005.\n'
    exit 0
    ;;
  *) printf 'Usage: %s [--debug]\n' "$0" >&2; exit 2 ;;
esac
if [[ $# -gt 1 ]]; then
  printf 'Usage: %s [--debug]\n' "$0" >&2
  exit 2
fi

# Keep a caller-selected JDK 21, even if the system default is a different version.
choplab_has_jdk_21() {
  local home="$1" version
  [[ -n "$home" && -x "$home/bin/java" && -x "$home/bin/javac" ]] || return 1
  version="$("$home/bin/java" -version 2>&1)" || return 1
  [[ "$version" == *'version "21.'* || "$version" == *'version "21"'* ]]
}
if ! choplab_has_jdk_21 "${JAVA_HOME:-}"; then
  candidate="$(/usr/libexec/java_home -F -v 21 2>/dev/null || true)"
  if ! choplab_has_jdk_21 "$candidate"; then
    printf 'JDK 21 が必要です。インストール後に JAVA_HOME を設定してください。\n' >&2
    exit 2
  fi
  export JAVA_HOME="$candidate"
fi
if ! xcrun --find swiftc >/dev/null 2>&1; then
  printf 'Install the Xcode Command Line Tools to build the system audio helper.\n' >&2
  exit 2
fi
cd "$CHOPLAB_ROOT"
exec ./gradlew "${CHOPLAB_ARGS[@]}"
