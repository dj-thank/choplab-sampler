# iPadOS host

`apple` は共有 `ui → core → engine` を実際の UIKit アプリへ接続します。
既定の Gradle graph には含めず、`-PchoplabIosPreview=true` で有効にします。
Swift の入口は `app/AppDelegate.swift`、共有画面の入口は `MainViewController.kt` です。
この host の最小 OS は iPadOS 18 です。デコーダーは明示的な `AVAudioFile.close()` を使います。
実機・Simulator とも arm64 専用です。Xcode の `ARCHS` を arm64 に固定し、宣言していない x86_64 target を選びません。
4 工程・大きい PAD・独立した SOURCE/HAND と mixer/FX は共有 UI/EngineCore を使います。

## 接続している機能

| 機能 | 実装と境界 |
|---|---|
| 再生 | AVAudioEngine/AVAudioPlayerNode、48 kHz stereo float、独立した SOURCE/HAND/曲。出力がない場合は編集のみで、再生要求は失敗を返す |
| 素材 | UIKit のコピー取込、WAV PCM16/24/float32、その他は AVAudioFile が実際に開ける mono/stereo format。元 bytes をそのまま保持 |
| Chop/PAD/曲 | 等分・attack chop、テンポ/キー候補の解析、PAD 変換、step/pattern、note repeat、内蔵ドラム音源、共有 mixer/FX |
| 保存 | 全 bytes SHA-256、サイズ・音声メタデータ、隠しファイルを含む quota、リンク拒否、厳格 ZIP、現行共通 schema、3 世代の原子的 autosave |
| 出力 | EngineCore のオフライン描画から 24-bit WAV。Files の Documents 保存と共有 sheet |
| 再開 | 必要資産を検証して復元。全 autosave が読めないときは保全して通知。開き直した後の新編集から Undo/Redo |
| 構想 | 独立した version 1 ノート。原文・訂正・案・判断を保存、採用案を制作タイトル/歌詞へ明示適用し制作の Undo で戻す。音声入力と AI provider は未接続 |

PCM は一つの 128 MiB 予算で resident/copy/resample/作業領域/出力を確保前に予約します。
Xcode の署名前の build phase で既存の LICENSE/NOTICE と取得索引を app 内の `source-notices/` へ入れ、検証時に source revision と各 bytes/hash を照合します。これは既知の本文と取得先の同梱であり、全依存の対応 source や正式公開の受入を完了したという宣言ではありません。
長い素材の paged PCM は未接続で、収まらない処理は失敗を返します。元ファイルは失いません。
マイク、録音 count-in、punch/comp、練習/pitch/coach、TTS、分離、library/provider、
stem export、system audio capture は未接続です。共有 UI の availability は false/null で、
成功した録音や音源を作ったようには扱いません。全制作機能の完成を意味しません。

## ローカル確認

JDK 21 と Android SDK を設定して repository root で実行します。Windows は `gradlew.bat` を使います。

```sh
./gradlew --no-daemon --max-workers=1 --console=plain -PchoplabIosPreview=true :apple:desktopTest
python3 scripts/check_repo.py
```

