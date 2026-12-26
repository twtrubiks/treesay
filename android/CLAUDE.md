# 樹說 Android 版

Kotlin + Jetpack Compose 原生 App，在 claude.ai/code 雲端 session 開發。
雲端 VM 沒有模擬器，模擬器操作與錄影交給 GitHub Actions（`.github/workflows/android-record.yml`）。

**根目錄 `CLAUDE.md` 的產品約束全部適用**：反目標（不把一天變成可比較的數字）、結算式種樹、不做逐則回應、
切日 4:00、補種窗口、記憶的界線、「本機」只涵蓋儲存、錯誤用療癒文案……動手前先讀過一遍。
這份只寫 Android 才有的事。

## 和網頁版的關係

- **先各自獨立**：手機自己存 SQLite、自己呼叫 Claude，跟電腦版的資料不互通。未來可能做同步，
  所以下面幾件事現在就要守，以後補不回來：
  - **主鍵用 UUID**，不用遞增整數——兩台裝置各自從 1 編號，同步時會撞號
  - **刪除留 `deleted_at`，不真的刪**——否則同步時另一邊的那筆會被同步回來，刪掉的記憶就復活了（收回訊息也一樣）
  - **時間存當地時間＋時差**——手機會跟著人出國，切日照當地的凌晨 4:00（`TreeDay.effectiveDate`）
  - **匯出 JSON 對齊網頁版 `/api/export` 的格式**——同步做出來前，手機匯出、電腦匯入（只加不蓋）就是手動同步；照片不在 JSON 裡
- **匯出檔兩邊讀得懂，用網頁版真的後端驗證**（`scripts/web-roundtrip.py`，要網頁版的虛擬環境）：
  - 電腦 → 手機：`WebRoundtripTest` 匯入 `app/src/test/resources/web-export/export.json`，那是網頁版真的走一輪
    （改字、收回、補種、跨過 4:00、週報、放下記憶）之後 `/api/export` 的原樣輸出
  - 手機 → 電腦：`WebRoundtripTest` 寫出 `app/build/web-check/android-export.json`（出國的時差、墓碑都在裡面），
    CI 跑完單元測試後用 `check` 匯進網頁版，每一天、每一則話、週報、記憶都要對得上，網頁版的每一頁都要讀得出來
  - 網頁版改了匯出或匯入：在 repo 根目錄跑 `python android/scripts/web-roundtrip.py fixture` 重新產生對照檔，
    再跑一次 `check`——網頁版的變更不會觸發 Android 的 CI
- 同一天兩邊都種了樹、兩邊的週報各自整理記憶，這類衝突留到真的做同步時再設計，現在不處理
- **規則照搬，先搬測試**：`backend/tests/` 的 pytest 案例就是規格，先改寫成 JUnit 再寫實作，規則才不會在改寫時走樣
- prompt 模板、JSON schema、今日問題題庫，之後盡量抽成兩邊共讀的檔案。題庫依「日期 mod 題數」定題，兩邊差一題，同一天就問不同題。
  抽出來之前：
  - `QuestionsTest` 直接讀 `backend/questions.py` 比對 `Questions.ALL`，網頁版加題時 Android 這邊要在同一個位置跟著加
  - `Prompts.kt` 逐字照搬 `backend/prompts.py`。`PromptsTest` 拿 `app/src/test/resources/web-prompts/` 的對照檔比對
    （網頁版用同一份 `cases.json` 產生的 prompt 與 schema），並核對 `prompts.py` 的 hash——網頁版改了 prompt，
    在 repo 根目錄跑 `python3 android/scripts/prompt-fixtures.py` 重新產生對照檔（只用標準函式庫），再把 `Prompts.kt` 改到測試通過

## Android 才有的約束

- **`android:allowBackup="false"`**：開著的話，系統會把整本日記自動備份到 Google 雲端硬碟，跟「本機」的說法對不上。
  換手機靠匯出匯入。真的要改成 `true`，文案要明白寫出日記會備份到 Google 雲端硬碟
