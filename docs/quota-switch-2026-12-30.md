# 测试期关闭额度拦截记录（2026-12-30）

负责人预览时在确认页收到「今日个人额度已用完，到下一自然日可重试。」，要求测试期不设置额度限制、上线再做额度控制。本次只关闭拦截开关，不删除额度代码、表结构或历史统计。

## 原因核对

- 现有 `todayeat` 库 `quota_policy` 为 `effective_day=2000-01-01, user_limit=20, global_limit=200`；`quota_bucket` 中 `2026-12-30` 的 `USER` 桶 `limit_count=20, sent=20` 已满、`GLOBAL` 桶 `limit_count=200, sent=20` 未满，因此触发个人上限 `PERSONAL_LIMIT`。
- 旧 `deploy/.local-session/quota-override.txt` 仅对指定账号在 `2026-12-29` 当天 `unlimited`，已过期且只豁免个人上限，不适用于本次全量测试账号与全局上限。
- 客户端错误文案来自既有 API 错误映射，本次不需要改客户端或预览包。

## 关闭方式与上线恢复

- 服务端新增配置 `todayeat.model.quota-enforcement-enabled`，默认 `true`；`application.yml` 支持 `TODAYEAT_MODEL_QUOTA_ENFORCEMENT_ENABLED` 环境变量覆盖。
- 现有 `todayeat-server` 使用 `application-local-session.yml` 的 `spring.config.import` 额外加载 `optional:file:/local/quota-enforcement.properties`（宿主 `deploy/.local-session/quota-enforcement.properties`）。当前文件内容为 `todayeat.model.quota-enforcement-enabled=false`。
- 关闭时 `ModelQuota.reserveBuckets` 不再因个人/全局额度或当日 UNKNOWN 冻结门禁返回拦截，同时仍执行 `quota_bucket` 的预扣/发送计数、`model_attempt` 插入与状态更新、`model_task` 签发与模型记录，保留额度统计和排障数据。`quota_policy` 的 20/200 策略与既有 `quota_bucket` 历史行未改动；`LocalUserQuotaOverride` 原逻辑保留但关闭期间不参与判定。
- 上线恢复：将 `deploy/.local-session/quota-enforcement.properties` 的值改为 `todayeat.model.quota-enforcement-enabled=true`（或删除该文件，默认即 `true`），重启现有 `todayeat-server` 即恢复原个人/全局限额及 override/冻结逻辑；无需重新构建或改数据库。启动日志在关闭状态会输出 `WARN ... ModelQuota : Model quota enforcement disabled; usage accounting remains active`。

## 测试与部署

- 新增 `ModelQuotaEnforcementTest` 4 项：关闭时个人与全局桶均满仍放行，并仍写入 `model_attempt`、`RESERVED` 与两桶预扣计数；启用时个人满返回 `USER` 并写 `BLOCKED`、全局满返回 `GLOBAL`、既有当日个人 override 仍可在全局有余量时放行。`mvn -o -Plocal-session test`（启用原库回滚夹具）共 21 项全部通过，日志见 [服务端测试日志](./quota-enforcement-tests-2026-12-30.log)。
- 部署：在现有 `todayeat-server` 容器内以 `local-session` profile 构建新 jar，备份原 jar 为 `deploy/.local-session/server.jar.pre-quota-switch`，原位替换 `deploy/.local-session/server.jar`（SHA-256 `31c716fa7b9f2d1eef9041a7eddc1f550eb66717dddde8b23833188290916d04`）后仅重启现有 `todayeat-server`。健康检查 200，启动日志出现上述 WARN 且无 ERROR；容器内 `/local/server.jar` 哈希与构建产物一致，`/local/quota-enforcement.properties` 可见。
- 未改任何数据库记录、未新建或重建容器、未使用微信开发者工具 CLI、未读取或输出密钥。

## 负责人确认步骤

在负责人已打开的 `phone-preview` 窗口完成一次拍照识别 → 确认页 → 生成菜谱：确认页不应再出现个人额度提示，菜谱应正常返回；可连续操作超过原个人上限 20 次验证不再拦截（会继续正常消耗模型调用并记入 `quota_bucket.sent`）。可用只读 SQL 核对新任务与统计：`SELECT kind, model, state, created_at FROM model_task ORDER BY created_at DESC LIMIT 5;` 与 `SELECT bucket_day, scope, limit_count, reserved, sent FROM quota_bucket WHERE bucket_day='2026-12-30' ORDER BY scope;`。