`desktopTest` は共通 WAV/予算・起動時資源回収の単体試験です。Apple API・実アプリの成功を証明しません。
Apple の確認には ARM64 Mac、対応 Xcode/iOS SDK と iPad Simulator が必要です。Xcode は [gradle.properties](../gradle.properties) の版番号とビルド番号からInfo.plist を生成します。Simulator用・実機用の両方で、完成したアプリの値と照合します。Compose 1.13.0 はiPadでも起動後に [Info.plist の設定を検査します](https://github.com/JetBrains/compose-multiplatform-core/blob/v1.13.0/compose/ui/ui/src/iosMain/kotlin/androidx/compose/ui/uikit/PlistSanityCheck.ios.kt#L29-L50)。`CADisableMinimumFrameDurationOnPhone` は真偽値の `true` を指定し、生成時とパッケージ検査時に確認します。

```sh
./gradlew --no-daemon --max-workers=1 --console=plain -PchoplabIosPreview=true \
  :apple:linkDebugFrameworkIosArm64 :apple:linkDebugFrameworkIosSimulatorArm64 \
  :apple:iosSimulatorArm64Test --device "$CHOPLAB_SIMULATOR" \
  --tests 'com.choplab.apple.AppleCodecTest' --tests 'com.choplab.apple.AppleStorageTest' \
  --tests 'com.choplab.apple.AppleStudioFlowTest' --tests 'com.choplab.apple.AppleResourceOwnershipTest' \
  --tests 'com.choplab.apple.AppleInceptionStoreTest'
python3 apple/scripts/build_simulator.py --device "$CHOPLAB_SIMULATOR"
python3 apple/scripts/build_device.py
```

`.github/workflows/ipad-native-foundation.yml` は共有 Native 試験に加え、
このアプリの unsigned Simulator build、install、画面構成後の起動/再起動 readback、
ARM64/iOS Simulator identity と Compose リソース、package bytes/hash を検査します。
CI は2台のMacで検証します。最初のMacでネイティブテストと両方のアプリのビルドを実行し、2台目のMacで同じコミットとSimulator用ZIPのSHA-256を確認します。別のビルドは使いません。展開時にパス、ファイル形式、実行権限を検査し、アプリ内のライセンスと版番号をもう一度照合します。

- `choplab-ipad-native-foundation-evidence` の `outcomes.json` と `native-results.json` でビルドとテストを確認します。
- `choplab-ipad-simulator-evidence` の `outcomes.json` と `app-results.json` で実際の起動と制作結果を確認します。ジョブ間の転送用ZIPに実行確認は含まれません。成功後のアプリは `choplab-ipad-simulator-app` にあります。
CIではアプリのインストール後、起動前にシミュレーターの表示とメモリ負荷を確認します。事前確認の画像は残しません。共有MacでのOS操作には `simctl launch` と `simctl terminate` の各コマンドで最大180秒を確保します。コマンドの時間切れは失敗とし、ジョブ内で再試行はしません。起動応答後の画面確認は90秒、終了応答後の旧プロセス消滅確認は30秒が上限です。アプリの起動記録には、編集領域の幅・高さが正になり、次のフレームが進んだことを含めます。初回の制作と原音を確認し、起動したアプリの終了を待ってから同じ保存先で再起動します。初回と再起動のそれぞれで画面表示後に10秒間、さらに復元した編集画面の取得前後と終了直前にもプロセスの生存を確認します。起動ごとの確認結果が書き出されない場合、プロセスが途中で消えた場合、前回の結果が残っているだけの場合は失敗します。画像の取得とプロセスの存在だけでは、画面内容や操作への応答は確認できません。ビルド時は `xcode-app.log`、起動や再開の失敗時は `simulator.log` で段階と経過時間を確認します。取得できた場合に限り、メモリ使用量と終了理由の分類を記録します。未署名の実機用ビルドは別に検査します。
`AppleStorageTest` は合成左右音源の取込→chop→PAD→曲→24-bit WAV→保存→再開→新編集 Undo/Redo と
破損・unknown schema・ZIP 不整合・quota・無出力・PCM 予算拒否を実行します。
`AppleStudioFlowTest` は production の `IosBackend` と `Studio` actor を起動し、
実 AVAudioEngine route が得られると SOURCE/HAND/曲を操作し、実 player の buffer 消費を確認します。
出力が得られない Native テスト runner では再生の拒否を検査し、export/archive/autosave の終了再開まで進みます。
テスト成功を音声出力の成功とは扱わず、`native-audio-capabilities.json` の `livePlayback` を確認します。
アプリ自身の出力状態は `app-capabilities.json` に別記録します。起動確認だけでは再生確認になりません。
両方に失敗段階・error domain/code・sample rate/channels を記録し、端末名や識別子は含めません。
予期しない driver 例外は利用不能とみなさず失敗にします。偽出力へ置き換えず、聴感は実機で確認します。
`AppleResourceOwnershipTest` は起動途中の取消、初回再描画前の終了、公開失敗時の資源回収を検査します。
autosave の復元が古い有効世代へ戻っても新編集を保存し、上書き先の読めない世代は別名で保全します。

構想は同じ profile 内の `inception-v1/` へ保存し、音楽制作の autosave/archive へ混入しません。
SHA-256 付き UTF-8 封筒、32 ノート/各 256 KiB/総 8 MiB、revision CAS、プロセス内排他と OS file lock を使います。
読めない既存版・未知 version・一時コピーは保全して失敗を返し、完全に検証できた一時コピーだけを回収します。
`AppleInceptionStoreTest` は再開、同時保存競合、容量不足、同サイズ破損、未知 version、UTF-8/パス、
削除と保存失敗の保全、実 controller から制作への適用/Undo を Native 上で確認します。

## 署名と所有 iPad での確認

CI の `ChopLab-iPad-Simulator.zip` は実機へ導入できる IPA ではありません。
`ChopLab-iPad-Unsigned-Device.zip` は arm64/iPhoneOS 向け `.app` の build・構造・hash を確認した成果物です。
署名・provisioning・実機導入を含まないため、その zip も直接 iPad へインストールできません。
`device-app-results.json` の source revision を使い、ARM64 Mac、iPhoneOS SDK を含む Xcode、
JDK 21、Android SDK platform `android-37.1` / build-tools `36.0.0` を準備します。
`JAVA_HOME` と `ANDROID_HOME` を設定してから、repository root で次を実行すれば未署名 build を再現できます。

```sh
python3 apple/scripts/build_device.py
open apple/ChopLab.xcodeproj
```

署名担当が `apple/ChopLab.xcodeproj` を Xcode で開き、`ChopLab` scheme と所有 iPad を選択し、
Signing & Capabilities の Team とこの Preview 用 bundle ID を設定して build/run します。
鍵・provisioning profile・Team の秘密情報は repository や CI artifact へ追加しません。
保存領域はアプリ内 `Application Support/ChopLab/next-v10`、持出しは Documents です。
別アプリの既存保存領域や署名を変更しません。

Simulator の実アプリ検証では、毎回生成する32桁のrun IDと起動nonceの両方を要求し、
通常の `next-v10` を開かない専用profileで合成音源を使います。実アプリ内で原音bytesの取込、
chop/PAD/曲配置、実AVAudioEngineのbuffer消費、SOURCE/HAND/曲の独立、24bit書出し、
archive/autosaveを確認してから画面を構成します。OSでアプリを終了し、同じprofileを新プロセスで復元し、
原音hashとarchiveを照合して新編集のUndo/Redoを行います。失敗・出力不可は成功へ置き換えません。
通常起動や従来のreadiness nonceだけでは、このfixtureを選択しません。
`app-results.json` の `studioAcceptance` と消費frame増分を確認してください。物理音の聴感は含みません。

実機担当は次の 5 点を source revision・実アプリ hash・OS/route と一緒に記録します。

1. 左右が異なる所有素材を Files から取り込み、元 bytes の hash を保存/再開後も照合する。
2. SOURCE を再生したまま HAND を操作・解除し、SOURCE と曲の位置が独立して保たれることを聴く。
3. PAD と曲配置から 24-bit WAV を書き出して共有し、終了→再起動→新編集 Undo/Redo を確認する。
4. 出力 route の喪失・割込・背景化で停止し、再接続操作後に意図せず自動再生しないことを確認する。
5. 回転・可変幅・大きい文字・VoiceOver を実際に操作し、未接続機能と失敗表示を確認する。

Simulator の起動は実機音声・マイク権限・VoiceOver・provider・署名配布・人の受入の証拠にはしません。
rollback は変更 commit の revert または opt-in の解除で行い、素材・制作は削除しません。