- **沒有 key 也能先寫，按下種樹（或打開週報）時才請使用者給 key**：白天丟訊息不需要 AI，一開門就先要 key
  跟零門檻丟訊息的定位相反。給完 key 回到原本的畫面接著種（`TreeSayApp` 的 `pendingPlant`）。
  key 存進 Android Keystore，不能打包進 APK、不能寫進 repo。`ApiKeyStore` 用 Keystore 裡的 AES-GCM 金鑰加密後放
  SharedPreferences；存之前 `ApiKeyCheck` 先拿這把 key 列一次模型（不耗 token）確認打得開門。之後在「設定」換 key 或清除
- **「設定」是工具，入口是首頁右上角的小字**，不進底部的主導覽（首頁、森林、週報、記憶）。
  裡面有 API key、模型與 effort、AI 費用、畫面動態（開／關／跟系統）、匯出與匯入
- **種樹、週報的模型與 effort 在「設定」裡選**（`AiProfiles`，規則照搬網頁版 `ai.resolve_profile`）。
  每個等級只給選一個型號，effort 不開 max。預設型號跟網頁版的 `ai.DEFAULT_PROFILES` 一樣，換的時候兩邊一起換。
  **換型號時把舊的那個加進 `AiProfiles.SUCCESSORS`**：設定是模型與 effort 一起存的，
  只改過 effort 的人也會存著舊型號，不接過去的話會掉回預設，原本選 Sonnet 種樹的人會變成付 Opus 的價錢
- **呼叫 Claude 用官方 Java SDK**（`com.anthropic:anthropic-java`，Kotlin 直接用）。請求一樣不帶任何工具、
  SDK 自己的重試一樣關掉（`maxRetries(0)`）。SDK 3.x 把 API key 放在 `Authorization: Bearer` 送出，不是 `x-api-key`。
  SDK 自帶 Jackson 的 R8 規則，`app/proguard-rules.pro` 只補了 OpenTelemetry 參照的 AutoValue
- **種樹交給 WorkManager**（`PlantWorker`），使用者切走 App 也會跑完；同一天只會有一份在跑（unique work、KEEP）。
  被系統停掉時 `Diary.plant` 會把鎖解開；整個行程被殺掉的話，下次啟動時 `releaseInterruptedPlanting` 放開
  （`AppContainer` 建立 `Diary` 時叫一次）——樹只在這個行程裡種，剛啟動就還鎖著的一定沒有人在種。不放開的話，
  那天過了凌晨 4:00 就永遠卡在「正在生長」、補種也按不下去。WorkManager 會把沒跑完的那份重排，
  所以畫面要不要顯示「正在長」問的是 `PlantWorker.running`，不能只看那天的狀態
- **按種樹會先把還沒送出的一起收下**：改到一半的那則、輸入框裡的字與照片都先存好才開始種——種下之後就不能再說、再改了。
  存不進去（例如照片讀不到）就不種，東西留在原位。只打了字、一則都還沒送出時也能按種樹。
  今天還沒種的時候，在森林裡點今天那一格是回首頁，不開詳情頁：從那裡種的話，首頁打到一半的字跟不上
- **補種會讓那一週的週報重新整理一次**：週一就能看上週的週報，而週日、週六在週一（週二）還能補種，光靠補種窗口短於一週擋不住。
  所以種下一天時刪掉那一週的週報快取，下次打開把那天也整理進去；整理週報的途中剛好補種完，那一份給人看但不存。網頁版還沒改
- **日期要在回到畫面時對一次**（`repeatOnLifecycle(RESUMED)`），不能只靠每分鐘的計時：手機睡著時計時也停著，早上打開會先看到昨天那一頁
- 週報不走 WorkManager，在 `AppContainer.scope` 裡跑完並快取，切走頁面不會中斷
- **不做推播提醒**：「今天還沒種樹喔」就是在檢查人
- 照片縮圖與 EXIF 轉正用 `Bitmap` + `ExifInterface`（`PhotoPrep`），規格同網頁版的 `ai.prepare_image`（長邊 1568px）；
  數字與預算的算術在 `Photos`（純 Kotlin，有 JVM 測試）。原圖照存在 `filesDir/photos/<日期>/<檔名>`，跟網頁版的 `photo_path` 同一種寫法；
  HEIC 這類 API 不收的格式在送出前轉成 JPEG
