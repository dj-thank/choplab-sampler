# アーキテクチャ

現行0.18.0と再構築の設計を分けます。採用・移植・廃止の進捗は [ROADMAP](ROADMAP.md) が管理します。

## 現行の境界

| Module | 0.18.0の責務 |
|---|---|
| `shared` | Compose画面、sampler/domain、ProductionCommand reducer、ProductionSession、共有DSP primitive |
| `jvm-core` | Android/Windowsのarchive・autosave・WAV/export・library・online取込・分離 |
| `app` | Android ViewModel、AudioTrack、MediaCodec、AudioRecord、SAF、Playback Capture |
| `desktop` | Windows controller、Java Sound、native dialog、provider UI、WASAPI endpoint probe |

編集の計画→必要な副作用→commit/cancelを維持します。PROJECT/SESSION/NONEを分け、失敗した停止や読込を編集成功として公開しません。2つのcontrollerとreal-time/offline voice実装は残っており、共通primitiveを使うことだけでは統一engine完成になりません。

`PcmAudio`はsample rateと1/2channelのPCM16を保持し、PADは同じaudioの範囲を参照します。フレーム範囲は `[start, end)`。波形用mono投影は音声channelを置き換えません。schema7 writer/1–7 readerは現行の保存境界です。schema8/9の後続ローカル実験を基準mainへ読み込み済みと扱いません。

## 目標の6 module（段階2から追加）

| Module | 責務と依存 |
|---|---|
| `engine` | 純Kotlin DSP、EngineCore、voice/sequence/mix/scratch。標準library以外のruntime依存なしを目標 |
| `core` | engine＋coroutines/serialization。Project、Intent/Reducer/EditSession、Studio、ports、取込・歌詞timing、全hostが共有するstrict制作JSON（`persistence.ProjectJson`） |
| `ui` | 共通Compose画面・部品・ja/en resources。coreのstateを描画しintentを送る |
| `jvm` | core portsの保存、asset、network、AI、ONNX、WAV実装 |
| `app` | AndroidHostがcore/ui/jvmとOS driverを組み立てる |
| `desktop` | DesktopHostがcore/ui/jvmとWindows driverを組み立てる |

依存は `ui → core → engine` と `jvm → core`。OS参照をengineへ入れず、DI frameworkは導入せずhostで組み立てます。旧moduleは移植が合格するまで残します。既定のKMP対象はAndroid/JVMです。[ADR10](adr/ADR-0010-ipad-native-support.md)のiPadOS再開では、共有3moduleにNative targetを追加し、Apple hostがcore portsを実装します。制作JSON（`ProjectJson`）はcore commonでJVMと共有し、JVMのFileAssetStore/ArchiveCodec/StreamingEnginePortに相当するApple実装と、Nativeの同期・lease・音声出力の検証は別途必要です。

## 状態・時刻・仕事の所有

`Project`は不変の保存文書。`Intent → Reducer → EditSession` がrevision、結合キー、最大100段のUndoを管理します。Studioが唯一の振る舞いの持ち主となり、文書・選択・job・playback stateを分離します。coreは型のある `Notice` で結果を伝えます。画面が `dispatchForResult` の返答を直接表示する場合、Studioは同じ返答を画面への通知 `announcements` から除きます。録音の再試行が成功した後、先の取り消しが表示に戻るのを防ぎます。読み込み・保存・書き出しの完了は別途通知し、診断用の `notices` には返答も残します。

AndroidではViewModelが起動中のセッションを受け取るまで、生成側が終了処理を担当します。「戻る」や画面の破棄が先になった場合は音声エンジンを解放し、未使用のセッションから最終保存を行いません。画面の回転ではViewModelを引き継ぎます。

デスクトップとAndroidでは終了時に音声出力を閉じ、未完の読み込みを取り消します。音源の準備とファイル処理の後始末には2秒の猶予を設け、応答の遅い提供元が残るときは終了後に処理を引き継ぎます。デコーダーは利用中の処理が戻ってから閉じます。まだ実行されていない読み込みを取り消した場合も、結果待ちの全リクエストへ通知します。

