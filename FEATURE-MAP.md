# Tsuitara 機能地図（FEATURE-MAP）

場所リマインダー Android アプリ（パッケージ `dev.tsuitara`、minSdk 26 / targetSdk 35）の全機能・到達方法・識別子・上限を、現行コードから実測して記録した地図。曖昧な報告から該当箇所へ辿るために使う。

前提の実態:

- UI は単一 Activity `MainActivity`（`app/src/main/java/dev/tsuitara/MainActivity.kt`）がコードで組み立てる。レイアウト XML と View の `android:id` は無い。画面要素の識別子は文字列リソース名（`R.string.*`）と関数名で示す。
- 検知は `LocationManager.addProximityAlert`（OS 側 geofence）。アプリの常時 GPS ポーリングは無い。Google Play services 依存なし。
- `AndroidManifest.xml` に INTERNET 権限は無い（権限は位置情報 FINE/COARSE/BACKGROUND、通知 POST_NOTIFICATIONS、RECEIVE_BOOT_COMPLETED の5つのみ）。自動バックアップは `android:allowBackup="false"`。

## 1. 機能一覧

### 1.1 メイン画面（`MainActivity.buildLayout()`）

| 機能 | 到達方法（UI） | 識別子 | 備考 |
|---|---|---|---|
| アプリ名・タグライン・プライバシー注記の表示 | 起動直後の画面上部 | `R.string.app_name` / `tagline` / `privacy_note` | — |
| 状態表示 | 画面上部のステータス行 | `statusView`（`MainActivity` のフィールド） | 監視上限超過時は `limit_warning`、背景位置情報が未許可なら `background_missing`、それ以外は `privacy_note` |
| 場所を現在地から追加 | ボタン「現在地から追加」 | `R.string.add_current` → `addCurrentPlace()` | 最終既知位置が2分以内なら即編集画面。それ以外は単発取得（`requestCurrentLocation()`、9秒でタイムアウト表示） |
| 場所をピンで追加 | ボタン「ピンで追加」 | `R.string.add_pin` → `showPinChooser()` | オフライン模式図ダイアログ（§1.2） |
| 場所を検索で追加 | ボタン「検索で追加」 | `R.string.add_search` → `showSearchDialog()` → `searchPlace(query)` | Android システムジオコーダー。結果は最大5件から選択（`choose_result`）。ジオコーダーが無い・例外の時は `search_error`、座標が未設定または範囲外の結果は `search_unusable` を表示して選択肢から外す |
| JSON 書き出し | ボタン「書き出し」 | `R.string.export_json` → `startExport()` | SAF `ACTION_CREATE_DOCUMENT`、既定ファイル名 `tsuitara-backup.json`、要求コード `REQUEST_EXPORT = 41` |
| JSON 読み込み | ボタン「読み込み」 | `R.string.import_json` → `startImport()` | SAF `ACTION_OPEN_DOCUMENT`、要求コード `REQUEST_IMPORT = 42`。結果は `import_result`（件数とエラー数）で表示。有効で0件の backup は成功する no-op として同じ結果表示になり、場所が1件も取り込めず error がある場合だけ `import_failed` |
| 保存データの読み込みエラー表示 | 起動・再表示時の自動表示 | `ReminderStore.lastLoadErrors`、`R.string.load_warning` | 読み込み問題が前回表示分と変わった時だけトースト |

### 1.2 ピン画面（オフライン模式図）

| 機能 | 到達方法（UI） | 識別子 | 備考 |
|---|---|---|---|
| 模式図の表示 | 「ピンで追加」ダイアログ内 | `dev.tsuitara.ui.OfflinePinView`、タイトル `R.string.pin_title`、注記 `offline_chart_note` | 地図タイルは取得しない。緯度・経度グリッドと中央ピンのみ |
| 中心座標の移動 | 図をドラッグ | `OfflinePinView.onTouchEvent()` → `centerLatitude` / `centerLongitude`、`onPinChanged` | 緯度は -85〜85 に制限、経度は ±180 で回り込み |
| 拡大・縮小 | ボタン「拡大」「縮小」 | `R.string.zoom_in` / `zoom_out` → `OfflinePinView.zoom(0.5)` / `zoom(2.0)` | 表示範囲（緯度）は 0.001〜90 に制限 |
| ピン位置で編集へ進む | ボタン「この場所を使う」 | `R.string.use_pin` → `showPlaceEditor(null, centerLatitude, centerLongitude)` | 初期中心は最終既知位置、無ければ東京駅（35.681236, 139.767125） |