- **畫面要不要動只問 `LocalReduceMotion`**（`MotionStore`：開（預設）／關／跟系統，跟系統看「移除動畫」），
  元件不要自己去問系統。Compose 預設照系統的動畫速度走，「移除動畫」（速度 0）時所有動畫直接停在終點，App 的「開」蓋不過；
  所以 `MainActivity` 自己建 Recomposer（`createLifecycleAwareWindowRecomposer`，其餘照 Compose 預設），
  動畫速度換成 `AppMotionScale`：0 當成 1，0.5 倍、2 倍照系統。跟網頁版一樣，App 的「開」蓋得過作業系統。
  季節與入夜只問 `LocalSky`（整個 App 一個每分鐘的節拍，規則在 `Seasons`，只看時鐘、不接任何使用者資料）
- **轉螢幕、切頁不能丟東西**：種樹畫面、樹回話打到哪裡存在 `rememberSaveable`；還沒送出的東西（打到一半的字、挑好的照片、
  改到一半的那則、正在回應的問題、說過「先不想」的那一題）存在 `Draft`，整個 App 共用 `AppContainer.draft` 那一份，每改一次就寫進手機。
  不能靠 `rememberSaveable`：首頁一離開畫面就整個拆掉；按返回鍵離開（Android 11 以前）、從最近使用清單滑掉，系統什麼都不留；
  存到一半轉螢幕，還原的是送出前的樣子，同一句會被收下兩次。照片挑好就抄一份進 `filesDir/draft/`，不能只記 `content://`——
  那個讀取權限只到行程結束。問題的兩個記的是**日期**不是題目：題庫會循環，記題目的話同一題下次輪到時會一直被藏著。
  收草稿、種樹都要拿著 `Draft.sending`，首頁重新打開時先等它放開，再看有沒有正在種的樹

- **失敗時要說得出原因，不閃退**：額度用完、模型不能用、連不上、key 不對，各有各的話（`Diary` 的常數），其餘才是「樹睡著了」。
  手機沒空間是 `NO_SPACE`：`AndroidSql` 把 SQLite 丟的例外換成 `TreeSayException`，畫面本來就接得住。
  種樹途中切去別頁，回來時用 `PlantWorker.takeFailure` 說一次為什麼沒種成
- **資料庫檔案壞掉時不能讓系統刪掉它**：Android 預設發現檔案壞了就刪掉重建，日記會一聲不吭消失。`AndroidSql` 改成把壞的那份
  改名留在旁邊（`treesay.db.damaged-<時間>`），首頁說一次（`Diary.DAMAGED`），按過「知道了」就不再出現。
  開著的途中才壞掉的話，那一次說「樹睡著了」，下一次讀就是空的一本，不用重開 App
- **畫面讀日記一律要接住 `TreeSayException`**：協程裡沒接住的例外會讓整個 App 閃退。接住之後說得出原因，畫面停在原本的樣子
- **收回要再按一次確認**：✕ 又小、又緊貼著 ✎，收回就拿不回來了。確認的「收回」放在下一行，連點兩下不會誤觸
- **匯入時照 id 認得放下的記憶**：墓碑不留內容，只比內容的話，匯入舊檔會讓放下的記憶復活。網頁版的 id 是流水號、刪掉後會重用，
  所以連建立的時間一起認（`memoryId`）。手機 → 網頁 → 手機繞一圈時網頁會重新編號，這個還認不出來，留給同步時處理
- **小圖直接從檔案邊讀邊縮**（`PhotoPrep.thumbnail`），不要先把整張原圖讀進記憶體：一天十幾張原圖，打開首頁就會記憶體不足閃退

## 程式的分層

- 規則都在純 Kotlin、有 JVM 測試：`Diary`（網頁版 `main.py` 每一支 API 背後的規則）、`Planting`、`Messages`、`Weekly`、
  `AiOutput`、`Prompts`、`Photos`、`Seasons`、`Format`。測試照搬 `backend/tests/` 的案例
- `Diary` 透過 `Sql` 介面存取資料庫：手機上是 `AndroidSql`（`databases/treesay.db`，關掉 WAL，匯入前整個檔案抄一份當備份），
  JVM 測試是 `JdbcSql`（sqlite-jdbc，SQL 跑在真的 SQLite 上）。**Android 9 的 SQLite 是 3.22**：不要用 UPSERT、
  window function、`VACUUM INTO`、`RETURNING` 這些新語法，JVM 測試擋不下來，要靠 `DeviceTest` 在模擬器上跑
