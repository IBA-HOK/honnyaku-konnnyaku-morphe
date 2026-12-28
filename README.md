# HKM Keyboard · 翻訳こんにゃく for Morphe

[English](#english) · [日本語](#日本語) · **Built with PLaMo.**

## English

HKM Keyboard is an unofficial Android keyboard based on Gboard with a live translation bar powered by [microPLaMo](https://github.com/IBA-HOK/microPLaMo). It uses its own app ID (`jp.hkm.gboard`), so you can keep official Gboard (`com.google.android.inputmethod.latin`) installed and switch between them. The two-line preview is inspired by [honnyaku-konnnyaku](https://github.com/IBA-HOK/honnyaku-konnnyaku).

### Install a single APK

1. Use an ARM64 Android 9+ test device with at least 1 GiB free for model installation. Keep a working keyboard enabled.
2. Download **[hkm-keyboard.apk](https://github.com/IBA-HOK/honnyaku-konnnyaku-morphe/releases/latest/download/hkm-keyboard.apk)** from [Releases](https://github.com/IBA-HOK/honnyaku-konnnyaku-morphe/releases/latest), check its hash against `SHA256SUMS`, then install it. **No companion app or manual patching is needed.** The `.mpp` is for builders only.
3. Open **HKM Keyboard**. Set **翻訳元（入力）** (source) and **翻訳先（出力）** (target). The default is **Auto → English**. Choose a specific source if detection is unreliable for short words. The 53 languages and Easy Japanese use one model. Settings are saved automatically.
4. Read the [PLaMo Community License](https://plamo.preferredai.jp/info/plamo-community-license-en). If you agree, tap **モデルをダウンロード**. When the transfer starts, you can close the app. Reopen it to check for **モデルはインストール済みです。** (Installed). If needed, check storage and connectivity and tap **再試行** (Retry).
5. Tap **Android の入力方法設定を開く** to enable **HKM Keyboard** in system settings. Return to the app and tap **キーボードを選択** to select it. Use the keyboard picker to switch back to Gboard. The **設定** button on the translation bar reopens the app.
6. In a notes app tap **翻訳 OFF** to enable translation. Type `こんにちは` or `bonjour` and pause. The upper line shows the original and the lower line shows the translation. The first request loads the model. Tap the translation to replace the line up to the cursor and turn translation off. Some editors support preview only.
   Tap **×** on the bar to hide it for the current field. It does not appear in fullscreen extract mode, landscape fields with too little space above the keyboard, or password/numeric fields.

**Updating from v0.3.0:** v0.3.0 placed the bar inside Gboard's `inputArea`, which could draw it at the top of the screen where Gboard's touch region excluded it. v0.3.1 draws a separate non-focusable overlay anchored to the keyboard's top inset and extends Gboard's touch region. Install the new APK over v0.3.0 (`adb install -r hkm-keyboard.apk`); your model download and language settings are kept.

**v0.3.2 (crash fix):** v0.3.1 could crash the keyboard because it called WindowManager `addView`/`updateViewLayout` synchronously inside `onComputeInsets`. Window updates now run from a posted main-thread task, and every hook entry point catches `Throwable` so a translation-bar failure cannot bring down the keyboard process. Install over any earlier HKM Keyboard release (`adb install -r hkm-keyboard.apk`); model and settings are kept. If the keyboard still fails to open, capture logs and share them: `adb logcat -c` then open the keyboard and run `adb logcat -d AndroidRuntime:E *:S`.

**Coming from v0.2.0?** This is a new app, not an in-place update. Download the model again and set your languages in HKM Keyboard. After testing, you can remove the old translator app. Do not uninstall official Gboard. If you previously replaced it with the old modified build, that build still occupies the official package name; HKM Keyboard does not restore or modify it.

### Privacy and limits

- Translation is off by default. When enabled it reads the current line before the cursor, including existing text, up to 96 UTF-16 units. Longer lines, selections, passwords, numeric and no-learning fields are skipped. Apps can mislabel fields; avoid sensitive input.
- Translation runs locally. The extension does not store typing history or change the underlying keyboard's own network settings. The model installer uses the [microPLaMo releases API](https://github.com/IBA-HOK/microPLaMo/releases), preferring stable `.p3q` assets with a matching SHA-256 sidecar, falling back to prereleases. Android DownloadManager downloads the model (currently ~480 MiB); a background job verifies it before installation. Mobile data is allowed; Wi-Fi is recommended.
- Experimental: APK structure and signatures are checked, not installation or runtime on a physical device. Google-dependent features, floating and split layouts may not work. This patch does not change signature checks.

## 日本語

HKM Keyboard は [microPLaMo](https://github.com/IBA-HOK/microPLaMo) で入力中の単語・短文を翻訳する非公式の Android キーボードです。[翻訳こんにゃく](https://github.com/IBA-HOK/honnyaku-konnnyaku) を参考に、原文と訳を2段で表示します。アプリ ID は `jp.hkm.gboard` で、公式 Gboard（`com.google.android.inputmethod.latin`）とは別です。**公式版を残したまま切り替えて使えます。**

### インストールする APK は1つだけ

1. Android 9 以上の ARM64 テスト端末で、モデルのインストール用に 1 GiB 以上の空き容量を用意します。現在使えるキーボードは有効にしたままにしてください。
2. [Releases](https://github.com/IBA-HOK/honnyaku-konnnyaku-morphe/releases/latest) から **[hkm-keyboard.apk](https://github.com/IBA-HOK/honnyaku-konnnyaku-morphe/releases/latest/download/hkm-keyboard.apk)** を取得し、`SHA256SUMS` と照合してインストールします。**補助アプリも手動パッチも不要**です。`.mpp` は自分でパッチを適用する人向けです。
3. **HKM Keyboard** を開き、**翻訳元（入力）** と **翻訳先（出力）** を選びます。初期値は **自動検出 → 英語** です。短い単語を誤判定する場合は翻訳元を指定してください。53言語と「やさしい日本語」を同じモデルで使えます。設定は自動保存されます。
4. [PLaMo Community License](https://plamo.preferredai.jp/info/plamo-community-license-en) に同意できる場合は **モデルをダウンロード** をタップします。転送が始まれば画面を閉じてもかまいません。開き直して **モデルはインストール済みです。** と表示されれば準備完了です。失敗時は空き容量と通信を確認し **再試行** をタップしてください。
5. **Android の入力方法設定を開く** をタップし、**HKM Keyboard** を有効にします。アプリに戻って **キーボードを選択** から HKM Keyboard を選びます。入力中はキーボード切り替えボタンで公式 Gboard に戻せます。翻訳バーの **設定** からもアプリを開けます。
6. メモアプリなどで **翻訳 OFF** をタップして翻訳を有効にし、`こんにちは` や `bonjour` と入力して少し待ちます。上段が原文、下段が訳です。初回はモデルの読み込みに時間がかかります。訳をタップするとカーソル直前の行を置き換え、翻訳が OFF に戻ります。置換できない入力欄ではプレビューのみです。
   バーの **×** でその入力欄での表示を閉じられます。全画面抽出モード、キーボード上に十分な空間がない横画面、パスワード・数値欄では表示されません。

**v0.3.0 からの更新：** v0.3.0 は Gboard 内部の `inputArea` にバーを追加するため、画面上部に表示されタッチ領域外となって操作できない問題がありました。v0.3.1 ではキーボードの上端座標に独立したオーバーレイを置き、Gboard のタッチ領域を拡張する方式に修正しました。同じ署名のまま上書きインストールできます（`adb install -r hkm-keyboard.apk`）。ダウンロード済みモデルと言語設定は引き継がれます。

**v0.3.2（起動クラッシュの修正）：** v0.3.1 では `onComputeInsets` の実行中に WindowManager の `addView` / `updateViewLayout` を直接呼んでいたため、再入的なレイアウト処理でキーボードのプロセスが落ちる可能性がありました。ウィンドウ操作は `Handler.post` 経由で判定処理の外側に実行するよう変更し、すべてのフック入口で `Throwable` を捕捉するようにしました。キーボードが開かなくても端末側の別キーボードや公式 Gboard に切り替えられるので、v0.3.2 APK を `adb install -r hkm-keyboard.apk`（または通常のインストール）で上書きしてください。モデルと設定は残ります。それでも起動しない場合は、`adb logcat -c` の後にキーボードを開き、`adb logcat -d AndroidRuntime:E *:S` の出力を共有してください。

**v0.2.0 からの移行：** 旧版への上書きではなく、新規インストールです。保存領域が異なるため、HKM Keyboard でモデルを再取得し、言語を設定してください。動作確認後、旧補助アプリは削除できます。公式 Gboard は削除不要です。以前に旧パッチ版を公式版の代わりに入れた場合、旧パッチ版は公式版と同じパッケージ名のままです。新版の導入だけでは公式版に戻りません。

### プライバシーと制限

- 翻訳は初期状態で OFF です。ON の間は既存の文字を含むカーソル直前の現在行（最大 UTF-16 96 単位）を読み取ります。長すぎる行、選択中、パスワード、数値、学習禁止の欄は対象外です。入力先が種類を誤って通知する場合があるため、機密情報には使わないでください。
- 翻訳は端末内で実行します。翻訳機能は入力履歴を保存せず、元のキーボードの通信設定は変更しません。[microPLaMo のリリース](https://github.com/IBA-HOK/microPLaMo/releases) から `.p3q` と対応する `.sha256` を探し、正式版がなければプレリリースを使います。Android DownloadManager で取得し、バックグラウンドで SHA-256 を照合してからインストールします。現在のモデルは約 480 MiB で、モバイル回線でも取得するため Wi-Fi を推奨します。
- 実験版です。APK の構造と署名は検証していますが、実機でのインストール・動作は未検証です。Google 連携機能、フローティング・分割表示は動作しない可能性があります。署名チェックは変更しません。

## Build and verify / ビルドと検証

Linux, JDK 21, Android SDK Platform 35, Build Tools 36.0.0, Bash, Python 3, curl, unzip and sha256sum are required. Set `JAVA_HOME` and `ANDROID_HOME`. / 上記のツールを用意し、JDK と Android SDK のルートを環境変数に設定します。

```sh
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
./ci/build-release.sh
```

This builds the patch, tests a synthetic IME, applies the patch to Gboard and compares provider authorities, custom permissions, IME and launcher registrations. Output: `build/unsigned/hkm-keyboard.apk` (requires signing) and `build/unsigned/translate-bar.mpp`. The original app and signing keys are not tracked in Git. / パッチをビルドし、テスト用 IME と Gboard に適用します。公式版とのプロバイダー・独自権限の競合、入力方法・設定画面の登録、内蔵ライブラリを検査します。ローカル出力の APK は未署名です。インストールには署名が必要です。

Inputs / 使用する配布物：

- [Google-signed Gboard 16.6.3.855170483 ARM64, third-party mirror / 第三者ミラー](https://github.com/SuperSaveGroup/GBoardAPK/releases/tag/16.6.3.855170483) — pinned SHA-256 and Google signing certificates. The output is **not** signed by Google. / 元 APK のハッシュと Google の署名証明書を検証します。出力 APK は Google 署名ではありません。
- [Morphe Desktop 2.9.0](https://github.com/MorpheApp/morphe-desktop/releases/tag/v2.9.0) and [microPLaMo v2.0](https://github.com/IBA-HOK/microPLaMo/releases/tag/v2.0) — pinned SHA-256. Only the ARM64 JNI library is extracted from microPLaMo. / ハッシュを照合し、microPLaMo からは ARM64 推論ライブラリのみ取り出します。

After enabling both keyboards on a USB debugging device, run `./tests/device.sh` to verify separate UIDs and IME registrations without changing device settings. / USB デバッグ端末で両キーボードを有効にした後、`./tests/device.sh` で UID が異なることと入力方法の登録を確認できます。端末設定は変更しません。

Run **Actions → Android release → Run workflow** on private `main` with a new `vMAJOR.MINOR.PATCH` tag. The separate signing job uses `GBOARD_KEYSTORE_B64` and `GBOARD_KEYSTORE_PASSWORD` (PKCS#12, alias `release`). Keep the same key for updates and back it up securely. / 非公開リポジトリの `main` で未使用のタグを指定して実行します。署名ジョブは上記2件の Secrets のみを使用します。更新用の鍵はリポジトリに含めず、安全にバックアップしてください。
