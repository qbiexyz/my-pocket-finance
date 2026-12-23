# 口袋帳本 · My Pocket Finance

繁體中文、離線優先的 Android 記帳工具。從一筆午餐到跨帳戶轉帳、信用卡與股票交割，都能在手機完成。Android 8.0 以上可用，日常記帳不需要註冊。

[下載最新 APK](https://github.com/qbiexyz/my-pocket-finance/releases/latest) · [隱私與備份](docs/privacy.md) · [開發與測試](docs/development.md) · [MIT 授權](LICENSE)

## 開始使用

1. 在帳戶頁建立現金、銀行或信用卡帳戶，確認起始餘額。也可以在空白帳本試用[範例資料](samples/demo-ledger.json)。
2. 新增支出時先輸入金額，再挑常用項目或分類。要更快開啟記帳，可加入桌面小工具。
3. 在總覽查看「存款與現金」及含投資估值的今日淨資產。點開資金預估，核對交割日前的可用餘額。
4. 到「設定 → 檔案匯入與匯出」選擇手機資料夾，一鍵另存可跨裝置還原的 ZIP。換機前請確認有手機以外的副本。

## 功能

- **日常帳務**　收支、轉帳、退款、拆分、信用卡帳單、篩選、對帳與垃圾桶。
- **規劃**　固定收支、預算、儲蓄目標與資金預估。
- **投資**　台美股與 ETF、持股數量與成本、損益、股息、收盤價、匯率及交割。新台幣淨資產顯示到整元，帳本保留原精度。
- **選用服務**　可設定 pCloud、行情更新及自備 API 金鑰的 OpenAI 功能。版本更新由公開 GitHub Releases 取得。

## 備份與還原

| 方式 | 內容 | 保留方式 |
| --- | --- | --- |
| App 內自動備份 | 裝置金鑰保護的本機版本 | 僅供同一安裝復原 |
| 手機另存 | 完整帳本 ZIP | 指定資料夾保留最新一份 |
| pCloud「立即備份」 | 帳本 ZIP 與財務分析.xlsx | 最新與前一個有備份的日期各一份 ZIP，Excel 只留最新 |
| pCloud 每日檢查 | 帳務異動時更新兩個檔案 | 無異動時沿用已驗證版本 |

**ZIP 與 Excel 未加密。** 只把檔案放在自己信任的位置。Excel 供分析使用，還原請選 ZIP。App 內備份可能隨解除安裝而消失。

pCloud 採瀏覽器 OAuth 授權。第一版需在進階設定填入已登記的公開 Client ID，可限定在授權根目錄下的一層子資料夾。[連線與還原說明](docs/privacy.md)

## 建置

使用 JDK 17、Android SDK 35 與專案的 Gradle Wrapper。於專案根目錄執行 `./gradlew :core:test :app:assembleDebug :app:lintDebug`，Windows 使用 `gradlew.bat`。自行建置的 Debug 版本有獨立的套件名稱。

原始碼使用 [MIT](LICENSE) 授權。Gradle Wrapper 與第三方程式庫保留各自的授權。