- 呼叫 Claude 的是 `Claude`（`TreeAi` 介面，測試換成假的）；畫面在 `*Screen.kt`，整個 App 的導覽在 `TreeSayApp`，
  共用的東西（日記本、key、設定）在 `AppContainer`（`TreeSayApplication.container`）
- 收回訊息、放下記憶只蓋 `deleted_at` 留墓碑，墓碑不留內容。匯入檔裡的照片路徑跑出 photos 資料夾的不認（收回時會刪照片）

## 專案約定

- Gradle 專案根目錄是 `android/`，所有 `./gradlew` 都在這裡跑（雲端 session 從 repo 根目錄開始，先 `cd android`）
- applicationId / namespace：`com.twtrubiks.treesay`（`scripts/ci/record.sh` 依賴這個值，改了要一起改）。
  不要改：applicationId 一變，手機會當成另一個 App，原本的日記就接不回來
- 單一 module `app`，主畫面 `MainActivity`
- **minSdk 28（Android 9）**，compileSdk 37.1，targetSdk 36，Java / Kotlin target 17
  （`java.time` 在 API 26 就內建，不需要 core library desugaring；新增 API 29+ 的 API 前先跑 `./gradlew lintDebug` 看 NewApi）
  （Compose 1.13 的 AAR metadata 要求 compileSdk ≥ 37.1，小版號寫在 `minorApiLevel`；缺 `platforms;android-37.1` 時 AGP 會自動下載）
- 依賴版本集中在 `gradle/libs.versions.toml`
- release 版開 R8（minify + shrinkResources）。簽名看環境變數：有 `TREESAY_KEYSTORE`、`TREESAY_KEYSTORE_PASSWORD`
  就用發版金鑰（PKCS12，alias `treesay`）；沒有就用這台機器的 debug 金鑰（錄影的 CI、自己 build），能和同一台機器的 debug 版互相覆蓋安裝
- **給別人（包括使用者）裝的 APK 一律從 GitHub Release 來**，不要再把 VM 裡 build 的 APK 傳給使用者：
  VM 的 debug 金鑰（`~/.android/debug.keystore`）每個 session 都不一樣，簽章對不上的 APK 不能直接更新，
  只能移除重裝——**移除就會刪掉手機上的日記和照片**（照片不在匯出檔裡）
  - 發版：`.github/workflows/android-release.yml`。把 `android/release-version` 改成新版本（例如 `2026.10.29`，
    同一天第二版寫 `2026.10.29.2`）推上去，就會 build、簽名、建 `android-v<版本>` 的 tag 並發 Release；
    那個版本已經發過的話跳過（merge 進 main 時不會重發）。雲端 session 的 git 只能推自己的 branch，推 tag 會斷線，
    所以用版本檔；使用者自己也可以推 tag 或手動觸發。使用者要 APK 時就發一版，給他 Release 的連結
  - 金鑰在 repo 的 Secrets：`ANDROID_SIGNING_KEYSTORE`（PKCS12 的 base64）、`ANDROID_SIGNING_PASSWORD`。
    簽完核對憑證 SHA-256 要等於 workflow 裡的 `EXPECTED_CERT`（`317fbf9e…f839`），Secret 被換成別把金鑰就不發
  - 這把金鑰是 2026-10-28 那個 session 的 debug 金鑰（使用者手機上第一批 APK 就是它簽的），換了密碼重新包成 PKCS12，
    檔案備份在使用者手上。弄丟了就再也發不出能直接更新的版本
  - versionCode 是 2026-01-01 起算的分鐘數（workflow 算好用環境變數帶進來），不管從哪個 branch 發都只會變大
  - README 的下載連結是 `releases/latest/download/treesay.apk`。之後網頁版也發 Release 的話，「latest」會指到網頁版那一個，連結要改
