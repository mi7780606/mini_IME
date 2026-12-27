# Mini IME 開発・テスト・公開ワークフロー

公開済みの `main` ブランチや普段使いの環境を壊さずに、新機能の開発 → 自分の端末での事前検証 → GitHub Releases への公開を行うための標準手順です。

---

## 全体像

```text
1. 作業ブランチ作成 (feat/xxx, fix/xxx)
        │
        ▼
2. 実装 ＋ 開発版 (Mini IME Dev) で実機検証  ← 普段使いの本番版と共存OK
        │
        ▼
3. 納得できたら main へマージ ＆ push         ← 自動テストのみ実行（未公開）
        │
        ▼
4. versionCode / versionName 更新 ＋ vX.Y.Z タグ push
        │
        ▼
5. GitHub Actions が本番署名 APK をビルド ＆ GitHub Releases へ自動公開
```

---

## 公開版と開発版の共存仕様

`debug` ビルドには `applicationIdSuffix = ".debug"` と専用ラベルを設定しているため、**1 台の Android 端末に「普段使いの公開版」と「テスト用の開発版」を同時にインストール**できます。

| ビルド種別 | パッケージ ID (`applicationId`) | アプリ / IME 表示名 | 署名鍵 | データ領域（辞書・設定・学習） |
| :--- | :--- | :--- | :--- | :--- |
| **公開版 (`release`)** | `io.github.miniime.keyboard` | `Mini IME` | 本番 Release Keystore | 公開版専用（保護される） |
| **開発版 (`debug`)** | `io.github.miniime.keyboard.debug` | `Mini IME Dev` | Debug Keystore | 開発版専用（独立） |

- 開発版のテストで設定や学習データを壊しても、普段使いの `Mini IME` には一切影響しません。
- 端末のキーボード切替メニューや設定画面タイトルにも `Mini IME Dev` と表示されるため、見分けがつきます。

---

## Step 1：作業用ブランチを作成する

`main` は常に安定版に保ち、機能追加や修正は必ず作業用ブランチで行います。

```powershell
git switch main
git pull
git switch -c feat/機能名
```
（バグ修正なら `fix/不具合名` など分かりやすい名前にします）

---

## Step 2：実装 → テスト → 実機（`Mini IME Dev`）で試す

### ローカル PC でビルドする場合
Kotlin / UI の変更であれば、手元の環境で数十秒で開発版 APK を作成できます。

```powershell
# JDK 17 を指定（環境変数に設定済みなら不要）
$env:JAVA_HOME = "<path-to-jdk-17>"

# ユニットテスト ＋ 開発版 APK ビルド
.\gradlew.bat testDebugUnitTest assembleDebug
```

生成される APK：
`app\build\outputs\apk\debug\app-debug.apk`

この APK を端末へインストール（`adb install -r app\build\outputs\apk\debug\app-debug.apk` またはファイル転送）し、Android のキーボード設定で **`Mini IME Dev`** を有効化して動作を確認します。

### GitHub Actions でテスト用 APK を作る場合（ネイティブ変更時など）
1. 作業ブランチを GitHub へ push します（`git push -u origin feat/機能名`）。
2. GitHub の **Actions** → **Build Mini IME (Mozc + Zenzai AI + APK)** → **Run workflow** を開きます。
3. **Use workflow from** で `feat/機能名` を選択して実行します。
4. 完了後に Artifacts から `mini-ime-mozc-debug-apk`（または `mini-ime-mozc-release-apk`）をダウンロードして端末で検証します（この時点では GitHub Releases には公開されません）。

---

## Step 3：問題なければ `main` へマージする

実機テストで問題ないことを確認できたら、`main` ブランチへ取り込みます。

```powershell
git switch main
git merge feat/機能名
git push origin main

# 使い終わった作業ブランチを削除
git branch -d feat/機能名
```

- `main` への push 時、GitHub Actions で自動的にユニットテスト・16KB ページアライメント検証・`INTERNET` 権限ゼロ検証が実行されます。
- まだ `v*` タグを打っていないため、この時点では一般ユーザー向けの GitHub Releases には公開されません。

> [!NOTE]
> もし途中で「この機能はいったんやめたい」となったら、`git switch main` して `git branch -D feat/機能名` で綺麗に破棄できます。

---

## Step 4：新バージョンとして公開する（GitHub Releases）

リリース準備が整ったら、バージョン番号を上げて `v*` タグを push します。

### 1. バージョンを更新する
`app/build.gradle.kts` の `versionCode` と `versionName` を更新します。

```kotlin
versionCode = 3        // 毎回必ず +1 する（未更新だと端末側で上書き更新できない）
versionName = "0.3.0"  // タグ名と揃える
```

必要があれば `README.md` の機能一覧や注意事項もあわせて更新します。

### 2. コミットしてタグを push する
```powershell
git add app/build.gradle.kts
git commit -m "chore: bump version to 0.3.0"
git push origin main

git tag v0.3.0
git push origin v0.3.0
```

### 3. 自動リリースを確認する
1. `v*` タグの push をトリガーに `.github/workflows/build-mozc-and-apk.yml` が自動実行されます。
2. ビルド成功後、GitHub の **Releases** ページに以下が自動公開されます：
   - `MiniIME-v0.3.0-arm64-v8a.apk`（本番 Release Keystore 署名済み）
   - `MiniIME-v0.3.0-arm64-v8a.apk.sha256`（SHA-256 チェックサム）
3. Releases ページの「Edit」から、必要に応じて日本語の変更内容（箇条書き）を追記します。
4. 最後に自分の端末の本番版 `Mini IME` へ公開 APK を上書きインストールし、起動とデータ引き継ぎを確認して完了です。

---

## よくあるトラブルと対処

### タグの公開をやり直したい場合
同じタグ名で再実行したい場合は、タグを付け直して push します（ワークフロー側で既存 Release の APK を `--clobber` で上書きできます）。

```powershell
git tag -d v0.3.0
git push origin --delete v0.3.0
# 修正コミット後に再度タグ付け
git tag v0.3.0
git push origin v0.3.0
```

### 端末にインストールしようとして「パッケージが競合しています」と出た場合
- **本番版（`Mini IME`）** に **デバッグ署名の Release APK** を上書きしようとすると署名不一致でエラーになります。
- テスト用途は **`Mini IME Dev`（`assembleDebug`）** を使い、本番版の上書きは **本番 Release Keystore 署名の APK（GitHub Releases）** を使うように分けてください。
