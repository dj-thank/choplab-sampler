# ROADMAP — 現在地と残課題

`main` を開発の基準とし、実装と未完の作業をここで追跡します。過去の実行結果は対象の版に限って参照してください。

## 現在地

- **Macを優先**　Apple Silicon向けNEXTで、取込・チョップ・ビート・保存の4工程を扱います。音源分離用のライブラリはMacで必要なファイルに絞り、同梱モデルで動作を確認します。400秒のFLACを使った後半の逆再生と保存再開、macOS 15と26での同じ配布用ZIPからの導入・更新・起動、FLACとMP3の曲名やアルバム情報の保持は [Mac CI](../.github/workflows/mac-preview.yml) の対象です。実音、物理マイク、システム音声、VoiceOverでの確認が残ります。
- **チョップ**　設定中のPADがUndoで空になったり、別のPADを選んだりすると、設定を閉じてライブチョップを開始できるようにします。ビートで連打を選んでいても、チョップでは空のPADを選んで切り出しを保存できます。入れ替える音のPAD番号を表示し、直前の範囲変更が取り消されたときやライブチョップ中は手動保存で上書きしません。選んだPADの設定から切り位置を1ミリ秒または10ミリ秒ずつ動かせます。ビートに戻ると元の連打設定が使えます。
- **表示と読み上げ**　音量や拡大縮小の記号はフォントに頼らず描きます。日英の狭い画面で文字を2倍にしたときも、原曲の再生ボタンと音量の値を一緒に確認できます。配置の音量は0〜800%の表示に合わせて、操作中も読み上げ用の値を更新します。
- **起動と曲の切り替え**　デスクトップの初期ウィンドウはメニューバーやDockを除く作業領域に収めます。初期BANKには「A メロディ」「B ドラム」などの役割を表示し、自分でつけた名前は保持します。起動直後の空の制作からは、ファイル選択でもドロップでも確認なしで開けます。未保存の曲や、編集を戻して空になった曲では確認を残します。別の制作を開く前の保存では、デスクトップのリンク先やAndroidの同じ文書を保存先に選ぶと、別の保存先を案内します。確認中はショートカットやドロップで別の保存・読込が始まるのを防ぎます。デスクトップでは編集パネル内の入力を守り、未適用の変更があり得る画面での終了は「編集を続ける」を初期選択にします。未適用の歌唱テイクの組み合わせも終了前に確認します。ライブチョップ補正の編集中は「全停止」でも手動の補正値を維持します。歌詞は曲を替えた後も、選択していた行がなければ先頭行から編集できます。Androidの「保存して開く」では、保存先が空と確認できない場合も書き込みを止めます。
- **音源分離と依存関係**　ONNX Runtime 1.32.0の配布物をOS別に照合します。Mac、Windows、Androidで読み込み前からテレメトリを停止し、Androidは最終APKとエミュレーターでも確認します。軽量候補はAPKに入った音声ライブラリなど9点を固定ハッシュと照合し、欠落や通常版との混在を検出します。署名鍵の失効と照合方法は[配布条件](RELEASE.md)に記載しています。依存の一覧はCycloneDX 3.6.1で作成し、ルートから全項目をたどれることを確認します。
- **歌詞の再試行**　利用制限の待ち時間中にスリープしても、復帰時に残り秒数を更新します。待ち時間が終わっても使用済みの許可は復活しません。再送は新しい確認と手動操作が必要です。
- **終了と録音**　自動試験では前の画面表示を次の録音の準備完了と取り違えないようにし、停止が重なっても2件とも保存されることを検証します。再起動時のPAD音源の準備中は録音の回収ボタンに「処理の完了を待ってください」と表示します。Macでの終了とAndroidでの「戻る」は、保存・書き出しの間は保留します。全停止してもファイル出力を続けます。Androidで起動中に戻った場合は、遅れて初期化されたセッションの音声出力を解放します。書き出しは保存画面で中止できます。録音保存を再試行した後は、先のキャンセル通知で成功表示が消えないようにします。PAD演奏の一部が変換できない場合も、アプリを開いている間は演奏全体を再試行できます。終了すると失われるため、追加を確認してから終了してください。
- **制作データ**　現行形式はschema 16です。schema 10〜15を読み込み、原音と加工履歴、Undo、ステレオの左右を保持します。さらに古い形式は原音救出の経路を使います。自動保存は3世代を保持し、必要な音源を検証できた最新の世代から開きます。復旧後に元の音源が戻っても新しい編集を優先します。再起動時は保存済みのPAD音源を読み込み、準備ができてから試聴を有効にします。読み込めなかった場合も曲を保存でき、画面から音源の再読み込みを試せます。復元中の停止や曲の切り替えで、前の音源が遅れて適用されないことを検査します。デスクトップのNEXTは同じ保存先の二重起動を防ぎます。保存中はOSのロックを取得し、別の画面による文書の入れ替わりを検出したら上書きを止めます。
- **音声と操作**　128 PADと1,024クリップを別々の音源で埋めた場合の再登録、再生中の割り当て、処理時間を計測します。16・64トラックの計測ではメモリ割り当ての発生位置、件数、最大値も残します。音声の更新と画面の読み取りが重なっても、試聴前の原曲の位置と音量を同時に記録します。ピッチやストレッチの試聴では、前の音の終了や編集の通知が遅れても新しい試聴を継続します。出力の再接続では前の音を再開せず、消音を含む監視音量を引き継ぎます。古い機器の書き込みや試聴の読み込みが終わる前に再接続しても、新しい出力に古い音声を流しません。ループ録音の試験は、合成出力を音声ブロックの境界で止めてPADを操作し、継ぎ目の前後に音が残ることを確かめます。リミッターは左右のピークをまとめて追跡し、従来の全走査とサンプル単位で出力を照合します。サンプルレート変換の左右同時計算とピッチ変更の初期化について、処理時間と出力の一致を確認します。CHOPの選択範囲やマーカーだけを変えるときは、再生中のPADを読み直しません。両端を続けて動かす操作、直後のUndoで範囲表示と再編集が元に戻ること、短い間隔で停止を繰り返したときの応答、ウィンドウ変更後のPADとタイムラインの幅、キーボード操作、録音と終了の競合を回帰試験に含めます。
- **Android / Windows**　[共通CI](../.github/workflows/ci.yml) でテスト、パッケージ、履歴検査と依存一覧を確認します。Kotlin 2.5.0とCompose Multiplatform 1.13.0を使い、CHOPの両端と音量のスライダーを全OSで共通化します。デスクトップの配布には対象OSとCPU用の描画ライブラリを同梱し、独立版を含めてJAR内の実装とハッシュを確認します。Mac・Windows・独立版の梱包前の全外部JAR、Windowsの配布ZIP内の描画ライブラリを実行用の依存一覧と照合します。AndroidのCompose BOMは2026.12.00、コンパイル用SDKは37.1です。最低対応はAndroid 10（API 29）、targetSdkは36を維持します。
- **iPadOS**　出力の切り替えが重なっても、再生位置と録音の開始時刻を同じエンジンの時計で読み取ります。[Appleホスト](../apple/README.md) と [Simulator CI](../.github/workflows/ipad-native-foundation.yml) があります。未署名ビルド、実機への署名導入、物理入出力は各々の結果で判断します。

