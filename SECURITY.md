# Security policy

未修正の脆弱性は、Issue、PR、公開ログに記載しないでください。GitHubの「Security」に非公開の報告フォームが表示される場合はそちらを使い、利用できない場合は管理者が案内している非公開の窓口から連絡してください。端末の個人情報、録音、制作データ、認証情報は送らず、再現用には合成データを使ってください。

## Supported code and reporting

Security fixes target current `main` across Mac, Windows, Android and iPadOS, plus the latest supported release for Android and Windows. Archived previews remain available as historical source. Release notes describe support and known limitations.

Do not disclose an unpatched vulnerability in a public issue, PR, recording or sample project. Use this repository's GitHub private vulnerability reporting form when available. If it is unavailable, use a private contact method published by the maintainer to establish a channel. Do not send credentials, user audio, OAuth tokens, signing keys or third-party personal data.

Include the revision/release, platform/OS, minimal synthetic reproduction, impact and affected boundary (capture, archive, provider, persistence or distribution). Suggested mitigations and meaningful regression tests help. Response times are not guaranteed.

## Controls

Imports and archives must have explicit path, entry, size, expansion and memory limits. Validate decoded content and hashes before publishing it as usable project/library state. A failed or cancelled job must not commit stale output. Rendering performs no file or network I/O.

Never commit or publish private signing material, provider credentials, user audio, models or local configuration. Scan source/current candidates, reachable history and final distribution contents separately. Rotation is required after credential exposure; deleting a later copy does not undo exposure.

[RELEASE](docs/RELEASE.md) defines signing, identity, archive and publication checks. Verify the administrator settings, provider behavior and distributed bytes for each release. Code review and CI cover the repository controls.
