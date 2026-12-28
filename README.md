# Honnyaku Konnyaku for Morphe · 翻訳こんにゃく

[English](#english) · [日本語](#日本語) · **Built with PLaMo.**

## English

An Android proof of concept for Japanese ↔ English translation while typing. A Morphe patch adds a two-line preview above Gboard. A companion app runs [microPLaMo](https://github.com/IBA-HOK/microPLaMo) locally. The layout is inspired by [honnyaku-konnnyaku](https://github.com/IBA-HOK/honnyaku-konnnyaku). Neither Gboard nor the model is included.

### Before installing

- Use a **64-bit ARM Android 9+ test device** with at least 1 GiB free for initial installation. Keep a second keyboard enabled.
- You need a standalone Gboard APK you are authorized to use, not a split APK, and [Morphe Desktop](https://github.com/MorpheApp/morphe-desktop/releases) (`*-all.jar`, tested with 2.9.0).
- **Experimental:** the patch changes the APK signature. It cannot update the official app in place, and a preinstalled Gboard may prevent installation. Some Gboard versions may reject modified builds. This patch does not change signature checks. No Gboard version has been verified on a physical device.

### 1. Build from source

On Linux install JDK 21, Android SDK Platform 35, Build Tools 36.0.0, Platform Tools (`adb`), Bash, curl, unzip and sha256sum. Set `JAVA_HOME` and `ANDROID_HOME` to the JDK and Android SDK roots. From the repository root:

```sh
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
./companion/build.sh
(cd morphe && ./gradlew buildAndroid)
```

The first build needs internet access. It extracts the ARM64 JNI library from the [microPLaMo v2.0 generic APK](https://github.com/IBA-HOK/microPLaMo/releases/tag/v2.0), checking both SHA-256 hashes. The companion uses a local debug key in `companion/build/`. Do not share the key.

### 2. Install the companion and model

1. Connect the test device with USB debugging enabled. Run `adb install -r companion/build/hkm-translator-debug.apk`.
2. Open **翻訳こんにゃく PoC**. Read the [PLaMo Community License](https://plamo.preferredai.jp/info/plamo-community-license-en). If you accept, tap **モデルをダウンロード** (Download model) and confirm. Wi-Fi is recommended; mobile data is allowed.
3. The app searches [microPLaMo releases](https://github.com/IBA-HOK/microPLaMo/releases) for a `.p3q` file with its `.sha256` sidecar. Stable releases take priority, with a prerelease fallback. The current Q4 model is about 480 MiB. Once the transfer starts, you can close the screen. Android DownloadManager continues the transfer; a background job verifies SHA-256 before installation.
4. Reopen the app to check for **モデルはインストール済みです。** (Installed). On failure, check storage and connectivity, then tap **再試行** (Retry).

### 3. Patch and enable Gboard

Set the paths to your Morphe Desktop JAR and Gboard APK. Keep the original package name `com.google.android.inputmethod.latin` so the companion can identify the active keyboard.

```sh
MORPHE=/path/to/morphe-desktop-2.9.0-all.jar
GBOARD=/path/to/Gboard.apk
PATCH=morphe/patches/build/libs/patches-1.0.0.mpp
java -jar "$MORPHE" patch -p "$PATCH" -o patched.apk "$GBOARD"
adb install patched.apk
```

In Android **Settings → System → Keyboard → On-screen keyboard**, enable the patched Gboard and select it as the current keyboard. Menu names vary by device.

### 4. Try it

Open a notes app, tap **翻訳 OFF** to turn translation on, type `hello` or `こんにちは`, and pause. The upper line shows the source and the lower line shows the translation. The first request loads the model. Tap the translation to replace the current line up to the cursor and turn translation off. Some editors support preview only. Kana or kanji selects Japanese → English; other input selects English → Japanese.

**Privacy and limits:** Translation starts off. When enabled it reads the current line before the cursor, including existing text, up to 96 UTF-16 units. Longer lines, selected text, password, numeric and no-learning fields are skipped. Editors can mislabel inputs; avoid sensitive data. Translation uses local Android IPC, not a cloud API. The extension does not save typing history or change Gboard's own network settings. Floating and split layouts are untested.

## 日本語

入力中の単語や短文を日英双方向に翻訳する Android 向け PoC です。[翻訳こんにゃく](https://github.com/IBA-HOK/honnyaku-konnnyaku) を参考に、Morphe で Gboard の上に原文と訳の2段バーを追加します。推論は補助アプリ内の [microPLaMo](https://github.com/IBA-HOK/microPLaMo) が端末上で実行します。Gboard 本体とモデルは同梱していません。

### インストール前の確認

- **Android 9 以上の ARM64 テスト端末**と、初回インストール時に 1 GiB 以上の空き容量を用意してください。別のキーボードも有効にしておいてください。
- 利用権限のある単体の Gboard APK（分割 APK は対象外）と [Morphe Desktop](https://github.com/MorpheApp/morphe-desktop/releases) の `*-all.jar` が必要です。テストでは 2.9.0 を使用しました。
- **実験版です。** パッチ後は署名が変わるため、公式版に上書きできません。Gboard がプリインストールされた端末ではインストールできない場合があります。署名チェックは変更していないため、改変版を起動できないバージョンもあります。実機で動作確認済みの Gboard バージョンはまだありません。

### 1. ソースからビルド

Linux に JDK 21、Android SDK Platform 35、Build Tools 36.0.0、Platform Tools（`adb`）、Bash、curl、unzip、sha256sum を用意します。`JAVA_HOME` と `ANDROID_HOME` にそれぞれ JDK と Android SDK のルートを設定し、リポジトリ直下で実行します。

```sh
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
./companion/build.sh
(cd morphe && ./gradlew buildAndroid)
```

初回ビルドにはネット接続が必要です。[microPLaMo v2.0](https://github.com/IBA-HOK/microPLaMo/releases/tag/v2.0) の generic APK から ARM64 JNI ライブラリを取得し、APK とライブラリの SHA-256 を照合します。`companion/build/` に生成されるデバッグ署名鍵は共有しないでください。

### 2. 補助アプリとモデルをインストール

1. USB デバッグを有効にした端末を接続し、`adb install -r companion/build/hkm-translator-debug.apk` を実行します。
2. **翻訳こんにゃく PoC** を起動し、[PLaMo Community License](https://plamo.preferredai.jp/info/plamo-community-license-en) に同意できる場合は **モデルをダウンロード** をタップして確認します。モバイル回線でも取得するため Wi-Fi を推奨します。
3. [microPLaMo のリリース](https://github.com/IBA-HOK/microPLaMo/releases) から `.p3q` と対応する `.sha256` を探します。正式版を優先し、なければプレリリースも対象にします。現在の Q4 モデルは約 480 MiB。転送開始後は画面を閉じても Android の DownloadManager が取得を続け、バックグラウンドジョブが SHA-256 を確認してからインストールします。
4. 補助アプリを開き直し、**モデルはインストール済みです。** と表示されれば準備完了です。失敗時は空き容量と通信状態を確認して **再試行** をタップします。

### 3. Gboard にパッチを適用して有効化

Morphe Desktop と手元の Gboard APK のパスを指定します。補助アプリが使用中のキーボードを確認するため、パッケージ名は `com.google.android.inputmethod.latin` から変更しないでください。

```sh
MORPHE=/path/to/morphe-desktop-2.9.0-all.jar
GBOARD=/path/to/Gboard.apk
PATCH=morphe/patches/build/libs/patches-1.0.0.mpp
java -jar "$MORPHE" patch -p "$PATCH" -o patched.apk "$GBOARD"
adb install patched.apk
```

Android の **設定 → システム → キーボード → 画面キーボード** でパッチ済み Gboard を有効にし、使用中のキーボードに選択します。項目名は端末によって異なります。

### 4. 翻訳を試す

メモアプリなどの通常の入力欄で **翻訳 OFF** をタップし、`hello` や `こんにちは` と入力して少し待ちます。上段に原文、下段に訳が表示されます。初回はモデルの読み込みに時間がかかります。訳をタップするとカーソル直前の行を置き換え、翻訳が OFF に戻ります。置換に対応しない欄ではプレビューのみです。漢字・かながあれば日→英、それ以外は英→日と判定します。

**プライバシーと制限：** 初期状態は OFF です。ON の間は既存の文字を含むカーソル直前の現在行（最大 UTF-16 96 単位）を読み取ります。長すぎる行、選択中、パスワード、数値、学習禁止の欄は除外します。入力欄の種類が正しく通知されないこともあるため、機密情報には使わないでください。翻訳は端末内のアプリ間通信で行い、拡張側は入力履歴を保存しません。Gboard 自体の通信設定は変更しません。フローティング・分割表示は未検証です。

## Tests / テスト

```sh
./tests/run.sh
./tests/patch.sh "$MORPHE" "$PATCH"
```

These check input boundaries, whitespace, translation direction and patch injection into a synthetic IME. They do not run Gboard or ARM64 inference. / 入力範囲・空白保持・翻訳方向と、テスト用 IME へのフック挿入・パッケージ可視性を検証します。Gboard 実機動作や ARM64 推論のテストではありません。