- AGP 9.x 使用 built-in Kotlin：**不要**套 `org.jetbrains.kotlin.android`，Compose 要套 `org.jetbrains.kotlin.plugin.compose`
- 版本起點（2026-12 查的最新穩定版）：AGP 9.5.3、Kotlin / Compose compiler plugin 2.5.0、Gradle wrapper 9.9.4、
  Compose BOM 2026.12.00、activity-compose 1.13.1、core-ktx 1.20.0、lifecycle-runtime-ktx 2.11.1、
  androidx.test runner 1.7.0、core 1.7.0、ext:junit 1.3.0、uiautomator 2.4.1、anthropic-java 3.27.0、
  work-runtime-ktx 2.12.0、exifinterface 1.4.2、sqlite-jdbc 3.55.0.0（只給 JVM 測試）。
  JSON 用 anthropic-java 帶進來的 Jackson（tree model，不靠反射，R8 不用另外加規則）。
  mockwebserver 刻意停在 4.12.0：要跟 anthropic-java 帶進來的 OkHttp 4.x 同一個大版本，lint 的 NewerVersionAvailable 不用理。
  若 build 報版本相容問題，以錯誤訊息為準調整，並更新這段
- 色票取自網頁版 `frontend/src/assets/main.css`（oklch 換算成 sRGB），不要另外配色

## 雲端 VM 環境

- Android SDK 由環境的 setup script（`android/scripts/cloud-setup.sh`）裝在 `/opt/android-sdk`，`ANDROID_HOME` 由環境變數提供
- SDK 不存在時先看 `/var/log/android-sdk-setup.log`
- 新 session 第一次 build 可能遇到 Maven Central 回 `429 Too Many Requests`（共用出口 IP 被限流），
  隔 20 秒左右重跑 `./gradlew` 即可，依賴進快取後就不會再遇到；不要為此改 repository 設定（CI 不受影響）。
  錯誤訊息通常不會直接寫 429，而是 `Plugin [id: '...'] was not found in any of the following sources`、
  `Could not resolve <group>:<artifact>:<version>` 或 `Configuration cache state could not be cached`，
  加 `--info` 才看得到底下的 `HTTP 429`。新 session 第一次 build 看到這幾種，先重跑，不要去改版本

## 在 VM 內驗證（每次 push 前）

```bash
cd android
./gradlew assembleDebug assembleRelease testDebugUnitTest assembleDebugAndroidTest
```

`assembleRelease` 會跑 R8，可以先抓到缺 class 之類的錯誤；執行時才會出現的問題要看 CI 的 release 冒煙測試。
和 Android 無關的邏輯（切日、補種窗口、資料清洗）寫成純 Kotlin，放在 JVM 單元測試裡測，幾秒就有結果。
CI 錄影前也會跑 `testDebugUnitTest`，沒過就不會錄影（失敗原因在 `gradle-build.txt`）。

## 錄影測試：DemoRecordingTest

`app/src/androidTest/java/com/twtrubiks/treesay/DemoRecordingTest.kt`，CI 只錄這個 class，
`record.sh` 在它執行期間用 `screenrecord` 錄整個螢幕。找元件、輪詢、截圖這些跟 `SystemUiTest`、`DailyLifeTest` 共用，放在 `UiTest`。

- 用 UiAutomator 操作（真實時間驅動，動畫會正常播放），不要用 Compose test rule
- **不要用 `ActivityScenario` 開 App**，用 `context.startActivity(Intent(...))`：樹的風與呼吸是無限動畫，主執行緒每一格都排著畫面更新，
  `ActivityScenario` 與 `Instrumentation.waitForIdleSync()` 等主執行緒閒下來會永遠等不到，測試卡到 job 逾時。
  同理，UiAutomator 的 `waitForIdleTimeout` 設成 0（`Configurator`），找元件用測試裡的 `waitFor` 每 0.1 秒輪詢，
  不要用 `device.wait(Until...)`（一秒才看一次）或 `device.waitForIdle()`，否則每一步都白等。
  元件找到之後畫面又重組了（例如打字機打完字），按之前要重新找一次，否則會拿到 `StaleObjectException`。
  動畫的值只在畫的時候讀（State 傳進 Canvas／graphicsLayer），不要在組畫面時讀，否則每秒重組 60 次
