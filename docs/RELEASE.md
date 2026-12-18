# 配布とreleaseの契約

進捗と実際に取得可能な配布物は [ROADMAP](ROADMAP.md) と各releaseへ記録します。以下は再構築の配布要件です。段階1Cのworkflow/署名/readbackが通る前に、新方式で配布済み・保護済みとは報告しません。

## 種類・identity・公開

- バージョンとビルド番号は `gradle.properties` の `choplabVersion` / `choplabBuildNumber` から生成します。旧タグがない場合も `choplabPreviousVersion` と `choplabPreviousBuildNumber` を下限にします。過去と同じビルド番号は拒否します。
- 手動の `workflow_dispatch` はタグを選んでも検証専用です。正式な署名と公開は、取得索引と同じリポジトリへの注釈付きリリースタグのpushで、履歴と対象コミットを検証した場合に限ります。
- 新しいリポジトリではAndroid Preview署名を既定で無効にします。固有の署名鍵と証明書指紋を登録した後に限り、Actions変数 `CHOPLAB_PREVIEW_SIGNING_ENABLED` を `true` にしてください。検証用APKは成果物名でsignedとunsignedを区別し、鍵が不完全な状態で署名を要求した場合は停止します。
- Preview CI artifactの作成とGitHub Releaseの公開を分ける。PreviewはAndroid `com.choplab.sampler.preview`、ja「おとひろい Preview」/en「Earth Song Preview」、正式版と別の継続署名鍵。authority/OAuth/deep linkとWindowsデータ領域も併存確認。
- 正式release tagはmain由来の `v${choplabVersion}`。rootが認可された公開範囲を実行し、必要check、差分、対象commit、署名、公開するbytesを直前確認する。既存tag/assetを上書きせず、失敗した公開のversionを再利用しない。
- 段階1Cでsigned Android APK、Windows zip、SHA-256、依存一覧/SBOM、source manifestを一組にする。secretがなければdebug/unsignedへ黙ってfallbackしない。Windowsのcode-signing状態はAndroid署名と別に明記。
- fork PRへ署名鍵を渡さない。署名はtrusted commitの配布runに限り、workflowの権限は既定read-only、publication jobだけ必要なwrite scopeを持つ。
- 配布後に公開先からartifactを取得してpackage/version/signature/hash/内容をreadback。CIの成功やアップロード応答だけでPUBLIC_PASSにしない。

Windows app-imageはprivate Java runtimeを含む一式であり、EXE単体ではありません。署名installer・更新は段階11。既存版とPreviewは設定/autosave/library/cache/lockを分け、署名変更を含む正式切替前に音声救出と復元を確認します。利用者の既存app/dataを削除して問題を回避しません。

iPadOS対応の再開は [ADR10](adr/ADR-0010-ipad-native-support.md) に従う。現在のrelease manifestの公開platform集合はAndroid/Windowsのままで、Mac previewと同様にiPadの開発候補を正式releaseへ混ぜない。Kotlin/Native frameworkや署名なしSimulator `.app` は実機用IPAではない。Apple hostの実装後、対応Mac/Xcode・bundle/profile・実機用署名と更新/復元を検証してから導入する。Personal Teamの期限付き自己端末試験と、Apple Developer Program/App Store Connect/TestFlight配布を区別し、upload・beta review・招待・実機導入を各readbackまで未確認として扱う。

## 配布サイズの測定境界

通常の[検証CI](../.github/workflows/ci.yml)は既定の未署名Release APKとWindows通常版ZIPを `--measurement-only` で測ります。「Inspect final release APK」と「Verify EXE version」のログでバイト数、SHA-256、内訳、`sizeGate` を確認できます。CIが成功しても `FAIL` の対象はサイズ条件未達です。NEXTのサイズ候補は別のワークフローで上限を超えた時点で停止します。

正式Android APKはarm64-v8aのみ、R8とresource shrinkingを有効にして50,000,000 bytes以下を検査します。debug/Previewはemulator ABIを含む別経路です。Previewの明示 `-PchoplabNewPipeR8Probe=true` は縮小時の互換確認用であり、正式署名・実機受入の代わりにはなりません。ORT JNI、YoutubeDLのJackson mapper、NewPipeのRhino/timeago/protobufの動的参照は保持規則の対象です。上流native bytesの固定値は引き続き検査し、codecや機能を外してサイズを通しません。

NEXTの50MB候補は `-PchoplabNextSizeProbe=true` で既存Previewのarm64/R8/resource shrinkingを明示して作ります。通常Preview、正式release、署名・application ID・NEXTの保存先は変更しません。releaseのsource setにはNEXTがないため、そのAPKのサイズをNEXTへ転用しません。候補の採用判断は同じ制作機能を含む統合treeと対象Androidでの受入後です。