### 1.3 場所カード（一覧の各場所）

| 機能 | 到達方法（UI） | 識別子 | 備考 |
|---|---|---|---|
| 場所の表示 | 一覧にカードで表示 | `placeCard(place, overflow)` | 名前、条件と半径と状態（`place_summary`）、緯度・経度、メモ件数と本文（`memo_count`）。停止中・監視対象外は灰色背景 |
| 編集 | カードのボタン「編集」 | `R.string.edit` → `showPlaceEditor(place, ...)` | §1.4 |
| メモ編集 | カードのボタン「メモ」 | `R.string.memos` → `showMemoEditor(place)` | §1.5 |
| テスト通知 | カードのボタン「試しに鳴らす」 | `R.string.test_notify` → `NotificationHelper.sendTest(place)` | 移動せずに通知を確認する。送信後に `test_sent` を表示 |
| 一時停止・再開 | カードのボタン「一時停止」「再開」 | `R.string.pause` / `resume` → `ReminderStore.setPaused(id, paused)` | 停止・再開で到着/離脱の観測状態はリセットされる |
| 削除 | カードのボタン「削除」→ 確認ダイアログで「削除する」 | `R.string.delete` / `confirm_delete` / `yes_delete` → `ReminderStore.delete(id)` | — |
| 空の一覧表示 | 場所が0件の時の文言 | `R.string.empty_places` | — |

### 1.4 場所編集ダイアログ（`showPlaceEditor()`）

| 項目 | 識別子 | 備考 |
|---|---|---|
| 名前入力 | `R.string.place_name`、入力欄 `nameInput` | 文字数フィルタは `PlaceReminder.MAX_NAME_CHARS`（1024字）。新規時の既定名は `created_default_name` |
| 半径入力（m） | `R.string.radius_m`、入力欄 `radiusInput` | 空欄は既定 200m。有限でない値（NaN 等）は `invalid_place` で拒否（`DistanceMath.parseRadiusInput()`） |
| 緯度・経度入力 | `R.string.latitude` / `longitude`、入力欄 `latInput` / `lonInput` | 範囲外は拒否（`DistanceMath.parseLatitudeInput()` / `parseLongitudeInput()`） |
| 通知条件の選択 | `R.string.trigger`、入力欄 `spinner` | 選択肢は `trigger_arrive` / `trigger_leave` / `trigger_both`（`TriggerKind.ARRIVE` / `LEAVE` / `BOTH`） |
| 保存 | `R.string.save` | 新規は `ReminderStore.newPlace(...)`、編集は `copy(...)` ののち `ReminderStore.upsert(...)`。座標・半径が変わらない名前だけの編集では観測状態を保持する |

### 1.5 メモ編集ダイアログ（`showMemoEditor()`）

| 機能 | 識別子 | 備考 |
|---|---|---|
| メモの一括編集 | 入力欄 `input`（`R.string.notes_hint`）、保存は `R.string.save` | 1行 = 1メモ。空白だけの行は除去。前後の空白は trim せず本文として保持。未編集のまま保存した場合は改行を含む既存メモもそのまま保持。編集時は本文が同じ既存メモを順に1回ずつ再利用して ID と作成時刻を保持、新規行は `ReminderStore.newMemo(text)` |

### 1.6 権限まわり（`MainActivity`）

| 機能 | 識別子 | 備考 |
|---|---|---|
| 起動時の権限要求 | `requestNeededPermissions()`、要求コード `REQUEST_FOREGROUND_PERMISSIONS = 43` | 位置情報 FINE/COARSE。Android 13 以上では通知 `POST_NOTIFICATIONS` も |
| 背景位置情報の案内 | `backgroundLocationMissing()`、`requestBackgroundPermissionIfNeeded()`、要求コード `REQUEST_BACKGROUND_PERMISSION = 44` | Android 11 以上では設定画面への案内ダイアログ（`background_location_title` / `open_settings` → `openAppSettings()`）。表示は1プロセスに1回まで |
| 権限結果の反映 | `onRequestPermissionsResult()`、`onResume()` → `refreshData()` | 画面に戻るたびに再読み込みし、`force = true` で全件再登録する。OS 側で消えた proximity alert を署名へ依存せず復元する |

