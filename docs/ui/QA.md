# 小秘日历 v0.2.0 · 實測與交付

## 結果

- 基準：gujiu502/mishu-calendar `e99a2960e0b2237d725a66720e64bbcdeadec851`。原始本機 checkout 保持乾淨，沒有提交、git push 或部署。
- 原生建置：Gradle 8.13 / JDK17 / Android SDK36，`:app:testDebugUnitTest :app:assembleDebug` 完成。JVM 測試 12 通過、0 失敗（原本的學校行事曆與新加的服務網址路徑）。
- APK：套件 `com.mishu.calendar`，versionCode 3、versionName 0.2.0。Android 15/API 35 模擬器上，`adb install -r` 已成功從本機 v0.1.1 debug APK 升級；兩版 debug certificate SHA-256 皆為 `93e4d5b263b543f04372b5501853cc7007cdcd1e39ee0eca32b5cdc7a14dcd52`。不代表任一 Play 或不同簽章版本能覆蓋安裝。
- 核心介面：PASS。日、周、月、年切換，今天及日期移動，年到月導覽，無活動時禁止刪除，設定中切換顯示 API Key，AI 選單，打開、重置、離開聊天室，空白傳送不觸發。
- 合成 AI：PASS。經由 Android 設定儲存 loopback 位址，送出文字至本地小型測試伺服器；實際走 `/v1/chat/completions` 且沒有重複 `/v1`。驗證等待提示、預覽、儲存兩筆、日曆顯示、單筆與全部刪除及兩次取消保持資料。
- 選檔、附件、取消匯入與錯誤路徑：PASS。
- 主畫面小工具：PASS：實際加入 Launcher3、檢查空日程、切換月曆、切回並開啟主程式；此模擬器預設為 4×3，實際尺寸由 Launcher 配置。未在桌面小工具上走查有日程狀態。。

## 相關截圖

`ImgGen/` 是 built-in ImgGen 的四張畫板：四種日曆、排程入口/聊天、六組模態狀態、三種小工具狀態。這些不是假的前端畫面；APK 仍使用真正的 Compose 操作、資源圖示與實際日程資料。`Emulator/` 是 Android 模擬器實際畫面，只有合成行程，沒有用戶的帳戶截圖。專案使用原有簡中介面。

## 沒有驗證

未碰真機、正式伺服器、私人日程、不同簽章升級或通知在真機背景上的精確時間。測試用連接器與附件全是本機合成資料。若電話已有正式版本且安裝時提示簽章不一致，不要解除安裝原版；先備份日程並另行確認簽章。

## 重現與封裝

解壓 `MishuCalendar-v0.2.0/` 後執行 `gradlew.bat --no-daemon :app:testDebugUnitTest :app:assembleDebug`。QA 程式只允許測試用 AVD 名稱 `MISHU_DOT_ISOLATED_20261202`、序列號 `emulator-5562`。程式使用 ADB、Python 3.12 和本機測試模型伺服器，沒有需要 API Key 的步驟。複製 APK 前核對外部 SHA-256。
