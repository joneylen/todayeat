# 模型按任务类型切换记录（2026-12-30）

负责人要求生成菜谱改用 DeepSeek 4.1，识别食材保持 `hy4-flash`。本次仅调整任务票与模型选择，不新增生图调用、不改表结构、不改额度两桶逻辑。

## 映射与校验

| 任务 kind | 服务端/云函数模型 | 说明 |
| --- | --- | --- |
| `RECOGNIZE` | `hy4-flash` | 保持不变；继续关闭默认深度思考 |
| `GENERATE` | `deepseek-v4.1-flash` | 生成菜谱 |
| `RETRY` | `deepseek-v4.1-flash` | 生成菜谱重试 |
| `REPLACE` | `deepseek-v4.1-flash` | 换一道 |

- 服务端 `ModelTaskService.modelFor(kind)` 统一映射：签发任务票时写入 `model_task.model`，`quota.reserve` 及 `model_attempt.model` 记录同一模型；票签名与回传后的结果验签仍绑定 `kind` 与模型，回传同时要求任务行模型、结果声明模型与类别映射三者一致，错配或跨类型返回 `INVALID_INPUT`。
- 云函数 `todayeatModel/task.js` 以 `MODELS`/`modelFor(kind)` 校验票面模型，`verifyTicket` 对错配返回 `INVALID_TASK`；`index.js` 使用按 kind 校验后的模型构造 `generateText` 请求，不读取票外模型输入。`RECOGNIZE` 的 `thinking: disabled` 保持不变，生成类任务沿用既有超时、摘要、JSON 解析与签名逻辑。
- `model_task` 表结构未变。数据库历史行保留原值（当前库内历史 `RECOGNIZE` 65 条、`GENERATE` 18 条、`RETRY` 5 条、`REPLACE` 5 条均为旧 `hy4-flash` 终态记录）。历史 `RECOGNIZE` 任务继续兼容；旧 `GENERATE`/`RETRY`/`REPLACE` 的 `hy4-flash` 已签发票按新映射拒绝，30 秒预算到期后超时，重新发起即可。

## 测试

- 服务端 `mvn -o -Plocal-session test`（启用原库回滚夹具）：17 项全部通过、0 跳过。新增 `ModelTaskServiceTest` 4 项覆盖：四类任务签发时 `model_task.model`、票模型、签名与 `quota.reserve`/`model_attempt` 模型一致；`GENERATE`/`RETRY`/`REPLACE` 写 `deepseek-v4.1-flash`、`RECOGNIZE` 写 `hy4-flash`；正确配对的失败回传可通过；结果模型错配、任务行模型与 kind 错配、跨类型回传均被拒绝。日志见 [服务端测试日志](./model-routing-server-tests-2026-12-30.log)。
- 云函数 `node --test task.test.cjs index.test.cjs`：源码目录与预览包副本各 10 项通过；部署后下载的云端函数副本同样 10 项通过。覆盖按 kind 映射、错配票在调用模型前返回 `INVALID_TASK`、`RECOGNIZE` 请求 `hy4-flash` 且关闭深度思考、`GENERATE`/`RETRY`/`REPLACE` 请求 `deepseek-v4.1-flash`、结果签名与规范化摘要。日志见 [云函数测试日志](./model-routing-cloud-tests-2026-12-30.log)。

## 部署

- 服务端：用现有 `todayeat-server` 容器内 Maven `local-session` profile 构建新 jar，备份原 jar 为 `deploy/.local-session/server.jar.pre-model-routing`，原位替换 `deploy/.local-session/server.jar`（SHA-256 `7459a22a2d79cfd3d2d1b304f66c17357df86dc2ea9ba223de1607d02ea63d75`）后仅重启现有 `todayeat-server`，健康检查 200、启动日志无 ERROR；容器内 `/local/server.jar` 哈希与构建产物一致。
- 云函数：源码 `apps/miniapp/cloudfunctions/todayeatModel` 与预览包 `apps/miniapp/target/phone-preview/cloudfunctions/todayeatModel` 的 `task.js`、`index.js` 及测试同步（`task.js` SHA-256 `382e90ca760947ffc9034d52e8f0b914755e0ce9ab2e92973fd06821ceb535fe`，`index.js` SHA-256 `b520ff164fb0b103835262d5230ea385bf663bb3ab4169afb7b2954b507bb199`）。经既有微信开发者工具 CLI 的云函数部署命令仅更新 `todayeat-dev-d8goa4p68ec12693a` 的 `todayeatModel`；部署后读回 `Active`、超时 `60`、运行时 `Nodejs16.13`，云端下载文件哈希与本地一致。未重开或关闭负责人已开窗口，未启用自动化或占用键鼠。
- 服务端与云函数直接调用的真实模型界面验证由负责人在其已打开的预览窗口完成：在拍照页选图识别（期望库内新任务 `kind=RECOGNIZE`、`model=hy4-flash`），在确认页点「生成菜谱」（期望 `kind=GENERATE`、`model=deepseek-v4.1-flash`），在菜谱页点「换一道」（期望 `kind=REPLACE`、`model=deepseek-v4.1-flash`）；可用 `SELECT kind,model,state,created_at FROM model_task ORDER BY created_at DESC LIMIT 5;` 核对。若生成超时，沿用原 30 秒预算与重试提示。
