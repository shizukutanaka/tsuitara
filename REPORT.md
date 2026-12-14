# Tsuitara ジオフェンス実践知照合レポート（2026-12-15）

対象: 夜間知見巡回 2026-12-15 の C18、知見5+6+7の統合。作業ツリーは `~/workspace/tmp-work/tsuitara-geofence-work`、基準は `origin/main` 53ecd30。

## 物差し3点の判定

### 1. OS ネイティブ監視のみ・半径下限と dwell の規則

**判定: 欠け（半径100m目安と入場 dwell の厳密適用のみ。監視機構と離脱確認は満たす）**

証拠:

- 監視登録は `LocationManager.addProximityAlert` を使う OS 側機構であり、Google Play services やアプリ常駐の監視ポーリングではない: `app/src/main/java/dev/tsuitara/geo/GeofenceScheduler.kt:27-39`。README も「アプリによる常時 GPS ポーリングなし」を明示している: `README.md:24`。
- 現在地取得は利用者が「現在地から追加」を使った時の単発取得で、監視ループではない: `app/src/main/java/dev/tsuitara/MainActivity.kt:245-302`。
- 半径は固定の範囲規則を持つが、現行下限は 100m ではなく 50m: `app/src/main/java/dev/tsuitara/data/GeoModels.kt:78-81`。これは README の公開仕様 `50m〜1000m、既定 200m` と一致している: `README.md:21`。
- 離脱は 3 分の状態確認を挟む: `app/src/main/java/dev/tsuitara/geo/ExitConfirmation.kt:12-16`、`app/src/main/java/dev/tsuitara/geo/ProximityReceiver.kt:29-40`。今回 3 分固定を明示テストに追加した: `app/src/test/kotlin/dev/tsuitara/LogicTests.kt:915-916`。
- ただし入場通知は遅延しない設計で、GeofencingClient の `INITIAL_TRIGGER_DWELL` に相当する「入場後の滞在確認」はない: `app/src/main/java/dev/tsuitara/geo/ExitConfirmation.kt:5-10`、`app/src/main/java/dev/tsuitara/geo/ProximityReceiver.kt:42`。

この欠けを直さなかった理由: 100m へ下限を上げることは README に書かれた半径仕様の変更であり、入場通知を遅らせることは「着いた時」の見える挙動の変更である。今回の指示は「看板・仕様の変更」と触ってよいファイル範囲を明示しており、半径文言・README・入場挙動を変える判断はこのレーンの権限を超えると判断した。したがって欠けを隠さず残す。

### 2. 定義の永続化と、再起動・アプリ更新・位置情報切替復帰での再登録

**判定: 満たす（今回修正）**

証拠:

- 場所定義は端末内ファイル `tsuitara-reminders.json` に永続化されている: `app/src/main/java/dev/tsuitara/data/ReminderStore.kt:7-10`。
- 再起動とアプリ更新は manifest 登録の `BootReceiver` で受け、永続化定義を `force = true` で再登録する: `app/src/main/AndroidManifest.xml:25-33`、`app/src/main/java/dev/tsuitara/geo/BootReceiver.kt:8-12`。
- 従来は起動時の通常 refresh が永続化署名を信用し、OS 側だけ消えた登録を戻せない欠けがあった。今回 `onResume()` で必ず強制再登録するようにした: `app/src/main/java/dev/tsuitara/MainActivity.kt:127-130`、`app/src/main/java/dev/tsuitara/MainActivity.kt:641-645`。
- 位置情報切替については、アプリ実行中は `LocationManager.MODE_CHANGED_ACTION` を動的購読し、有効化された時だけ強制再登録する: `app/src/main/java/dev/tsuitara/MainActivity.kt:653-679`。判定条件は pure logic に分離した: `app/src/main/java/dev/tsuitara/geo/MonitoringRestore.kt:1-13`。
- アプリが画面に居ない間に切り替えられた場合は、次回 `onResume()` の強制再登録が backstop になる。これは種記事が示す「BOOT_COMPLETED / MY_PACKAGE_REPLACED / app launch」の型に合わせたものである。
- 強制再登録は中断時に古い署名を残さない既存の interruption-safe な手順を通る: `app/src/main/java/dev/tsuitara/geo/GeofenceRefreshController.kt:17-49`。
- 起動時照合テストを追加した。OS 側登録だけが消えた状態を probe で作り、強制再登録後に「登録済み件数」と「永続化された監視対象定義件数」が一致することを確認する: `app/src/test/kotlin/dev/tsuitara/LogicTests.kt:528-552`。
- 再登録契機の定数と enabled/disabled 判定もテストした: `app/src/test/kotlin/dev/tsuitara/LogicTests.kt:432-448`。

### 3. 遷移ハンドラはローカル状態と通知だけ、重い処理は電池効率の良いスケジューラへ

**判定: 満たす（変更不要）**

証拠:

- 遷移 receiver はローカル保存データの読み込み、観測状態の更新、離脱確認 mark、通知可否判定、通知だけを行う: `app/src/main/java/dev/tsuitara/geo/ProximityReceiver.kt:19-68`。
- ネットワーク送信・同期・全件外部送信は存在しない。manifest に INTERNET 権限がないことは検証済み。
- 離脱の再確認は即時の重い処理ではなく `AlarmManager` による遅延 recheck に渡される: `app/src/main/java/dev/tsuitara/geo/ProximityReceiver.kt:29-40`、`app/src/main/java/dev/tsuitara/geo/ExitConfirmationState.kt:55-63`。
- 既存の離脱 debounce 3 分は変更していない。テストでも 180,000ms に固定した: `app/src/test/kotlin/dev/tsuitara/LogicTests.kt:915-916`。
- Tsuitara にはネットワーク同期やサーバー配送という「重い処理」自体がないため、WorkManager や指数バックオフを新設する対象はなかった。通知とローカル状態更新だけの現行境界を維持した。

