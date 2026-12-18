# Third-party notices / 第三者ソフトウェア

ChopLab / おとひろい / Earth Song のオリジナルコードは [MIT License](LICENSE) で提供します。
第三者のライブラリ、実行環境、モデル、同梱ツールには各提供元の条件が適用されます。

NIO再ビルド検証の `scripts/acceptance/NioUndesugar.java` は、R8の `DesugaredLibraryJDK11Undesugarer` の変換を単独実行用に移したものです。R8 project authorsのBSD条件を [r8-verification-BSD.txt](licenses/r8-verification-BSD.txt) に保持します。検証時に使うOW2 ASM 9.9.1はBSD-3-Clauseです。これらは検証用で、アプリへ新しい実行依存を追加しません。
この索引だけで、配布物のライセンス本文や対応するソースの提供を代替しません。

配布時は `scripts/prepare_source_notices.py` がこの本文、独立したlicense全文、固定manifestとrecipe、`SOURCE-INDEX.json` / `SOURCE-INDEX.md` を同梱します。Androidは `assets/source-notices/`、Macは `Contents/app/`、Windowsはapp-image直下から読めます。共通のApache-2.0・LGPL-2.1・JNA表示とGPLv3本文の取得物・entry・hashは `config/source-notice-texts.json` に記録し、NIO configurationの本文は下記の固定bytesを使います。取得indexの生成は全依存のnotice網羅・完全な対応source・公開提供の認定ではありません。未解決のAndroid再利用native、NIO、Mac toolsはindexにも明記します。

## Built-in sounds

DUSTY JAZZ、BOOM BAP、VINYL SOUL、LO-FI TAPE、CLEAN STUDIO は、
`shared/src/commonMain/kotlin/com/choplab/sampler/audio/BuiltInDrumKits.kt` にある
独自の決定的PCM合成です。第三者の録音素材をコピー・ダウンロードしたものではありません。
この実装と生成音はChopLabのMIT Licenseで提供します。利用者が持ち込む素材の権利は別です。

## Current dependency families

実際のバージョンはGradle設定・バージョンカタログを正本とし、ReleaseのSBOMで解決済みの依存を記録します。
推移依存とネイティブ部品も、最終APK/Windows zipに入った実物を確認します。

