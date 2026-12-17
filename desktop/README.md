# ChopLab Desktop — Windows / Mac

Macで4工程の **ChopLab NEXT** を試す場合は [Macでの起動と取り込み](#macでの起動と取り込み) から始めてください。配布用アプリの作成は [Macの4工程NEXT](#macの4工程next) にあります。

NEXTは `ui` の編集画面、`core` の編集・保存規則、`engine` の音声処理、`jvm` の入出力を使います。従来版は `shared` の画面と `jvm-core` の保存・取込・分離処理を使います。対応状況は [ROADMAP](../docs/ROADMAP.md) を参照してください。

## 起動・package

repository rootから、checkoutに合うJDKで実行します。

```powershell
.\gradlew.bat :desktop:test
.\gradlew.bat :desktop:run
.\gradlew.bat :desktop:packageWindows
```

app-imageは `desktop/build/windows-app-image/ChopLab/ChopLab.exe`。音声取込に使う `tools`、`app`、`runtime` を含むフォルダ一式を保持します。EXE単体やpackage成功だけで音声出力を確認したとは扱いません。

現行launcherは最初の引数に `.wav` / `.choplab` を受け取ります。表示中の4×4PADは `1234 / QWER / ASDF / ZXCV` で演奏でき、keyupは元のPADを解放します。録音・loading・source再生中や修飾shortcutとの競合では所有を守ります。native menuからopen/save/export、Undo/Redo、transportへ到達します。

ローカルchooserの基準はWAVです。オンライン取込で使う外部取得/decode経路とは別であり、新しいpackaged decoderのfixtureが通る前に全形式対応と表示しません。NEXTのWindows既定はWASAPI shared event出力です。「音声出力」メニューでJava Soundへの切替・再接続を明示できます。入力は録音操作まで開かず、マイクはmono、通常endpoint mixのシステム音はstereoで保持します。録音中や旧route未解放は切替を拒否し、自動fallbackは行いません。endpoint probe・合成host試験と、対象Windows実機の長時間・実音・Human受入は別です。

## 音楽を選んで取り込む

PreviewのSpotifyは接続だけで全お気に入りをダウンロードしません。アーティストを検索→アルバムを開く→曲を選択、またはお気に入り/保存したアルバムを開き、「選んだN曲をダウンロード」で追加します。次のページは手動です。取得済みの音源は再利用します。Libraryはアーティスト/アルバム/曲と検索で探せ、40件ずつ表示します。古い音源にartist/albumがない場合は情報なしのまとまりに残します。

NEXTのSpotify窓は同じmetadata一覧を使い、従来どおり情報の閲覧とSpotifyで開く操作を扱います。NEXTへの音源取込はオンライン候補・ファイル・Libraryから行います。

## Macでの起動と取り込み

JDK21とXcode Command Line Toolsを用意し、repository rootで `./scripts/run_mac_next.sh` を実行すると、最新の4工程NEXTをソースから起動します。従来画面は `./gradlew :desktop:run` です。`run`、`runLinkedPreview`、`installDist` はMacでScreenCaptureKit helperをbuildします。圧縮音声・YouTube取込にはffmpeg、ffprobe、yt-dlp、nodeが必要です。同梱directory、PATH、Homebrewの順で解決します。Homebrewを使う場合は `brew install ffmpeg yt-dlp node@24`、既存版がある場合は互換性を確認して使います。

開発起動の制作・ライブラリ・モデルはcheckout内の `work/desktop-development/data/ChopLab Preview`、録音等の一時領域は同じ開発rootの `tmp` に保存します。インストール済みNEXTの制作と分離し、`gradlew clean` でも開発制作を消しません。通常終了で保存した制作は次の開発起動で復元します。Gradleから直接起動する場合も `:desktop:runLinkedPreview` が同じ境界を使います。別の隔離rootは `-PchoplabDevelopmentRoot=<directory>` で選べます。

`./scripts/run_mac_next.sh --debug` は、最初にビルド準備を行います。`Listening for transport dt_socket` が表示されるまでデバッガを接続しないでください。その表示後、アプリのmain実行前に `127.0.0.1:5005` でJVMデバッガの接続を待ちます。IDEのRemote JVM Attachで同じhost/portへ接続し、`LinkedPreviewMain.kt`、`NextBackend.kt`、共有Presenter/engineにbreakpointを置けます。JDKの `jdb -attach 127.0.0.1:5005` でも接続できます。別portは `./gradlew :desktop:runLinkedPreview --debug-jvm -PchoplabDebugPort=5006` です。音声threadを停止するbreakpointは音切れと時刻の停滞を起こすため、デバッガ停止中の遅延値を音声性能の測定に使いません。

音源選択はネイティブのファイルパネル、ウィンドウへのドロップにも対応。Commandキーのopen/save/Undo/Redo/quitを使います。新規データはApplication Support、既存の旧データ領域がある場合は移動せず維持します。システム音はhelperを優先し、OSの画面収録・システムオーディオ録音の許可が必要です。マイク許可は別です。

`youtube.com/watch?...` や `youtu.be/...` の貼り付けはHTTPS動画URLへ正規化します。複数ファイルは件数と現在のファイルを表示し、一部が失敗しても残りを処理します。完了後に成功分と失敗ファイルを確認して再試行できます。圧縮音源の取込直後の使用では、同じbytesの検証済みPCMを1回だけ再利用します（64MiB以内の1素材）。音質・フレーム・左右は変えず、超過した素材も従来と同じdecodeで扱います。

Macの配布・OS/CPU別の受入と、開発起動の成功は区別します。最新結果はROADMAPで確認してください。

NEXTもMacの「ファイル」「編集」「再生」メニューから操作できます。Command-Nで新しい制作、Command-Iで音源、Command-Oでライブラリ、Command-Shift-Oで制作を開き、Command-Sで保存、Command-EでWAV書き出し、Command-Z / Command-Shift-Zで制作のUndo / Redo、Command-.で全停止します。全停止後も、確定したプロジェクト保存とWAV・ステム書き出しは続きます。書き出しだけを止める場合は保存画面で「書き出しを中止」を選びます。新しい制作へ進む前に、保存・破棄・取消を選べます。録音中や処理中は、対応する編集・保存操作を無効にします。補助窓でも全停止を使え、Escapeで閉じられます。Windowsは既存と同じControlキー、RedoはControl-Yです。

「表示 → 文字サイズ」で100%・130%・200%を選ぶとその場で反映し、次回起動にも引き継ぎます。「表示 → 言語」はOS既定・日本語・英語を保存し、編集中の入力を保つため次回起動から適用します。ライブチョップや演奏録音中のPADはTabで選び、Space/Enterで押す・離す操作ができます。原曲波形は左右キーで移動、Home/Endで先頭・末尾へ移動し、HANDの円盤も左右キーで操作できます。

録音前の見込み時間、録音中の入力レベル・経過・残り時間、入力や出力の中断理由を表示します。保存できなかった録音は原音を保ち、再試行または明示的な破棄を選べます。Macの音声メニューから入力・出力機器の選択、一覧更新、再接続ができます。保存・書き出し成功後はSAVE画面にファイル名と「保存先を表示」が出ます。取消や失敗を成功として表示しません。

NEXTのウィンドウへ音源または `.choplab` 制作ファイルを1つドロップして開けます。音源の追加は1回のUndoで戻せ、元の音声bytesは保持します。複数の音源はライブラリの「ファイルを追加」から選びます。フォルダ・URL・複数ファイルをドロップしても、勝手に一覧取得したり先頭の音源へ置き換えたりしません。

## Mac同梱Preview

`./gradlew :desktop:packageMacPreview` は `desktop/build/mac-preview-app-image/ChopLab Preview.app` を生成します。Java、録音helper、取得/decodeツール、分離モデルを含み、起動folderやHomebrew PATHに依存しません。Previewの保存先は正式版と分離します。初回準備はHomebrewのffmpegとnode@24とXcode CLI、Python3.11以降が必要です。yt-dlpはupstreamの固定version/hashで取得し、同梱ファイルの一覧は [Macの依存定義](../scripts/mac_tool_policy.py) にあります。検証用Ogg fixtureには `brew install vorbis-tools` を使います。

このtargetは**ローカルad-hoc署名**です。Developer ID署名を求める場合は `CHOPLAB_MAC_SIGNING_IDENTITY` にKeychainの証明書名を設定し、`:desktop:packageMacSignedPreview` を使います。未設定/無効な証明書で自動的にad-hocへ切り替えません。署名・公証・再配布条件の実確認は別の受入です。product versionとMac buildは同じ `gradle.properties` のversion/buildNumberから生成します。

登録済みの公開Spotify Client IDは、Windowsと同じ `CHOPLAB_SPOTIFY_CLIENT_ID` をビルド時に指定するとMacアプリにも引き継がれます。Client Secretやtokenは同梱しません。未設定でもファイル取込などの制作は使え、Spotify接続時にClient IDを入力できます。実アカウントでのOAuthとAPI操作は別途確認します。

受入試験にはPython 3.11以降とJDK 21を使います。macOSに登録していないJDKの場合は、最初の行を `build_jdk="JDK 21のホームの絶対パス"` に置き換えてください。

```sh
build_jdk="$(/usr/libexec/java_home -F -v 21)" &&
python3 scripts/run_mac_acceptance.py \
  --app 'desktop/build/mac-preview-app-image/ChopLab Preview.app' \
  --java-home "$build_jdk"
```

`--system-audio` は短い確認音を鳴らし、PCM16とNEXT用float32の両経路で、他process音の取得・自分の音の除外・左右の分離を測ります。無関係な再生を止め、画面収録/システム音声の許可がある表示sessionで実行します。raw録音はメモリだけ、codec fixtureは一時領域に作成し最後に削除します。聴感を自動認定しません。

## Macの4工程NEXT

`./gradlew :desktop:packageMacLinkedPreview` で `desktop/build/mac-linked-preview-app-image/ChopLab NEXT.app` を作成します。Java、録音helper、取得/decodeツール、ドラム分離モデルを含み、単体で起動できます。初回ビルドはHomebrewのffmpegとnode@24、Python3.11以降とXcode CLIが必要です。[Macの依存定義](../scripts/mac_tool_policy.py) に登録した組合せだけを同梱します。現在の [40ファイル](../config/mac-media-tool-files-20261217.txt) と、[音声専用の21ファイル](../config/mac-audio-tool-files-20261217.txt) は別々に検証します。元の4工程・大きなPAD・右側の曲配置を使う新しい編集入口です。既存Previewと別のapp identityを持ち、制作はPreview領域の `next-v10` に分離します。ローカルad-hoc署名で、公証済みの一般配布とは別です。

WAV・FLAC・MP3・M4A（AAC/ALAC）・AAC・Ogg・Opus・AIFF/AIF・MP4・WebMの取込、チョップ、PAD、合成ドラム、曲への配置、原曲用のマイク録音、曲に合わせた声の録音、スクラッチ、保存/再開、WAV書出しを接続しています。オンライン候補からの明示取込、Mac端末音録音、音源ライブラリ、ドラム分離もNEXTへ接続済みです。NEXTのSpotify窓では曲情報を検索し、音源のダウンロードはPreviewで選択して行います。ライブラリはアーティスト→アルバム→曲の順に絞り込めます。起動と保存復元の再現手順は [TESTING](../docs/TESTING.md)、全制作機能と長尺音源の受入は [ROADMAP](../docs/ROADMAP.md) で管理します。

helperはmacOS14.0を明示してbuildし、最終アプリの最低OSは同梱helper・ツール・Java runtime・JAR内native依存の実バイナリから判定して、Info.plistと配布manifestへ記録します。ZIPの「はじめに.txt」にも同じ最低OSを記載します。例えばmacOS27.0を要求するcodecを含むbundleはmacOS27.0以降用です。使う配布物の記録を確認してください。Apple Silicon以外や古いOSは別のbytesでの検証が必要です。

窓の可視領域はOSの作業領域と文字サイズで確認します。文字を大きくした場合はPAD/詳細面をスクロールでき、曲と全停止は固定です。原曲の音量は大文字時にラベルを上へ配置して操作幅を保ちます。実ウィンドウの受入ではouter/content/work areaを測り、その内容sizeで16PADと主要操作の可視領域・実入力を別途確認します。PNGだけを実端末入力や音質の受入にはしません。

CIのZIPやローカルDMGからの導入・更新は、Python 3を用意して同梱の **「インストール.command」** を開きます。先に対象アプリの制作を保存して終了してください。この入口はアプリと対応manifestのbytes・署名を照合し、両方を同時に更新します。起動中は更新を拒否し、失敗時は元の組へ戻します。標準の導入先はホームフォルダーの `Applications` で、旧アプリとmanifestはその中の `.choplab-backups` に保全し、制作やLibraryのprofileには触れません。単に.appだけをドラッグした場合はmanifestが更新されないため、この入口を使ってください。ソースから同じ導入を行う場合は `python3 scripts/install_mac_preview.py --app <配布元.app> --manifest <対応manifest.json>` です。

配布用の内容は `python3 scripts/stage_mac_preview_distribution.py --app <NEXT.app> --manifest <対応manifest.json> --output <新しい出力先>` でまとめます。clean sourceのapp/manifest、installer、最低OSと導入手順を一緒に格納します。Mac CIは最終ZIPを展開し、隔離先への新規導入と更新、その導入先からの制作・通常終了再開まで検査します。

梱包後の受入は `scripts/run_mac_next_acceptance.py` を使います。インストール済みアプリでは、インストール時に保存したmanifestを `--manifest` で指定します。標準のbuild出力では省略できます。全ファイル・hash・署名を照合してから隔離profileで制作通しと通常終了・再開を確認します。

受入試験にはPython 3.11以降とJDK 21を使います。macOSに登録していないJDKの場合は、最初の行を `build_jdk="JDK 21のホームの絶対パス"` に置き換えてください。

```sh
build_jdk="$(/usr/libexec/java_home -F -v 21)" &&
python3 scripts/run_mac_next_acceptance.py \
  --app "$HOME/Applications/ChopLab NEXT.app" \
  --manifest "$HOME/Applications/.choplab-manifests/ChopLab NEXT.app.json" \
  --java-home "$build_jdk"
```

## 保存と復旧

MacとWindowsのNEXTで、曲の保存やWAV・ステムの書き出し中に終了を選ぶと、処理を続けて画面に案内を出します。保存先を確認し、処理が終わってからもう一度終了してください。録音の保存や自動保存に失敗したときは、確認画面で終了を取り消すと同じ画面で再試行できます。

MacとWindowsのNEXTは、録音途中のファイルを別の起動中の画面が復旧しないように、保存先ごとに一つのアプリだけが開けます。「保存先を使用中です」と出たら、先に開いたアプリで制作を保存して終了し、「再試行」を選びます。終了後はOSがロックを解放します。空の `.next-session-v1.lock` と `.autosave-v1.lock` は残っていて正常です。手動で削除する必要はありません。

自動保存は原音を含めて復元できた最新の世代から再開します。読み取れない文書を置き換えるときは、`autosave` 内に `retained-unreadable-*.json` として元の内容を退避します。復元に失敗したときは「保存先を開く」からフォルダ全体を別の場所へコピーし、原音や自動保存を保持してください。

## データ・接続・検証

Mac NEXTの受入scriptへ `--microphone` を付けると、実マイクを約2秒だけ開き、素材化・Undo/Redo・自動保存からの再開・入力解放を確認します。録音は隔離した一時profileに置き、終了時に削除します。標準の検証やCIでは実マイクを開きません。マイク許可と入力デバイスが必要で、聴感や往復遅延の検査とは別です。

制作autosaveとlibraryはapp専用領域にあり、実行ファイルの更新と分けます。既存install scriptはversion/hashに結び付いたapp-imageを保持し、利用者の制作を上書きしません。Previewの専用設定/autosave/library/cache/lock分離は段階1Cで検証します。

NEXTの「Spotify情報」は曲名・artist・お気に入り・検索結果を表示し、「Spotifyで開く」から対象曲へ戻る専用窓です。制作・音声・Undo・ライブラリを変更せず、旧PreviewのYouTube自動照合へ接続しません。認可は[PKCE S256](https://developer.spotify.com/documentation/web-api/tutorials/code-pkce-flow)、scopeは `user-library-read` のみです。tokenと取得した曲情報はメモリ内だけに保持し、連携解除・アプリ終了で破棄します。窓を閉じると進行中の認証・取得を取り消し、成立済みの接続はアプリ終了まで保持します。429は `Retry-After` の待ち時間を表示して取得を止め、時間経過後に利用者が再試行できます。

公開Client IDは `CHOPLAB_SPOTIFY_CLIENT_ID` でMac NEXTのビルドへ渡すか、窓内でその起動中だけ設定します。Client Secret・token・秘密鍵は指定・同梱しません。Spotifyの登録先[Redirect URI](https://developer.spotify.com/documentation/web-api/concepts/redirect_uri)は `http://127.0.0.1/callback`（ポートなし）。実際の認証では空いている動的ポートを使い、token交換にも同じURIを渡します。`localhost` は使いません。[Development mode](https://developer.spotify.com/documentation/web-api/concepts/quota-modes)ではアプリ所有者のPremiumと最大5人の許可ユーザー登録が前提です。OAuth画面を通っても未許可ユーザーのAPIは403になるため、接続表示をAPI成功としません。

2026-09-28に[Developer Policy](https://developer.spotify.com/policy)を照合しました。リンク付きmetadata閲覧を独立させていますが、他サービスのcontentとの統合禁止、mix禁止、帰属表示などの製品全体の条件を満たしたとの判定は未了です。実accountのOAuth/API、native窓の操作、一般配布の適合確認は独立した受入としてROADMAPに残し、未解決の連携を一般配布へ有効化しません。従来のPreviewで選んだ曲を取り込む操作と、NEXTの曲情報を閲覧する操作は分けて検証します。

Windows配布物はWindowsで起動・応答・停止、native dialog、音声routeを試し、対象revisionと全app-image bytesを結果に結び付けます。詳しくは [TESTING](../docs/TESTING.md)、[RELEASE](../docs/RELEASE.md)、[PRIVACY](../PRIVACY.md) を参照してください。

NEXTの圧縮音源は元のbytes・rate・左右を保って保存し、再生時はfloatへデコードして共有の48 kHz変換を使います。新engineの常駐上限（48 kHz stereoで約349秒）が適用されます。圧縮原本を含むschema10制作ファイルのAndroid NEXTでの再開は未対応です。Mac/Windows NEXT間は同じdecoder経路ですが、実Windows端末でのcodec受入は別途行います。

NEXTの「1 入れる」→「マイクで録音」は空の制作でも使えます。停止すると音全体が原曲になり、既存のPAD・曲を保持したままチョップできます。録音の取消は制作を変更せず、停止後はUndoで前の原曲へ戻れます。最大5分で、制作内の音声量上限・保存容量によって短くなります。入力は既存Java Sound経路の48/44.1 kHz・PCM16、ステレオ入力はモノラルに合成し、保存はfloat WAVです。実機の録音品質・遅延は別途確認します。