自動保存からPADのある曲を復元したときは、Studioが最初の再生プログラムを準備します。準備中も停止、終了、曲の切り替えを受け付けます。エンジンから適用完了の応答が来るまではPADを鳴らせません。読み込みが失敗しても文書を開いたまま保存と再試行ができます。復元だけでは再生もUndo履歴の追加も行いません。iPadでは初回の音声出力の初期化を最長15秒待ち、再生指令の応答期限とは分けています。音声出力が無効な場合も編集できます。

原音の選択範囲・マーカーだけの変更と歌詞だけの変更は、文書の版番号を進め、再生プログラムを維持します。範囲変更を続けたときは操作ごとに予期する文書の版番号を添えて送り、別の編集が先に確定した場合は古い操作を拒否します。確定済みの結果がまとめて届いても、原音の識別子・直前の範囲・操作の拒否回数を照合してから後続のドラッグを反映します。先の編集が拒否されたときは、Undoでたまたま同じ版番号と範囲に戻っても、続けて送られた古い操作を適用しません。

- UI/main: intent受付、状態と必要な表示の更新。表示の時計はLiveReadoutを描画へ橋渡しする。
- Studio/control: producerを一つへ集約。命令に絶対 `effectiveFrame` と順序IDを付ける。
- render: ControlRingを読み、命令/Program変更のframeでblockを分割。EventRingは適用frameを返す。late/overflow/Stop優先/取りこぼし/再同期を定義する。
- worker: decode、prefetch、network、推論、録音書込み、保存、offline render。job IDとproject revisionでcancel後やproject交換後の応答を拒否する。

音声クロックが主時計です。tick（960/四分音符）とframeの変換は端数を保持。LiveReadoutは整合した小さなsnapshotで、原子変数を読むだけで再描画が発生すると仮定しません。render内にI/O・ロック・確保を持ち込まず、実際のJVM/ARTで測定します。

## 音声資産と保存（NEXT schema16の契約）