この候補だけはAGPの [DEX packaging](https://developer.android.com/reference/tools/gradle-api/9.2/com/android/build/api/variant/DexPackagingOptions) を `useLegacyPackaging=true` にし、最適化済みDEXの内容を変えずAPK内で可逆圧縮します。R8のreflection/TraceReferences保持、全nativeの固定bytes、ja/en資源は維持します。圧縮前後の全entry名・展開後bytes一致と同じmappingを検証し、APKのdownloadサイズとインストール後のDEX展開・最適化cacheを区別します。対象Androidの起動・codec・制作受入は対応するtest APKで別に確認します。

同じ固定入力の再現は `python3.14 scripts/prepare_next_native_candidate.py android --ndk "$ANDROID_NDK_HOME" --work work/next-native-android` でも実行できます。下位recipeを順に呼び、native入力の固定値を確認してから候補をstageします。以下の本体buildへは、使用したrecipeの実出力pathを渡します。

```sh
./gradlew --no-daemon --max-workers=1 --no-watch-fs :app:assemblePreview :app:assemblePreviewAndroidTest \
  -PchoplabNextSizeProbe=true \
  -PchoplabAndroidAudioRuntime=work/native-build/output/ffmpeg-audio-arm64.aar \
  -PchoplabAndroidPythonRuntime=work/python-linkage/library-linkage-arm64.aar
# version/buildNumberはgradle.propertiesの値を渡す。署名済みなら、その最終APK名を使う。
python3 scripts/verify_android_next_probe.py \
  --apk app/build/outputs/apk/preview/app-preview-unsigned.apk \
  --mapping app/build/outputs/mapping/preview/mapping.txt \
  --version <choplabVersion>-preview --version-code <choplabBuildNumber> \
  --test-apk app/build/outputs/apk/androidTest/preview/app-preview-androidTest.apk \
  --test-mapping app/build/outputs/mapping/previewAndroidTest/mapping.txt \
  --test-configuration app/build/outputs/mapping/previewAndroidTest/configuration.txt \
  --output work/next-size-probe.json
python3 scripts/check_public_surface.py --archive app/build/outputs/apk/preview/app-preview-unsigned.apk
```

NEXTのサイズ検査では、最終APKに必要なarm64ライブラリ8点とyt-dlp本体をリポジトリのサイズ・SHA-256と照合し、各圧縮サイズを `candidateRuntime` に記録します。FFmpeg一式とPythonの計4点には、指定した音声専用候補の組み合わせが必要です。

この検査はNEXT launcher/task、非debuggable、ja/enラベル・Compose資源、APK内のR8 IDとmapping、動的参照class名・runner共有Trace/LazyKt・codec入口、DEX継承先のpackage/publicアクセス、arm64と実bytes/hashを結びます。対応test APKを指定するとtarget package、DEX/mapping、AGPが適用した本体mappingと両APK間の継承アクセスも照合します。JSONは常にcandidateとし、runtime/device/providerを未実行と記録します。resource shrinkingの実行はbuild task出力も保持します。署名情報がなければPreviewは未署名のままで、検査が署名鍵を代用しません。runtimeの実行は[TESTING](TESTING.md)の対応するPreviewAndroidTestで確認します。

`python scripts/measure_distribution.py --archive <APK> --kind android-release --output <JSON>` はABI・実bytes・hashと50MB条件を検査します。Windows ZIPは同じコマンドの `--kind windows` で初期200,000,000 bytes以下（最終目標150,000,000 bytes以下）を検査します。測定だけの `--measurement-only` でも未達はJSONに `FAIL` と残ります。Windowsの正式比較はCIの `Compress-Archive -CompressionLevel Optimal` で作成した最終ZIPに対して行います。展開サイズ、初回追加download、私有cacheは別に記録します。未署名APKの計測成功を正式配布へ昇格させず、最終署名後の同一bytesで既存の署名・version・native・公開面の検査を再実行します。

Androidの音声runtime候補は明示 `-PchoplabAndroidAudioRuntime=work/native-build/output/ffmpeg-audio-arm64.aar` でだけ選択します。既定の上流AAR・署名設定を変更しません。候補AAR全体はGradleで固定size/hash照合、APK内の3置換entryは既存公開面scannerで別の固定値へ照合し、元33 pinを維持します。生成物内の自己申告manifestを許可根拠にしません。

```bash
python3 scripts/build_android_audio_runtime.py --ndk "$ANDROID_NDK_HOME" \
  --aar "$CHOPLAB_ORIGINAL_FFMPEG_AAR" --python-aar "$CHOPLAB_ORIGINAL_PYTHON_AAR" \
  --work-dir work/native-build --jobs 2
# 上のAARはMavenのffmpeg:0.18.1/library:0.18.1。NDKは28.2.13676358。
# ビルドは固定hashを検証し、私有work内へ公式sourceを取得する。
./gradlew --no-daemon --max-workers=1 --no-watch-fs :app:assembleRelease \
  -PchoplabAndroidAudioRuntime=work/native-build/output/ffmpeg-audio-arm64.aar
```

JDK 21とNDKを明示して実行し、`ffmpeg-audio-receipt.json` と最終APKの実bytes/hashを対に保存します。source/header cacheの改変、欠けた音声codec/TLS/filter、解決できない共有依存、異なるAARは拒否します。生成物は追跡せず、配布に必要なsource/notice条件は[NOTICE](../NOTICE.md)の未完項目も含めて確認します。

`scripts/acceptance/native_audio_codecs.py` は実FFmpeg/FFprobeで合成11形式、24bit/左右/極性、delay/end trim、区間seek、44.1→48kHzと旧converterコマンドを検査します。Macでの同version source試験はAndroid実行の代用ではありません。rootは隔離したarm64 Android対象で `AndroidNativeCodecTest` を明示実行し、`choplabCodecFixture=true` と固定候補の `choplabCodecExpectedFfmpegSha256` をinstrumentation引数へ渡します。試験は所有cache内の合成音とlocal file URLのyt-dlp変換だけを使い、マイク・制作data・providerへ接続しません。通常のdebug test APKを利用者の正式appへ上書きせず、既存Previewの署名も変更しません。software試験が通っても実音、route、provider、正式署名、PUBLIC_PASSは別の受入です。

音声候補は `scripts/prepare_android_python_runtime.py --python-aar <固定元library AAR> --ffmpeg-aar <固定元FFmpeg AAR> --ndk <固定NDK> --work-dir <私有出力先>` の Python linkage 派生と組で検証します。`-PchoplabAndroidPythonRuntime=<library-linkage-arm64.aar>` を既存 `-PchoplabAndroidAudioRuntime=<ffmpeg-audio-arm64.aar>` に追加すると、Gradle artifact transform が元の module/依存 metadata を保持して固定 Python AAR だけを置換します。既定の上流 AAR は変えません。除去するのは system と衝突する版なし liblzma alias 1 個であり、版付き codec と Python/TLS は同 bytes です。元の初期化 source は ZIP の長さを `pythonLibVersion` として比較するため、recipe は元と異なる長さを必須とし、次の process 初期化で既存の展開 cache を再作成させます。利用者の制作・原音・署名には触れません。新しい APK bytes を再検査し、更新前の展開 cache がある状態と新規 cache の双方で root が実 Android codec 試験を完了するまでは採用候補です。

Windowsの初期ZIPにドラム専用モデルを同梱せず、初回の分離操作でcommit/hash/size固定のモデルを取得します。従来画面とNEXTはprofile内の `models` cacheを共有し、別process間の排他・取消・hash不一致・原子的確定を維持します。元音やProject/archiveにmodelを混ぜません。明示指定／既存Mac bundleのモデルを優先する経路は維持します。初回downloadは165,612,636 bytes、必要空き容量はこれに64MiBの余裕を加算。4stemの別モデルと実推論受入は別に扱います。Windows ORTは完全な上流JARから全Java/noticeとwin-x64 nativeを残す再現可能な派生とし、元artifact・entry集合・派生bytesを固定manifestと公開面検査で照合します。Mac/Androidのruntime梱包をこの派生へ置換しません。

WindowsのEJS runtimeは `config/windows-quickjs.json` に固定した公式QuickJS-NG 0.17.0 x64を使用します。Nodeを含む既存の外部tool directoryとMacは従来経路を維持。Windows package gateでは `tools/qjs.exe` のexact bytes、source receipt、同梱MIT本文、`scripts/acceptance/quickjs_offline.py` によるyt-dlp 2026.12.12のhash検証済みEJS fixture、同条件のZIPサイズを確認します。実Windows artifact上で実行した結果とMac上の同version fixtureを区別し、新runtimeでのprovider受入も別に残します。公式EJS実行環境の置換は音声codecを変更しません。

Windows の最終 150 MB 目標用に、`config/windows-ffmpeg-audio.json` の FFmpeg 8.1.2 音声専用候補を opt-in で用意します。全 native 音声 codec、既存の外部音声 codec、Media Foundation の音声 encoder、audio filter、demux、GnuTLS/SRT/SSH/ZMQ を維持し、video codec と表示用 filter、不要な debug 情報を同梱対象から外します。Rubber Band は公式 4.0.0 source から構築。compiler と UCRT の DLL/headers、元 package と対応 source、派生 files を固定し、PE import の DLL と名前付き export を照合します。これだけで Windows 実行・音質・150 MB を合格にしません。

Mac の隔離 Python 3.14 環境に Meson 1.9.0、Ninja 1.13.0 と既存の pkg-config/make を用意し、`python scripts/prepare_next_native_candidate.py windows --work work/next-native-windows` を実行します。下位 recipe の再build結果をrepository内の全file/ZIP固定値へ照合してから、`candidate/ffmpeg-windows-audio.zip` へstageします。固定LLVM-MinGWはmacOS universal版なので、このWindows cross buildはMacで行い、未固定のLinux compilerへ切り替えません。対応 source は同work配下の `windows/sources/` の依存 package と `windows/downloads/` の FFmpeg/Rubber Band の固定 archive です。MSYS2 source archive には upstream code と PKGBUILD/patch を含み、`.SRCINFO` の版を binary package と照合します。source/recipe/NOTICE の提供を release に含める前提は維持し、source を用意しただけで公開提供済みとは記録しません。

Windows package へは `-PchoplabWindowsAudioRuntime=<展開した候補 directory>` を明示して渡します。候補の全 file set/hash/source/notice を検証し、従来の generated tools と別 directory に stage。既定の Gyan tools と Mac の標準 model 同梱経路は維持します。採用は同一 combined NEXT app-image の実 Windows codec/TLS/通常終了再開、全 archive 検査と CompressionLevelOptimal の ZIP 実測後に判断します。unsigned tools の cross build や旧 app-image への容量 projection を正式配布、署名成功、最終目標達成の証拠へ読み替えません。rollback は opt-in property を外して元の tools に戻すことと本変更の revert です。

Windowsの音声専用候補は、`packageWindowsLinkedPreview` と `-PchoplabWindowsAudioRuntime` の両方を指定した場合だけ、Java 21のモジュールを無圧縮で格納します（`jlink --compress=zip-0`）。配布ZIPの作成時にまとめて圧縮してダウンロード量を抑えます。展開先では約52 MB多く使用します。モジュール、ロケール、音声コーデックは保持します。検証では `size-verification.json` の `bytes` と `expandedBytes` の両方を確認します。

Windows native候補は `PRIVATE_UNSIGNED` です。新規展開した配布物がWindowsのアプリケーション制御に拒否された場合は、実パッケージ受入を `HOLD` とし、署名・OS承認を満たした対象で同じ受入をやり直します。既存の許可pathへの移動や安全設定の無効化で成功へ置き換えません。native単体・旧appへのoverlayのLOCAL結果と、新規ZIPからのpackage受入は分けて記録します。

Windowsへ同じrevisionと候補ZIPを渡し、次を実行します。展開はZIP全体と内部file集合・hashをrepositoryの固定値へ照合し、新しいdirectoryだけへ確定します。受領したJSONの自己申告hashだけでは許可しません。

```powershell
python scripts/prepare_next_native_candidate.py unpack-windows `
  --archive work/native-transfer/ffmpeg-windows-audio.zip --output work/next-native-runtime
.\gradlew.bat --no-daemon :desktop:packageWindowsLinkedPreview `
  -PchoplabWindowsAudioRuntime=work/next-native-runtime
```

手動起動の [NEXT native candidate workflow](../.github/workflows/next-native-candidate.yml) は、この同じrecipeからAndroidのNEXT本体と対応R8 test APK、Windowsの全NEXT app-imageを作ります。Androidは50,000,000 bytesと両APKの静的整合、Windowsは実同梱codec/TLSと、同じ最終ZIPからの全制作・通常終了再開を検査し、Optimal圧縮した150,000,000 bytes以下の候補だけをuploadします。Windows候補専用の `--kind windows-next-candidate` を使い、既存の初期200MB gateを成功として流用しません。artifact名は `choplab-android-next-native-candidate` / `choplab-windows-next-native-candidate`（7日保存）で、source revision・native入力hash・受入JSON・最終bytesのSHA-256を添付します。Android artifactは明示的に未署名であり、ownerが既存Previewと整合する鍵で署名後、最終bytesと対応instrumentationを再検査します。

このworkflowは既定native、正式legacy identity、署名、release公開を変更しません。未知の再build hashは失敗にし、自動的にpinを更新しません。workflow作成・cross build・静的検査だけで対象runtime、実音、provider、公開配布、人の受入を成功と記録しません。rootが同じ全機能の統合sourceと対象runtimeを確認してから既定採用を判断し、署名・source/license提供・公開readbackは別のrelease条件として維持します。

`NextWholeCreationSelfTest` とその制作機能の公開導入で、Windowsの手動workflowに必要な既存5入口を含む全6入口が揃います。helperはrequired classの欠落・重複を実行前に拒否し、全制作を省略するflagや成功への条件分岐は設けません。入口の公開導入と最終Windowsの同一ZIPによる実行受入は別に判定します。source `60cabab2` の実ZIP/全制作・通常終了再開/codec/TLSのsoftware受入は[当時の検証記録](https://github.com/dj-thank/choplab-sampler/blob/a34547243b184439759a5e9ff30902c6a0a846f1/docs/ROADMAP.md?plain=1#L123-L131)に固定bytes/hashと記録し、当時の必須CIと統合経緯は[PR220](https://github.com/dj-thank/choplab-sampler/pull/220)を参照します。統合sourceから作る同じ最終ZIPに対する既存workflowのcodec/制作/署名観測/公開面・bytes検査を保持し、installer NOT_RUN・正式署名/完全source/実機/Provider/Public/Human未確認をsoftware成功へ含めません。通常CIの既存検査とNEXT ZIP生成はこの手動受入に依存しません。

Mac NEXT preview（`:desktop:packageMacLinkedPreview`、workflow `mac-preview.yml`、artifact `choplab-mac-next-preview`）は、4工程・大PADと連動する曲配置から取込・ビート・歌/練習・mix/FX・保存再開・出力までの全制作を検証する、ローカルad-hoc署名・未公証のApple Silicon用CI artifact（7日保存）です。固定済みmedia tool・ドラム分離モデル・ScreenCaptureKit helperを同梱し、複数codecの音源取込、オンライン取込、ドラム分離、端末音録音へ接続しています。同梱Javaによる合成全制作と実codec・実モデル・日英TTS・通常終了再開をそれぞれ検査し、fresh packageとインストール先の更新/bytes照合を分けます。各routeの検証範囲はROADMAPに記録し、同梱だけでprovider・録音許可・聴感受入の成功とは扱いません。Spotify情報の接続は専用metadataセッション（`user-library-read`）で扱い、音源・制作と分離します。public Client IDだけを同梱設定へ渡し、tokenはsession内メモリに保持して終了時に破棄します。OAuth/APIの実観測と、製品全体の一般配布条件の適合が確認できるまではPUBLIC_PASSとしません。旧YouTube自動照合は接続しません。専用bundle ID `com.choplab.sampler.preview.next`、データはPreview領域の `next-v10`。音源ブラウザ更新のbuild31はPreview/NEXTを区別して梱包する。Previewは明示選択した曲だけを旧取得経路へ渡し、NEXTはmetadata専用を保持する。ローカルDMGは同じclean sourceのapp/manifestを格納し、全bytes/署名・read-only mountとマウントしたappの隔離受入を確認する。動作中のbundleは置換せず、既存制作と旧bundleを保持する。GitHub Releaseの公開物ではなく、Developer ID署名・公証・PUBLIC_PASSの成功にも数えません。

Mac NEXTでは、`jpackage` が作成した一時領域のONNX Runtimeだけを署名前にApple Silicon向けに絞ります。開発用の `installDist` とGradleキャッシュは完全な上流JARを保持します。`config/desktop-onnxruntime.json` にある上流・派生JARのサイズとSHA-256、保持したファイルの一覧と各ハッシュを照合します。圧縮後とインストール後にも派生JARと `Contents/app/onnxruntime-mac.json` を検査し、同梱モデルで分離を実行します。別のバージョンに更新する場合は、各OSの必要なライブラリと第三者表示を再確認してください。

Mac NEXTの配布用ZIPはApple SiliconのmacOS 15で作ります。Homebrewのツールも含め、実際のバイナリから判定した最低OSが15.0を超えたら配布検査を止めます。macOS 26の別の環境でそのZIPをダウンロードし、ビルド時のSHA-256、同梱のチェックサム、検査対象のコミットを照合してから、同じ導入・更新・制作再開を試します。両方のジョブが成功した実行を使ってください。インストーラーはNEXTに必要なCPUと最低OSを旧アプリの置き換え前に確認します。Intel Macでは導入できません。Apple Silicon上でPythonだけがRosetta経由でも導入できます。

[macOS 15の実行環境の廃止予定](https://github.com/actions/runner-images/issues/15456)に先立ち、対応するツールのビルド方法と最低OSを再評価します。環境を更新しても署名後の最低OSを手作業で引き下げません。

Mac NEXTのCI ZIPにはappと同じsource/bytesのmanifest、Python 3用installer、最低macOS版を記載した導入手順を含めます。最終ZIPを展開し、隔離したApplicationsへ新規導入→同じpackageで更新→導入先の全制作・通常終了再開を検査します。appだけのbuild出力で成功しても、この配布経路の成功へ置き換えません。インストール先は標準で利用者のホーム内Applications、以前のapp/manifestは同所の `.choplab-backups` に保存し、制作profileは変更しません。

更新時はmacOSのファイルロックで同時実行を防ぎます。処理が強制終了した場合は、同じZIPから再実行できます。旧版の空フォルダによるロックは自動で解除しません。再起動後、インストーラを開く前に同梱の「はじめに.txt」で対処手順を確認してください。

導入直後の一時的なOS読取も含め、bundle内の全open handleがなくなったことを確認してから更新します。idle確認は既存の30秒上限全体を共有して再観測し、使用が続く・検査が失敗する・timeoutする場合は更新を拒否します。process名による除外や強制終了は行いません。

ONNX Runtimeを更新する場合は、Gradleの版、[デスクトップの原本と同梱分](../config/desktop-onnxruntime.json)、[AndroidのAARとABI別の同梱分](../scripts/android_runtime_pins.json)、NOTICEを同時に確認します。1.30.0と1.32.0のMaven署名には失効した鍵が使われており、有効な署名による発行者の確認はできません。取得先のチェックサムだけに頼らず、別ミラーとの照合、固定したSHA-256、配布ファイルの中身と推論結果を確認します。正式公開の判断は別途行います。

デスクトップの配布前に、実行用とWindows用の依存をすべて解決したうえで、CycloneDXの一覧と縮小前の外部JARを照合します。集約版とデスクトップ版のいずれでも依存先の参照切れ、重複、到達できない部品があると検査を停止します。配布用に加工したONNX Runtimeは別に原本と照合します。

ONNX Runtimeのテレメトリはアプリのプロセス内で停止する。[公式の初期化前要件](https://github.com/microsoft/onnxruntime/blob/v1.32.0/docs/Privacy.md#disabling-telemetry)に従い、native ORTを読む前に `ORT_DISABLE_TELEMETRY=1` を設定する。Windowsの公式ビルドも1DSの対象に含まれる。desktopの直接起動時はWindowsでWin32のプロセス環境、MacでCの環境変数を設定して読み戻す。MacのLaunchServices用plist、AndroidのApplication初期化、GradleのJavaExec/Test、同梱Javaを実行するMac・Windowsの受入scriptでも設定する。両分離モデルでJavaの `setTelemetry(false)` も呼び、WindowsのETWを含むイベントを停止する。OS全体の設定は変更しない。モデル・推論設定は維持し、固定モデルの同じPCMとプロセスの自然終了を確認する。既存配布物への一時環境変数による診断は、修正を含むfresh packageの受入と区別する。

## 鍵と設定の区分

| 設定名 | 内容 | 取り扱い |
|---|---|---|
| `CHOPLAB_ANDROID_KEYSTORE_BASE64` | stable release keystore | secret。repository/protected environmentに保管 |
| `CHOPLAB_ANDROID_STORE_PASSWORD` | keystore password | secret |
| `CHOPLAB_ANDROID_KEY_ALIAS` | release-key alias | signing設定。CI secretとして扱う |
| `CHOPLAB_ANDROID_KEY_PASSWORD` | key password | secret |
| `CHOPLAB_ANDROID_CERT_SHA256` | 期待するrelease証明書のSHA-256 | 公開可能なfingerprint。private keyと混同しない |
| `CHOPLAB_SPOTIFY_CLIENT_ID` | 登録したSpotify appの識別子 | public ID。値と適用mode/scopeを確認して設定し、tokenとは別管理 |

Android Previewの署名には、移行先に専用のSecrets `CHOPLAB_PREVIEW_KEYSTORE_BASE64`、`CHOPLAB_PREVIEW_STORE_PASSWORD`、`CHOPLAB_PREVIEW_KEY_ALIAS`、`CHOPLAB_PREVIEW_KEY_PASSWORD`、`CHOPLAB_PREVIEW_CERT_SHA256` を設定します。既存利用者が同じアプリを更新するには、移行元で確認したPreview証明書の継続利用と、最後に署名したAPKを上回るビルド番号が必要です。署名を有効化する前に両方を照合し、同じ番号の別ビルドを複数のリポジトリで配布しないでください。

正式版には別の鍵を使用します。キーストアと復旧情報はオフラインで暗号化して保管し、秘密値をログ、成果物、サンプル、制作ファイルに含めません。

## 維持する検査能力

source/history scannerを短くすること自体は合格条件ではありません。旧検査の検出例・誤検出例を移し、新旧比較の後に置換します。

1. current tracked/nonignored候補とreachable Git historyを別に検査。key/token/private signing、個人path、音声/モデル/binary、symlink targetを扱い、secret-shaped findingはredactして出力。
2. Androidのsignature fingerprint、debuggable、package/version、permission/exported component、alignmentを検査。正式/Preview/debugは明示した別契約であり、見つかったbytesを後から適切な種類と呼び替えない。
3. Windows全app-imageのversionとruntime/library/resourceを含むhash、最終APK/ZIP内部を検査。source検査だけでは生成物の安全を証明しない。
4. ZIPは展開前にentry/path/count/size/CRC/local-central整合、compressed span/descriptorの連続所有を検証。safe名のtextでも音声magic/secretを走査。UTF-16/32、comment/extra field、nested ZIPも対象にする。
5. 既存上限の意味を保持: 4,096 entries、通常text512KiB/member、metadata/output4MiB/archive、decoded text入力4MiB、100:1、LZMA辞書16MiB。nested depth3、通常64archives、16MiB/member、256MiB共有container/expanded上限。NewPipe同梱後の明示Windows app-image/Preview/NEXTとMac NEXT Previewの4種の配布ZIPだけはnested JARを最大80件まで検査する（他の上限と全JAR内容検査は維持）。root/history集計やJIMAGEの例外も無制限化せず、置換にはattack/negative fixtureを付ける。
6. 正式download後、manifest/hash/attestation/publication前にも最終配布surfaceを検査。Ubuntuで生成する集約SBOMにWindows x64用のSkikoを含め、公開前にWindowsの配布ZIPから該当JARを読み、ファイル名・版・SHA-256を照合する。SBOMとsource/artifact identityを結び付け、依存licenseと再配布条件をNOTICEへ反映。

公開証明書とprivate keyを区別し、合成fixtureの許容は必要箇所だけに限定します。第三者依存のGPL等はNOTICE追記だけで完了にせず、combined workの配布条件・対応source・build手順を確認します。

## NewPipe/NIOを含む配布の条件

NewPipeExtractorはGPL-3.0-or-laterで、直接リンクした組合せをChopLabのMIT表示だけで配布可能とは扱いません。元コードのMIT表示を保持しながら、組合せ全体と各依存に必要な条件を満たします。[GNUの組合せに関する説明](https://www.gnu.org/licenses/gpl-faq.en.html#GPLStaticVsDynamic)と[GPLv3の対応source・配布条件](https://www.gnu.org/licenses/gpl-3.0.html)を根拠とし、次を公開判定へ含めます。Preview/CI artifactという呼称だけでは、第三者への配布に伴う条件を免除しません。

1. **配布bytesとの対応**: `config/newpipe-dependencies.json` のruntime 7 JARとAndroid desugar 2 JARの解決graph・bytes/hashを検証し、APK内のD8/R8生成classとdesktopに同梱する実JARをsource・licenseへ対応付ける。config JARにも補助classがあるため、build用設定だけとして除外しない。hash一致は取得物の同一性であり、licenseやsourceの完全性の代用ではない。
2. **対応sourceとbuild**: 配布revisionのChopLab、NewPipeと必要な依存の改変に適したsource、生成設定・変換・build/install用script、必要なversion/取得手順を提供する。一般のtool/system libraryの範囲はGPL本文に従って判定する。source JAR、Git source manifest、ChopLabだけの `git archive` は単独で完全なCorresponding Sourceを示さない。NIO本体の全1,459 class/header対応と再buildでのclass bytes一致は[NOTICE](../NOTICE.md#android-nio-desugar-215--source-and-license-evidence)に記録済み。byte一致の再buildは対応を確認する検証方法であり、それだけをGPLの法的要件と読み替えない。
3. **実際の提供経路**: 配布binaryと一緒に完全なlicense本文・著作権/noticeを渡し、binary取得ページのすぐ近くから対応sourceを同等に取得できるようにする。GPLv3 6(d)の第三者server利用を選ぶ場合も、正しいsourceへの明確な案内と必要な可用性の責任は配布者に残る。最終APK/ZIPを再取得して本文とsource linkをreadbackする。現状のrelease asset一覧/SBOMだけでは、NIOを含む完全な対応source提供とAPKへのnotice配達は確認できていない。
4. **未確定なlicense対応**: NIO本体は各source headerと再現したclassの対応からGPL-2.0-only＋Classpath例外とApache-2.0を記録する。configurationのBSD本文と29補助classのsource/build対応を記録し、生成JSON/lintと配布物での対応は別に確認する。既存のyoutubedl-android、FFmpeg、yt-dlp、Java runtime等も、それぞれの配布構成に必要な条件を別に満たす。機能やcodecを削ってサイズ・license判定だけを通過させない。
5. **provider受入との分離**: 実サービスへの取得試験は、素材の権利とサービスが許す取得・自動アクセスの条件、利用者の明示同意をそれぞれ確認してrootが実行する。[YouTube利用規約](https://www.youtube.com/static?template=terms)はダウンロード等と自動アクセスを別に制限しているため、権利者の許可・CC表記・アプリの同意だけでNewPipeによる取得が許可されたと推定しない。今回の依存調査では実providerを呼び出しておらず、許可根拠のある対象・方法を確定するまでは `PROVIDER_PASS` は未確認。softwareの配布条件も満たしたことにはならない。

これらの未確認事項が残る間は `PUBLIC_PASS` にしません。sourceの公開場所や配布条件を変更する外部操作はrootの配布判断で実施し、秘密鍵・token・私有音声を対応sourceへ含めません。

固定NIO sourceの検証入口は `scripts/acceptance/rebuild_nio_linux.sh` です。source/binary hashを照合し、BUILDの選択・生成・addon統合順で全classの候補を対応付け、隔離したLinuxのBazel/JDK/Android SDKで再buildを試します。これはpublisherの未記録toolchainを確定したものではなく、候補toolchainによる比較です。CIはmissing/extra/異なるclass bytesを成功にせず、失敗時もbuild log・toolchain・比較を保持します。全class一致してもcombined work全体の対応source提供・notice配達・公開許可の代用にはしません。

noticeの配達は `scripts/prepare_source_notices.py` で共通化します。Androidの `assets/source-notices/`、Macの `Contents/app/`、Windows app-image直下へ、正本NOTICE・LICENSE、独立したlicense本文、固定manifest、使用するrecipe、`SOURCE-INDEX.json` / `SOURCE-INDEX.md` を配置します。既存のnative ZIP内license、JARのThirdPartyNoticesとJavaのlegal文書は保持します。NOTICEから配布条件へのリンクは同梱文書で解決し、同梱しない参照とrecipeの外部linkには実際に同bytesのGit commitだけを使います。作業treeまたは入力がcommitと異なる場合はlocal変更を示し、source snapshot URLと該当fileのimmutable URLをnullにします。 Python recipeは説明headerと明示区切りを付けた `.py.txt` の参照用plain textで、区切りの間に元source bytes・copyright・shebangを無改変で保持します。indexのsourcePath/sourceBytes/sourceSha256は原本、path/bytes/sha256は表示copyを区別し、元 `.py` は固定URLまたはGit snapshotから取得します。変更されたheader/bodyもclean source checkoutによる全canonical bytes照合で拒否します。Android/WindowsのGradle taskは自分のgenerated notice出力だけを毎回再生成し、旧recipeをpackageへ残しません。

手動NEXT候補の3jobはartifact近傍の `source-notices/` と `source-notices.zip` に同じ取得indexを添付します。正式releaseには `ChopLab-v<version>-source-notices.zip` とchecksumを追加し、既存manifestが同revision・固定file集合・各hash・未解決表示を照合します。候補と正式releaseのsidecar生成は `--require-committed` で変更中のsourceを拒否します。索引は取得URLとhash、header/source JAR/対応source候補の区別を提供するもので、source archive本体の代わりではありません。Android再利用nativeのsource/Termux patch対応、NIO configurationの生成JSON/lint、Mac toolsのsource/notice対応は未解決です。NIO本体のclass再現後も、全体の `sourcePublicationVerified=false` は維持します。index生成・source取得link・notice stagingを完全source、署名、実機や `PUBLIC_PASS` の合格に数えません。

## CIと運用のreadback

段階1CではPR/main push/手動を使い、branch push重複を抑えます。移行中は `verify`、`Test and package EXE`、`History scan and dependency SBOM` の既存check名を維持。Linuxはcommon/JVM/Android test・lint・APK・小emulator、WindowsはOS test/package/start-stop smoke、policyはsource/history/artifactを担当します。skip時もrequired checkがpendingのまま残らない構成にします。artifactは7日を基本とし、SBOMの重い収集はrelease/full runへ集約可能です。

main/tag rules、CODEOWNERS、review、force-push/delete禁止、secret scanning/push protection、private vulnerability reportingは管理者設定です。設定のreadbackなしに有効と断定しません。404/403は保護存在の証拠になりません。失敗や保護を迂回せず原因を示します。

```bash
gh api 'repos/{owner}/{repo}/rulesets'
gh api 'repos/{owner}/{repo}/branches/main/protection'
gh api 'repos/{owner}/{repo}/actions/permissions/workflow'
```

配布を受け取る人は同梱SHA-256を照合し、attestationがある場合はrepository/sourceと一致するか検証します。attestationはplatform code-signing、脆弱性不存在、実機品質の保証ではありません。

NIO configurationの29補助classの再現入口は `scripts/acceptance/verify_nio_configuration.py` です。67個のBSD source入力と公式wrapper変換を検証します。class一致は生成JSON/lint、ZIP全体、完全source配布の合格を意味しません。