## 使う・開発する

[最初の制作](../README.md) · [開発環境とモジュール](../CONTRIBUTING.md) · [確認方法](TESTING.md) · [配布条件](RELEASE.md)

## 実装と受入の状況

「統合済み」はソースの状態です。最新の配布物や全OSの実機受入を意味しません。過去の端末記録は、そのrevision・artifact・経路だけの証拠です。

| 段階 | mainの実装 | 残る受入 |
|---|---|---|
| 0–1 基盤・文書・build・CI | 統合済み。Previewのidentity/data・署名・公開面検査を分離 | 最新の対象artifactごとに検証 |
| 2 engine・4工程・制作通し | 統合済み。SOURCE/HAND独立、PAD、Undo、保存再開 | 実音・物理入力・正式切替。旧経路は保護試験と置換完了まで保持 |
| 3 取込・ライブラリ | ファイル/録音/オンライン取込、codec、Library、圧縮原音保全 | 実provider、対応範囲、完全source提供、正式署名・配布サイズ |
| 4 ビート | BPM/tap/swing、STEP/pattern、3連、LiveChop、WSOLA、Loop、trim済みWSOLA再伸縮 | 実端末のタイミング・聴感 |
| 5 ボーカル・歌詞 | LRC、take/comp/punch、区間練習、録音受理・復帰 | 物理マイク、route別補正後±5ms、聴感 |
| 6 作詞・TTS | Google提案の同意/費用/取消境界、構造歌詞、端末TTS | 実Google往復・価格/modelの確認、物理音。実送信の成功は未宣言 |
| 7 ミックス・FX | ミキサー、FX、24bit/STEM/LRC書出し、同一graph | 実音・64track性能・長時間underrun |
| 8 ピッチ補正 | 非破壊加工、原音/加工来歴、trim済み再編集、異なるrateを含むtrim済み保存版切替、保存再開 | 実音・人の品質受入 |
| 9 4パート分離 | 本番ORT経路、メモリ境界、取消、固定モデル推論。JVM既定HTTPSの初回取得/修復を実通信で確認 | 長尺/実曲品質、取得UIと他OSのネットワーク経路、実機受入 |
| 10 練習coach | 練習・履歴・掛合いの制作接続 | 実音・人の体験受入 |
| 11 仕上げ・1.0 | WASAPI、初回guide、配布/NOTICE基盤 | 正式署名/公証、完全source、実route/性能/VoiceOver/TalkBack、HUMAN_GO |
| iPadOS | Apple host、厳密な保存/資産、AVAudioEngine、4工程、構想、24bit WAV、Simulator/実機向けbuild入口 | Simulatorの導入と再起動、未署名の実機向けビルドをCIで確認。署名と所有iPadでの制作通しは未確認。未接続adapterは[Apple host](../apple/README.md)に明記 |

