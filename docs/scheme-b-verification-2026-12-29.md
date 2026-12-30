# 方案 B 业务接入验收记录（2026-12-29）

负责人已授权把此前验证通过的小程序成长计划模型按方案 B 接入业务代码。本记录区分模拟测试、本地工具核对、开发者工具 CLI、开发者工具模拟器和真机结果。没有把本地签名结果写成真实模型识别，也没有用固定食材或固定菜谱代替验收。

## 1. 结论

| 项 | 结果 |
| --- | --- |
| 业务入口固定返回鸡蛋/番茄 | 已去掉。`cloudbase-task` 模式下，同一识别入口对两张不同样图返回 `TASK`，不再返回 `items`。 |
| 两张样图输入不同 | 已证明。当前样图原文件摘要分别是 IMG-01 `ebce1caae9af2fa0191a04d6ddc2d8a9988389bd6a38cfc2e40238b13f206c9d`，IMG-02 `3545dc483efe598440b164abe39e476c90e62565e6ecdeec8940a0fd6e32f82e`。识别票绑定上传原图 SHA-256。 |
| 真实模型识别内容不同 | 开发者工具模拟器已完成。鸡蛋样图返回 `["鸡蛋"]`，番茄样图返回 `["番茄"]`。模型标识 `hy4-flash`。 |
| 确认食材后的真实菜谱和换一道 | 开发者工具模拟器已完成。确认鸡蛋后生成「水煮蛋」，换一道得到「干煎鸡蛋」。 |
| 签名拒绝、超时、重复提交 | 本地工具已核对。坏签名 `400 INVALID_INPUT`；超时后核对为 `TIMEOUT`，再提交 `504 RECOGNITION_TIMEOUT`；重复提交不增加当日 `sent`。 |
| 业务预览码 | 已有 `docs/phone-preview-qr-2026-12-29-scheme-b.jpg`。本轮只改了服务端识别摘要，小程序产物未变，因此没有重发二维码。真机扫码未做。 |
| 普通构建 | `apps/miniapp/miniprogram/services/environment.js` 仍为空 `apiBase`、空本地登录码、`cloudbaseBusinessEnabled=false`。 |

开发者工具模拟器结果不能写成真机通过。真机扫码、大图 CDN 路径仍未实测。

## 2. 方案 B 落地

- 保留 Java Spring Boot、`ModelClient` 和原业务入口。后端继续负责会话、照片/流程、配额、幂等、结果校验、保存和统计。
- `todayeat.model.mode=cloudbase-task` 时，识别/生成/换一道先返回限时单用途任务票。票绑定 `taskId`、`operationId`、`attemptId`、操作类型、模型、输入摘要、截止时间和 AppID `wx3d07daa33a436854`。
- 业务模型固定 `hy4-flash`。DeepSeek 仍只用于评估对照，不随每个业务请求再耗一份配额。
- 小程序在原交互里用 `wx.cloud.callFunction` 调用非公开云函数 `todayeatModel`。客户端不能指定模型、提示词或消息。
- 云函数用当前入口的微信用户身份调用 CloudBase：`main` 内 `createNewInstance({ env: DYNAMIC_CURRENT_ENV, user: { event, context } })`，SDK 为 `wx-server-sdk` `4.0.3-beta.2`。校验票、AppID/OpenID 和输入摘要后签名结果。Java 再独立验签、核对任务和输入，并拒绝伪造结果。
- 签名密钥只放在 `deploy/.local-session/model-task.secret` 和云函数环境变量 `TODAYEAT_MODEL_TASK_SECRET` 中，不写入小程序、仓库或日志。控制台该键存在且已遮罩；本记录不回读、不展示密钥值。
- 原库 `todayeat` 已就地应用 `005-model-task`。没有新建数据库、MySQL 实例或数据库容器。
- 云函数不访问本机局域网，也没有公开后端或云函数 HTTP 代理。Spring Boot 和 CLI 都没有代用成长计划额度。
- 识别任务摘要绑定上传原图像素字节的 SHA-256，与小程序随后读出并交给云函数的同一文件一致。服务端去元数据后的存储字节只用于保存。

识别提示词沿用已验证评估提示词。菜谱提示词保留原调味白名单和只输出 JSON 的约束，但步骤改为现有业务 `method` 结构，以便 `RecipeValidator` 校验。

## 3. 分类证据

### 模拟