### 1.7 検知と通知（`dev.tsuitara.geo`）

| 機能 | 入口・識別子 | 備考 |
|---|---|---|
| 監視対象の決定 | `GeofencePlanner.build(places)`（`data/GeofencePlan.kt`） | 停止中を除く。100 件以下では更新の新しい順に全件が監視対象。100 件超で位置の参照値がある時は近い順に 99 件を監視し、残り 1 枠を再ソート用大円に使う。位置の参照値がない時は更新の新しい順に 100 件。超過分は `overflow` |
| 登録の差分更新 | `GeofenceScheduler.refresh(places, force)` → `GeofenceRefreshController.refresh(...)` | 場所の署名（緯度・経度・半径・条件）が変わった分だけ登録し直す。署名の保存先は SharedPreferences `geofence-state` のキー `active_signatures`（`RegisteredSignatureCodec`）。再ソート用大円の署名は `rotation_signature` |
| proximity alert の登録 | `AndroidProximityRegistrationPort.add(place)`（`GeofenceScheduler.kt` 内） → `LocationManager.addProximityAlert(...)` | 有効期限なし（-1）。PendingIntent は `tsuitara://place/<placeId>`、要求コードは `placeId.hashCode()`、フラグは `FLAG_UPDATE_CURRENT or FLAG_MUTABLE`（`ProximityPendingIntentFlags.forBroadcast()`） |
| 再ソート用大円の登録と受信 | `AndroidProximityRegistrationPort.addRotationFence(...)` → `LocationManager.addProximityAlert(...)`、アクション `GeofenceScheduler.ACTION_ROTATION` | 100 件超で位置の参照値がある時だけ登録する内部監視円（半径 2000m）。離脱時に `ProximityReceiver` が監視計画を作り直し、近い順の登録へ切り替える |
| 到着・離脱の受信 | `ProximityReceiver.onReceive()`、アクション `GeofenceScheduler.ACTION_PROXIMITY = "dev.tsuitara.action.PROXIMITY"`、追加情報 `EXTRA_PLACE_ID` | 同じ状態の繰り返しは `TransitionObservation.isRepeatedState(...)` で無視し、観測状態を `ReminderStore.updateObservedInside(...)` に記録 |
| 到着通知 | `NotificationHelper.sendTransition(place, entering = true)` | 即時。タイトル `arrived_title` |
| 離脱通知（遅延） | `ExitConfirmationState.begin(place)` → `ExitRecheckScheduler.schedule(...)` → `ProximityReceiver` が `ACTION_EXIT_RECHECK = "dev.tsuitara.action.EXIT_RECHECK"` で再確認 | 確認窓 3 分（§3）。窓の内に入り直すと取り消し。再確認は `AlarmManager.setAndAllowWhileIdle`（`ELAPSED_REALTIME_WAKEUP`） |
| 通知の重複抑制と再武装 | `TransitionNotificationLimiter` / `TransitionThrottle` / `TransitionRearmCoordinator`（`TransitionNotificationState.kt`、`TransitionThrottle.kt`） | 同じ場所・同じ遷移・同じ形（座標と半径）の再通知を通常は 5 分間抑制。到着通知時にメモ行があった場所では、行が残る限り次の入場で再通知し、その行が無くなった後は再通知しない。メモ行が最初から無い場所は通常の抑制だけ。記録は SharedPreferences `transition-notification-state` と `transition-rearm-state`、離脱確認用は `exit-confirmation-state` |
| 通知の表示 | `NotificationHelper.show(...)` | チャンネル ID `place-reminders`、重要度 HIGH。本文はメモ全文（無ければ `memo_fallback`）。タップで `MainActivity` を開く |
| 通知 ID の割り当て | `NotificationKeys` | テスト = 100000、到着 = 200000、離脱 = 300000。タグは場所 ID |
| 再起動・更新後の監視復元 | `BootReceiver`（Manifest 登録、アクション `BOOT_COMPLETED` / `MY_PACKAGE_REPLACED`） → `MonitoringRestore.shouldRestore(action)` → `GeofenceScheduler.refresh(..., force = true)` | 全件を強制再登録する。位置情報の切替復帰は `MainActivity` が実行中に `LocationManager.MODE_CHANGED_ACTION` を動的購読し、有効化を `MonitoringRestore.shouldRestoreLocationMode(...)` で確認して全件強制再登録する。アプリが居ない間の切替は次回起動時の強制再登録で復元する |

