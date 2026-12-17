# ChopLabへの参加

[AGENTS](AGENTS.md) と [ROADMAP](docs/ROADMAP.md) を読み、対象の機能と現在の担当を確認してください。Android・Windows・Macの共通の振る舞いを小さな変更で改善します。iPadOSの再開範囲は [ADR10](docs/adr/ADR-0010-ipad-native-support.md) に従います。

[現在地](docs/ROADMAP.md#現在地) と [次に取り組む残課題](docs/ROADMAP.md#次に取り組む残課題) を照合し、変更した契約を該当文書へ反映します。

## 変更する場所

| 対象 | ディレクトリ |
| --- | --- |
| 再生、ミックス、書き出しの共通処理 | [engine](engine/) |
| 楽曲形式、編集、Undo、保存の規則 | [core](core/) |
| 4工程の画面、PAD、タイムライン | [ui](ui/) |
| ファイル、音源の検証、自動保存 | [jvm](jvm/) |
| MacとWindows、Android、iPadOSの入口 | [desktop](desktop/) · [app](app/) · [apple](apple/) |
| 従来版の共通画面とファイル互換処理 | [shared](shared/) · [jvm-core](jvm-core/) |
| 検証、依存定義、ライセンス | [scripts](scripts/) · [config](config/) · [licenses](licenses/) |

## 最初の確認

Python 3.11以降とGitを用い、クローンした作業ディレクトリで実行します。Macのビルドに必要なツールは [デスクトップ手順](desktop/README.md) にあります。

```bash
bash scripts/validate_project.sh
./gradlew :engine:desktopTest :core:desktopTest :jvm:test :ui:desktopTest
./scripts/run_mac_next.sh
```

Windowsでは `python -m unittest discover -s scripts/tests` と `.\gradlew.bat` を使用します。

## 開発環境

現行toolchainはJDK21、Java/Kotlin出力は17です。Android SDK Platform 37.1、Build Tools 36.0.0と同梱Gradle Wrapperを使います。実際の版はcheckoutのGradle設定を正本とします。Macの実行・取込ツールは [desktop手順](desktop/README.md) を参照してください。

WindowsではPowerShell 7を優先します。SDKは既存環境を利用し、`local.properties`、SDKパス、APIキーをコミットしません。

```powershell
.\scripts\doctor.ps1
.\gradlew.bat :desktop:run
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

Linux x64とDev Containerでは、ターミナルで `bash scripts/dev-setup.sh` を実行し、Android SDKの使用条件を確認します。完了後に `source build/dev-tools/env.sh` でツールを読み込みます。`bash scripts/dev-setup.sh --check` はインストール済みの構成を確認します。

macOS/Linuxの開発チェックには同梱 `gradlew` と `scripts/doctor.sh` を使えます。Windows固有の音声・ダイアログ・パッケージ起動はWindowsで確認します。検証コマンドと層の違いは [TESTING](docs/TESTING.md) を参照してください。

iPadOS用の [UIKitアプリ](apple/README.md) は、対応するMac・Xcodeとarm64 Simulatorを使い、取込、再生、保存、再起動と復元を確かめます。所有端末では別途署名と実機確認を行います。

共有frameworkだけをビルドする場合は `./gradlew -PchoplabIosPreview=true :ui:linkDebugFrameworkIosArm64 :ui:linkDebugFrameworkIosSimulatorArm64` を使います。通常はpropertyを指定せず、従来の対象だけをビルドします。Apple環境と選択したSimulatorの検証は [Native基盤CI](.github/workflows/ipad-native-foundation.yml) を参照してください。

## 変更とPR

1. ROADMAPの一つの作業を選び、基準revision・対象・成功条件・停止条件を決めます。
2. 一つのwriterが小さな変更を担当し、利用者データと無関係なdirty変更を保持します。
3. 影響する振る舞いを下の層から確認し、差分と必要なCIを確認します。
4. PRに問題・変更後の動作・確認結果・未確認項目を書き、ROADMAPへ結果と次の一手を反映します。

文書だけの変更にはリンクと内容の確認で十分です。意味のない件数達成や同じ台帳の複製を避け、実際の回帰を防ぐテストを残します。音の変更は [AUDIO](docs/AUDIO.md)、配布の変更は [RELEASE](docs/RELEASE.md) の契約を満たしてください。依存の追加時はNOTICEと配布条件も更新します。

音声・制作ファイル・鍵・tokens・生成物・個人パスは添付しません。再現には合成素材を使い、脆弱性は [非公開の報告手順](SECURITY.md) に従います。