- NEXTのwriterはschema16、readerはschema10–15を明示移行して16を読む。schema13のmixer graph・schema14のピッチ補正recipe・schema15のBEATテンポ伸縮の来歴を保持し、16では比較用の正規化原音hashと伸縮cropの基準範囲を加える。旧schemaに後続fieldを混ぜず、未知field・欠落・型違いを拒否する。旧アプリのschema7 writer/1–7 readerと別に扱う。構造化歌詞は曲名・言語・section名/種別/小節数、行IDと本文snapshotに結び付く読み・再計算したモーラ/韻を保存。word時刻はMANUAL/RETURNED/ESTIMATEDを保持する（[ADR9](adr/ADR-0009-structured-lyrics-and-timing.md)）。鍵・prompt・provider session・cache pathは保存しない。
- BEATの伸縮来歴は対象PAD/clip ID、元hash/native範囲、結果hash/範囲、素材/曲のmilliBPM、algorithmVersionを最大256件保存する。結果は元hashを`derivedFrom`に持つ必須float WAVで、原音と結果をarchive・自動保存・Undoから保護する。1:1は元asset/native範囲をそのまま参照する。後のBPM変更はrecipeを書き換えず、元音からの明示再処理だけを1Undoで確定する。試聴・準備中の状態は文書に保存しない。
- トリム済み伸縮の再処理では、全結果に対するcropの整数端点と基準frame数を保存する。倍率変更はこの基準から直接丸め、前回の丸め値へ倍率を重ねない。1:1でもcropがある場合は全原音文脈の48kHz float結果を使う。非48kHzのピッチ原音切替は初回だけ全原音文脈を48kHz stereoへ正規化し、そのhashをrecipeと同じ1編集で保存する。正規化原音も必須資産としてarchive/autosave/Undoに保持する。
- 声の各takeは録音資産と絶対48kHz開始位置を候補として保持し、通常clipを移動・削除しても失わない。compは選んだtake ID、start-inclusive/end-exclusiveの絶対frame、歴史的な歌詞行ID、確定したrender資産を保存する。歌詞の後編集や消去から選択レシピを推測し直さない。候補録音と通常配置は1Undo、明示comp適用は別の1Undo。必須資産はhash検証してarchive/autosave全世代とUndo参照から保護する。
- 単音voiceのピッチ補正はclip ID、元資産hashとnative範囲、補正資産hash、key/scale/amount/retune/vibratoとalgorithm versionを保持する。準備・A/B試聴は文書を変えず、明示適用と保存済み原音/補正の切替はそれぞれ1Undo。再補正は保存した原音から行い、元take・配置時刻・左右・長さを保持する。原音と補正資産をarchive/autosave/Undoの参照から保護し、低信頼・無声・補正量0で変更がない候補は派生資産を確定しない。
- `.choplab`: 先頭 `project.json`、`assets/<sha256>.<許可拡張子>`。元圧縮素材、編集/録音/生成float32 WAV、再生成可能PCM cacheを区別する。manifestから必須/派生/再生成可能を判断し、含まれるbytesをhash検証する。
- AssetStore: 短いPADはresident、長い伴奏/歌はworkerのprefetch＋paged PCM。共有128MiB ledgerへcache・program/SOURCEのlease・作業copy/窓/ringを先予約し、非active LRUのみ解放。予約失敗はtyped拒否。page missはrenderでI/Oせず無音/typed通知、READY/FAILEDとReloadをhostへ返す。Reloadは文書revision/Undoを変えず自動再生しない。native30,000,000frame・1GiBの資産/disk scratch制限、managed PCMとOS/推論RAMの区別は[AUDIO](AUDIO.md)に従う。
- 自動保存は音源を一時ファイルに書き、同期・検証して確定してから、参照する文書を3世代で更新する。世代を入れ替える際、文書が読めない場合や必須音源が欠けている場合は、元の文書を同じフォルダの `retained-unreadable-*.json` に退避する。退避した文書は自動で開かない。復旧時は音源と文書をまとめて保全し、別の作業場所で確認する。
- Asset lifetime: Undo/Redo、autosave全世代、実行中jobが参照する資産を保持。GCはrender外で、参照保護・中断復旧の検証後に導入する。
- NEXTの元資産の許可拡張子はWAV/MP3/FLAC/Ogg/Opus/M4A/AAC/AIFF/AIF/MP4/WebM。コンテナ内の音声を検証し、元bytesを保持する。追加形式を含む制作は、その形式に対応したNEXTで開く（古いNEXT readerは未知の拡張子を拒否する）。
- Import validation: 未知schema、path traversal、case衝突、重複ID/entry、不整合hash、ZIP bomb、過大size/frame、非有限値を拒否。拡張子・metadataだけを信頼しない。
- Legacy salvage: schema1–7をまず実fixtureで音声救出。schema8/9は別履歴のfixtureが揃った場合だけ追加し、対応を自称しない。hash・frame長・channelを照合し、元を保持。容量不足・cancel・再試行は再実行可能にする。

PreviewはAndroid package/authority/deep link、Windows設定/autosave/library/cache/lock領域を分離します。正式な同一データ領域切替でのみ旧autosaveを `legacy/` へ退避し、Previewから旧アプリの私有データへ直接入れるとは仮定しません。

## 移植と判断

ProductionCommand/Sessionはcore edit、モデルはcore doc、mailbox/voice ownership/DSPはengine、zero-crossing/合成drumは共通実装へ移します。archiveの保護機能と振る舞いテストは意味を保って移植します。新旧の小さい制作経路が通ってから旧codeを削除します。

JDK21・Java/Kotlin target17、CMP更新、NewPipe、YIN/PSOLA、WASAPI等は段階ごとの候補です。versionの存在だけでこのrepositoryの互換性を保証しません。pure Kotlin engineが計測条件を満たさなければ、全面UI配線へ進む前にADRで再設計します。C++/Oboeへ自動的に切り替えません。

歴史的判断は [ADR1](adr/ADR-0001-production-command-effect-seam.md)、[ADR2](adr/ADR-0002-production-session-transactions.md)、[ADR3](adr/ADR-0003-audio-parity-primitives.md)、[ADR4](adr/ADR-0004-pattern-master-parity-gate.md)、[ADR5](adr/ADR-0005-guided-first-screen-flow.md) に保持します。旧4画面など置換する契約は新要件の受入まで現行に適用し、[ADR6](adr/ADR-0006-android-windows-focus.md) / [ADR7](adr/ADR-0007-concise-development-governance.md) とROADMAPで変更を明示します。
