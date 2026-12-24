# 開發指南

## 環境

使用 JDK 17、Android SDK Platform 35 與 Build Tools 35.0.0。以 Android Studio 開啟專案，或將 ANDROID_HOME 指向 SDK 後在專案根目錄執行以下指令。

```sh
./gradlew :core:test :app:assembleDebug :app:lintDebug
./gradlew :app:testDebugUnitTest :app:assembleDebugAndroidTest
```

Windows 可換成 gradlew.bat。首次執行需要網路下載相依套件。CI 只進行核心測試、Debug 編譯與 Lint。Android 儀器測試會修改測試資料庫與設定，只應在拋棄式測試模擬器跑，請勿指向日用手機。

## 程式架構

- **app**　Compose 畫面、Room 儲存與遷移、WorkManager、Android Keystore、小工具、備份協調與安裝包檢查。UI 程式碼依總覽、帳戶、投資、記帳、規劃、設定與助理分目錄，沿用共同的 Kotlin 套件。
- **core**　純 Kotlin 帳務運算、投資與交割、備份格式、報表、服務通訊與更新驗證。單元測試使用合成資料，不需要正式服務帳號。
- **app/schemas**　Room 版本歷史供遷移測試，升級時需保留。
- **samples**　示範帳本。原始帳本、簽章及私人憑證不可放入 Git。
- **scripts**　選用的 Windows 工具。部分腳本預期專案內有獨立的 .tooling 目錄，標準 Gradle 建置不依賴這些腳本。

## 發行與整合

建置時可使用 Gradle 屬性 MPF_PCLOUD_CLIENT_ID 指定已註冊的公開識別碼。未設定時，App 會引導使用者輸入。請參考[備份說明](privacy.md)。

正式版需以自己的簽章建置，從環境變數 MPF_KEYSTORE_PATH、MPF_KEYSTORE_PASSWORD、MPF_KEY_ALIAS 與 MPF_KEY_PASSWORD 讀取。請勿提交金鑰。Fork 發行時請更換套件、OAuth 回呼與 GitHub 更新來源，並保留開源授權聲明。App 更新會核對 GitHub 專案、APK 摘要、套件、版本與簽章。

提交變更前，請測試空白帳本、舊版資料遷移、還原預覽、離線重試與窄螢幕。備份測試應用模擬端點或專屬空白資料夾，避免接觸正式資料。
