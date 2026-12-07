# Tsuitara STATUS — 2026-11-28

## 作ったもの

- Kotlin / Android プロジェクト一式（`dev.tsuitara`、minSdk 26 / targetSdk 35）
- 場所登録
  - 現在地取得
  - オフライン模式図でのピン入力
  - Android システムジオコーダーによる住所・地名検索
- 場所ごとの複数メモ編集
- 到着 / 離脱 / 両方の通知条件
- 場所ごとの半径 50m〜1000m、既定 200m
- テスト通知
- 一覧・編集・削除・一時停止
- Android フレームワーク `LocationManager.addProximityAlert` を使った検知登録
- 再起動後の監視再登録 receiver
- 監視数の保守的上限 100 件と超過時の画面表示
- 8言語の文字列リソース（日本語・英語・スペイン語・ドイツ語・フランス語・ポルトガル語・韓国語・簡体字中国語）
- JSON 書き出し / 読み込み
- INTERNET 権限なしの Manifest
- MIT LICENSE、README、検証スクリプト
- debug APK 手動組み立てスクリプト

## 検証結果

`./tools/build_apk.sh` を最後に実行し、内部で `./tools/verify.sh` も実行した。

- ロジック単体テスト: 5/5 合格
  - MiniJson
  - ReminderCodec round trip
  - ReminderCodec validation and merge
  - GeofencePlanner
  - DistanceMath and normalization
- 全 Kotlin ソース: Android SDK `platforms/android-35/android.jar` に対して compile 合格
- `aapt2 compile` / `aapt2 link`: 合格
- `values` と `values-ja` の文字列キー一致: 合格
- AndroidManifest に `android.permission.INTERNET` がないこと: 確認済み
- 生成 APK: `build/apk/tsuitara-debug.apk`
- 生成 APK の permission dump: FINE_LOCATION、COARSE_LOCATION、BACKGROUND_LOCATION、POST_NOTIFICATIONS、RECEIVE_BOOT_COMPLETED のみ
- APK には `classes.dex` と `resources.arsc` が含まれ、`apksigner verify` 合格
- debug 署名は検証用の使い捨て鍵

## 自己改善ループの記録

- 初回 compile で `ReminderCodec` の `emptyList` 型推論エラーが出たため、明示型に修正して再実行した。
- 直接 kotlinc 実行では `R` が自動生成されず compile エラーとなったため、検証スクリプトで `aapt2` 生成の `R.java` を compile に使う形へ修正した。
- 手動 APK で `R` クラスが dex に入らない問題を見つけ、`aapt2` 生成クラスを dex 入力へコピーし、dex 内存在確認を追加した。
- `javac` の既定出力が Java 21 class file となり build-tools 34 の d8 が扱えなかったため、生成 `R.java` だけ `--release 8` で compile するよう修正した。
- dex 確認の `strings | grep -q` が `pipefail` 下で SIGPIPE 扱いになる誤検出を、バイナリ直接 `grep -a` に修正した。
- 修正後は全テスト・全ソース compile・APK 組み立てが通った。

## Gradle 試行

`gradle --no-daemon :app:assembleDebug` を試したが、この VM の既知制約により daemon 通信ができず、次のエラーで停止した。

```text
Could not receive a message from the daemon.
```

JVM 引数を外した2回目も同じ daemon 原因だったため、3回目は試さず停止した。Gradle プロジェクトファイル自体は通常環境用に残してあるが、この VM での完了判定には kotlinc / aapt2 / d8 を使う検証を使った。

## 未検証

- 実機・エミュレーター上での UI 操作
- 実機での現在地取得、通知権限、バックグラウンド位置情報設定画面
- アプリ終了後・端末再起動後の proximity alert 発火
- Android システムジオコーダーの有無と検索結果品質
- 実際の移動による enter / exit の精度と再入場時の挙動
- 各言語表示の実機確認

## 制限・判断記録

- ピン入力は地図タイルを取得しないオフライン模式図であり、道路や建物が表示される完全な地図ではない。INTERNET 権禁止との両立を優先した。正確な緯度・経度は編集画面で直接直せる。
- 検索は Android システムジオコーダーへ検索語を渡す。アプリに INTERNET 権限はないが、ジオコーダー提供者がアプリ外でネットワークを使う可能性があるため、検索画面と README に明記した。保存済みの場所・座標・メモは送信しない。
- `LocationManager.addProximityAlert` は Android フレームワーク API で、Google Play services 依存を避けられる。deprecation 注記のある API だが API 35 の android.jar に存在し compile は通る。AOSP では OS 側の geofence manager / adaptive polling に接続されるため、アプリが常時 GPS ポーリングを回す実装ではない。ただし端末ごとの実測電力は未検証。Google Play services の `GeofencingClient` が近年の標準 API であることは認識した上で、依存と配布物を増やさない判断を記録する。
- 監視数上限は端末差を吸収するため保守的に 100 件とし、超過分は新しい更新順を優先して監視対象から外す。画面に件数と対処を表示する。
- Android 自動バックアップは位置情報・メモを端末外へ出さない方針に合わせて無効化した。端末移行は利用者操作による JSON 書き出し / 読み込みで行う。