- `npm run test:miniapp`：24 通过。其中业务任务用例模拟 `wx.cloud.callFunction`，并断言请求不含模型字段。
- 云函数 `task.test.cjs`：4 通过。覆盖票篡改、过期、非 `hy4-flash`、结果签名和规范化摘要。
- 服务端 `-DskipITs test`：8 通过。未对原库运行会清空业务表的集成测试。

### 本地工具

样图是非个人评估图：

- IMG-01 `apps/miniapp/eval-fixtures/photos/img-01-eggs.jpg`，画面为锅中煎蛋，标签鸡蛋。
- IMG-02 `apps/miniapp/eval-fixtures/photos/img-02-tomato.jpg`，画面为番茄，标签番茄。

回环 API `http://127.0.0.1:18080/api/v1`，本地会话 `local-approved`：

- 两张图识别都返回 `200`、`state=TASK`、`model=hy4-flash`，响应不含 `items`。
- 坏签名提交返回 `400 INVALID_INPUT`。
- 同一 `Idempotency-Key` 重放返回同一 `taskId`。
- 修复空 `failure` 被误判为非法输入后，本地按服务端同一规范签名的成功结果可被 Java 接受。这只证明验签和业务落库，不证明模型看见了图。
- 本地签名识别后，确认清单可签发 `GENERATE` 任务；本地签名菜谱确认后可签发 `REPLACE` 任务。菜谱名分别是本地构造的「家常菜」和「另一道家常菜」。
- 已完成结果再次提交，当日用户/全局 `sent` 不变。
- 另一张图任务等到截止后，API-009 返回 `TIMEOUT`；再提交模型结果和同键重放都返回 `504 RECOGNITION_TIMEOUT`，`sent` 保持 33。
- 局域网代理未授权访问 `model-result` 返回 `401 SESSION_EXPIRED`。

### 开发者工具 / CLI

- 已登录 CLI 使用 AppID `wx3d07daa33a436854`，`islogin` 为 `{"login":true}`。环境列表只有 `todayeat-dev-d8goa4p68ec12693a`，函数列表只有 `todayeatModel`。
- 成功跑通后再次查询：`todayeatModel` 状态 `Active`，超时 `60`，运行时 `Nodejs16.13`。运行环境不能原地修改，因此没有删除或重建该函数。
- 为兼容 Node.js 16，部署包固定 `sax` `1.8.1`，并上传本地 `node_modules`，没有使用会忽略 overrides 的云端远程安装。
- CloudBase 控制台已登录 `todayeat-dev` 个人版。CloudBase CLI 仍无有效登录身份；没有启动交互式 `tcb login`，也没有索取 AppSecret 或 API Key。
- 集合 `todayeat_model_task` 位于已开通环境的自带文档库实例 `tnt-0jathfsrg`。权限为 `无权限[ADMINONLY]`，客户端不可读写。截图见 `docs/scheme-b-collection-permission-2026-12-29.png`。
- 业务预览包 `apps/miniapp/target/phone-preview`：`apiBase=http://192.168.1.2:18081/api/v1`，`cloudbaseBusinessEnabled=true`，函数名 `todayeatModel`，环境 `todayeat-dev-d8goa4p68ec12693a`。
- 已有二维码 `docs/phone-preview-qr-2026-12-29-scheme-b.jpg`。本轮没有重发。

### 开发者工具模拟器

路径是业务上传入口，身份是已登录开发者工具中的真实小程序身份，调用 `wx.cloud.callFunction` 进入 `todayeatModel`。这是模拟器自动化，不是手机扫码。

第一次两张样图识别都在数秒内失败，页面提示「识别失败，可用原图重试。」库内两次 `RECOGNIZE` 为 `FAILED` / `VALIDATION`，任务摘要仍是去元数据后的存储字节 `64c2df99...` 和 `60e0238f...`。云函数日志时长 180 ms 和 110 ms，集合有写入，但没有 `hy4-flash` 调用。原因是识别票绑定了存储重编码字节，而小程序读出并发送的是上传原文件。随后把识别摘要改为 `image_object.file_hash`，原位替换本地会话 JAR，并保留回滚副本 `deploy/.local-session/server.jar.pre-original-digest`。

修复后再次从业务上传入口跑通：