- 一個 `@Test` 跑完整的展示流程，每個操作之間停 1～1.5 秒讓影片看得清楚
- 全長控制在 150 秒內（`screenrecord` 上限 180 秒）
- 用 `By.text(...)` 找元件；要用 testTag 時，在 root 加 `Modifier.semantics { testTagsAsResourceId = true }` 再用 `By.res(...)`
- 要確認細節的畫面用測試裡的 `screenshot("名稱")` 另存截圖
- CI 沒有 API key，種樹這類要呼叫 Claude 的流程不能真的打 API：
  - 第一次要 key 時輸入一把假 key 讓真的 Claude API 回 401，順便驗證 SDK 在模擬器上連得到、解讀得了錯誤
  - 之後的種樹與週報打到測試在模擬器上開的假 Claude 伺服器（MockWebServer，回應照 Messages API 的格式）：
    測試設定 `AppContainer.claudeBaseUrlForTests`，只有 debug 版認這個值；`app/src/debug/` 的 network security config
    只對 127.0.0.1 放行明碼連線。請求一樣經過真的 SDK 序列化、回應由 SDK 解析
  - 在測試裡直接 `ApiKeyStore.save` 一把假 key（只會送到假伺服器），結束前清掉
  - 過去一個月的日記、記憶用 `Diary.import` 先放進去，森林、週報、記憶才有東西看；日期都相對今天算
- 鍵盤開著才按返回鍵收起（`hideKeyboard()`）——沒開的時候按返回鍵會離開那一頁

## 模擬器上的測試：DeviceTest

`app/src/androidTest/java/com/twtrubiks/treesay/DeviceTest.kt`，`record.sh` 在錄影前先跑、不錄影，輸出在 `device-test.txt`。
只放模擬器才測得到的事：`Diary` 在 Android 9 的 SQLite 上跑一輪（訊息、種樹、週報、記憶、匯出匯入、備份），
`PhotoPrep` 用真的 Bitmap 與 ExifInterface 縮圖轉正（直拍的 JPEG、手機拍的 HEIC）。
`androidTest/assets/portrait.heic` 是 pillow-heif 產生的：方向放在 HEIF 的 irot 裡（跟手機拍的一樣），
上半紅下半藍，轉正之後紅色要在右邊——只看長寬的話，轉錯方向也會過。

## 系統畫面的測試：SystemUiTest

`app/src/androidTest/java/com/twtrubiks/treesay/SystemUiTest.kt`，不錄影。錄影留下的今天已經種下了、送不了新的話，
所以 `record.sh` 在錄影結束、截圖 pull 回來之後先 `pm clear` 再跑，輸出在 `system-ui-test.txt`、`logcat-system-ui.txt`，截圖是 `system-*.png`。
只放不是 App 畫的畫面，每個 Android 版本長得不一樣，只能點一次才知道接不接得上：
- 系統的照片挑選器：Android 9、10 是檔案畫面（找得到檔名），Android 11 以後是照片挑選器（只有縮圖，挑第一張）。
  照片先放進相簿：Android 10 以後 App 直接寫 MediaStore，Android 9 要權限，交給 shell 複製再廣播掃描。
  檔案畫面會停在上次開的資料夾，找不到照片時先從左上角的選單切到「最近」
- 存檔與開檔的檔案畫面：匯出到 Download（先從左上角的選單切到 Downloads，停在「最近」的話不能存），
  用 shell 讀出檔案內容核對，再從開檔畫面挑同一份匯回來
- 系統「移除動畫」：隔 0.7 秒拍兩張比對，App 選「開」要在動，選「關」或「跟系統」要靜止。結束時把動畫速度改回 1
- 小手機（`wm size`、`wm density` 調成 360×640dp）加上系統字體最大、鍵盤開著、橫著拿：
  題目、照片、十幾行字都在的時候，輸入框和「丟給樹」還是看得到、按得到。結束時全部改回來

## 像真的人一樣過一天：DailyLifeTest

`app/src/androidTest/java/com/twtrubiks/treesay/DailyLifeTest.kt`，不錄影，`record.sh` 在 SystemUiTest 之後 `pm clear` 再跑。
錄影走順利的路，這裡走手忙腳亂的那條：連點、只有空白也按送出、打到一半按 Home、返回鍵、轉螢幕或切頁、改字改到一半轉螢幕、收回、
沒按送出（或沒按「改好」）就按種樹又馬上轉螢幕、種樹種不起來再按一次、等的時候切走、改到一半就去改另一則。新的操作會不會弄丟使用者打的字，加在這裡。
- 白天（`#daytime`）與晚上（`#evening`）分兩次 `am instrument`，中間 App 的行程會被關掉，白天的話要靠磁碟留到晚上；兩次之間不清資料。
  白天結束前把今天標成「正在種」，當作種到一半 App 被系統關掉，晚上重新打開要能照常寫、照常種
