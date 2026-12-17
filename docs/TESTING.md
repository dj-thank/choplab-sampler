# 検証の契約

変更の影響に合う最小の意味ある試験から始め、必要なCIを完了して差分を確認します。結果の索引は [ROADMAP](ROADMAP.md)、詳細はrevisionに束縛されたPR/CI artifactに置きます。同じ入力の無変更な高コスト試験を毎回やり直す必要はありません。

## 層と言えること

| 層 | 言えること | 言えないこと |
|---|---|---|
| LOCAL unit/host/DSP | reducer、範囲、保存、取消、fixtureに対する音声差/性能 | 実端末の音・権限・provider・主観品質 |
| Compose / ImageComposeScene / Xvfb | state、geometry、semantics、合成入力、48dp、選択した画面 | native dialog、physical touch、マイク、読み上げ |
| Android instrumentation / framework node / emulator | Android frameworkのnode/action/gesture、選択したemulator上の動作 | TalkBackが実際に何を読むか、物理音・route品質 |
| DEVICE | 指定bytes・機種・routeのinstall、lifecycle、音声/録音/割込み | 全機種保証、人間の品質評価 |
| PROVIDER | 実アカウントの指定操作と結果・拒否/取消 | 公開配布の適合、人間の受入 |
| PUBLIC | 公開先からのversion/signature/hash/内容readback | 実機品質、Human GO |
| HUMAN_GO | 人間による試聴、TalkBack、操作感、製品受入 | 全自動回帰の代替 |

`LOCAL_PASS → DEVICE_PASS → PROVIDER_PASS → PUBLIC_PASS → HUMAN_GO` は別の境界です。必要な層を省略・昇格せず、scopeと未確認を併記します。historical receipt、画像、health応答、子agentの文章は新しい上位passではありません。

Google作詞の個別session受入は、`GoogleLyricAdmissionTest` の整数費用上界/未知条件/通貨/期限/overflow/1回消費と、`GeminiLyricProviderTest` の送信直前失効・0 POST・取消/timeout後の再利用拒否を確認します。`GeminiLyricFlowTest` は通常Desktop hostが両host共通bridgeへ渡す確認recordからowned fake HTTPを1回だけ呼び、schema/かな→preview→明示1Undo→archive/autosaveと元文書/音声revision、鍵/本文/確認条件の非保存を検査します。`LyricProposalControllerTest` と日英wide/compactの `LyricProposalPanelTest` は既定UNVERIFIED、条件変更時の同意解除、課金上限表示、古いrevision/取消/遅着を保持します。合成価格/合成modelは利用者の条件や実価格ではなく、Android compileや共有bridge試験も実provider/実Android受入へ昇格しません。

Windows 音声専用 FFmpeg 候補の実行受入は、package された `tools` directory を指定して行います。隔離 Python に `python -m pip install -r config/windows-audio-acceptance-requirements.txt` を入れ、`python scripts/acceptance/windows_audio_tools.py --tools <app-image>/tools --work <new-private-directory>` を実行します。既存 `native_audio_codecs.py` を再利用して 11 codec・24bit/先頭末尾・左右極性・delay/end trim・44.1→48kHz・range seek・legacy converter と原本 hash を検査します。追加は実 CLI の 221 decoder/86 encoder と protocol/filter 名、Rubber Band の有限非無音出力、生成した一時 CA による loopback HTTPS の全 PCM 一致と不信 CA 拒否、同梱 yt-dlp→同梱 FFmpeg の MP3 後処理だけです。一時秘密鍵は試験後に消し、利用者の trust store や既存 profile を変更しません。

この receipt は実行した個別 fixture の LOCAL 結果です。通常 EXE の終了再開、制作を通した全新機能、実モデル分離、QuickJS EJS、実 audio endpoint、provider、署名・公開・Human はそれぞれ既存の別 gate で追跡します。Mac の同 helper の部分試験を Windows 成功へ転用しません。cross-build、対応 source/hash と公開面検査の成功だけで audio runtime を既定に切り替えません。

## 0.18.0 moduleのコマンド

checkoutのJDK/SDKを設定してrepository rootから実行します。Windowsは `gradlew.bat`、他hostは `./gradlew` を使います。

```powershell
.\gradlew.bat :shared:desktopTest :shared:testAndroidHostTest :jvm-core:test :desktop:test
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
.\gradlew.bat :desktop:packageWindows
```

`:desktop:installDist` は、Composeの `Composer` と `Saver` が指定版の実装入りJARに1組だけあり、OS・CPUに合うSkikoのライブラリと同梱のSHA-256が一致することを確認します。MacとWindowsでは梱包用JDKとGradleのCPUを照合してからアプリを作り、起動を検査します。デスクトップのCycloneDX依存一覧には実行用とWindows配布用の構成を指定し、開発専用のホットリロード環境を除きます。独立版とWindowsのCIでは梱包前の外部JARと依存一覧をSHA-256と個数で双方向に照合し、欠落・重複・別の描画ランタイムの混入を検出します。Windows版ではONNX RuntimeをWindows用に絞り込む前のJARをこの検査に使い、配布ZIP内の描画用JARも別途照合します。