| 步骤 | 客户端耗时 | 服务端耗时 | 结果 | 模型 |
| --- | --- | --- | --- | --- |
| IMG-01 识别 | 7914 ms | 7511 ms | `["鸡蛋"]`，确认页 | `hy4-flash` |
| 生成 | 12907 ms | 12618 ms | 菜谱「水煮蛋」，食材 `["鸡蛋"]` | `hy4-flash` |
| 换一道 | 11188 ms | 10788 ms | 菜谱「干煎鸡蛋」，食材 `["鸡蛋"]` | `hy4-flash` |
| IMG-02 识别 | 11913 ms | 4445 ms | `["番茄"]`，确认页 | `hy4-flash` |

四次客户端和函数耗时都低于 30 秒。Java 接受签名结果，校验为 `PASS`，操作为 `DELIVERED` / `SUCCESS`，任务为 `COMPLETED`。成功识别任务摘要与对应 `file_hash` 一致。

云函数日志中这四次调用状态 200，并出现 `hy4-flash` HTTP 200：

- 17:20:38 请求 `8db881ef-6e5a-4e78-a4d2-55566b5e3b61`，函数 2556 ms，鸡蛋识别
- 17:20:42 请求 `82183ced-8478-459a-8d6b-87c8730a01fc`，函数 11405 ms，生成
- 17:20:55 请求 `cb96a3f3-5458-487c-b303-be9ba2a310e6`，函数 9144 ms，换一道
- 17:21:18 请求 `36d974cf-c946-4e45-86fe-e55a876d5c92`，函数 2859 ms，番茄识别

集合文档列表现有 6 条，状态都是 `DONE`。其中成功四条的 `_id` 与任务 ID 一致：鸡蛋识别 `0edeb08d-226f-453c-8706-e26a82e1d4c7`，生成 `5a601a6a-2b6c-4c52-9278-875afce5c848`，换一道 `5f092d2a-9503-41b3-a934-d9a218756eb2`，番茄识别 `6bee12a7-dc66-4ac1-959a-815129da3429`。成功识别文档的 `inputDigest` 分别是原图摘要 `ebce1caa...` 和 `3545dc48...`。

当日配额在成功跑通后为用户 `39/40`、全局 `39/240`，`reserved=0`，`UNKNOWN` 尝试数为 0。本轮开始前 `sent` 为 33；摘要不一致的两次失败识别计为已发送，成功四次再计 4 次。用户桶还剩 1 次，本轮没有再发起真实模型调用。

成长计划赠送额度：

- 成功跑通前，`查看用量` 显示 Token 总配额 `1,000,000,000`，已使用 `0`，剩余 `1,000,000,000`，剩余 `100%`，已过期 `0`，趋势「暂无数据」。生图已使用 `0`，剩余 `100,000`。截图 `docs/scheme-b-gift-usage-before-2026-12-29.png`。
- 成功跑通后，Token 已使用 `15,955`，剩余 `999,984,045`，剩余仍显示 `100%`，已过期 `0`。趋势图在 `2026-12-29` 出现用量。生图仍为已使用 `0`，剩余 `100,000`。截图 `docs/scheme-b-gift-usage-after-2026-12-29.png`。

### 真机

未扫码，未在手机上跑识别、确认、出菜或换一道。现有业务码仍是 `docs/phone-preview-qr-2026-12-29-scheme-b.jpg`。本轮没有把未在真机上实测的新码交给负责人反复扫描。

## 4. 仍待完成

1. 真机扫码验证识别、确认、生成和换一道。需要手机扫描现有业务码，并确认手机能访问 `192.168.1.2:18081`。
2. 样图小于内联上限，识别走了 base64。更大照片依赖 `wx.cloud.CDN` 和云函数只下载允许的 CloudBase HTTPS 主机；这条大图路径尚未实测。云函数仍然不能拉取本机局域网图片。
3. 用户当日配额为 `39/40`。继续真机或补测前，需要确认是否还允许新的真实模型调用。
4. `CookingService.complete()` 在流程关闭后的 `CANCELLED` 或模型超时 `TIMEOUT` 路径仍未调用任务放弃。本次成功跑通没有留下 `UNKNOWN`。决策取消和过期核对已经会放弃任务。

## 5. 本轮未做

- 未开启按量付费，未购买资源，未正式上线。
- 未提交，未推送。
- 未从 Spring Boot 或 CLI 调用成长计划模型。
- 未接受腾讯云用户协议弹窗，未打开 API Key，未展示或复制云函数环境变量值。
