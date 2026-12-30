## HKM Keyboard · Android 9+ / ARM64

**試験配布 / Pre-release** — Built with PLaMo. 公式 Gboard を有効にしたまま、`hkm-keyboard.apk` だけをインストールしてください。`translate-bar.mpp` はビルド用です。初回は HKM Keyboard からモデル（約 480 MiB）を入手します。

### 試してほしい操作

1. 送信言語を日本語 → 英語に設定し、メモの行末で「おはよう」を翻訳・反映。続けて「 今日はどう？」と入力し、追記だけが翻訳されるか確認。「元に戻す」で直前の訳を戻せます。
2. 受信カードで相手の文を固定します。固定してもクリップボードの更新は止まらないので、別の文をコピーしたときに自動更新の設定どおり表示が切り替わることを確認してください。キーボードを閉じて開き直すと、対象の入力欄で **受信を翻訳** を押さなくてもカードが自動で開きます。固定は解除するかカードを明示的に閉じるまで、現在の IME プロセス内で続き、保存されません。同じセッションで同じ入力欄と確認できれば原文・訳文・言語設定が復元されることがあります。別の入力欄や新しいセッションでは、クリップボードから通常どおり新しいカードを作り、自動更新の設定も適用されます。入力欄IDを持たないWebViewなどでは、同じ入力欄と確認できないことがあります。返信の翻訳が優先され、中断された受信翻訳は再実行されます。
3. 詳細から全文・選択範囲・長文を確認し、必要に応じて逆翻訳。送信前に原文と訳を確認してください。
4. 設定で表示テーマ、コンパクト表示、翻訳モードの保持範囲、アプリ別ルール、固有名詞、省電力、モデル管理を試せます。

### 注意点

- 非公式の再署名ビルドで、実機の動作・速度は未検証です。入力欄によっては置換や取り消しが使えません。保護された入力欄は対象外ですが、機密情報では試さないでください。
- 翻訳は端末内で処理します。モデル取得には通信が必要で、Gboard 本体の通信設定は変更しません。受信カードは開いた時と更新時にクリップボードを読みます。自動更新は設定で無効化できます。
- 固定したカードはキーボードと一緒に隠れ、画面下に常時表示するオーバーレイではありません。固定は現在の IME プロセス内だけで、プロセスが終了すると失われて保存されません。キーボードを開き直すと対象の入力欄で自動的に開きますが、内容を復元できるのは同じセッションで同じアプリ・入力欄と確認できる場合だけです。内容はアプリをまたいで保存されません。
- 問題の報告には端末・Android バージョン・対象アプリ・再現手順を記載し、個人情報や実際のメッセージは含めないでください。

### English

Install only `hkm-keyboard.apk` and keep official Gboard enabled as a fallback. Verify the download against `SHA256SUMS`. Download the model in HKM Keyboard on first use. This unofficial build has not been tested on physical hardware.

Try translating just the text appended after a commit, undoing a translation, pinning a received message, prioritizing a reply, and opening details for selection, long text and reverse translation. A pinned card opens automatically the next time the keyboard appears in an eligible field, without another tap on Translate received, until you unpin it or close the card explicitly. Pin lasts only for the current IME process and is not saved. Reopening in the same identifiable field from that session may restore the card’s contents; otherwise a fresh card follows the normal clipboard behavior, including the automatic-update setting. Pinning no longer freezes clipboard updates. The card hides with the keyboard and is not a persistent on-screen overlay. Settings include display, app profiles, protected names, privacy, power and model controls. Some editors support previews only. Translation runs locally; this does not change the underlying keyboard’s own network settings. Avoid sensitive inputs.

---

**RC3 update — automatic received-card opening:** Pin now means “open Translate received with the keyboard.” It no longer freezes clipboard updates. Unpinning or explicitly closing the card disables automatic opening; the setting is held only in the current IME process and is not persisted.