## 次に取り組む残課題

Issueを閉じることと、機能の実装完了は区別します。下記は未完のままmainで追跡します。実装時はこの順で関係する契約を読み、限定PRで更新します。

| 優先 | 課題 | 完了条件・次の作業 |
|---|---|---|
| P1 | 旧形式stagingの移行（旧 [#207](https://github.com/dj-thank/choplab-sampler/issues/207)） | 新形式はOS排他と完全な所有記録を導入し、異常終了後にquota回収→再試行できる。旧 `.pending-UUID`・不完全な小さな所有記録は所有を証明できないため保全し、quotaに数える。これらの移行は個別確認が必要。prefixだけの削除はしない |
| P1 | trim済み加工音の品質受入 | 非48kHzの保存版切替は全原音文脈の48kHz比較用資産を使い、WSOLAは基準cropを保持して再処理する。実WAV・archive・取消・Undoを検証。極端な伸縮率や実音の品質受入は残る |
| P1 | 64trackの実時間性能 | Linux合成p99=0.821ms・追加割当0・PCM欠落0は確認済み。不変のbypass判定を事前計算し、16trackのLinux render CPUは2対の比較で10〜14%減。64trackの差は計測幅内で改善未確定。Windowsの実出力へ無音を送る64FX/32同時clipの10分harnessは、artifact取得/検査並行時にp99=4.0713ms、render割当896bytes、softwareStarvation141672framesで未達。hardware underrunは未計測。負荷を欠いた旧測定や合成Macの短時間測定で代替せず、実pump条件で切り分ける。Mac/Pixelの10分underrunも未解決 |
| P1 | Macの日常制作受入 | main由来artifactで導入/通常終了/保存再開、実音/物理マイク/システム音、VoiceOverを確認。専用profileの検証済み配布物で実Macの署名整合・ウィンドウ起動を確認。日常制作・実音・物理マイク・システム音・VoiceOverは未確認 |
| P2 | iPadOSアプリ | 保存/資産・基本制作・構想のNative試験、実アプリのbuild/導入/再起動をCIへ接続。arm64だけを対象にし、app内の既知NOTICE/取得索引をsource revisionと照合。署名・所有iPad・物理音と未接続adapterの受入を継続 |
| P2 | 正式配布 | 通常版APKとWindows ZIPの実測値をCIのログで追跡。既定のAndroid依存だけでは50MBを超えるため、NEXTの候補は別途検証。Windowsの音声専用候補ではJavaのモジュールを配布ZIPで一度だけ圧縮し、展開サイズも記録。[RELEASE](RELEASE.md)の署名・公証・サイズ・完全source/NOTICEと実artifactのhashを確認。main更新から公開を推定しない |
| P2 | iPadの独立ピアノ練習（旧 [#255](https://github.com/dj-thank/choplab-sampler/issues/255)） | 要望として保存。両手・左右別の再生、速度・音量、再生/停止と秒数・時刻移動、練習専用のボタン割当と終了時の復元が必要。左右未分類のMIDIの扱い、動画との同期と音量の対象を決め、権利を確認した素材で実機検証する。未実装。 |

### 構想形成ワークスペース（旧 #221–#227）

テーマが未定の素材・独り言から「何を表現したいか」を育てる構想です。歌詞の自動量産とは区別し、原文・AI仮説・本人の採用を分離します。旧Issueの要件から新規実装した候補は、Android/Desktop/iPadの手動編集→根拠→採用→プレビュー→制作へ1Undoで適用、独立version 1の保存再開、許可ノートだけの文字列検索を接続しました。[実装契約](inception/README.md)と[評価境界](inception/EVALS.md)を参照してください。元ZIPは取得していません。providerは毎回の用途・model・料金上限の確認と同意を必要とし、実通信は未検証です。Androidの端末内ASRは対応端末だけで有効で、原音保存・Desktop/iPad ASR・JAM自動応答・意味検索・実機と人の受入は未完です。

| 順序・旧Issue | 実装と受入条件 |
|---|---|
| IN-01 / [#221](https://github.com/dj-thank/choplab-sampler/issues/221) | 要件から新規実装した素材/仮構想/関係/採用履歴、取消/古い応答拒否/明示適用の候補を正式Gradleで検証。元候補package（SHA-256 `67b26a58e3b2f71aa8dfc253348e3eca01111caecaefa342019169abca765355`）は未取得で、同一実装とは主張しない |
| IN-02A / [#222](https://github.com/dj-thank/choplab-sampler/issues/222) | 音楽projectのschemaと独立したversion付きローカル保存。原文/根拠ID/判断の保存再開、atomic publish、中断/破損/未知version/容量不足/過大入力の拒否。削除は索引/cache/Undo/autosaveへ伝播し、backup/provider保持は明示 |
| IN-02B / [#223](https://github.com/dj-thank/choplab-sampler/issues/223) | 既存4工程から明示入口。AIなしの手動作成/更新/Undo、原文と根拠の往復、0〜3案の比較/編集/採用/保留。連打/新入力/停止/画面閉鎖/workspace切替で旧応答を破棄。IME/長文/幅/キーボード/空・エラーを検証 |
| IN-03 / [#224](https://github.com/dj-thank/choplab-sampler/issues/224) | provider実接続は毎回同意・選択素材・整数費用上限・期限・取消境界を守る。strict応答schema、根拠/ID/revision、未知field/過大/二重応答/timeout/429を試験。自動retryなし。公式model/価格と意味評価を実providerで確認し、合成fixtureと分離 |
| IN-04 / [#225](https://github.com/dj-thank/choplab-sampler/issues/225) | テキスト縦断後に明示マイク入力とASRへ。原音/文字起こし/訂正を分離。QUIETは無応答、JAMも本人の発話境界だけ。停止でcapture/ASR/TTS/provider取消・遅着破棄。拒否/音楽かぶり/無声/不明話者/再開を実機検証 |
| IN-05 / [#226](https://github.com/dj-thank/choplab-sampler/issues/226) | 許可workspaceだけを横断検索。類似/対比/変化/補完に根拠。傾向は仮説→本人確認→適用、編集/解除/削除。候補表示を採用扱いせず、今回の好みやAI生成文から人格を推定しない。通常/違う案と小さい評価集合で価値を確認 |
| IN-06 / [#227](https://github.com/dj-thank/choplab-sampler/issues/227) | 選択した構想snapshotと素材IDだけをプレビュー→明示適用→1Undoで歌詞/制作へ。テーマ未定→素材→呼出し→根拠→修正→採用→保存再開を通す。歌詞を作らず構想が明確になる体験も独立に受入 |

各Issueの元の受入条件はリンク先に保全しています。原文・音声・認証情報をログ/公開repositoryへ置かず、送信/音声/長期学習は別々の同意です。既存4工程とSOURCE/HAND・音声engine・制作dataを保持します。

## 検証の根拠

現在の変更には同じコミットのCIと成果物のハッシュを使います。[検証手順](TESTING.md) に従い、端末、オンライン提供元、公開条件、人の使い勝手を個別に確認します。過去の結果と課題の詳細は [2026年10月25日の検証記録](https://github.com/dj-thank/choplab-sampler/blob/0c5a2a26a4c006365bbd36e22791d98a7e49fd1c/docs/ROADMAP.md) に残しています。

## 正本と固定条件

製品要件は [PRODUCT](PRODUCT.md)、画面は [DESIGN](DESIGN.md)、保存/job所有は [ARCHITECTURE](ARCHITECTURE.md)、音は [AUDIO](AUDIO.md)、任意AIは [AI](AI.md)、判断は [ADR](adr/) に置きます。

元の4工程・大きな4×4 PAD・案2の連動配置・SOURCE/HAND独立を保持します。5画面カードへの全面刷新は採用しません。元音・stereo・start-inclusive/end-exclusive frame・Undo・既存dataを保護し、renderで割当/lock/I/Oを行いません。開発者の担当や古いセッション手順を現在の利用者指示より優先しません。

## 要求を落とさない対応表

| 要求 | 正本・担当段階 | 受入の焦点 |
|---|---|---|
| 日本語「おとひろい」/英語「Earth Song」、内部ChopLab | [DESIGN](DESIGN.md) / 1C–2B | resource/実APK/Windows/title、2段label廃止、Preview識別 |
| Android10+・Windows・Mac、iPadOS対応再開 | [ADR8](adr/ADR-0008-mac-function-parity.md)・[ADR10](adr/ADR-0010-ipad-native-support.md) | OS別の実装・配布・実機受入を区別 |
| 元の4工程とPAD/自由配置の編集構成 | [PRODUCT](PRODUCT.md)・DESIGN / 2A–2B | stateを伴う制作通し、狭画面/横/font1.3/2.0 |
| 既存のライブchop/Undo/合成drum/安全策 | PRODUCT・[ARCHITECTURE](ARCHITECTURE.md) / 2B-2 | 機能別の移植・意図的廃止・未完をPRへ列挙 |
| 128PADをA–H×16へ、役割/名前/色自由 | PRODUCT・DESIGN / 2B–4 | selection/identity、保存、音数、scroll/input |
| 統一DSP・高音質・元音保持 | [AUDIO](AUDIO.md) / 2A–7 | 同一命令/seed/block一致、左右/headroom、帯域/alias/click/tail/ディザ |
| 1–8小節と表示16/32/64列の分離 | PRODUCT・AUDIO / 4 | 4/4・16分8小節=128step、tick/3連/録音補正 |
| 歌詞を見て自分で歌う、take/comp/punch | PRODUCT・AUDIO・DESIGN / 5 | mic/伴奏clock、同期行、count-in、route補正、非破壊編集 |
| 作詞、TTSをbeatへ、練習相手 | [AI](AI.md) / 6・10 | 提案/試聴/適用/Undo、構造/かな検証、timingとscore根拠 |
| mixer/FX/pitch補正/4stem | AUDIO / 7–9 | mix graph/出力点、tail、bypass品質、実model/長尺メモリ |
| NEXTの現行schemaと旧音声救出、autosave保持 | ARCHITECTURE / 2A–2B | 1–7実fixtureから開始、8/9は別fixture合格時のみ。atomic save/3世代/Undo資産、取消・容量不足・再試行 |
| Spotify/YouTubeを両OSへ残し改善 | PRODUCT・[PRIVACY](../PRIVACY.md) / 3 | 選択だけ取込、候補確認、metadata≠音声、実scope/mode/terms、失敗時local継続 |
| 正式arm64 APK≤50MB | [RELEASE](RELEASE.md) / 3・11 | release/R8で計測。emulator ABIは別。初回DL/cacheを別欄 |
| Windows初期zip≤200MB、最終≤150MB目標 | RELEASE / 3・11 | 同じ圧縮方式/variantで比較、展開/初回DL/cacheを別計測。音質を下げて達成しない |
| 短いルール、PR/CIに根拠、single writer | [ADR7](adr/ADR-0007-concise-development-governance.md)・[TESTING](TESTING.md) / 全段階 | 一つのcurrent index、適切な検証、fresh readback、機密混入0 |
| 保留候補: MIDI/DDJ-200/歌唱AI/声複製/ASR/store/cloud | PRODUCT / 今回対象外 | adapterの余地だけを残し、完成範囲へ混ぜない |

## 整理と履歴の入口

旧版の履歴、過去のPR・Issueと保存タグは [移行元](https://github.com/dj-thank/choplab-sampler/tree/0c5a2a26a4c006365bbd36e22791d98a7e49fd1c) から参照できます。新しい作業では開発対象の `main` に対して短いブランチを使い、統合後に片付けます。過去の端末情報・制作ファイル・署名鍵は移行対象に含めません。