### 1.8 データと保存（`dev.tsuitara.data`）

| 機能 | 入口・識別子 | 備考 |
|---|---|---|
| 保存と読み込み | `ReminderStore`（`load()` / `upsert()` / `delete()` / `setPaused()` / `replaceAll(...)`） | 保存先は内部ストレージの `tsuitara-reminders.json` |
| 原子的な書き込み | `AtomicFileWrite.writeText(...)` | 一時ファイルへ書いて fsync し、rename で差し替える |
| JSON 形式 | `ReminderCodec`、`MiniJson`（自前 JSON 実装） | 形式名 `tsuitara-reminders`、形式版 `FORMAT_VERSION = 1` |
| 書き出し | `ReminderCodec.exportJson(places, exportedAtEpochMs)` | — |
| 読み込みと統合 | `ReminderCodec.importJson(...)` / `importStoredJson(...)` / `mergePlaces(...)` | ID が重なる取り込み場所は複製として保持（元の場所を壊さない）。重複 ID の複製用接尾辞は同じ入力から同じ値へ再生成される。保存データ読み込み（`importStoredJson`）にはサイズ上限を適用しない |
| 読み込みサイズ制限つき読み取り | `ReminderCodec.readUtf8Bounded(input, maxBytes)` | 既定上限は §3 |
| 座標と距離の計算 | `DistanceMath`（`haversineMeters(...)`、`validLatitude(...)`、`validLongitude(...)`、編集用文字列化 `editableCoordinate(...)` / `editableRadius(...)`） | 地球半径 6,371,000m |

## 2. 核の流れ（最初の成功まで）

「最初の成功」= 場所を1件登録し、その場所が監視中と表示されること。操作数はコードから数えた**設計上の値**で、実機での実測は**未検証**（実機確認は README「実機で確認すること」の範囲）。

| # | 操作 | 識別子 | 備考 |
|---|---|---|---|
| 1 | アプリを起動する | `MainActivity.onCreate()` | 初回は権限ダイアログが出る（下記注記） |
| 2 | 「現在地から追加」を押す | `R.string.add_current` → `addCurrentPlace()` | 最終既知位置が2分以内なら即座に編集ダイアログ。無ければ単発取得を待つ |
| 3 | 編集ダイアログで内容を確認し「保存」を押す | `showPlaceEditor()` → `R.string.save` → `ReminderStore.newPlace(...)` / `upsert(...)` | 名前は自動で入っている。半径の既定は 200m、条件の既定は「着いた時」 |
| 4 | 一覧のカードに「監視中」と出ることを確認する | `render()`、`R.string.monitoring` | 保存直後の再表示（`refreshData()` → `GeofenceScheduler.refresh(...)`）で proximity alert が登録される |

- 最短の操作数: ボタン押下 2 回（追加ボタンと保存）。権限許可のダイアログ操作は端末と OS 版で変わるため数に入れていない（設計上の値）。
- 派生の流れ: 監視確認まで含めると、カードの「試しに鳴らす」（`test_notify`）で通知が届くことまでが移動なしで確認できる範囲。実際の到着・離脱通知の発火は実機での移動が必要で**未検証**。
- メモ追加まで含める場合: カードの「メモ」（`memos`）→ 入力 →「保存」（`save`）で +3 操作（設計上の値）。

## 3. 上限と定数

すべて現行コードの定義箇所で裏取りした値。