- 最後的 `#lookingBack` 是回頭看：森林翻到上個月、點進某天再回來要停在原本的月份；週報挑的那一週、拿完 key 回來、失敗再試一次
- 假伺服器回的日記是真的 Opus 5.6 拿同樣的訊息與 prompt 寫的，一天裡好事壞事都有

## 每一顆按鈕、手機出狀況：EveryButtonTest

`app/src/androidTest/java/com/twtrubiks/treesay/EveryButtonTest.kt`，不錄影，在 DailyLifeTest 之後跑。別的測試沒按到的按鈕都在這裡按一次。
五段各自從剛裝好的樣子開始（`record.sh` 一段一次 `pm clear` 加一次 `am instrument`，截圖每一段跑完就 pull），新增一段要同時加進 `record.sh` 的 `EVERY_BUTTON_PARTS`：
- `#homeButtons`：不回應這一題、拿掉照片、照片卡在雲端下不來（用具名管道假裝：打開之後沒有人寫就一直等）、不改了、沒有 key 時連點兩下種樹
- `#settingsButtons`：給 key、換一把、清除，每個模型與 effort 各選一次，再種一次樹確認請求真的帶著選的那組。手機開著深色模式，看截圖有沒有字看不見
- `#waitingAndLookingBack`：等的時候連按「再種一次」只能送出一次請求；森林換月、連點兩下某一天、過了補種窗口的那天
- `#brokenDiary`：打開 App 時資料庫檔案已經壞了
- `#offline`：`svc wifi`／`svc data` 關掉網路，結束時打開

## 放過一夜再打開：OvernightTest

`app/src/androidTest/java/com/twtrubiks/treesay/OvernightTest.kt`，不錄影，在 EveryButtonTest 之後 `pm clear` 再跑。
用 `su 0 date` 調模擬器的時鐘（真機做不到），`record.sh` 跑完會調回來——時鐘不對，後面的冒煙測試連 Claude 時 TLS 會失敗。
六段（`#part1Night`～`#part6NothingLeftToPay`）照順序各跑一次 `am instrument`，每一段之間 App 的行程都被砍掉、資料留著：
晚上打到一半睡著、隔天早上打開、等樹長大時跨過凌晨 4:00、拿 key 時跨過 4:00、樹的回話開著放過 4:00、額度用完。
假的 Claude 是 `ScriptedClaude`（可以排好哪一次要慢、要失敗），`DailyLifeTest`、`EveryButtonTest` 也用同一個。

## 錄影流程（GitHub Actions）

1. push 到目前的 branch；改到 `android/app/**`、`android/gradle/**`、`android/*.gradle.kts`、`android/gradle.properties` 會自動觸發。
   網頁版（`backend/`、`frontend/`）的變更不會觸發。
   只改 `android/scripts/ci/**` 或 workflow 時要手動觸發：
   `gh api -X POST 'repos/{owner}/{repo}/actions/workflows/android-record.yml/dispatches' -f ref=<branch>`
   錄影一律用 API 28（最低支援的 Android 9）的模擬器，push 和手動觸發都是；不要另外再跑其他 API level。
   使用者明確要求其他版本時才在手動觸發加上 `-f "inputs[api-level]=<level>"`（例如 Android 14 是 34），
   不同 API level 會同時跑，但都寫到同一個 `android-media` branch，用 `info.txt` 的 `api level` 分辨
   （後跑完的會蓋掉先跑完的：每 15 秒 fetch 一次，看到哪個 level 就先 `git archive` 存起來）。
   2026-10 在 API 28、34、36 都跑過一輪（DeviceTest、錄影、SystemUiTest、release 冒煙測試全過），三個都有 `default` 映像檔。
   只改文件（`CLAUDE.md`、`docs/**`）不會觸發；萬一只改文件卻觸發了 build 或錄影，不用問使用者，直接取消：
   `gh api -X POST 'repos/{owner}/{repo}/actions/runs/<id>/cancel'`
2. 查進度：`gh api "repos/{owner}/{repo}/actions/runs?branch=<branch>&per_page=1" --jq '.workflow_runs[0] | {id, status, conclusion, head_sha}'`
   （雲端 session 的 GitHub proxy 擋 GraphQL，`gh pr` / `gh issue` 不能用，一律用 `gh api` 打 REST）
