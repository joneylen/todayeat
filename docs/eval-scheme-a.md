# 方案 A：小程序模型验证入口

独立验证入口，默认关闭，仅本地开发版和体验版可启用。一期首页与业务链路保持原行为。本入口不访问 Java / Spring Boot、ModelClient、业务配额或数据库。

## 配置位置

| 配置 | 准确位置 | 说明 |
| --- | --- | --- |
| 云开发环境 ID | `apps/miniapp/config/cloudbase-eval.local.json` 的 `cloudbaseEnvId` 与 `enabled` | 该文件被 gitignore。只有 `npm run build:miniapp:eval` 会读入并写入独立产物 `apps/miniapp/target/eval/services/environment.js`，再由 `wx.cloud.init({ env })` 使用。普通构建、测试构建和真机预览构建保持 `evalEnabled=false`、环境 ID 为空。 |
| 小程序 AppID | 开发者工具项目的 `project.config.json`，以及构建环境变量 `TODAYEAT_MINIAPP_APP_ID` | 不写入业务代码。已有项目配置只在显式设置该变量时合并 `appid` 字段。 |

授权后的项目号：

- 开发者工具当前项目 `apps/miniapp/miniprogram/project.config.json` 已是 `wx3d07daa33a436854`，保持该值。
- 重新构建的 `apps/miniapp/target/phone-preview/project.config.json` 与 `apps/miniapp/target/eval/project.config.json` 使用同一新号。
- 构建脚本默认仍是 `touristappid`，只在 `TODAYEAT_MINIAPP_APP_ID` 存在时覆盖项目配置中的 `appid`。
- `docs/10-deployment-ops.md` 仍记载仓库默认 `touristappid`。

无真实小程序身份、游客 AppID 或基础库低于 3.15.1 时，不调用成长计划赠送额度。

## 真机步骤（配置到位后）

1. 负责人提供新 AppID 与云开发环境 ID。
2. 写入 `apps/miniapp/config/cloudbase-eval.local.json`：`enabled: true` 与真实 `cloudbaseEnvId`。
3. 用真实 AppID 打开开发者工具项目，基础库至少 3.15.1。不要把 AppID 写进业务代码。
4. 记录控制台成长计划余额或用量、时间窗，以及其他可能干扰的调用。
5. 开发版或体验版打开验证页 `pages/eval/index`。默认关闭或正式版应看不到入口。
6. 按 `apps/miniapp/eval-fixtures/labels.json` 复跑 10 张有标签照片：hy4-flash 识图，记录漏识别、误识别、首次契约合格、分母、端到端耗时。
7. 按固定食材 CASE-R01 至 CASE-R05，用完全相同清单分别调用 hy4-flash 与 deepseek-v4.1-flash 生成菜谱。
8. 30 秒记超时并忽略迟到结果。记录响应 usage 作辅助。
9. 窗口结束后再读控制台余额或用量，注明可能延迟。未测与零分开。
10. 用 `apps/miniapp/eval-fixtures/REPORT-TEMPLATE.md` 填写最终验证报告。日志不留凭据和原始图像。

调用方式：`wx.cloud.init` 与 `wx.cloud.extend.AI.createModel('cloudbase').generateText`。