| 項目 | 値 | 定義箇所 |
|---|---|---|
| 半径の既定値 | 200m | `PlaceReminder.DEFAULT_RADIUS_METERS` |
| 半径の範囲 | 50m〜1000m（保存時にこの範囲へ丸める） | `PlaceReminder.MIN_RADIUS_METERS` / `MAX_RADIUS_METERS`。README の看板（50m〜1000m、既定 200m）と一致 |
| 監視件数の上限 | 100 件（停止中を除く。上限超過時は位置の参照値があれば近い順、なければ更新の新しい順） | `GeofencePlanner.DEFAULT_LIMIT`。README の看板（保守的上限 100 件）と一致。上限超過かつ位置の参照値がある時は 99 件の場所 + 再ソート用大円 1 件に分け、超過分は `limit_warning` で画面表示 |
| 再ソート用大円の半径 | 2,000m（利用者場所の半径仕様とは別の内部監視円） | `GeofencePlanner.ROTATION_RADIUS_METERS` |
| 読み込み可能な場所数 | 1000 件（超過分は切り捨ててエラー報告） | `ReminderCodec.MAX_PLACES` |
| 場所あたりのメモ数 | 100 件 | `ReminderCodec.MAX_MEMOS_PER_PLACE` |
| 1メモの文字数 | 1024 字（超過分は切り捨て。サロゲートペアは分断しない） | `MemoItem.MAX_MEMO_CHARS` |
| 場所名の文字数 | 1024 字（入力欄のフィルタと正規化の両方） | `PlaceReminder.MAX_NAME_CHARS` |
| バックアップ読み込みのサイズ上限 | 1 MiB（1,048,576 バイト）。利用者の読み込み操作にのみ適用 | `ReminderCodec.MAX_BACKUP_BYTES`、`readUtf8Bounded()` |
| 離脱通知の確認窓 | 180,000ms = 3 分 | `ExitConfirmation.CONFIRM_WINDOW_MS` |
| 同一遷移の再通知抑制 | 300,000ms = 5 分（到着後にメモ行が残る場所の再入場は再武装で抑制を越える） | `TransitionThrottle.SUPPRESSION_WINDOW_MS` |
| 最終既知位置を即利用する鮮度 | 120,000ms = 2 分以内 | `MainActivity.addCurrentPlace()` 内のリテラル |
| 現在地の単発取得の待ち上限 | 9,000ms = 9 秒 | `MainActivity.requestCurrentLocation()` の `postDelayed(..., 9000L)` |
| 検索結果の表示件数 | 最大 5 件 | `MainActivity.searchPlace()` の `getFromLocationName(query, 5)` |
| 座標の範囲 | 緯度 -90〜90、経度 -180〜180 | `DistanceMath` / `ReminderCodec` の検証 |
| ピン模式図の初期表示範囲 | 緯度スパン 0.02（経度スパンは緯度から換算） | `OfflinePinView.spanLatitude` |
| ピン模式図の拡大縮小範囲 | 緯度スパン 0.001〜90 | `OfflinePinView.zoom()` |
| 通知 ID | テスト 100000 / 到着 200000 / 離脱 300000 | `NotificationKeys` |
| 保存ファイル | 内部ストレージ `tsuitara-reminders.json` | `ReminderStore` |
| 文字列リソースのキー数 | 基本 71 キー。日本語（values-ja）も 71 キーで一致を検証が固定 | `app/src/main/res/values/strings.xml`（実測） |
| 言語リソース | 基本 + 19 ロケール（ar, zh-Hans, zh-Hant, de, es, fr, hi, in, it, ja, ko, nl, pl, pt, ru, th, tr, uk, vi） | `app/src/main/res/values-*`（実測）。README の「基本リソースに加えて19ロケール」と一致。なお日本語以外の18ロケールは 69 キーで、`load_warning` と `search_unusable` は未訳（基本の英語にフォールバックする） |

## 4. 確かめ方

- 全体検証: `./tools/verify.sh`
  - ロジックテスト（`app/src/test/kotlin/dev/tsuitara/LogicTests.kt` のテスト関数 49 件）を kotlinc でコンパイルして実行
  - 全 Kotlin ソースが `platforms/android-35/android.jar` に対してコンパイルできること
  - `aapt2 compile` / `link` によるリソース検証
  - `values` と `values-ja` の文字列キー一致
  - Manifest に INTERNET 権限が無いこと
  - `BootReceiver` に `BOOT_COMPLETED` と `MY_PACKAGE_REPLACED` の両方が登録されていること
- APK まで含める場合: `./tools/build_apk.sh`（生成物は `build/apk/tsuitara-debug.apk`）
- 定数の再測定: `grep -rn "DEFAULT_LIMIT\|MAX_PLACES\|CONFIRM_WINDOW_MS\|SUPPRESSION_WINDOW_MS" app/src/main/java` で定義行を確認する
- 識別子の再測定: UI 文言は `grep 'name="' app/src/main/res/values/strings.xml`、画面遷移は `MainActivity.kt` の関数名で検索する
- 実機でしか測れないもの（未検証）: 権限ダイアログを含む実際の操作数、到着・離脱通知の発火と精度、再起動後の発火、ジオコーダーの有無と結果品質（README「実機で確認すること」5項目に対応）
