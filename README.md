# Mini IME

**完全オフライン・ライブ変換・ローカル AI 変換（Zenzai / GGUF）対応の Android 向け日本語キーボードアプリ**

![Android 14+](https://img.shields.io/badge/Android-14%2B%20(API%2034%2B)-3DDC84?logo=android&logoColor=white)
![ABI](https://img.shields.io/badge/ABI-arm64--v8a%20(16KB%20aligned)-blue)
![Offline](https://img.shields.io/badge/Network-完全オフライン%20(通信権限ゼロ)-00897B)
![License](https://img.shields.io/badge/License-Apache--2.0-orange)


Mini IME は、12 キーフリック操作での**リアルタイムのライブ変換**、端末内で完結する**ローカル AI 変換**を組み合わせた、オープンソースの Android 向け日本語入力アプリ（IME）です。

`INTERNET` 権限を一切持たず、入力内容・学習データ・クリップボード・ユーザー辞書はすべて端末内のみで処理・保存されます。

<p align="center">
  <img src="docs/mini_ime_demo.gif" alt="Mini IME 12キーフリック×ライブ変換デモ" width="320" />
</p>

> [!IMPORTANT]
> 本アプリは現在開発途中です。アップデートに伴い仕様や設定項目が変更されたり、不具合が発生したりする場合があります。お気づきの点がありましたら、GitHub Issues やアプリ内のフィードバックフォームよりお知らせください。

---
## 開発背景・コンセプト

12キーフリック入力に対応したライブ変換キーボードアプリの中で、納得のいく使用感のものが見つからなかったため制作しました。

従来のPC向け（QWERTY配列前提）のライブ変換をそのまま移植するのではなく、**12キーフリック特有の入力や操作感に最適化された挙動**を突き詰めて開発しています。

## 12 キーフリックで破綻しないライブ変換

ライブ変換をスマホで使うと、「末尾を 1 文字だけ消したいのに文全体がひらがなに戻ってしまう」「入力の途中でカーソルを戻すと変換が崩れる」といったストレスが起きがちでした。

Mini IME では、読み（ひらがな）と変換後テキストの対応関係を **ひらがな・記号アンカーを使った DP アライメント＋入力中スナップショット** で文節単位に管理しています。

- たとえば `きょうはいいてんき` → `今日` + `はいい` + `天気` のように分割して保持
- 末尾で Backspace を押すと、**末尾の変換済み単語だけ**を未変換に戻し、前の文節は漢字のまま維持
- 文の途中の漢字へカーソルを移動すると、**その単語だけ**未変換に戻り、編集せずカーソルを離せば自動で元の漢字に復元
- 未確定文の途中で Enter を押すと、**カーソル位置まで確定して後ろの未確定文をそのまま維持**

これにより、「ライブ変換による軽快さ」と「文章を修正したいときの扱いやすさ」の両立を狙っています。
## 主な特長

- **完全オフライン・通信権限ゼロ**
  - `android.permission.INTERNET` を宣言していません（CI ビルド時にも自動検証しています）。
  - パスワード入力欄では学習・履歴記録・クリップボード監視を自動で停止します。プライベートモードもワンタップで切替可能です。
- **ライブ変換 ＋ Mozc ＋ ローカル AI（Zenzai）**
  - 標準で **Mozc** 変換エンジンとライブ変換を搭載し、APK を入れるだけですぐに使えます。
  - お好みの **Zenzai 系 GGUF モデル**（`zenz-v3.5` / `sweet-zenz` 等）を読み込むと、`llama.cpp` により前後の文脈を踏まえた高精度なニューラル変換が完全オフラインで動作します。
  - 約 2.5 万語のオフライン・カタカナ外来語辞書（複合語自動分割・表記ゆれ吸収・外来語ブースト対応）および日本語＋数字変換（例：`だいいちもん` → `第1問`、`ごごさんじはん` → `午後3時半`）を内蔵し、ユーザー辞書は単語ごとにライブ変換への反映を個別設定できます。
- **快適な 12 キーフリック ＆ 誤入力防止**
  - 縦画面／横画面ごとに **12 キーフリック** と **QWERTY（ローマ字）** を設定でき、ツールバーの「配列切替」からいつでも切り替えられます。
  - フリック入力のみ（トグル無効）・実寸キーでのフリック感度テストパッド・変換キーの動作切替（通常変換／文字種切替）・変換欄 2 段目右端の文字種切替ボタン・英語 QWERTY（オフライン予測／自動修正／カスタムキー）・数字／記号配列に対応。
  - 空間的タイポ補正、指を離す際のドリフト抑制、フリック角度と 12 キー当たり判定の自動キャリブレーションを個別にオン／オフできます。
- **豊富なジェスチャー・ショートカットと外観カスタマイズ**
  - スペースバーの 2D トラックパッド移動、Backspace 左スワイプ一括削除／右スワイプ復元、長押し編集ショートカット、ドラッグ並び替え対応ツールバー、拡張クリップボード、定型文、実キーボード表示での高さ視覚調整、背面ブラー・背景画像・独自テーマ ZIP に対応。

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
2. おすすめモデル一覧から使いたいモデルの **「ブラウザでダウンロード」** を押し、`.gguf` ファイルを保存します。
3. Mini IME に戻って **「ダウンロードした GGUF を選択」** を押し、`Download` フォルダ内の `.gguf` ファイルを選択します。
   - 推奨モデルは SHA-256 ハッシュからモデル名と最適なプロンプト形式が自動判定され、そのままローカル AI 変換が有効になります。

### アプリ内カタログの推奨モデル

| モデル名 | 分類 | 目安サイズ | 特徴 | 配布元 |
| :--- | :---: | :---: | :--- | :--- |
| **zenz-v3.5-xsmall (Q8_0)** | 高速 | 55.7 MB | 新世代アーキテクチャで非常に高速。ライブ変換の反応速度と変換精度を両立したバランス型 | [Hugging Face](https://huggingface.co/Miwa-Keita/zenz-v3.5-xsmall-gguf) |
| **sweet-zenz-v1.2-xsmall (Q8_0)** | 軽量・低スペック向け | 24.6 MB | 省メモリで軽快に動作。エントリー機やバッテリー重視でも日常会話・短い単語を自然に変換 | [Hugging Face](https://huggingface.co/haruuuuu-1256/sweet-zenz-v1.2-xsmall-gguf) |
| **sweet-zenz-v1.2-small (Q8_0)** | 最高精度・上位機向け | 94.4 MB | 性能に余裕のある端末向け。会話文・ネット語・技術用語・同音異義語まで最高クラスの精度 | [Hugging Face](https://huggingface.co/haruuuuu-1256/sweet-zenz-v1.2-small-gguf) |

> [!NOTE]
> 上記以外の Zenzai 互換 `.gguf` モデル（`zenz-v3` / `sweet-zenz` / `zenz-v2` / `zenz-v1` 形式）も手動選択で読み込めます。各モデルの利用条件は配布元リポジトリのライセンスに従ってください。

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
- **[EJDict-hand](https://github.com/kujirahand/EJDict)**（CC0 1.0）・**[CMU Pronouncing Dictionary](https://github.com/cmusphinx/cmudict)**（BSD-2-Clause） — オフライン・カタカナ外来語辞書の構築に利用

---

## フィードバック・不具合報告

不具合報告や機能要望は [Issues](https://github.com/mi7780606/mini_IME/issues) よりお寄せください。