| Family | Upstream and license information | Distribution handling |
|---|---|---|
| Kotlin、coroutines、serialization | [JetBrains Kotlin](https://github.com/JetBrains/kotlin)、[kotlinx.coroutines](https://github.com/Kotlin/kotlinx.coroutines)、[kotlinx.serialization](https://github.com/Kotlin/kotlinx.serialization) / Apache-2.0 | 各ライセンスと著作権表示を保持 |
| AndroidX、Jetpack Compose | [AndroidX](https://android.googlesource.com/platform/frameworks/support/) / Apache-2.0 | 解決されたAAR/JARのnoticeを保持。AndroidX Test runner 1.7.0は対応instrumentation APKだけの明示依存 |
| Compose Multiplatform、Skiko | [Compose](https://github.com/JetBrains/compose-multiplatform)、[Skiko](https://github.com/JetBrains/skiko) / Apache-2.0 | Skiaなど内包ネイティブ部品のnoticeも保持 |
| Java Native Access | [JNA](https://github.com/java-native-access/jna) / Apache-2.0 または LGPL-2.1-or-later | 選択した配布条件と同梱native noticeを保持 |
| ONNX Runtime 1.32.0 | [ONNX Runtime](https://github.com/microsoft/onnxruntime/tree/v1.32.0) / [MIT](licenses/onnxruntime-LICENSE.txt) | [第三者の表示](https://github.com/microsoft/onnxruntime/blob/v1.32.0/ThirdPartyNotices.txt) とAndroid・Windows・Macの各配布物を照合 |
| youtubedl-android | [youtubedl-android](https://github.com/yausername/youtubedl-android) / GPL-3.0 | 現在のAndroid取込に同梱。Python/FFmpeg等の条件と対応sourceを含めて扱う |
| NewPipeExtractor v0.26.5 | [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor/tree/v0.26.5) / GPL-3.0-or-later | 新しい取込workerのruntime依存。正確なcommit・JAR/POM/module/source JARのhashと推移依存は `config/newpipe-dependencies.json` に固定。公開時は組合せのライセンス条件、対応sourceとbuild手順、表示を実物に合わせて提供 |
| NewPipeExtractorの推移依存とAndroid NIO desugar | nanojson、jsoup、jsr305、protobuf-javalite、Rhino、`desugar_jdk_libs_nio`、`desugar_jdk_libs_configuration_nio` | 固定座標・個別license表示・取得物hashは `config/newpipe-dependencies.json` を参照。最終APKに実際に含むものを照合し、必要なlicense本文・表示・source提供条件を満たす |
| yt-dlp 2026.12.12 | [本体](https://github.com/yt-dlp/yt-dlp/blob/2026.12.12/README.md#licensing) はUnlicense。Mac・Windows同梱のPyInstaller版はGPL-3.0-or-later | [本体の表示](licenses/yt-dlp-LICENSE.txt)・[第三者の表示](licenses/yt-dlp-THIRD-PARTY.txt)・[GPL全文](licenses/GPL-3.0.txt)を同梱。第三者の表示は行末の空白のみ正規化 |
| FFmpeg / FFprobe | [FFmpeg](https://ffmpeg.org/legal.html)、[Windows build](https://www.gyan.dev/ffmpeg/builds/) | build構成によりGPL等が適用される。実際の固定buildに対応するlicense/sourceを提供 |
| Node.js | [Node.js](https://github.com/nodejs/node) / MITおよび同梱部品の条件 | Mac CIで使用した [v24.24.0の全文](licenses/node-v24.24.0-LICENSE.txt) を同梱。別の版を使う場合は、ツールの記録とその版の表示を照合 |
| Windows 音声専用 FFmpeg 候補 | [FFmpeg 8.1.2](https://ffmpeg.org/releases/)、[Rubber Band 4.0.0](https://breakfastquay.com/rubberband/)、[MSYS2 CLANG64](https://packages.msys2.org/) | opt-in。GPL-3.0-or-later の FFmpeg tools と固定した音声 codec/TLS の DLL。`config/windows-ffmpeg-audio.json` が元 binary・対応 source archive・派生 files を固定し、`ffmpeg-notices/` と `FFmpeg-SOURCES.json` を保持する。対応 source は app ZIP と別に提供し、公開提供条件の確認は release gate |
| Windows 音声候補の build tools | [LLVM-MinGW](https://github.com/mstorsjo/llvm-mingw/releases/tag/20260922)、[NASM](https://www.nasm.us/)、[Meson](https://mesonbuild.com/)、[Ninja](https://ninja-build.org/) | build 時だけ使用。LLVM/MinGW runtime notice は候補に保持。compiler/source の hash と手順は上記 manifest と `scripts/build_windows_audio_runtime.py` |
| cryptography 50.0.2 | [PyCA](https://pypi.org/project/cryptography/50.0.2/) | Apache-2.0 OR BSD-3-Clause。loopback TLS 試験の一時証明書生成用。app へ同梱しない |
| QuickJS-NG 0.17.0 (Windows) | [upstream source](https://github.com/quickjs-ng/quickjs/tree/6d46d07d04041b40f4f49eaa7fdebe44c314c699) / MIT | 公式x64 executable、source commit、実bytes/SHA-256とMIT本文を `config/windows-quickjs.json` に固定。全文を `licenses/quickjs-LICENSE.txt`（行末空白のみ正規化）と配布 `tools/QuickJS-LICENSE.txt`（上流固定bytes）に保持 |
| Drum separation model | [StemSplitio/htdemucs-ft-drums-onnx](https://huggingface.co/StemSplitio/htdemucs-ft-drums-onnx) / model cardのMIT条件 | 固定commit・hash・model cardと元Demucsのattributionを保持 |
| Four-part separation model | [StemSplitio/htdemucs-onnxの固定model card](https://huggingface.co/StemSplitio/htdemucs-onnx/blob/d54ed9eb60e258ea82131c6ee14578628816456a/README.md) / MIT、元[Demucs](https://github.com/facebookresearch/demucs/blob/main/LICENSE)のattribution | 単一HT-Demucs、commit `d54ed9eb60e258ea82131c6ee14578628816456a`、`htdemucs_fp16weights.onnx` 165,612,636 bytes、SHA-256 `d05c269d0178d2a72ad484b10b11dd370193fc923201c3b27a99f848745db70a`。明示download・全size/hash検証・既存cache保全。FT drums専用モデルとは別 |
| Desktop Java runtime | [Eclipse Temurin](https://adoptium.net/)、[OpenJDK](https://openjdk.org/legal/) | GPL-2.0 with Classpath Exception等。runtime/legalの同梱表示を保持 |
| Gradle Wrapper / build plugins | [Gradle](https://github.com/gradle/gradle)、[CycloneDX Gradle](https://github.com/CycloneDX/cyclonedx-gradle-plugin) | Wrapper・build用依存の各licenseを保持 |

Androidの任意指定の音声runtime候補は、元のFFmpeg AAR 0.18.1を保持し、arm64のFFmpeg/FFprobeとその共有library ZIPの3 entryだけを置換します。FFmpegは同じ7.1.1の[公式source](https://ffmpeg.org/releases/ffmpeg-7.1.1.tar.xz)からNDK r28c/API 29で再buildし、音声decoder/encoder、音声filter、container/parser/protocolとTLSを残します。不要な動画codec・描画・debug情報を除き、共有libraryの重複を避けます。libvorbis、Opus、LAME、GnuTLS等の外部libraryとPython側の共有依存は、hash固定した元AARのbytesを変更せず再利用します。Java、consumer rules、他ABIも元bytesのままです。

この候補と組み合わせる Python linkage 派生は、同じ library AAR 0.18.1 の arm64 ZIP にある link 用 alias `usr/lib/liblzma.so` だけを除きます。Android system の同名 library を私有 cache が隠す問題への互換修正です。実行時 SONAME `liblzma.so.5`、元 XZ 5.8.1 ELF、Python `_lzma` を含む 1,006 entry は内容と mode を保持します。元 Python/FFmpeg の 252 ELF の DT_NEEDED を検査し、除去名への依存がないことを recipe が要求します。再梱包に伴う ZIP 圧縮形式と bytes の変更は `config/android-ffmpeg-audio.json` に固定し、元 AAR/source の identity、25 個の他 AAR entry、依存 metadata、各ライセンス・対応 source の提供条件を維持します。codec/TLS の削除や OS library の同梱はしません。

元AAR・公式source・上流Termux recipeのcommit・対応する18組の公開header source・NDK・派生AAR/各native entryのbytes/SHA-256は `config/android-ffmpeg-audio.json`、再build手順は `scripts/build_android_audio_runtime.py` が正本です。生成receiptは依存closure、変更しないentry集合、configure内容を含みます。このFFmpeg buildは `--enable-gpl --enable-version3` を用い、GPLv3本文をnative ZIP内の `licenses/FFmpeg-COPYING.GPLv3` に保持します。外部libraryの個別license、元AARの対応sourceとTermux patch群、必要なbuild/install手順、配布物近傍のsource提供と利用者へのnotice配達は引き続き公開判定の対象です。hash一致やこの候補recipeだけで、それら全ての提供を完了したとは扱いません。

`scripts/prepare_next_native_candidate.py` と手動のNEXT native candidate workflowは、上記Android/Windows recipeと固定値を再利用して候補appへ接続します。新しいnative依存やlicense例外を追加しません。候補名・CI artifactの保存期間・cross buildの成功によって、対応sourceとnoticeの提供条件は変わりません。対象source cacheと受入の再現手順は [RELEASE](docs/RELEASE.md#配布サイズの測定境界) に記載します。

WindowsとMac NEXTには、Maven CentralのONNX Runtime 1.32.0から `scripts/prepare_desktop_runtime.py` で作成したJARを同梱します。Javaクラス、POM、ThirdPartyNotices、対象OSで読み込むライブラリは元のバイト列を保持します。Windowsはx64用DLL、Mac NEXTはApple Silicon用の `libonnxruntime.dylib` と `libonnxruntime4j_jni.dylib` を使います。対象外のOS用ライブラリとMacのデバッグ情報は除きます。モデル、演算子、精度は変わりません。

上流のJARとソースのURL、サイズ、SHA-256、MITライセンスの出所、OS別の検証値は `config/desktop-onnxruntime.json` にあります。各ファイルのサイズとSHA-256をWindowsの `app/onnxruntime-windows.json` とMac NEXTの `Contents/app/onnxruntime-mac.json` に記録します。JARは再現可能なZIP_STORED形式で作り、配布ZIPで圧縮します。MIT全文は `licenses/onnxruntime-LICENSE.txt` と同梱のライセンスに収録します。対応するソースの提供条件は [配布手順](docs/RELEASE.md) を参照してください。

Windowsのドラム専用モデルは初回の明示分離操作時に既存のcommit固定URLから取得し、165,612,636 bytesとSHA-256を検証して私有cacheへ保存します。これは4stemモデルとは別資産で、旧ドラム専用モデルの成功を4stem品質の証拠にしません。Macの既存モデル同梱構成は維持します。

GPL部品を組み合わせた配布物には、その組合せに適用されるGPL条件と対応するsource/build手順が必要です。
ChopLab単体のMIT表示だけで、組合せ全体をMIT-onlyと扱いません。
署名鍵・token・利用者音声は対応sourceへ含めません。
旧版は [元のリポジトリの保存タグ](https://github.com/dj-thank/choplab-sampler/tree/archive/pre-rebuild-v0.18.0) から追跡できます。

Mac media policy `config/mac-media-tool-files-20261024.txt` adds the exact observed 40-file graph with Brotli 1.2.1 (MIT), c-ares 1.34.9 (MIT), HdrHistogram_c 0.12.1 (CC0-1.0 OR BSD-2-Clause), and SQLite 3.54.1 (upstream blessing). Source URLs, publisher-declared source hashes, ABI evidence and the CI observation are recorded in `config/mac-media-source-review-20261024.json` and included in source notices. The c-ares `21:8:19` libtool version maps to `2.19.8`, and HdrHistogram's ABI version is `6.5.4`; neither is the project version. Previous exact graphs remain valid; mixed or unknown library sets are rejected. This reviewed input graph is not a complete corresponding-source or public-release receipt.

The October 25 policy `config/mac-media-tool-files-20261025.txt` replaces only the three ICU 78.3 libraries with ICU 79.1. [ICU's fixed release license](https://github.com/unicode-org/icu/blob/release-79.1/LICENSE) is Unicode-3.0 with included third-party notices. The official source URL, declared hash, version-header evidence and failed CI observation are in `config/mac-media-source-review-20261025.json`. All three libraries must match the same reviewed graph; partial upgrades and future versions are rejected. This source review does not complete the bundle's corresponding-source delivery.

## Android NIO desugar 2.1.5 — source and license evidence

`config/newpipe-dependencies.json` はGoogle Mavenで取得したNIO本体とconfigurationの両JAR/POMをURL・bytes・SHA-256で固定します。`:app:verifyNewPipeDesugaring` は解決した推移依存を含む全座標と両JARを照合します。設定だけでなく、configuration JARにある29個の補助classも検査対象です。これらが最終APKへどの形で入るかはD8/R8後の配布物で確認します。

- NIO本体は[固定source](https://github.com/google/desugar_jdk_libs/tree/73170c345e6a762fc6a1f0301bb15218850023ef)のBazel targetとR8の公開配布変換から全1,459 classのbytesを再現しました。[CI結果](https://github.com/dj-thank/choplab-sampler/actions/runs/40186680717)と `config/nio-source-class-map-20261025.json` にclass hash・生成元・source headerを保持します。577 source fileのうち571はGPL-2.0-only＋Classpath例外、6はApache-2.0の本文を持ち、集約条件をmanifestへ反映しました。[GPLv2＋Classpath例外本文](licenses/desugar-jdk-libs-LICENSE.txt)とApache-2.0本文を同梱します。8生成classを含め全classが一致しますが、ZIP全体のbytesは異なります。これはNIO本体の対応確認であり、アプリ全体の対応source提供・notice配達を完了したという意味ではありません。
- configurationの[固定R8 source](https://r8.googlesource.com/r8/+/c331a820ddae7dea41f41a04375b784486d0f705/src/library_desugar/)では、BSD-3-Clauseの67入力から補助classをコンパイルし、公式のwrapper変換を適用して全29 class bytesの一致を確認しました。`config/nio-configuration-source-class-map-20261025.json` と `scripts/acceptance/verify_nio_configuration.py` が入力と再現手順を保持します。Gitilesのtar/gzip包は取得ごとに変化するため、全74 source fileの内容digestと各compile入力hashを検証します。生成されたconfiguration JSON・lint 2ファイルと、アプリ全体の対応source提供は未確認です。

以下はconfiguration JAR内の `LICENSE` 全文です（1,491 bytes、SHA-256はmanifestの `license_evidence`）。この本文の保持だけで、NIO全体の例外判定、組合せの対応source提供、APK内のnotice配達が完了したとは扱いません。公開前の判定は[RELEASE](docs/RELEASE.md#newpipenioを含む配布の条件)に従います。

```text
Copyright (c) 2016, the R8 project authors.
All rights reserved.

Redistribution and use in source and binary forms, with or without
modification, are permitted provided that the following conditions are met:

* Redistributions of source code must retain the above copyright notice, this
  list of conditions and the following disclaimer.

* Redistributions in binary form must reproduce the above copyright notice,
  this list of conditions and the following disclaimer in the documentation
  and/or other materials provided with the distribution.

* Neither the name of Google Inc. nor the names of its
  contributors may be used to endorse or promote products derived from
  this software without specific prior written permission.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE
FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL
DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR
SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER
CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY,
OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE
OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
```

## Planned dependencies

Concentus、4stemモデル、AI SDK等は、実際に導入した時点で
正確なversion・取得元・条件・配布内容をこの文書とSBOMへ追加します。
計画に名前があるだけの部品を、現在同梱しているとは記載しません。

## Trademarks

AKAI、AKAI Professional、MPCは各権利者の商標です。
ChopLabは独立した製品で、これらの権利者との提携・後援を示しません。
第三者のロゴ、firmware、専有project形式、固有の外観は同梱しません。

## Local macOS Preview tools

Mac PreviewはHomebrewのFFmpeg/FFprobe、Nodeとそれらのdylibを私有build領域へ複製し、loader参照を同梱配置へ変更します。元のインストールは変更しません。実version、元bytes/配置変更後のhashはtool manifest、許可するnative集合は `scripts/mac_tool_policy.py` に列挙した日付付きの完全集合が正本です。yt-dlp standaloneは2026.12.12、upstream assetのSHA-256を固定します。

2026-10-06のMac CIでNode共有依存の2ファイルが更新されたため、従来の40ファイル集合に加え、`config/mac-media-tool-files-20261006.txt` の40ファイル集合を明示して扱います。差分は `libhdr_histogram.6.3.3 → 6.4.4` と `libsimdjson.33.0.0 → 34.0.0` のみ。両集合は準備時に完全一致で検査し、混在・追加・欠落を許可しません。選択した集合をtool manifestへ記録します。Homebrewの現行recipeは [HdrHistogram_c 0.12.0](https://github.com/HdrHistogram/HdrHistogram_c/tree/0.12.0)（CC0-1.0 OR BSD-2-Clause）、[simdjson 5.0.2](https://github.com/simdjson/simdjson/tree/v5.0.2)（Apache-2.0）を参照します。これらのsource取得先・宣言licenseと、実bundleの対応source/build/本文配達の完了を区別し、Mac toolsの `NOASSERTION` と公開前の提供条件を維持します。

2026-10-13のMac CIでOpenSSLのABIが更新されたため、`config/mac-media-tool-files-20261013.txt` の40ファイル集合を追加します。20261006集合からの差分は `libcrypto.3.dylib`/`libssl.3.dylib` を `.4.dylib` へ置き換えた2ファイルだけで、旧集合・新集合とも完全一致を要求し、片方だけの更新を拒否します。CIが使用したHomebrew OpenSSL 4.0.3のsourceは [openssl-4.0.3.tar.gz](https://github.com/openssl/openssl/releases/download/openssl-4.0.3/openssl-4.0.3.tar.gz)、recipeのSHA-256は `325b5c806167c13b40b1ffeadfe0248197c00eccc4cf123ec1e28d2d2fd216d9`、[upstream license](https://github.com/openssl/openssl/blob/openssl-4.0.3/LICENSE.txt) はApache-2.0です。既存のApache-2.0本文と新policyをsource noticeへ含めます。実bundleの対応source/build・全notice提供を確認するまで、Mac toolsの `NOASSERTION` とlocal-acceptance-only境界は維持します。

2026-10-15のMac CIではSQLiteだけが `libsqlite3.3.53.4.dylib` から `libsqlite3.3.54.0.dylib` へ更新されました。`config/mac-media-tool-files-20261015.txt` にその1ファイルだけを置換した40ファイル集合を追加し、他の集合との混在・追加・欠落と未確認の将来版は引き続き拒否します。Homebrew recipe（commit `05a2163181f54c724469013573922fab4d054e47`）が示すSQLite 3.54.0の [公式source](https://www.sqlite.org/2026/sqlite-autoconf-3540000.tar.gz) を取得し、SHA-256 `134ec0802dda5795816e25d25872d20b312cb3973438c49b30bc40b7705ea9ed` とsource先頭のblessingを照合しました。SQLiteは [public domain](https://www.sqlite.org/copyright.html) です。sourceの本文を以下に保持します。完全なMac bundleの対応source/build提供が完了したとの宣言にはしません。

```text
2001 September 15

The author disclaims copyright to this source code.  In place of
a legal notice, here is a blessing:

   May you do good and not evil.
   May you find forgiveness for yourself and forgive others.
   May you share freely, never taking more than you give.
```

Mac NEXTもオンライン音源取得のため同じFFmpeg/FFprobe・Node・yt-dlpとdylibを同梱し、上記の完全一致policyと同じlicense/source条件を適用します。NEXTにも既存Previewと同じcommit/SHA-256固定のドラム分離モデルを同梱し、上記モデルのライセンス条件を適用します。ローカルcodecだけの構成も、旧版と現在の21件を `scripts/mac_tool_policy.py` で個別に確認します。

このローカルbundleは一般配布のlicense適合済みartifactではありません。FFmpegのGPL構成、Nodeの内包/共有library、yt-dlp standalone内の依存のlicense本文・対応source/build手順の提供を、公証/公開前に完了する必要があります。JDKのlegal文書は内容を保ち、bundle内の参照リンクを通常ファイルとして同梱します。
