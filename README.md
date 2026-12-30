# HKM Keyboard · 翻訳こんにゃく for Morphe

[English](#english) · [日本語](#日本語) · **Built with PLaMo.**

## English

HKM Keyboard is an unofficial Android keyboard based on Gboard with a live translation bar powered by [microPLaMo](https://github.com/IBA-HOK/microPLaMo). It uses its own app ID (`jp.hkm.gboard`), so you can keep official Gboard (`com.google.android.inputmethod.latin`) installed and switch between them. The bar sits just above the keyboard candidate strip without hiding it, and the patch extends the IME's reported content and visible insets by the bar height so apps lift their input boxes above the bar too. The two-line preview is inspired by [honnyaku-konnnyaku](https://github.com/IBA-HOK/honnyaku-konnnyaku).

### Trying the release candidate

Choose the **Pre-release** entry in [Releases](https://github.com/IBA-HOK/honnyaku-konnnyaku-morphe/releases) for the features below. The `latest` link still points to the stable version. This is an unofficial build. Keep a fallback keyboard enabled.

- **Write in stages:** tap a translation at the end of the line, then keep typing. Only the new part is translated while the committed prefix still matches. **Undo** restores a recent translation in compatible editors, preserving your additions.
- **Read and reply:** when you pin a received message, **Translate received** opens automatically the next time the keyboard appears in an eligible field, until you unpin it or close the card explicitly. The pin lasts only for the current IME process and is not saved. Reopening in the same identifiable field from that session may restore the card's contents; otherwise a fresh card follows the normal clipboard behavior, including the automatic-update setting. Pinning no longer freezes clipboard updates. The card hides with the keyboard. You can refresh it explicitly, collapse it, or use its language for your reply. A reply takes priority over a pending received translation, which can restart afterward.
- **Check before sending:** open details or long-press the preview to read the full result. With no current result, select text or place the cursor at the end of a long line and open details for manual translation. Reverse translation is for comparison, not a guarantee of accuracy. HKM never presses Send.
- **Personalize:** use either language menu to save or swap pairs. Settings include appearance, app-specific rules, privacy, protected names, power saving and model management.

### Install a single APK

1. Use an ARM64 Android 9+ test device with at least 1 GiB free for model installation. Keep a working keyboard enabled.
2. Download **[hkm-keyboard.apk](https://github.com/IBA-HOK/honnyaku-konnnyaku-morphe/releases/latest/download/hkm-keyboard.apk)** from [Releases](https://github.com/IBA-HOK/honnyaku-konnnyaku-morphe/releases/latest), check its hash against `SHA256SUMS`, then install it. **No companion app or manual patching is needed.** The `.mpp` is for builders only.
3. Open **HKM Keyboard**. Set **翻訳元（入力）** (source) and **翻訳先（出力）** (target). The default pair is **Auto → English**. Choose a specific source if detection is unreliable for short words. The 53 languages and Easy Japanese use one model. Settings are saved automatically.
4. Read the [PLaMo Community License](https://plamo.preferredai.jp/info/plamo-community-license-en). If you agree, tap **モデルをダウンロード**. When the transfer starts, you can close the app. Reopen it to check for **モデルはインストール済みです。** (Installed). If needed, check storage and connectivity and tap **再試行** (Retry).
5. Tap **Android の入力方法設定を開く** to enable **HKM Keyboard** in system settings. Return to the app and tap **キーボードを選択** to select it. Use the keyboard picker to switch back to Gboard. The gear icon on the bar reopens settings.
6. In a notes app turn on the translation switch on the bar above the keyboard to enable translation. Type `こんにちは` or `bonjour` and pause. The upper line shows the original and the lower line shows the translation. The first request loads the model. When the translation appears on the bar, tap it to replace the line before the cursor. With the default scope, translation mode stays on after tapping and when switching fields (turn the switch off manually to stop it). Some editors support preview only.
   Tap **×** on the bar to hide it for the current field. It does not appear in fullscreen extract mode, landscape fields with too little space above the keyboard, or password/numeric fields.

### Translate a received message

1. Copy the message in your chat app, open the reply editor, then tap **Translate received** on the HKM bar. The card shows the translation first, then the original. The initial pair is your usual pair inverted (your **Tgt** language becomes **Src**, and your **Src** becomes **Tgt**, using the device language when **Src** is Auto).
2. The card's top row has the source dropdown on the left and the target dropdown on the right. Change either to re-translate immediately; these do not change the bar's sending settings.
3. The card stays open while you type your reply, so you can read it and use normal bar translation at the same time: pause typing, tap the preview translation on the bar to put it in the input field, and press send in the chat app. While the card is visible, HKM reports the card's top edge as the IME content top, so apps that resize or pan above the keyboard also lift their input area above the card (closing the card restores the usual height). Close the card with **×** or **受信を閉じる** / **Close received**; switching to another input field also closes an unpinned card. Choose **Pin** (**固定**) on the card to keep the received translation ready: the next time the keyboard appears in an eligible field, the card opens automatically without tapping **Translate received**, until you unpin or close it explicitly. The pin lasts only for the current IME process and is not saved. Reopening in the same identifiable field from that session may restore the card's contents; a card opened in another field uses the current clipboard and follows the automatic-update setting. Pinning does not stop clipboard updates. Language dropdowns open just below the tapped button and close when you tap the same button again.

**Updating from v0.3.0–v0.3.2:** Those builds either drew inside Gboard's `inputArea` (top-of-screen untouchable bar) or crashed at startup. Root causes found via emulator testing: Gboard's `Application.onCreate` rejects non-Google signing certificates (`APK is signed by unrecognized certificates`), and `onComputeInsets` bytecode hooks were fragile. v0.3.3 disables Gboard's self-signature check during patching, never patches `onComputeInsets` in bytecode, and shows a `PopupWindow` positioned by querying Gboard's public `ime.onComputeInsets()`. Install the new APK over earlier HKM Keyboard releases (`adb install -r hkm-keyboard.apk`); your model and language settings are kept.

**Coming from v0.2.0?** This is a new app, not an in-place update. Download the model again and set your languages in HKM Keyboard. After testing, you can remove the old translator app. Do not uninstall official Gboard. If you previously replaced it with the old modified build, that build still occupies the official package name; HKM Keyboard does not restore or modify it.

### Privacy and limits

- Live translation is off by default. It translates up to 96 UTF-16 units before the cursor on the current line, including existing text. After a commit it can read back up to 4096 additional units of committed prefix plus a boundary character to verify edits. The last eight bar edits are held only in memory for that input session. Manual details can read text and selections up to 4096 UTF-16 units. Longer lines, selections, passwords, numeric and no-learning (e.g. incognito) fields are skipped. URL/search bars in Chrome are included (except Incognito). Apps can mislabel fields; avoid sensitive input.
- Received-text translation reads the clipboard when you open the card and while the card stays open with automatic updates enabled. Pinning does not stop these reads or clipboard-driven updates. The clipboard listener is removed as soon as the card closes and never runs in the background; it never writes to the clipboard. The copied text is used in memory only for the current field, up to 480 UTF-16 units. Longer messages are refused with a request to copy a shorter excerpt instead of being silently truncated. The feature makes no network requests, does not save settings and adds no Android Share action.
- Translation runs locally. The extension does not persist typing history or change the underlying keyboard's own network settings. The model installer uses the [microPLaMo releases API](https://github.com/IBA-HOK/microPLaMo/releases), preferring stable `.p3q` assets with a matching SHA-256 sidecar, falling back to prereleases. Android DownloadManager downloads the model (currently ~480 MiB); a background job verifies it before installation. Mobile data is allowed; Wi-Fi is recommended.
- Experimental: APK structure and signatures are checked, not installation or runtime on a physical device. Google-dependent features, floating and split layouts may not work. Gboard's own startup signature check is disabled so the re-signed keyboard can run; Google Play Services may refuse some Google-account cloud features for the unofficial signature.

## 日本語

HKM Keyboard は [microPLaMo](https://github.com/IBA-HOK/microPLaMo) で入力中の単語・短文を翻訳する非公式の Android キーボードです。[翻訳こんにゃく](https://github.com/IBA-HOK/honnyaku-konnnyaku) を参考に、原文と訳を2段で表示します。バーは変換候補の帯を隠さず、その上側に配置します。同時にIMEが報告するコンテンツ上端をバー分だけ上に広げるため、DiscordやMuseのようなアプリも入力欄をバーの上まで持ち上げます。バーも変換候補も隠さず両方使えます。アプリ ID は `jp.hkm.gboard` で、公式 Gboard（`com.google.android.inputmethod.latin`）とは別です。**公式版を残したまま切り替えて使えます。**

### プレリリース版を試すには

以下の新機能を試す場合は [Releases](https://github.com/IBA-HOK/honnyaku-konnnyaku-morphe/releases) の **Pre-release** 表示がある版を選んでください。`latest` は引き続き正式版を指します。非公式ビルドのため、代替キーボードは有効にしておいてください。

| やりたいこと | 操作 |
| --- | --- |
| 一文ずつ返信する | 行末で訳をタップしてから追記すると、反映済みの部分が一致する間は続きだけを翻訳します。対応する入力欄では「元に戻す」で追記を残して直前の訳を戻せます。 |
| 相手の文を読みながら返信する | 受信カードの **固定** を押すと、次に対象の入力欄でキーボードを開いたとき、**受信を翻訳** を押さなくてもカードが自動で開きます。解除するかカードを明示的に閉じるまで続きます。固定は現在の IME プロセス内だけで、保存されません。同じセッションの同じ入力欄と確認できれば内容を復元することがあります。それ以外はクリップボードから通常どおり新しいカードを作ります（自動更新の設定も適用）。固定してもクリップボードの更新は止まりません。キーボードを閉じるとカードも隠れます。手動更新、折りたたみ、返信言語への反映もできます。返信翻訳を優先し、中断した受信翻訳は後からやり直します。 |
| 訳の意味を確認する | 詳細ボタンまたは訳の長押しで全文を確認できます。逆翻訳は確認の補助であり、正確性を保証するものではありません。送信は必ず元のアプリで行います。 |
| 長文や選択範囲を訳す | 範囲を選択するか長い行の末尾にカーソルを置き、詳細を開いて明示的に翻訳します。分割翻訳のため、文をまたぐニュアンスは確認してください。 |
| よく使う組み合わせに戻る | 翻訳元・翻訳先のメニューから言語ペアの保存や入れ替えができます。 |
| 自分の用途に合わせる | 設定から配色、バーの表示、アプリ別ルール、翻訳対象、固有名詞、省電力、モデル管理を変更できます。 |

### インストールする APK は1つだけ

1. Android 9 以上の ARM64 テスト端末で、モデルのインストール用に 1 GiB 以上の空き容量を用意します。現在使えるキーボードは有効にしたままにしてください。
2. [Releases](https://github.com/IBA-HOK/honnyaku-konnnyaku-morphe/releases/latest) から **[hkm-keyboard.apk](https://github.com/IBA-HOK/honnyaku-konnnyaku-morphe/releases/latest/download/hkm-keyboard.apk)** を取得し、`SHA256SUMS` と照合してインストールします。**補助アプリも手動パッチも不要**です。`.mpp` は自分でパッチを適用する人向けです。
3. **HKM Keyboard** を開き、**翻訳元（入力）** と **翻訳先（出力）** を選びます。初期値は翻訳元 **自動検出**、翻訳先は **英語** です。短い単語を誤判定する場合は翻訳元を指定してください。53言語と「やさしい日本語」を同じモデルで使えます。設定は自動保存されます。
4. [PLaMo Community License](https://plamo.preferredai.jp/info/plamo-community-license-en) に同意できる場合は **モデルをダウンロード** をタップします。転送が始まれば画面を閉じてもかまいません。開き直して **モデルはインストール済みです。** と表示されれば準備完了です。失敗時は空き容量と通信を確認し **再試行** をタップしてください。
5. **Android の入力方法設定を開く** をタップし、**HKM Keyboard** を有効にします。アプリに戻って **キーボードを選択** から HKM Keyboard を選びます。入力中はキーボード切り替えボタンで公式 Gboard に戻せます。翻訳バーの 歯車アイコンからもアプリを開けます。
6. メモアプリなどでキーボード上のバーにある 翻訳スイッチをONにして翻訳を有効にし、`こんにちは` や `bonjour` と入力して少し待ちます。上段が原文、下段が訳です。初回はモデルの読み込みに時間がかかります。バーに訳が表示されたら、訳をタップするとカーソル直前の行を置き換えます。標準の保持範囲では反映後も翻訳モードはONのままで、入力欄を移動しても自動でOFFにはなりません（OFFにするにはスイッチを手で切ります）。置換できない入力欄ではプレビューのみです。
   バーの **×** でその入力欄での表示を閉じられます。全画面抽出モード、キーボード上に十分な空間がない横画面、パスワード・数値欄では表示されません。

### 受信したメッセージを翻訳する

1. チャットアプリでメッセージをコピーし、返信欄を開いて HKM バーの **受信を翻訳** をタップします。カードに訳文、原文の順で表示します。言語の初期値は通常の送信用ペアを反転したものです（通常の **先** が受信の **元**、通常の **元** が受信の **先** になります。通常の **元** が自動検出の場合は端末の言語になります）。
2. カードの上段には、左に翻訳元・右に翻訳先のプルダウンがあります。どちらを選んでもすぐ翻訳し直します（バーの送信用言語設定は変わりません）。
3. カードは返信を入力している間も消えません。上のカードで受信の訳を読みながら、下のバーで通常の翻訳が動きます（少し待ってバーの訳をタップして入力欄に入れ、チャットアプリで送信します）。カードの表示中はカードの上端をIMEのコンテンツ上端として通知するため、キーボードの上に追従して伸縮するアプリでは入力欄がカードの上まで持ち上がります（カードを閉じると元に戻ります）。カードを消すには右上の **×** か **受信を閉じる** を押します（固定していない場合は、別の入力欄へ移っても閉じます）。カードの **固定** を押すと、次に対象の入力欄でキーボードを開いたとき、**受信を翻訳** を押さなくてもカードが自動で開きます。解除するかカードを明示的に閉じるまで続きます。固定は現在の IME プロセス内だけで、保存されません。同じセッションの同じ入力欄と確認できれば内容を復元することがあります。それ以外はクリップボードから通常どおり新しいカードを作ります（自動更新の設定も適用）。固定してもクリップボードの更新は止まりません。言語のプルダウンは押したボタンのすぐ下に開き、同じボタンをもう一度押すと閉じます。

**v0.3.0〜v0.3.2 からの更新：** これらの旧版には、画面最上部に出て押せない／キーボードが起動時にクラッシュする問題がありました。エミュレータで原因を特定したところ、主因は (1) Gboard 本体の `Application.onCreate` が非公式署名を検出して例外を投げること、(2) `onComputeInsets` へのバイトコード差し込みの不備でした。v0.3.3 ではパッチ段階で Gboard の自己署名チェックを無効化し、`onComputeInsets` のバイトコード改変は行わず、公開メソッド `ime.onComputeInsets()` で取得したキーボード上端の直上に `PopupWindow` を表示する方式に変更しました。同じ署名のまま上書きインストールでき、モデルと言語設定は引き継がれます（`adb install -r hkm-keyboard.apk`）。

**v0.2.0 からの移行：** 旧版への上書きではなく、新規インストールです。保存領域が異なるため、HKM Keyboard でモデルを再取得し、言語を設定してください。動作確認後、旧補助アプリは削除できます。公式 Gboard は削除不要です。以前に旧パッチ版を公式版の代わりに入れた場合、旧パッチ版は公式版と同じパッケージ名のままです。新版の導入だけでは公式版に戻りません。

### プライバシーと制限

- ライブ翻訳は初期状態で OFF です。対象は既存の文字を含むカーソル直前の現在行（最大 UTF-16 96 単位）です。反映後は照合のため、反映済みの部分（最大 4096 単位）と境界確認の1単位も読み取ることがあります。バーの取り消し用に直近8回分を現在の入力セッションのメモリ内だけに保持します。詳細画面では明示操作で長文・選択範囲（最大 4096 単位）も読み取ります。ライブ翻訳では長すぎる行、選択中、パスワード、数値、学習禁止の欄（シークレットモードなど）は対象外です。ChromeのURL・検索窓も対象です（シークレットモードは除く）。入力先が種類を誤って通知する場合があるため、機密情報には使わないでください。
- 受信文の翻訳はカードを開いたときと、自動更新が有効なカードを表示している間にクリップボードを読み取り、別の文をコピーしたら表示も更新します。固定してもこの読み取りや更新は止まりません。監視はカードを閉じたら直ちに解除し、バックグラウンドでは行いません。クリップボードへの書き込みも行いません。コピーした文字列は現在の入力欄のメモリ内だけで使い、最大 480 UTF-16 単位です。長いメッセージは静かに切り捨てず、短い抜粋をコピーするよう案内して受け付けません。この機能で新しい通信、設定の保存、Android の共有アクションは発生しません。
- 翻訳は端末内で実行します。翻訳機能は入力履歴を永続保存せず、元のキーボードの通信設定は変更しません。[microPLaMo のリリース](https://github.com/IBA-HOK/microPLaMo/releases) から `.p3q` と対応する `.sha256` を探し、正式版がなければプレリリースを使います。Android DownloadManager で取得し、バックグラウンドで SHA-256 を照合してからインストールします。現在のモデルは約 480 MiB で、モバイル回線でも取得するため Wi-Fi を推奨します。
- 実験版です。APK の構造と署名は検証していますが、実機でのインストール・動作は未検証です。Google 連携機能、フローティング・分割表示は動作しない可能性があります。非公式署名で起動できるよう Gboard 本体の自己署名チェックは無効化します。そのため署名を検証する Google 関連のクラウド機能は利用できない場合があります。

## Build and verify / ビルドと検証

Linux x86-64, JDK 21, Android SDK Platform 35, Build Tools 36.0.0, NDK 27.2.12479018 (r27c), Bash, Python 3, curl, tar, patch, unzip and sha256sum are required. Set `JAVA_HOME` and `ANDROID_HOME`. / 上記のツールを用意し、JDK と Android SDK のルートを環境変数に設定します。NDK を SDK 外に置く場合は `ANDROID_NDK_HOME` に絶対パスを指定します。

```sh
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
./ci/build-release.sh
```

This builds the patch, tests a synthetic IME, applies the patch to Gboard and compares provider authorities, custom permissions, IME and launcher registrations. Output: `build/unsigned/hkm-keyboard.apk` (requires signing) and `build/unsigned/translate-bar.mpp`. The original app and signing keys are not tracked in Git. / パッチをビルドし、テスト用 IME と Gboard に適用します。公式版とのプロバイダー・独自権限の競合、入力方法・設定画面の登録、内蔵ライブラリを検査します。ローカル出力の APK は未署名です。インストールには署名が必要です。

Inputs / 使用する配布物：

- [Google-signed Gboard 16.6.3.855170483 ARM64, third-party mirror / 第三者ミラー](https://github.com/SuperSaveGroup/GBoardAPK/releases/tag/16.6.3.855170483) — pinned SHA-256 and Google signing certificates. The output is **not** signed by Google. / 元 APK のハッシュと Google の署名証明書を検証します。出力 APK は Google 署名ではありません。
- [Morphe Desktop 2.9.0](https://github.com/MorpheApp/morphe-desktop/releases/tag/v2.9.0) and [microPLaMo generic ARM64 source](https://github.com/IBA-HOK/microPLaMo/tree/81bb905329c2306fbe244e2c584647e43830b75c) — pinned SHA-256. The APK check matches its engine bytes against the library built in the same run. / 固定したソースに `companion/native/inference.patch` を適用し、ビルドした ARM64 JNI ライブラリとAPK内のライブラリのSHA-256が一致するか検証します。

### Native A/B test / 推論性能の比較

The engine shares RoPE angles across heads and reuses only the fixed template prefix in the existing KV cache when the window cannot wrap. No input or translation cache is added. / 端末の CPU 数と、取得できる場合は Linux の `cpu_capacity` を使って推論スレッド数を選びます。最大4、情報不足時は利用可能な CPU 数を上限に従来の4を使用します。コアの固定は行いません。

Use g++ and a local, verified model obtained under the [PLaMo license](https://plamo.preferredai.jp/info/plamo-community-license-en). / ライセンスに同意して取得・検証したモデルを指定します。モデルは CI では取得しません。

```sh
bash companion/fetch-engine.sh host
python3 tests/benchmark-native.py build/native/baseline.so build/native/optimized.so "$MODEL"
# Isolate the thread-count change; choose two available physical CPU IDs.
taskset -c 0,1 python3 tests/benchmark-native.py build/native/optimized.so build/native/optimized.so "$MODEL" --optimized-threads 2
```

The first pass warms both contexts. Subsequent passes alternate order and check token equality, cancellation and reuse. Host timings do not predict Android latency. / 最初の一巡は測定から除き、以降は実行順を交互に変えます。出力トークンの一致と中断後の動作も確認します。PC 上の結果は Android 実機での測定値ではありません。

The ARM64 library uses I8MM for paired Q4_0 projections when `HWCAP2_I8MM` is available. Otherwise it uses the existing SDOT or NEON kernel; odd tails in each worker slice also keep that fallback. The model format is unchanged. / ARM64版は I8MM 対応時に Q4_0 の出力行を2行ずつ処理します。非対応CPUや各スレッドで余った1行は従来の SDOT／NEON を使います。

```sh
bash companion/fetch-engine.sh test-arm64
qemu-aarch64 -cpu max build/native/i8mm-kernel-test I8MM
qemu-aarch64 -cpu cortex-a76 build/native/i8mm-kernel-test SDOT
qemu-aarch64 -cpu cortex-a53 build/native/i8mm-kernel-test NEON
```

This synthetic test checks bit equality across the kernels, including odd worker slices. QEMU verifies dispatch and correctness, not performance. / このテストは各カーネルの演算結果・端数処理の一致を確認します。QEMU では性能を評価しません。

After enabling both keyboards on a USB debugging device, run `./tests/device.sh` to verify separate UIDs and IME registrations without changing device settings. / USB デバッグ端末で両キーボードを有効にした後、`./tests/device.sh` で UID が異なることと入力方法の登録を確認できます。端末設定は変更しません。実機での回帰試験、速度測定、撮影の手順は [Android device testing / 実機テスト](docs/device-test.md) を参照してください。

Run **Actions → Android release → Run workflow** on `main` (public or private repositories). With no options it uploads unsigned artifacts. Enable `sign` to get a signed APK artifact without a release, or supply a new `vMAJOR.MINOR.PATCH` tag to sign and publish a GitHub release. The separate signing job uses `GBOARD_KEYSTORE_B64` and `GBOARD_KEYSTORE_PASSWORD` (PKCS#12, alias `release`) and never runs on pull requests. Keep the same key for updates and back it up securely. / 公開・非公開どちらのリポジトリでも `main` から手動実行できます。オプションなしでは未署名APKを、`sign` を有効にするとリリースを作らずに署名済みAPKを出力します。タグを指定すると署名してGitHubリリースを公開します。

For a reviewed release candidate, dispatch `gh workflow run release.yml --ref vMAJOR.MINOR.PATCH-rc.N -f sign=true` on the pushed RC tag. Leave the `tag` input blank. Verify the signed artifact before publishing with `gh release create --verify-tag --prerelease --latest=false`. / プレリリースはレビュー済みの RC タグを実行対象に指定し、`tag` 入力欄を空にして署名します。自動公開されないので、署名済み成果物を検証後、正式版とは別にプレリリースとして公開してください。