## 変更内容

1. `MainActivity` の `refreshData()` に `forceGeofenceRestore` を追加し、`onResume()` では常に強制再登録するようにした。これにより、永続化署名が「登録済み」を示していても OS 側で静かに消えた proximity alert を復元する。
2. `LocationManager.MODE_CHANGED_ACTION` の動的 receiver を `MainActivity` に追加し、位置情報が有効へ戻った時は即座に強制再登録するようにした。無効化方向では再登録しない。
3. `MonitoringRestore` に位置情報切替アクションと enabled 判定の pure logic を追加した。
4. 起動時照合テスト `Startup registration reconciliation` を追加した。OS 側登録だけが消えた probe で、強制再登録後の登録件数が永続化された monitorable 定義件数と一致することを確認する。
5. 離脱確認窓が 3 分であることを固定する assertion を既存 `Exit confirmation` テストへ追加した。
6. テスト件数と実装の実態に合わせて `FEATURE-MAP.md` を更新した（34件→35件、起動時強制再登録と位置情報切替復帰の説明）。

通知文言、通知の意味、サーバー／アカウントの有無、INTERNET 権限、半径仕様、バージョン番号は変更していない。

## 検証

実行コマンド: `./tools/verify.sh`（Gradle デーモン不使用。既存の kotlinc 直接実行とテストランナー）

結果: 終了コード 0。

正確な件数:

- 変更前 baseline: **34件全合格**（`ALL 34 TESTS PASSED`）
- 変更後 final: **35件全合格**（`ALL 35 TESTS PASSED`）
- 追加後の失敗件数: **0件**

final 実行で確認された検証項目:

- `ALL 35 TESTS PASSED`
- `RESOURCE XML AND TRANSLATION KEYS VALID`
- `MONITORING RESTORE BROADCASTS REGISTERED`
- `ANDROID SOURCES COMPILE AGAINST android.jar`
- `INTERNET PERMISSION ABSENT`

`git diff --check` も実行し、空白エラーなし。

## 未検証

- 実機・エミュレーターでの確認は対象外のため未実施。実際の proximity alert 発火、通知到達、電池消費、OEM 差は未検証。
- 端末再起動・アプリ更新後の実ブロードキャスト受信は未検証。
- 位置情報 off/on に対する動的 receiver の実機挙動は未検証。特にアプリが画面に居ない間の切替は即時再登録できず、次回 `onResume()` で復元する設計である。
- `LocationManager` には OS 側 proximity alert の現在件数を問い合わせる API がないため、「件数照合」は probe によるロジックテストであり、実機の OS 内台帳を直接読んだ検証ではない。
- 背景位置情報・通知権限の実ダイアログ、ジオコーダー、実際の移動精度は未検証。

## 選ばなかった案と理由

1. **半径下限を 100m に引き上げる案**: 知見の電池原則には沿うが、README の `50m〜1000m` という公開仕様と衝突する。今回の「仕様変更禁止」と触ってよい範囲を優先し、実施しなかった。
2. **入場通知にも dwell 遅延を入れる案**: 厳密な dwell には沿うが、「着いた時」通知の見える挙動を変える。固定時間の指定もなく、既存の離脱 debounce 維持だけが明示されていたため実施しなかった。
3. **`MODE_CHANGED` を manifest receiver に追加する案**: Android 8 以降、多くの implicit broadcast は manifest 登録では届かない。確実性の低い見かけだけの登録にせず、実行中は動的購読、離れている間は次回起動時強制再登録にした。
4. **位置情報状態を定期確認する JobScheduler／常駐 foreground service**: 即時性は上がるかもしれないが、監視とは別の定期 wake や常駐通知を増やし、電池原則と「OS ネイティブ監視のみ」の方向に反する。種記事も常駐 foreground service は不要としているため選ばなかった。
5. **Google Play services の GeofencingClient へ移行する案**: 近年の標準 API だが、現行の Google Play services 非依存という既存判断を壊し、依存と配布物を増やす。今回の範囲は登録・再登録・遷移の欠け修正なので選ばなかった。
6. **遷移処理へ WorkManager を新設する案**: ネットワーク同期やサーバー配送が存在せず、渡すべき重い処理がない。不要な依存を増やさず、現行の AlarmManager による離脱 recheck だけを維持した。

## ループへの還元

- 欠陥パターン P-13 同系の教訓: **ローカルな「登録済み」台帳は外部 OS 状態の証拠にならない**。静かに消える外部登録は、台帳と件数を見て安心するのでなく、信用境界（起動・更新・位置情報復帰）で冪等に再登録する必要がある。
- 物差しの改善候補: 「半径100m目安」を公開仕様より優先する hard rule にするのか、用途次第で小さい半径を許す advisory にするのかを明記するとよい。あわせて dwell が「入場通知の遅延」まで意味するのか、「遷移状態の確認」全般を意味するのか、推奨時間を明記するとよい。現行指示だけでは、仕様変更禁止と同時に満たせない。
- Android 8+ では位置情報切替 broadcast を manifest で確実に受けられないため、「即時契機」と「アプリ停止中に何ができるか」を分けて書くと、次回の点検が実装可能な形になる。

## コミットハッシュについて

`REPORT.md` 自身を含むコミットのハッシュは自己参照になるため、このファイルには確定前の値を書けない。ブランチ先端コミットのフルハッシュはセッション最終報告に記載する。
