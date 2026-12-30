# 真机预览个人额度临时加次 2026-12-29

负责人扫码后看到「个人额度用完」。本次只核对本地账本和错误分类，并给当前获准的 phone-preview 测试账号临时多留 5 次。未调用真实模型，未改二维码，未改登录码。

## 根因

- 业务日 2026-12-29，Asia/Shanghai。
- 获准测试账号当日 USER 桶原为 `limit_count=40`、`reserved=0`、`sent=40`。
- GLOBAL 桶为 `limit_count=240`、`reserved=0`、`sent=40`。
- `UNKNOWN` 尝试为 0，不是并发冻结。
- 2026-12-29 09:39:17 UTC 的识别已 `SENT`，失败分类 `VALIDATION`，计入第 40 次。
- 2026-12-29 09:39:25 UTC 的下一次识别为 `BLOCKED`，`failure_category=QUOTA`，`blocked_scope=USER`，`blocked_by=USER_CALL`。
- 接口错误码为 `PERSONAL_LIMIT`，HTTP 429，文案「今日个人额度已用完」。小程序展示「今日个人额度已用完，到下一自然日可重试。」
- 这是本地个人业务配额用尽。全局上限未满。此前云开发赠送 Token 用量远低于赠送额度，本次未扩大云端额度，也未开启按量付费。

`quota_policy` 当前行仍是个人 20、全局 200。当日已冻结桶仍按桶内 `limit_count` 核算：该测试账号原为 40，全局为 240。本次没有改策略行，也没有改正式默认值。

## 临时配置

仓库没有按测试身份生效的现成开关。新增默认关闭的本地覆盖：

- 配置路径仅 local-session 默认指向 `/local/quota-override.txt`，对应忽略目录 `deploy/.local-session/quota-override.txt`。
- 文件缺省、`enabled` 不是 `true`、日期不是当日、账号不在服务端批准名单、或 `extra` 不在 1 到 5 时，不提高任何上限。
- 账号取自服务端会话对应的内部账户，并再次核对准入名单。不接受客户端自报身份。
- 仅当该账号当日 USER 桶仍是基线 40，或已经是 45 时，把该桶上限调到 45。已用 `sent` 和 `reserved` 保持不变。
- 其他账号、全局桶、幂等和 30 秒预算保持原样。

应用后只读计数：

| 范围 | 上限 | 预扣 | 已用 | 剩余 |
| --- | --- | --- | --- | --- |
| 获准测试账号 USER | 45 | 0 | 40 | 5 |
| GLOBAL | 240 | 0 | 40 | 200 |

当日 USER 桶仍只有这一户。`UNKNOWN` 仍为 0。后端 `http://127.0.0.1:18080/actuator/health` 为 UP。局域网代理仍监听 `192.168.1.2:18081`，`POST /api/v1/sessions` 使用 `local-phone-preview` 返回 200。现有二维码 `docs/phone-preview-qr-2026-12-29-172843.jpg` 未重发。

本地单元测试 `LocalUserQuotaOverrideTest` 3 项通过。未跑会清库的集成测试，也未再消耗模型调用。

## 恢复

- 最长有效到 2026-12-29 当日结束。2026-12-30 00:00 Asia/Shanghai 起，覆盖文件日期不再匹配，新业务日按当时 `quota_policy` 建新桶。
- 若需提前收回：把 `deploy/.local-session/quota-override.txt` 的 `enabled` 改为 `false`，并在 `sent + reserved <= 40` 时把该测试账号当日 USER 桶 `limit_count` 改回 40。不要改 `sent`，不要删配额记录。
- 回滚 JAR 保留在 `deploy/.local-session/server.jar.pre-quota-override`。

## 可重试

负责人现在可以继续扫现有二维码。该账号本地剩余 5 次，足够拍照识别、生成、换一道和一次失败重试。上一次真机识别在额度用尽前已因 `VALIDATION` 失败，重试仍可能遇到同一图片校验问题；那不是这次额度拦截的原因。
