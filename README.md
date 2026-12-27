# Mini IME

**完全オフライン・ライブ変換・ローカル AI 変換（Zenzai / GGUF）対応の Android 向け日本語キーボードアプリ**

![Android 14+](https://img.shields.io/badge/Android-14%2B%20(API%2034%2B)-3DDC84?logo=android&logoColor=white)
![ABI](https://img.shields.io/badge/ABI-arm64--v8a%20(16KB%20aligned)-blue)
![Offline](https://img.shields.io/badge/Network-完全オフライン%20(通信権限ゼロ)-00897B)
![License](https://img.shields.io/badge/License-Apache--2.0-orange)


Mini IME は、12 キーフリック操作での**リアルタイムのライブ変換**、端末内で完結する**ローカル AI 変換**を組み合わせた、オープンソースの Android 向け日本語入力アプリ（IME）です。

`INTERNET` 権限を一切持たず、入力内容・学習データ・クリップボード・ユーザー辞書はすべて端末内のみで処理・保存されます。

---
## 開発背景・コンセプト

12キーフリック入力に対応したライブ変換キーボードアプリの中で、納得のいく使用感のものが見つからなかったため制作しました。

従来のPC向け（QWERTY配列前提）のライブ変換をそのまま移植するのではなく、**12キーフリック特有の入力や操作感に最適化された挙動**を突き詰めて開発しています。

## 主な特長

- **完全オフライン・通信権限ゼロ**
  - `android.permission.INTERNET` を宣言していません（CI ビルド時にも自動検証しています）。
  - パスワード入力欄では学習・履歴記録・クリップボード監視を自動で停止します。プライベートモードもワンタップで切替可能です。
- **ライブ変換 ＋ Mozc ＋ ローカル AI（Zenzai）**
  - 標準で **Mozc** 変換エンジンとライブ変換（入力欄へのリアルタイム事前反映）を搭載し、APK を入れるだけですぐに使えます。
  - お好みの **Zenzai 系 GGUF モデル**（`zenz-v3.5` / `sweet-zenz` 等）を読み込むと、`llama.cpp` により前後の文脈を踏まえた高精度なニューラル変換が完全オフラインで動作します。
  - ライブ変換中の部分的な未変換戻し（Backspace）・カーソル位置までの確定・慎重な個人学習優先など、実用的な編集挙動を備えています。
- **快適な 12 キーフリック ＆ 誤入力防止**
  - 12 キーフリック（フリック専用／トグル切替・感度調整・フリックインジケーター）・ローマ字 QWERTY・英語 QWERTY（オフライン予測／自動修正）・数字／記号配列に対応。
  - 空間的タイポ補正、指を離す際のドリフト抑制、フリック角度と 12 キー当たり判定の自動キャリブレーションを個別にオン／オフできます。
- **豊富な編集ジェスチャーとカスタマイズ**
  - スペースバーの 2D トラックパッド移動、Backspace 左スワイプ一括削除／右スワイプ復元、長押し編集ショートカット、ドラッグ並び替え対応ツールバー、拡張クリップボード、定型文、Material You／すりガラス（Android 14+ 背面ブラー）／背景画像／独自テーマ ZIP に対応。

---

## 動作環境

| 項目 | 要件 |
| :--- | :--- |
| **対応 OS** | Android 14 以上（API 34+） |
| **対応アーキテクチャ** | `arm64-v8a`（16KB ページサイズ対応済み） |
| **必要な権限** | バイブレーション（`VIBRATE`）のみ（通信権限なし） |

---

## インストール方法

1. [Releases](https://github.com/mi7780606/mini_IME/releases) ページから最新のリリース APK をダウンロードします。
2. ダウンロードした APK を端末にインストールします。
3. Mini IME アプリを開き、案内に従って **Android の「画面キーボード」設定で Mini IME を有効化** し、使用するキーボードとして選択します。

---

## ローカル AI 変換（Zenzai / GGUF）の設定手順

Mini IME は通信権限を持たないため、モデルファイルのダウンロードは端末のブラウザに委譲し、保存された `.gguf` ファイルをアプリ側で読み込む安全な設計になっています。

1. Mini IME の設定アプリから **「AI・ライブ変換」** を開きます。
2. 推奨モデルカタログから使いたいモデルのダウンロードボタンを押し、ブラウザで `.gguf` ファイルを保存します。
3. Mini IME に戻って **モデル読み込みボタン** を押し、`Download` フォルダ内の `.gguf` ファイルを選択します。
   - 推奨モデルはファイルサイズからモデル名と最適なプロンプト形式が自動判定され、そのままローカル AI 変換が有効になります。

### アプリ内カタログの推奨モデル

| モデル名 | 目安サイズ | 特徴 | 配布元 |
| :--- | :---: | :--- | :--- |
| **zenz-v3.5-xsmall (Q8_0)**| 55.7 MB | 新世代アーキテクチャで非常に高速。ライブ変換の反応速度と精度のバランスが良好 | [Hugging Face](https://huggingface.co/Miwa-Keita/zenz-v3.5-xsmall-gguf) |
| **sweet-zenz-v1.2-xsmall (Q8_0)** | 24.6 MB | 省メモリ・軽量。エントリー機やバッテリー重視でも軽快に動作 | [Hugging Face](https://huggingface.co/haruuuuu-1256/sweet-zenz-v1.2-xsmall-gguf) |
| **sweet-zenz-v1.2-small (Q8_0)** | 94.4 MB | 性能に余裕のある端末向け。会話文・技術用語・同音異義語まで高精度 | [Hugging Face](https://huggingface.co/haruuuuu-1256/sweet-zenz-v1.2-small-gguf) |

> [!NOTE]
> 上記以外の Zenzai 互換 `.gguf` モデル（`zenz-v3` / `sweet-zenz` / `zenz-v2` / `zenz-v1` 形式）も手動選択で読み込めます。各モデルの利用条件は配布元リポジトリのライセンスに従ってください。

---

## 主な機能一覧

### 入力・変換
- **キーボード配列**: 12 キー日本語フリック（フリック専用／トグル切替）、ローマ字 QWERTY、英語 QWERTY（上フリック数字入力・オフライン自動修正・自動大文字化）、数字／記号
- **ライブ変換**: 入力欄へのリアルタイム反映（事前入力ミラー）、2 段 AI 候補行、Backspace での部分未変換戻し、カーソル位置までの部分確定、変換キーでの表記サイクル切替
- **誤入力防止（実験的機能・個別切替可）**: 空間的タイポ補正、離指ドリフトフィルタ、フリック角度の自動キャリブレーション、12 キー当たり判定の自動キャリブレーション
- **学習・ユーザー辞書**: 変換学習・修正学習、候補長押しからのクイック単語登録、英単語ユーザー辞書対応、TSV 形式のインポート／エクスポート

### カーソル操作・編集ジェスチャー
- **スペースバー 2D トラックパッド**: 左右／上下スワイプでの直感的なカーソル移動（感度調整可）
- **Backspace スワイプ**: 左スワイプでの一括削除、右スワイプでの削除復元、`Shift + Backspace` 前方削除
- **編集ショートカット ＆ パネル**: 長押し編集ショートカット（全選択／元に戻す／やり直し／切取／コピー／貼付）、テキスト編集専用パネル
- **カスタマイズ可能なツールバー**: ドラッグ＆ドロップでの並び替え、表示／非表示切替、2 段ツールバー、ピン留め固定、タップ後自動クローズ、行頭／行末／Tab／矢印キー配置

### ユーティリティ・外観・データ管理
- **拡張クリップボード**: 保持件数・保持期間・文字数上限・プレビュー行数の調整、ピン留め固定
- **定型文・絵文字・顔文字**: 定型文（スニペット）管理、絵文字ピッカー（履歴・日英検索）、顔文字・特殊記号パレット
- **フローティング Web 検索**: キーボード内の検索バーから既定ブラウザを起動（アプリ自体の通信権限はゼロ）
- **外観・テーマ**: Material You（ダイナミックカラー）、ライト／ダーク／AMOLED 黒などのプリセット、すりガラス（Android 14+ 背面ブラー）、高さ・余白・角丸・キー枠線・フォントサイズ・スペースバー表示カスタム、背景画像、独自テーマ ZIP のインポート／エクスポート
- **バックアップ**: 全設定の JSON バックアップ／復元

---

## プライバシーとセキュリティ

- **通信権限ゼロ**: マニフェストに `INTERNET` 権限を含めません。外部サーバーへのキーログ送信・テレメトリ・広告通信は仕組み上発生しません。
- **機密入力の自動保護**: パスワード欄やワンタイムコード入力欄を検知した場合、学習・変換履歴・クリップボード監視を自動で無効化します。
- **CI による自動検証**: ビルドパイプライン内で `aapt2` による `INTERNET` 権限不在チェックと、16KB ページアライメント検証を毎回実行しています。

---

## 開発者向け情報

### アーキテクチャ概要
- **キーボード描画**: カスタム `View` / `Canvas` による低遅延・省メモリ描画
- **設定画面**: Jetpack Compose（Material 3 / Dynamic Color）
- **変換エンジン**:
  - `libmozc.so` + `mozc.data`（Mozc C++ JNI 連携、未配置時は内蔵フォールバックエンジンで動作確認可能）
  - `libzenzai_llama.so`（`llama.cpp` ベースのオンデバイス推論 JNI）

### ビルド手順

<details>
<summary>ローカル環境でのビルド方法（クリックして展開）</summary>

#### 1. Android アプリ単体ビルド（JDK 17 + Android SDK）

```bash
./gradlew testDebugUnitTest assembleDebug
```

Windows（PowerShell）の場合：

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug
```

#### 2. ネイティブライブラリ（Mozc / Zenzai llama.cpp）のビルド

Linux または WSL2（Ubuntu）上で Android SDK / NDK を設定して実行します：

```bash
export ANDROID_HOME=/path/to/android-sdk
export ANDROID_NDK_HOME=/path/to/android-sdk/ndk/<version>

# Mozc (libmozc.so + mozc.data)
./scripts/build_mozc.sh

# Zenzai llama.cpp (libzenzai_llama.so)
./scripts/build_llama_zenzai.sh
```

生成物は自動的に以下へ配置されます：
- `app/src/main/jniLibs/arm64-v8a/libmozc.so`
- `app/src/main/jniLibs/arm64-v8a/libzenzai_llama.so`
- `app/src/main/assets/mozc.data`

#### 3. GitHub Actions でのクラウドビルド

[`.github/workflows/build-mozc-and-apk.yml`](.github/workflows/build-mozc-and-apk.yml) を実行すると、Mozc・llama.cpp のネイティブビルド、スモークテスト、ユニットテスト、APK 出力、16KB アライメントおよび無通信権限チェックまで自動で完了します。

</details>

---

## 謝辞・ライセンス

Mini IME 本体のソースコードは **[Apache License 2.0](LICENSE)** のもとで公開されています。

本プロジェクトは以下のオープンソースプロジェクトおよび公開モデルに支えられています。

- **[Mozc](https://github.com/google/mozc)** — 日本語かな漢字変換エンジンおよびオープンソース辞書（BSD-3-Clause ほか各辞書ライセンス）
- **[llama.cpp](https://github.com/ggml-org/llama.cpp)** — オンデバイス推論バックエンド（MIT License）
- **Zenzai / zenz・sweet-zenz モデル群** — 日本語ニューラルかな漢字変換モデル（各モデルリポジトリのライセンスに準拠）

---

## フィードバック・不具合報告

不具合報告や機能要望は [Issues](https://github.com/mi7780606/mini_IME/issues) よりお寄せください。