3. 看哪一步失敗：`gh api 'repos/{owner}/{repo}/actions/runs/<id>/jobs' --jq '.jobs[] | {name, conclusion, steps: [.steps[] | select(.conclusion=="failure") | .name]}'`
4. 不論成功或失敗，run 結束後都讀 `android-media` branch（每次會被覆蓋，先核對 `info.txt` 的 commit 是不是自己這次的）：

   ```bash
   git fetch origin android-media
   rm -rf /tmp/media && mkdir -p /tmp/media
   git archive origin/android-media | tar -x -C /tmp/media
   ```

   - `/tmp/media/frames/*.png`：每 2 秒一張影格，用 Read 看圖確認畫面
   - `/tmp/media/screenshots/*.png`：測試在關鍵畫面存的截圖（半解析度）
   - `/tmp/media/screenshots/system-*.png`：`SystemUiTest` 的截圖（挑選器、檔案畫面、移除動畫時的首頁、小手機加大字體）
   - `/tmp/media/screenshots/life-*.png`：`DailyLifeTest` 的截圖
   - `/tmp/media/screenshots/tap-*.png`：`EveryButtonTest` 的截圖
   - `/tmp/media/screenshots/night-*.png`：`OvernightTest` 的截圖
   - `/tmp/media/screenshots/release-*.png`：錄影結束後覆蓋安裝 release 版拍的截圖。`release-1-launch.png` 是剛打開的首頁，
     `release-2-key-check.png` 是用 `uiautomator dump` 找元件：丟一句話、按種樹、在輸入 key 的畫面輸入假 key 之後等到 401 文案。
     樹一直在動的話 dump 等不到畫面靜止（`could not get idle state`）。App 的「開」蓋得過系統的移除動畫，
     所以趁 debug 版還在時 `pm clear`、再用 `run-as` 把「畫面動態」設成「關」（`shared_prefs/ui.xml`），覆蓋安裝 release 版時資料會留著；
     系統的轉場與鍵盤動畫也設成 0。
     輸入框拿到焦點後游標會閃、鍵盤會打開，一樣等不到，所以每一頁先在沒有人拿到焦點時 dump 一次記下座標，打完字收起鍵盤再按
     （R8 壓過的 SDK 只有真的打 API 才跑得到，等不到文案 job 會失敗）；
     `release-3-restored.png` 是切到桌面、`am kill` 收掉 App 之後再打開，要停在原本輸入 key 的那一頁；
     `release-smoke.txt` 是啟動時間，`logcat-release.txt` 有 `FATAL EXCEPTION` 時 job 會失敗
   - `/tmp/media/info.txt`：branch、commit、api level、run 網址、job status
   - `/tmp/media/gradle-build.txt`：CI 的 Gradle build 輸出
   - `/tmp/media/web-roundtrip.txt`：手機匯出檔匯進網頁版後端的結果
   - `/tmp/media/device-test.txt`：DeviceTest 的輸出
   - `/tmp/media/instrument.txt`、`logcat.txt`：DemoRecordingTest 的輸出與 log
   - `/tmp/media/system-ui-test.txt`、`logcat-system-ui.txt`：SystemUiTest 的輸出與 log
   - `/tmp/media/daily-life-daytime.txt`、`daily-life-evening.txt`、`daily-life-lookingBack.txt`、`logcat-daily-life.txt`：DailyLifeTest 的輸出與 log
   - `/tmp/media/every-button-*.txt`、`logcat-every-button.txt`：EveryButtonTest 每一段的輸出與 log
   - `/tmp/media/overnight-*.txt`、`logcat-overnight.txt`：OvernightTest 每一段的輸出與 log
   - `/tmp/media/demo.mp4`：壓縮後的影片（給使用者看）

看完 frames 確認畫面正常後，把 `/tmp/media/demo.mp4` 複製到 session 的 scratchpad 目錄，
用 SendUserFile（`display: render`）直接傳給使用者，讓使用者不用 pull 就能播放。
傳之前先核對 `info.txt` 的 commit 是這次的。

## 環境設定

claude.ai/code 的環境設定步驟寫在 `android/docs/cloud-setup.md`，改了 `android/scripts/cloud-setup.sh` 或網路設定要一起更新。
