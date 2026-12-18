# ChopLab · おとひろい / Earth Song

録音や音楽ファイルから気に入った一瞬を切り出し、4×4のPADで演奏して曲にするサンプラーです。音源が手元になければ、**ビート → ドラムを足す** で内蔵キットを選ぶと「B ドラム」が開きます。上の段のキックと、2段目のスネアを交互に鳴らしてみてください。

**[Macで試す](#macで試す)　[ソースから起動](#ソースから起動)　[機能と残課題](docs/ROADMAP.md)　[開発に参加](CONTRIBUTING.md)**

## Macで試す

**ChopLab NEXT** は、Apple Silicon（M1以降）を搭載したMac向けの試用版です。現行のビルドはmacOS 15と26で導入を検査します。Intel Macには対応していません。アプリはローカル署名で、Appleの公証は受けていません。導入にはPython 3、ダウンロードにはGitHubへのログインが必要です。

1. [Mac用ビルド](https://github.com/dj-thank/choplab-sampler/actions/workflows/mac-preview.yml) で `main` の成功した実行を開き、**Artifacts** から `choplab-mac-next-preview` を取得します。保存期間は7日です。
2. 外側のZIPを展開し、内側の `ChopLab-mac-next-preview.zip` と同じ場所で `shasum -a 256 -c ChopLab-mac-next-preview.zip.sha256` を実行します。`OK` を確認して内側のZIPを展開してください。
3. 「はじめに.txt」で必要なmacOSのバージョンを確認します。過去のビルドはmacOS 26以降が必要な場合があります。編集中の曲を保存し、起動中のアプリを終了して「インストール.command」を開きます。アプリと検証情報を更新し、旧版をバックアップします。
4. ホームフォルダの `Applications` から `ChopLab NEXT.app` を開きます。起動にJavaやPythonの追加導入は不要です。録音にはマイクの使用許可が必要です。

### 最初のビートを作る

| 工程 | 操作 |
| --- | --- |
| 入れる | ファイル、録音、音源ライブラリから原曲を選びます。ライブラリへの追加だけでは編集中の曲は変わりません。 |
| チョップ | 「A メロディ」などで空のPADを選び、始点と終点を決めて「切り出しを保存」を押します。A05に入れたら「A05 の設定」で1ミリ秒ずつ調整できます。 |
| ビート | PADで演奏して、ステップやクリップを並べます。PADとタイムラインの境界はドラッグ、またはフォーカスして左右キーで動かせます。 |
| 保存 | 「制作を保存」で `.choplab` を残します。聴いてもらうときは曲全体のWAV、パートごとに渡すときはWAVのZIPを書き出します。 |

**最初の1音を曲に置く**　「B ドラム」でB01を選び、「B01 の操作」→「曲に置く」を押します。リズムを弾いて残すなら「演奏を録る」を使います。置いた音は「配置の音量」や「ミキサー・FX」で調整できます。

**別の制作を開くとき**　起動直後の空の状態なら「制作を開く」から直接開けます。今の制作も保存する場合は、開こうとしているファイルと別の名前か場所を選んでください。確認画面では最初に「キャンセル」が選ばれます。保存中に「今の制作に戻る」を押すと、保存は続き、今の曲と「戻す」の履歴が残ります。

**編集途中で終了するとき**　歌詞やミキサーの入力、歌唱テイクの組み合わせは、適用してから保存してください。終了の確認で「編集を続ける」を選ぶと入力に戻れます。

原音をまとめて持ち出すには **入れる → 音源ライブラリ…** を開きます。必要なら「ファイルを追加…」で取り込み、アルバムか曲の一覧で「セットに含める」にチェックを入れます。「選んだ1曲を書き出す…」で `.choplib` に保存できます。ボタンには選んだ曲数が表示されます。上限は32曲、合計1 GiBです。

再起動すると、前回の曲とPADの音源が読み込まれます。読み込み中はPADの試聴を待ってください。失敗したときは、曲を保存したうえで画面の「再読み込み」を試せます。

**旧版の曲を開く前に**　NEXTは従来のPreviewと別の保管場所を使います。旧形式の `.choplab` は音声を救出し、最初の音を原曲にして残りを含め順にPADへ入れます。旧版での切り方や曲の並びは移行されません。元ファイルは残ります。

Macの取込対象はWAV、FLAC、MP3、M4A（AAC/ALAC）、AAC、Ogg、Opus、AIFF、MP4・WebM内の音声です。元の圧縮音声も保持します。「ドラムを分離」は端末内で実行し、結果を原曲として選ぶまで編集中の曲を変えません。オンライン取込は通信と提供元の条件に依存します。Spotifyの曲情報だけでは音声を再生できません。[対応範囲](docs/PRODUCT.md) と [プライバシー](PRIVACY.md) を参照してください。

## 各プラットフォーム

| 環境 | 入り口 |
| --- | --- |
| macOS / Windows | [デスクトップの起動とパッケージ](desktop/README.md)。WindowsはEXEと `app`・`runtime`・`tools` を含むフォルダ一式を保ちます。 |
| Android 10以降 | [ビルドと署名の手順](docs/RELEASE.md)。検証用の未署名APKは配布対象外です。 |
| iPadOS 18以降・arm64 | [Appleホスト](apple/README.md)。Simulatorで制作・保存・再起動を検査できます。所有端末への導入は署名が必要で、TestFlight配布は未実施です。 |

正式版は [Releases](https://github.com/dj-thank/choplab-sampler/releases) の対象OS、署名、チェックサムを確認してください。ソースや試用版の更新と正式配布は別です。

## ソースから起動

MacにJDK 21とXcode Command Line Toolsを用意し、リポジトリ直下で実行します。初回はGradleと依存ライブラリの取得にインターネット接続が必要です。環境の詳細は [開発ガイド](CONTRIBUTING.md) にあります。圧縮音声やオンライン音源を取り込む場合は [Macの取込ツール](desktop/README.md#macでの起動と取り込み) も用意してください。

```bash
./scripts/run_mac_next.sh
```

開発用の曲や音源は、このフォルダの `work/desktop-development/data/ChopLab Preview` に保存されます。配布版とは保管場所が分かれています。フォルダを削除する前に、必要な曲を別の場所に `.choplab` で保存してください。

リポジトリと配布ポリシーの確認には `bash scripts/validate_project.sh` を使います。音声処理や画面のテストは [検証手順](docs/TESTING.md) を参照してください。

- [設計とデータ保護](docs/ARCHITECTURE.md) · [音声](docs/AUDIO.md) · [画面](docs/DESIGN.md) · [AI](docs/AI.md) · [用語](docs/GLOSSARY.md)
- [変更履歴](CHANGELOG.md) · [安全上の報告](SECURITY.md) · [ライセンス](LICENSE) · [第三者表示](NOTICE.md)

### 履歴を分けて開発する

[独立版の検証](https://github.com/dj-thank/choplab-sampler/actions/workflows/clean-repository.yml) で `main` の成功した実行を開き、`ChopLab-clean-main` をダウンロードします。展開後の `README-ja.txt` に沿ってハッシュを照合し、`bash create-choplab.sh` を実行すると、履歴が1コミットの `ChopLab` フォルダができます。旧版の履歴・タグ・制作データは含みません。

成果物の保存期間は90日です。期間後は、このリポジトリを取得して `python3 scripts/export_clean_repository.py --out ../ChopLab-export` で同じ構成を再生成できます。対象は現在のコミットで、作業中の変更は含みません。既存の出力先は上書きしません。

## English

ChopLab is a sampler for building a beat from recordings or imported audio. The Mac NEXT preview targets Apple Silicon. Android and Windows builds and the iPadOS simulator host share the four-stage editor. See the [roadmap](docs/ROADMAP.md) for verification status and the [desktop guide](desktop/README.md) for local builds.
