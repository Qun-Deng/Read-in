# Part 12 独立盲审

仅限未接触旧分和预审意见的真人。用本机 Edge 或 Chrome 直接打开
`%LOCALAPPDATA%\Read-in\readin-epub-v1\calibration\p12-offline-v1\human-review.html`。
无需服务或联网。若文件尚不存在，在仓库根目录运行 `node eval/part12/offline-review.mjs form`，已有文件不会被替换。

1. 使用个人浏览器配置和唯一审阅代号，只开一个标签页。同一路径、配置与代号可续审。代号不是密码。定期下载草稿，尤其是浏览器禁用本地存储时；用原代号在无同名暂存的配置中恢复。
2. 仅看题内材料，逐项判断并写可核查的理由。不确定要主动选择，留空不等于不确定。完成全部 60 题后，由本人确认独立性并导出 `human.json` 到私人下载目录，不替换任何文件。
3. 交由汇总者在仓库根目录执行以下命令（路径改为实际下载位置）。导入只接受完整且通过校验的表，并独占创建校准目录的 `human.json`。若该文件已存在，只做核验，不要删除或替换。

~~~powershell
node eval/part12/offline-review.mjs check-human "$HOME\Downloads\human.json"
node eval/part12/offline-review.mjs import-human "$HOME\Downloads\human.json"
node eval/part12/offline-review.mjs check-human
node eval/part12/offline-review.mjs report
~~~

无参数的 `check-human` 只查校准目录。校验能核对批次、代号、独立声明与判分一致性，不能证明身份或独立性。汇总含分组和预审统计，不给盲审者看。HTML、浏览器暂存、草稿及导出文件均属私有资料，禁止入库或上传。