試聴の検査では、切り抜き後に以前の処理中通知が届く場合も、現在の録音・保存状態をもとにピッチとストレッチの試聴を判定します。同じ原音で試聴を入れ替え、前の終了通知を遅らせたときの継続と、停止時の位置・音量の復元を確認します。LiveChopでは合成出力を1ブロックずつ進め、遅延の読み取りが3回連続で競合しても同じ出力先の手動補正が保持されることを検査します。

出力機器を開く途中、音声を一部だけ書いた直後、試聴の読み込み中、原曲の位置を復元した直後に出力を切り替えます。旧機器の残りの音声と遅れて届く障害通知を破棄し、明示した停止が自動復旧で取り消されないことを確認します。位置と音量の復元に失敗したあと、切断の通知を処理する前に同じ形式で再接続しても、再生を止めたまま復元を完了し、原曲を再び操作できることを検査します。

デスクトップの画面テストでは、Composeの遅延処理と同じSwingイベントスレッドで画面を作成し、描画から破棄までを実行します。NEXTでは画面の検査や破棄に失敗しても、音声や保存先の解放を呼び出し元で実行します。

ループをまたぐ録音だけを再検査するには `./gradlew :desktop:test --tests 'com.choplab.desktop.next.NextLoopOverdubTest.nextPassAudio*' --rerun` を使います。合成出力が44,000フレームに届いた最初のブロックで止まり、PADの押下と解放をエンジンが受理するごとに進めます。先頭と末尾のPCM、次周の再生、1回のUndoとRedo、原音の保存、再起動前後の24bit WAVの一致を確認します。失敗時はデスクトップ試験のログで、該当する判定とスタックを確認できます。

関連するUI suiteと公開surface/配布検査も選びます。新module/Preview variantを追加したPRで実在するtask名をROADMAP/CIへ反映し、全体 `check`だけで全module実行とみなしません。文書だけならリンク、契約の整合、機密/個人path、必須CIを確認し、fresh buildと報告しません。

Linux emulator gateの `python3 scripts/run_android_instrumentation_gate.py` は、Gradle起動前に `app/build/outputs/androidTest-results` と `app/build/test-results/connected` の通常XMLだけを除去します。前回の結果が必要なら実行前にbuild外へ保管します。repository/app/build自体がsymlinkなら起動前に拒否します。結果のsymlinkとhost unit report・診断logは除去せず、除去失敗は起動前に停止します。新しいXMLの欠落・0件・failure/error/skip、Gradle失敗はそれぞれ拒否し、古い成功結果を今回の受入に使いません。host回帰は `python3 -m unittest scripts.tests.test_android_instrumentation_gate scripts.tests.test_instrumentation_summary` で実行でき、emulatorや実端末の受入とは別です。

### ローカルGradleの反復

JVM coreの反復は `./gradlew --daemon --build-cache --configuration-cache :jvm-core:test` を使えます。configuration cacheはtask graphの設定を再利用します。`verifyNewPipeDependencies`は設定再利用後も毎回実行し、NewPipeの推移依存集合・各JARのbytes数・SHA-256を読み直します。`UP-TO-DATE`や`FROM-CACHE`のテストを新しい実行結果とは扱いません。コンパイル済みの同じテストを毎回実行して計測する場合は `:jvm-core:test --rerun` とします。

`python3 scripts/check_gradle_configuration_cache.py --offline` は、依存取得済みの環境で実Gradleの保存・再利用と検証処理の継続を確認します。一時コピーだけを使ってpinのhash不一致、推移pinの欠落、JAR bytesの変更をそれぞれ拒否し、復元後に成功することを要求します。repoのpinや共有Gradle cacheは変更しません。依存未取得なら`--offline`を外します。この検査はLinux CIでも通常ビルドの後に実行します。

configuration cacheをrepo全体の既定にはせず、他のtask、配布・source-bound手順では個別の互換性と既存の検証条件を優先します。`--configuration-cache-problems=warn`で問題を隠して高速化成功とはしません。

Android NEXTの縮小候補は[RELEASE](RELEASE.md)の `choplabNextSizeProbe=true` で、本体と `:app:assemblePreviewAndroidTest` を同じtree・property・runtime AARで作ります。[AGPのtestBuildType](https://developer.android.com/studio/test/advanced-test-setup#change-test-build-type) を `preview` に設定し、本体のR8 mappingでtest APKも縮小・参照変換します。DebugAndroidTestをR8本体へ組み合わせると、Kotlin等の難読化済みclassへ到達できません。probeだけは `src/nextRuntimeTest`、明示実行専用の `src/nextAndroidTest` と既存codec testを対象にし、Compose内部APIへ直接入る通常Debug UI suiteと分けます。runnerはEspressoの間接依存にせずtestへ明示依存します。本体だけの最適化で `Trace` / `LazyKt` のholderやcodec入口が消えるため、probe専用規則はAGPの縮小前classfile入力に対してR8 `TraceReferences --keep-rules` で抽出したtest→本体の共有APIを保持します。名前付きholderと実際の参照memberだけが対象で、package wildcardや広いCompose/制作class保持、本体の欠落class警告抑制は加えません。annotationにしか現れずtestのmethod/field参照がない型は除外し、`kotlin.Metadata` による本体全体のmetadata保持を避けます。fixture・共有依存を変えたらこの境界も再抽出し、実APKとmatching testを実行し直します。

境界抽出では `minifyPreviewWithR8.classes` をtarget、`minifyPreviewAndroidTestWithR8.classes` をsource、AGPの `bootClasspath` をlibraryにします。directory入力はclassfile JARへ束ね、AGP同梱R8の `TraceReferences --keep-rules` を使います。Android SDK stubが持たないrunnerの `ExposedInstrumentationApi.execStartActivity` 継承先はframework側の診断として確認し、共有APIの未解決参照と混同しません。

APKのclass定義から本体・testの全superclass/interfaceを照合し、別packageから非public型を継承する成果物を拒否します。Kotlin collection facadeの `CollectionsKt__IterablesKt` は移動する子クラスとの境界に限って [allowaccessmodification](https://developer.android.com/topic/performance/app-optimization/add-keep-rules#keep-option-modifier) を許可し、保持するAPIを増やさずアクセス整合を保ちます。

test専用の欠落診断抑制は、AndroidX runner/monitorが参照するError Proneの `CanIgnoreReturnValue` / `MustBeClosed` だけです。両者はCLASS retentionのbuild時annotationで、実行時classの欠落を隠しません。

端末ownerだけが専用arm64対象の隔離profileへ対応APK一式をinstallし、両APKの署名・hash・対象packageを記録します。`app-preview-androidTest.apk` も名前から署名済みと判断せず `apksigner verify` で確認します。継続Preview鍵がない場合の検証copyへの明示署名は、既存Previewを上書きしない隔離対象だけに限定します。署名後のbytesでも公開面/サイズを再確認します。以下はinstall後に明示serialへ行うオフライン検証です。

```sh
adb -s "$CHOPLAB_TEST_SERIAL" shell am instrument -w -r \
  -e class com.choplab.sampler.next.NextRuntimeShrinkTest -e choplabNextRuntimeFixture true \
  com.choplab.sampler.preview.test/androidx.test.runner.AndroidJUnitRunner
adb -s "$CHOPLAB_TEST_SERIAL" shell am instrument -w -r \
  -e class com.choplab.sampler.audio.AndroidNativeCodecTest -e choplabCodecFixture true \
  -e choplabCodecExpectedFfmpegSha256 "$CHOPLAB_FFMPEG_SHA256" \
  com.choplab.sampler.preview.test/androidx.test.runner.AndroidJUnitRunner
```

`CHOPLAB_FFMPEG_SHA256` は固定候補のFFmpeg entry pinです。runtimeの4 testはja/en launcher、Rhino interpreter/timeago reflection、ORT JNI tensor、公開Android入口からの実Activity起動・初回案内を閉じる操作・4工程のframework accessibility表示を検査します。model/provider/マイクへ接続せず、testは所有する隔離profileだけで実行します。通常Debugの `NextEditorDeviceTest` は合成WAV取込・kit配置・Undoも引き続き確認しますが、縮小本体の受入へ転用しません。codec testは11形式・区間seek・24bit/左右・resample・local yt-dlp変換に加え、local FLAC metadataをproduction Jackson mapperで読む経路を確認します。テスト数/失敗/runner crashをreadbackし、未実行やskipを成功にしません。native loaderで止まった場合はcodec未受入のまま保持し、Java/R8検査成功から繰り上げません。実provider、物理音/route、縮小本体の全制作通し、署名配布は別の受入です。

旧Python cacheの移行は、端末ownerが所有する隔離Previewでcodec試験を新しいprocessから実行し、上の引数へ `-e choplabCodecSeedLegacyPythonCache true` と `-e choplabCodecExpectedPythonSha256 <config/android-ffmpeg-audio.json の pythonLinkage.member.sha256>` を追加して確認します。fixtureはnative初期化前に、固定ZIPの変更されていない版付きliblzmaを版なしaliasへ複製し、上流のprefsへ旧ZIP長 `14305904` を設定します。実際の `YoutubeDL.init` がcacheを再展開し、version `41890175`・alias不在・版付きELFのSHA不変を満たしてから、既存11codec/metadata試験を続けます。receiptの `cacheMigration` はこの明示的な旧cache模擬だけの結果であり、旧APK/元ZIPのinstall試験や利用者data移行の証拠にはしません。flagなしではcacheを模擬せず `NOT_RUN` と記録し、新規cacheの試験と区別します。元ZIP・音声・利用者dataはfixtureへ同梱しません。

端末TTSの実software受入は、ownerが同じpackageのJava/libraryで `com.choplab.desktop.next.NextTtsProductionSelfTest --choplab-offline-tts-fixture` を実行します。Macは導入済み `say`、Windowsは `System.Speech` を使い、固定された日英の合成用短文だけを無音でWAVへ生成します。言語別receiptは、実PCM→本番VocalTtsService→明示guide配置1Undo/Redo→24bit→archive/autosave再開、原音bytes・推定word timing・終了PCM0を検査します。声がなければ `UNAVAILABLE` / process exit 2であり、fake音声へ置換しません。必要なfixtureのtempoはtyped `CANNOT_FIT` の実測値から明示選択し、40–240 BPM・WSOLA 0.6–1.6を維持します。

Windowsで新しいproject JARを既存private app-imageのJRE/第三者依存と組み合わせる隔離診断は、fresh packageの受入から分けます。rootがschema互換のproject7個を一式固定し、元project7個を除外した新7＋固定第三者57個の明示classpathを使います。元64JARの前後hashを照合し、image外の新規profile/tmpだけで実行します。既存 `NextFourStemProductionSelfTest` はownerが指定した固定165,612,636 bytes・SHA-256を満たすモデル単一引数だけを受け、モデルをdownloadせず実推論・原音・明示1UndoRedo・24bit/archive/autosave・PCM終了0を検査します。モデルも前後hashを照合します。このDesktop entryはnative取消を検査せず、Androidのnative出力直後取消の証拠と混同しません。seed済みcacheの推論試験だけでは初回download/破損修復を通りません。Androidの追加caseは固定supplied modelをcontrolled-local `ModelDownload` として実Storeへ渡し、空cacheからの取得・途中取消後のpart削除/旧corrupt cache保全・hash検証後の修復を確認してから既存seed/inferを続けます。これはネットワークを使わない取得処理の検証で、receiptの `modelHttpDownloadVerified=false` を保持し、実HTTPS取得やproviderの成功にしません。診断のexit0/LOCAL_PASSをfresh package・物理音・provider・公開・Humanへ昇格しません。

```sh
"$CHOPLAB_BUNDLED_JAVA" -cp "$CHOPLAB_APP_LIBS/*" \
  com.choplab.desktop.next.NextTtsProductionSelfTest --choplab-offline-tts-fixture
adb -s "$CHOPLAB_TEST_SERIAL" shell am instrument -w -r \
  -e class com.choplab.sampler.next.NextOfflineTtsProductionTest -e choplabOfflineTtsFixture true \
  com.choplab.sampler.preview.test/androidx.test.runner.AndroidJUnitRunner
adb -s "$CHOPLAB_TEST_SERIAL" shell am instrument -w -r \
  -e class com.choplab.sampler.next.NextFourStemProductionTest -e choplabFourStemFixture true \
  com.choplab.sampler.preview.test/androidx.test.runner.AndroidJUnitRunner
```

Androidの2言語TTSと1件の実4stemは、ownerの隔離Preview・対応test APKだけで実行します。新fixtureのtest→本体参照は、上のTraceReferences手順で最終同一sourceから再抽出してからpairを作ります。4stem用モデルはownerがappの `getExternalFilesDir(null)/acceptance/htdemucs_fp16weights.onnx` へ置いた固定165,612,636 bytesだけを読み、[FourStemSpec](../jvm/src/main/kotlin/com/choplab/jvm/separation/FourStemSpec.kt)のsize/SHAを外部入力と私有seedの両方で検査します。downloadやモデル同梱はせず、実ActivityManagerのRAM判定を保った本番workerで24,000 source frames→4つの44.1kHz float資産・各22,050 native frames→明示INSTRUMENTAL/1Undo→24bit→再開を検査します。取消は実native結果返却直後・資産公開前の境界へ固定し、公開資産0と再試行、原音・文書保全を検査します。native実行中の停止応答や物理音の証拠へは広げません。 Androidの空き容量は対象pathの `File.usableSpace` 実値で4出力＋16MiBを満たすことを要求し、0/不足はNO_SPACEとします。NIOのfilesystem情報取得がAndroidで拒否されても、架空の空きを返したり判定を省いたりしません。fixtureのmemory preflightは実ActivityManagerのtotal/available/lowMemoryを使い、CLIで容量を割り当てたsoftware emulatorの結果を物理端末へ読み替えません。

これらのAndroid fixtureは明示flagなしで `NOT_RUN` skip、声・モデル・実RAM不足なら `UNAVAILABLE` receiptとskipです。この2classは `choplabNextSizeProbe=true` のPreview test source setだけへ含め、通常Debug CIのsource setへ追加しません。XMLの失敗・skip拒否自体は保持します。実行receiptはinstrumentation statusと同じapp外部acceptance directoryの新規JSONへ出し、原音・モデル・voice名・端末識別子・個人pathを含めません。source/hash・本体/testの署名後bytesと実行時刻に束縛し、成功した言語/fixtureだけをLOCALのsoftware証拠に数えます。Googleの利用適合・費用・actor/毎回同意、物理音、TalkBack、Human、公開配布は別の未確認条件です。

Macでは同じJVM/desktop suiteに加え、`:desktop:compileMacSystemAudioHelper`、`:desktop:desktopUiQualityTest`、`:desktop:desktopLongPressUiTest` を実行します。実ファイル・providerの取込は私有の隔離ライブラリで確認し、取得時間とdecode/再読込を分けて測ります。合成音源の比較ではフレーム・rate・左右・サンプル一致も確認します。

音源ブラウザは800件の合成metadataで、接続だけの取得0、明示ページごとの取得、アーティスト→アルバム→曲、選択した曲だけの追加、取得済み音源のbytes保持・metadata補完を検査します。`MusicBrowserUiTest` は実Compose描画の日英・狭幅・文字2倍、ページ操作とRetry-After後の操作再開（自動API再試行0）を確認します。梱包したJavaの `MusicBrowserNativeSelfTest` は所有する実Library/Spotify窓を開いてCompose表示後に閉じ、残存窓0・初期API要求0・音源取得0を確認します。合成アカウントと一時profileだけを使い、実Spotify OAuth/APIと利用者の操作感は別の受入です。

[Mac CI](../.github/workflows/mac-preview.yml) は梱包前にFFmpegで400秒のステレオFLACを合成し、後半の精度、PADの逆再生、原音のハッシュ、保存後の再起動を確認します。通常のローカルテストでは省略されるので、FFmpegとFFprobeを用意した環境では次のように再現します。

```sh
encoder="$(command -v ffmpeg)" &&
CHOPLAB_LONG_CODEC_TEST=1 CHOPLAB_TEST_FFMPEG="$encoder" CHOPLAB_MEDIA_TOOLS="$(dirname "$encoder")" \
  ./gradlew :desktop:test --rerun --tests com.choplab.desktop.next.LongOriginalAudioDecoderTest
```

インストールしたアプリでは、同梱のツールで合成したFLACとMP3の日本語の曲名、アーティスト、アルバム、ディスク番号、曲番、元ファイルの一致と重複防止も検査します。

Mac NEXTの梱包後は、同梱Javaから `NextWholeCreationSelfTest` の全制作を実行し、さらに次を確認します。manifestの全ファイル・署名、PATHをシステム標準だけにした同梱codecで11種類（FLAC/MP3/AAC in M4A/raw AAC/Ogg/Opus/ALAC/AIFFとAIF/MP4/WebM）の取込、24bit losslessの値一致・44.1 kHz monoの共有変換・原本bytes保持・取消後再試行、同梱Javaでの取込/chop/PAD/pattern/保存/再開/UndoRedo/16・24bit書出し、合成マイクから実presenter/host窓口を通した原曲録音（44.1 kHz floatの全sample保持、PAD・曲・24bit出力・autosave再開）、実libraryでの追加/明示選択/タイトルと元bytes保持/bundle往復/UndoRedo/PAD配置/24bit書出し/保存再開、実launcherの画面応答と通常終了・再起動2回、各起動で録音・出力と保存先を解放した後にだけ生成する確認ファイル、自動保存の編集内容と全音源hash一致を確認します。合成素材・一時profile・無音出力を使い、利用者データは読み書きしません。実音・実マイク・ファイル窓口の手操作・聴感は別の確認です。 全制作の合成TTS/分離modelと、同じpackageでの実codec・実モデル・日英の端末TTSは別のfixtureとして記録します。fresh packageの成功とインストール先の更新・bytes照合も分け、後者を実施するまではinstalled=falseを保持します。

受入試験にはPython 3.11以降とJDK 21を使います。macOSに登録していないJDKの場合は、最初の行を `build_jdk="JDK 21のホームの絶対パス"` に置き換えてください。

```sh
build_jdk="$(/usr/libexec/java_home -F -v 21)" &&
python3 scripts/run_mac_next_acceptance.py \
  --app 'desktop/build/mac-linked-preview-app-image/ChopLab NEXT.app' \
  --java-home "$build_jdk"
```

Windows の同等な配布検証は `scripts/run_windows_acceptance.py` を実 Windows の対話 desktop 上で実行します。Python 3.11+、PowerShell 7、隔離 Python 環境の `yt-dlp[default]==2026.12.12` が必要です。後者は既存 `scripts/acceptance/quickjs_offline.py` が同梱 QuickJS を実行するための、同 version の EJS adapter です。同梱 `yt-dlp.exe` 自体の version/hash は別に検査し、実 provider 接続は行いません。

対象は `:desktop:packageWindowsLinkedPreview` が生成する `desktop/build/windows-linked-preview-app-image/ChopLab Preview` 一式です。旧 `DesktopAppKt` の Preview ZIP は NEXT の証拠に使えません。梱包する writer は、専用出力先に `Compress-Archive -Path 'desktop/build/windows-linked-preview-app-image/ChopLab Preview' -DestinationPath 'dist/ChopLab-windows-next.zip' -CompressionLevel Optimal` で ZIP を作り、元 CI の source revision と SHA-256 を取得します。検証する側はこの値を別途照合して指定します。script は ZIP bytes を照合しますが、自己申告の source revision から source provenance を生成しません。

```powershell
# 先に隔離環境へ固定した adapter を導入する。実配布 tool は ZIP 内のものを使う。
py -3 -m venv work/windows-acceptance-python
& work/windows-acceptance-python/Scripts/python.exe -m pip install 'yt-dlp[default]==2026.12.12'
& work/windows-acceptance-python/Scripts/python.exe scripts/run_windows_acceptance.py `
  --archive dist/ChopLab-windows-next.zip `
  --sha256 <independently-obtained-zip-sha256> --source-revision <full-ci-source-revision> `
  --version <numeric-package-version> --output work/windows-acceptance-new-run `
  --allow-drum-model-download
```

新規の `--output` にだけ展開・隔離 profile・合成旧版 data sentinel を作り、同梱 Java 21/tools、公開面、署名の観測状態、初期 ZIP 200 MB 条件と最終 150 MB 目標を記録します。`NextWholeCreationSelfTest` と既存 `NextSelfTest`、`NextCodecSelfTest`、`NextMicrophoneSelfTest`、`NextLibrarySelfTest`、`NextOnlineSelfTest` と QuickJS offline fixture を再利用し、同じ合成制作の profile を保って通常 EXE を 2 回起動・正常終了します。両回で autosave の Project/revision/全 asset hash、旧版 sentinel、終了後の package bytes を照合します。保存 bytes の一致は、復元した制作を人間が画面で確認した証拠にはしません。無音 endpoint の通常終了は実音・マイク・手操作の合格ではありません。

`--allow-drum-model-download` を指定した場合だけ、既存 `NextSeparationProductionSelfTest` が初回の固定モデルを私有 cache へ取得し、次の新 JVM では HTTPS proxy を閉じて同じ cache の再使用を確認します。既にある固定モデルを `--drum-model <path>` でコピーして使う場合は、初回 download 成功とは記録しません。いずれも未指定なら分離は `NOT_RUN` です。4 stem は別の `--four-stem-model <path>` と `NextFourStemProductionSelfTest` により検証し、未指定なら `NOT_RUN` のままです。

`acceptance.json` は check ごとに scope、PASS/FAIL/NOT_RUN、revision、ZIP hash と所要時間を残し、全体の `COMPLETED` は選択した手順の終了だけを示します。最終全機能通し・署名済み正式配布・provider・実音・Human GO へ昇格させません。ログと合成素材を含む run directory は私有の readback 用に保持し、公開前に対象を選んで既存 scanner を通します。既存版の installer は別の `scripts/test-install-windows-app.ps1` で隔離して確認し、この Preview harness から既存アプリを置換しません。

全制作の公開入口 `com.choplab.desktop.next.NextWholeCreationSelfTest` は、既存5入口と合わせた全6入口の一意なclassをhelperで確認してから実行します。欠落・重複は `self-test-entrypoints=FAIL`、未実行の制作試験は `NOT_RUN` で停止し、全制作を省略して成功にする分岐は設けません。最終Windowsの全制作・通常終了再開は、公開sourceに束縛した同じZIPで確認します。source `60cabab2` の実行結果は[当時の検証記録](https://github.com/dj-thank/choplab-sampler/blob/a34547243b184439759a5e9ff30902c6a0a846f1/docs/ROADMAP.md?plain=1#L123-L131)にartifact bytes/hashとsoftware受入の範囲を記録し、当時の必須CIと統合経緯は[PR220](https://github.com/dj-thank/choplab-sampler/pull/220)を参照します。installer・正式署名・物理音/Provider/Humanは個別判定です。

全制作は、SOURCE解析の明示テンポ適用/アタックchop→三連STEP/note repeat/BANKループ録音→WSOLA→歌詞/2take/punch/comp/guide→練習/pitch/coach→4stem→mix/FX・24bit WAV/stems/LRC→archiveとautosaveを新backendで再開→共有PCM解放、の9工程を順序どおりに確認します。15回の明示Undo/Redo、原音と全asset hash、再開後の同じ文書・同じ24bit出力、共有128MiB以内・終了PCM/lease0を要求します。Desktop入口とAndroidの `NextCreationProductionTest` は合成入力/マイク/clocked sink・決定的TTS/分離modelを使い、実voice/model・GUI・音声endpoint・provider・Humanの証拠にはしません。

Androidの全制作は、同一source/runtimeの縮小Previewとmatching test APKに対し、ownerが `com.choplab.sampler.next.NextCreationProductionTest` と `choplabCreationFixture=true` を明示して実行します。全体の9 methodは既存runtime4、codec1、別fixtureの実TTS日英2＋実4stem1、合成Whole1です。codec1 methodが検査する11形式を11 methodと数えず、実native3件とWholeの `realTts=false` / `realModel=false` を混同しません。成功は各methodの実結果/skip0と対応receiptを照合して記録し、未実行を埋めません。

Androidの今回の受入条件はlargeHeapを使わない既定heap192MiB・engine共有PCM128MiBです。WAV/STEM ZIP/project archive等のfile SHA-256は64KiBの固定bufferで逐次計算し、全fileをheapへ展開して上限を増やす回避をしません。共有予算不足時の録音開始前拒否、loop取消、録音/job排他と遅着拒否でも文書・原音を保持し、終了後のPCMと所有tmpは0を確認します。旧hash計算のOOMは旧attemptの失敗として残し、修正pairの成功とは分けます。OOM・timeout・cleanup失敗をskipや成功へ変えません。実行したrevision・pair bytes・時刻・結果はROADMAPと私有receiptへ束縛します。

## 必須の振る舞い

- `EditorSessionStartupTest` ではAndroidの起動処理を保留し、画面の終了や「戻る」が先になった場合、音声フォーカスの設定が失敗した場合にセッションが一度だけ解放されることを検査する。正常時はViewModelが終了処理を引き継ぐ。
- `NextEditorDeviceTest` はデバッグ用のキャッシュにテストごとの保存先を作成する。通常の保存先では編集を開始しない。WAV取込後にCHOPの両端を変更し、2回のUndoで画面と文書の両方が戻ることを確認する。
- 自動保存にPADを割り当てた曲を残し、再起動直後に自動再生やUndo項目がなく、最初の一打で出力が届くことを確認する。読み込みの遅延・取消・再試行、別の曲への切り替えも検査する。準備が終わるまでWAVの保存先選択を開かない。声の録音、ノートリピート、単一・複数のトラックに重ねたループについて、復元した曲と音声エンジンの版が一致してから書き出し、再起動前後のWAVがバイト単位で一致することを確認する。JVMでは合成出力のサンプルを、iPad Simulatorでは最初の再生要求と停止の応答を検証する。
- CHOPの範囲を素早く続けて動かす場合、先行するドラッグの拒否後に後続の操作が適用されないことを確認する。長さの同じ原音へ切り替えたときに以前のフレーム数入力を適用できないことも確認する。
- Macで保存先の選択中と書き出し中に全停止し、確定したファイルが完成することを確認する。書き出しの中止は指定の処理にのみ適用する。PAD演奏の追加に失敗した場合は終了を取り消し、再試行で1回だけ追加されることを確認する。

- editing: 純reducer、plan/effect/commit/cancel、revision、Undo/Redo、busy/no-op、対象を固定した確認、stale job拒否。
- persistence: roundtrip、hash/channel/frame、未知schema/重複/path/ZIP bomb/上限、atomic publish、中断/容量不足、復旧3世代とUndo資産保全。
- audio: [AUDIO](AUDIO.md) の固定fixture、command frame、block一致、左右、quantize/tail、停止/steal/loopと負経路。
- UI: SOURCE→CHOP→PAD→step→再生→書出し→保存→再開→Undoの通し、文字倍率1.3/2.0、scroll/focus/keyboard。kit変更・loop・record/interrupt/route loss・共有/.choplib・アクセス不能資産を追加。
- BEATテンポ伸縮: ja/en・広幅/390px文字2倍の実host入力でPAD/clipの素材BPM→準備→原音/処理後A/B→明示1Undo/Redo→24bit WAV→archive/autosave再開。BPM変更だけでは音源不変、明示再処理は元音から、1:1は元範囲へ戻ることを確認する。取消/閉じる/対象変更/保存/録音/古revision/終了後の遅着、不完全結果、worker busy、RAM/disk/scratch/project上限を拒否し、原bytes/左右/来歴とSOURCE復帰を照合する。長尺400秒のpaged/4096frame/shared budget、音程・transient oracleとHuman聴感は別結果にする。
- online/AI: fake contractの後に明示された実accountで確認。取消/429/失効/遅い応答、metadataと音声の分離を試す。
- package: Windowsの実app-imageをWindowsで起動/停止、native処理を確認。Androidは対象variantのlint/assemble、signature/package/version/hashをreadback。

## 4-partモデルの実HTTPS取得と修復

`scripts/acceptance/FourStemDownloadCheck.java` は、実アプリと同じ `FourStemModelStore` の既定HTTPS downloaderを使う明示的な通信試験です。対象revisionで作ったJVM/core JARと対応Kotlin stdlibのclasspathでcompile/runします。引数は `--allow-real-https-download <まだ存在しないfixture-directory> <入力JARのsource commit 40桁>` で、既存directoryには書き込みません。receiptには実際にloadされたJVM/core/stdlib JARの名前・bytes・SHA-256と宣言されたsource revisionを含めます。revisionは自己申告なのでbuild記録との照合は別に必要です。約330MBの固定モデル取得を伴うため、通常のoffline単体試験には含めません。

空cacheのdownload拒否→実HTTPSを1MiB受信後に取消→part残留0→初回全取得とsize/hash→通信を拒否したcache再使用→fixture内の1byte破損拒否→修復取消時の旧corrupt保全→全修復とhash一致を検査し、source/JARのidentityとともに私有receiptを残します。音源・鍵は使いません。この試験だけでモデルの推論品質、アプリのdownload UI、Android/iPad実機音、配布やHUMAN_GOが確認できたとは扱いません。

## 実機の所有

ADBは一つの明示serialだけを対象にし、全connected device taskを使いません。install前にowner/lease、対象APKと署名、残すデータを確認します。無断uninstallや端末初期化を行いません。合成fixtureと隔離profileを優先し、最終状態をreadbackして解放します。

iPadOSは [ADR10](adr/ADR-0010-ipad-native-support.md) に従い、対象の所有iPad、対応Xcode/SDK、実機用bundle/profileと署名を確認してから導入する。Native compile、Simulator、実機導入、実音/録音/遅延、VoiceOver、人の制作通しを分ける。既存JVMのallocation計測やAndroid/Macの成功をiPadへ転用しない。ユーザーが端末を手元に持つことと、remoteから操作できることは別であり、必要な実機操作は本人の接続状況に合わせる。UDID・Team・個人素材や署名情報は私有領域で扱う。

[Apple CI](../.github/workflows/ipad-native-foundation.yml) はARM64 MacとApple SDKで共有frameworkをリンクします。Nativeテストに加え、SimulatorにUIKitアプリをインストールし、素材の取込、再生バッファ消費、SOURCE・HAND・曲の独立、24bit WAV書出し、保存後の再起動、原音のハッシュ、UndoとRedoを確認します。初回プロセスの生存と別プロセスでの再起動を確認し、古い結果の再利用を防ぎます。実機向け未署名ビルドとSimulatorの成果物から、所有端末の署名・録音・実音の合格は判断できません。

既存の `config/choplab-review-avd.json` とemulator runnerは、対象AVD・source provenance・実test数・fatal/ANR・font/rotation復元を検査します。テストをcompileしただけでは実行済みになりません。emulator runnerがphysical serialを拒否する保護を保持してください。

性能試験はwarm-up、rate/buffer、機種、OS、冷間/熱時、反復数、p99/最大/underrunを添えます。サイズは同じbuild種別・圧縮形式で測り、初回DL・展開・利用者素材/cacheを分けます。human確認は最大5項目に絞り、未回答は未確認のまま残します。

Mac preview CIは `LargeArrangementAllocationTest` をcache再利用なしで実行し、16/64track・同時32reader・192frame・全FX/stemの1万block計測をsource/OS/開始時刻/XML/logへ結びます。render割当0・PCM欠落0をassertし、p99/最大/CPU時間は実測値として読むこと。CIの成功はp99目標や物理出力の10分underrunが合格した意味ではありません。

研究資料は [Android audio/accessibility review](research/android-audio-accessibility-reference-review-2026-08-17.md) に保存しています。資料の日時とsource revisionを現在の検証結果へ読み替えません。

Mac NEXTのオンライン取込は `NextOnlineSelfTest` で合成providerから候補確認→明示取得→原本保持→制作・24bit書出し・保存再開を検証する。これは実YouTube/provider合格ではない。`run_mac_next_acceptance.py` は同梱Node/yt-dlpの起動も確認する。実providerとnative候補選択窓の操作は別に記録する。
