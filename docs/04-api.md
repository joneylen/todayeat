# 今天吃啥 接口文档

> 版本：v0.2\
> 状态：评审中\
> 最后更新：2026-12-25\
> 关联文档：[SDD](./00-sdd-guide.md)、[产品需求](./01-prd.md)、[技术架构](./02-architecture.md)\
> 评审：Trae 首轮已评审，待关闭复核；Cooper 裁决，Len 定稿。
>
> 数据映射：[数据库设计](./03-database.md)

## 1. 通用约定

HTTPS，环境主机由 10 定义，统一前缀 /api/v1。除上传文件外请求与响应均为 UTF-8 JSON。字段名 lowerCamelCase，ID 为 UUID 字符串，时间为 UTC RFC 3339 字符串，毫秒为非负整数。下文 F、O、R 分别代表真实的流程、操作和结果 UUID；示例仅列成功响应的 data 对象。字段默认必填，标「可选」者可省略。

成功响应为 {"code":"OK","requestId":"…","data":{}}，错误为 {"code":"FLOW_CONFLICT","requestId":"…","message":"当前操作状态已变化","retryable":false}。requestId 由服务端生成用于排障。retryable 仅说明临时故障可恢复，模型调用是否新发由幂等键及操作状态决定。所有接口除登录外均要求 Authorization: Bearer <token>。令牌使用不透明随机值，固定有效期建议 24 小时，服务端仅存摘要。每次请求校验会话和对象归属。会话过期后同账户重新登录再恢复操作。

### 错误码

错误响应在顶层附带可选 operationId。已受理模型操作的 OP_RUNNING、PERSONAL_LIMIT、GLOBAL_LIMIT、阶段 502/504 均必带该字段；鉴权、格式及受理前冲突错误省略。例：{"code":"GENERATION_TIMEOUT","requestId":"…","operationId":"O","message":"生成超时","retryable":true}。06 以稳定 code 映射页面，message 仅用于脱敏兜底，不承载业务参数；网络中断时用原 Idempotency-Key 重送获取同一操作结论。提交新键的 retryOf 引用该 operationId。示例中的短标识仅用于阅读。

| HTTP / code | 对外处理与指标 |
| --- | --- |
| 400 INVALID_INPUT | 类型、清单数量、名称或版本字段无效，调整输入。 |
| 401 LOGIN_CODE_INVALID / SESSION_EXPIRED | 重新取得微信 code 或重新登录。 |
| 503 LOGIN_UNAVAILABLE / SERVICE_UNAVAILABLE | 登录上游暂时不可用或内部服务故障，提示稍后重试。 |
| 404 RESOURCE_UNAVAILABLE | 无记录或非本人资源，统一提示不可用。 |
| 409 FLOW_CONFLICT / KEY_CONFLICT / OP_RUNNING | 版本或状态已变化、幂等键输入不一致、原操作尚在处理。最后一种可用原键重送。 |
| 410 IMAGE_EXPIRED / RESULT_EXPIRED | 重拍或重选创建新流程，或保留当前显示并提示重新生成。 |
| 413 IMAGE_TOO_LARGE / 415 IMAGE_UNSUPPORTED | 体积或像素超限／格式或解码失败，重新选图。 |
| 503 UPLOAD_FAILED / SAVE_FAILED | 保留原流程或结果，原键重试。 |
| 429 PERSONAL_LIMIT / GLOBAL_LIMIT | 用户主动调用被拦，按流程和类别去重进入超限率，同时耗尽优先个人。 |
| 502 RECOGNITION_FAILED / GENERATION_FAILED | 对应阶段失败。模型故障、校验失败、内部重试被配额拦截均在服务端记录原因，后一种不计超限率。 |
| 504 RECOGNITION_TIMEOUT / GENERATION_TIMEOUT | 关闭本次预算，已发送调用照计。保留原图重试入口或清单；换一道超时保留当前菜谱。 |

以下各接口共用 INVALID_INPUT、SERVICE_UNAVAILABLE；需鉴权的接口另共用 SESSION_EXPIRED、RESOURCE_UNAVAILABLE。禁止向前端返回 openid、供应商原文、对象地址、内部堆栈或秘密。计次只发生于实际发送模型请求；单次用户请求最多两次。额度查询未单设接口，用户按本次请求的实际判定得到超限原因。

## 2. 接口清单

| 编号 | 方法与路径 | 作用 | REQ | TBL |
| --- | --- | --- | --- | --- |
| API-001 | POST /sessions | 微信登录 | REQ-001 | TBL-001、TBL-002 |
| API-002 | PUT /flows/{F}/image | 上传原图 | REQ-002 | TBL-003、TBL-004 |
| API-003 | POST /flows/{F}/recognitions | 同步识别 | REQ-003、REQ-006 | TBL-003 至 TBL-007、TBL-010 |
| API-004 | POST /flows/{F}/recipes | 首次生成及主动重试 | REQ-003、REQ-004、REQ-006 | TBL-003、TBL-005 至 TBL-008、TBL-010 至 TBL-013 |
| API-005 | POST /flows/{F}/replacements | 换一道 | REQ-004、REQ-006 | 同 API-004 |
| API-006 | PUT /flows/{F}/operations/{O}/decision | 确认菜谱交付或取消识别／菜谱操作 | REQ-003、REQ-004 | TBL-003、TBL-005、TBL-008 |
| API-007 | PUT /saved-recipes/{R} | 手动保存 | REQ-005 | TBL-003、TBL-008、TBL-009、TBL-010 |
| API-008 | PUT /flows/{F}/events/{kind} | 上传开始、清单或菜谱实际展示 | REQ-002 至 REQ-004 | TBL-003、TBL-005、TBL-008、TBL-010 |

## 3. 接口详情

**API-001 登录。** 请求 {"code":"微信临时凭证"}。后端调用 code2session 并按应用与用户标识唯一映射账户。200 示例 {"token":"不透明会话令牌","expiresAt":"2026-12-26T00:00:00Z"}。登录可签发独立会话，丢包后重新获取 code，沿用同一账户。失败停留入口，重试成功进入图片选择。专用错误 LOGIN_CODE_INVALID、LOGIN_UNAVAILABLE。

**API-002 上传。** 路径 F 为本次选图生成的 UUID，先用 API-008 登记 UPLOAD_START。multipart/form-data 仅含 file 二进制。建议单图 JPEG 或 PNG，最多 8 MiB、1600 万像素，有界解码确认真实格式并去元数据。建议值待真机实测与 Len 确认。200 示例 {"flowId":"F","version":0,"expiresAt":"2027-01-01T00:00:00Z"}。先检查 F 已由 API-008 建立且属于本账户，否则返回 RESOURCE_UNAVAILABLE；CLOSED 返回 FLOW_CONFLICT；已有图片过期返回 IMAGE_EXPIRED；其余情况下同文件内容复用成功结果，不同内容返回 KEY_CONFLICT。并发胜者登记对象，失败写入的孤立对象由清理任务处理。到期后原图禁读，重拍／重选换 F。专用错误 IMAGE_TOO_LARGE、IMAGE_UNSUPPORTED、UPLOAD_FAILED、IMAGE_EXPIRED、KEY_CONFLICT、FLOW_CONFLICT。

**API-003 至 API-005 共用同步调用契约。** Idempotency-Key 为客户端本次操作的 UUID，绑定账户、F、操作类型及规范化输入。服务端另返 operationId。通信重送复用原键，进行中返回 OP_RUNNING，终态复用成功或原失败，已过交付期限的候选返回对应超时。键冲突返回 KEY_CONFLICT。用户明确重试、换一道才用新键，每次仍走配额判定。流程只允许一个占用当前版本的菜谱操作。个人／全局超限、操作冲突、幂等冲突适用于这三个接口。

- 服务端记录识别的 receivedAt 和 responseAt，差值向上取整为毫秒。首次生成处理上限为 max(0, 30000 − 最近有效识别服务端耗时 − 安全余量)。识别、主动重试生成、换一道的上限为 30000 毫秒减安全余量。每段以服务端收件时刻起算。共用可选请求字段 clientElapsedMs 仅为校验参考。响应 budgetRemainingMs 表示响应发出时服务端剩余时长，不能在客户端据此延长本地截止。
- 客户端从上传后发起识别到清单可编辑、从点击生成到菜谱可见分别使用单调时钟计时。首次两段合计最多 30 秒，用户编辑耗时排除。内部重试、确认交付及渲染均须留在可见预算内。客户端截止后丢弃迟到结果，并以原操作提交取消。断线恢复只接受仍有效且在本地预算内的响应。

**API-003 识别。** 路径 F，请求 {}。成功 200 示例 {"operationId":"O","version":0,"items":["鸡蛋"],"budgetRemainingMs":21000}。items 为候选字符串数组，空数组仍可手动补录。当前识别结果可编辑时报告 LIST_SHOWN。version 取自 003.version，新流程为 0，识别不改变版本，只有成功交付菜谱才递增。识别超时、最终失败或图片过期分别返回 RECOGNITION_TIMEOUT、RECOGNITION_FAILED、IMAGE_EXPIRED。未过期原图可在同 F 用新键重新识别并从零计时。

**API-004 生成。** 请求 {"recognitionId":"O","items":["鸡蛋"],"version":0}，主动重试用新 Idempotency-Key 并另给可选 retryOf（前次失败或超时的生成操作 ID）。服务端检查最近有效识别、清单及版本；retryOf 必须对应本账户流程、同清单且已终结。recognitionId 须等于未关闭流程的 last_recognition_id，对应 DELIVERED 识别且 payload 仍在建议的 30 分钟窗口内；同 F 重新识别成功替换旧 ID。ID 格式错误返回 INVALID_INPUT，非本人引用返回 RESOURCE_UNAVAILABLE，本流程已过期或失效返回 FLOW_CONFLICT，提示重新识别。retryOf 写入 005.retry_of，比对前次同识别、同清单摘要；引用失效或非可重试终态返回 FLOW_CONFLICT。主动重试独立从 30 秒起算，重新判定两类额度。version 使用最近一次 API-003 或 API-006 返回的当前版本。识别结果为空但成功展示时仍可补录。输入去首尾空白、去重，保留 1–20 项，02 §4.2 的每项 20 字在接口层按 Unicode 码点计（组合序列逐码点计，09 验证 20/21 边界），拒绝空项和纯符号。服务端剩余预算小于等于零时，受理操作随即置 TIMEOUT 并返回 504 GENERATION_TIMEOUT 和 operationId，模型零调用、零计次。识别本身达到截止点则返回 RECOGNITION_TIMEOUT；已成功识别但首次生成预算耗尽，仍可用 retryOf 单独重试。生成失败／超时保留最终清单，错误 GENERATION_FAILED、GENERATION_TIMEOUT。

API-004 和 API-005 的成功响应均为候选结果，例如：

```json
{"operationId":"O","resultId":"R","baseVersion":0,"finalItems":["鸡蛋"],"expiresAt":"2026-12-25T00:30:00Z","budgetRemainingMs":8000,"recipe":{"name":"水煮蛋","ingredients":[{"key":"egg","name":"鸡蛋","role":"MAIN","amount":"1 个","bring":false},{"key":"water","name":"清水","role":"SEASONING","amount":"500 毫升","bring":true}],"steps":[{"text":"将鸡蛋放入清水中煮熟。","ingredientKeys":["egg","water"]}]}}
```

resultId 为服务端分配的不透明 UUID，经 HTTPS 在 JSON 和带鉴权的资源路径传递，独立于操作标识。finalItems 为最终确认清单快照，recipe.ingredients 为实际菜谱配料。候选 ACCEPT 必须在 005.deadline 前完成条件切换；达到截止即超时，未交付候选不可保存。expiresAt（建议自签发起 30 分钟）只限制已交付 CURRENT 结果的首次保存，不延长 ACCEPT 窗口。baseVersion 为候选所基于的版本。ingredients 每项 key 在菜谱内唯一，amount 必填，bring 只对最终清单外的白名单调味料为真。steps 非空，数组顺序即操作顺序。服务端按 02 §4.2 检查正文和引用后才签发结果。

**API-005 换一道。** 请求 {"resultId":"R","version":1}。version 必须等于 003.version，新操作受理后以 active_op_id 占用该版本，RUNNING 和 CANDIDATE 阶段均保持占用。同键 RUNNING 返回 OP_RUNNING，同键 CANDIDATE 在期限内重放候选；不同键竞争返回 FLOW_CONFLICT。终态事务按原操作 ID 释放占用。baseVersion 即受理时的 version。服务端从当前有效结果取同一份最终清单，拒绝客户端置换清单。成功结构同 API-004，resultId 为新值；API-006 确认成功前保留旧版本。失败／超时保留当前菜谱。专用错误 RESULT_EXPIRED、FLOW_CONFLICT、GENERATION_FAILED、GENERATION_TIMEOUT。

**API-006 操作确认与取消。** 路径 F、O，请求 {"action":"ACCEPT","resultId":"R","baseVersion":0}。取消为 {"action":"CANCEL"}。ACCEPT 在锁定流程后验证归属、候选、服务端截止和版本，原子切换至当前结果。200 示例 {"state":"DELIVERED","version":1,"resultId":"R"}。CANCEL 同时适用于识别与菜谱操作。服务端主动到期转 TIMEOUT，与取消使用同一条件更新。成功示例 {"state":"CANCELLED"}。同操作相同行为重放原结论，已交付后收到取消返回已交付状态，禁止撤销已提交的保存。确认响应丢失可同键重读，截止后客户端丢弃迟到显示并保留上次页面；下次操作据交付状态重新同步版本。成功交付只有在客户端实际渲染后才通过 API-008 计展示。专用错误 RESULT_EXPIRED、FLOW_CONFLICT、GENERATION_TIMEOUT。

**API-007 保存。** 路径 R 即结果凭据，请求 {}。当前会话解析出的账户 user_id 与 R 构成保存幂等键，对应 009 主键 (user_id,result_id)。已存记录先返回成功，否则从可信待保存结果校验归属、当前版本和有效期，服务端将 008.recipe 与 008.final_items 复制至 009 对应字段，并发切换按 03 §5 串行。200 示例 {"resultId":"R","saved":true}。写入失败原页可重试，已写成功但响应丢失用同 R 重送，即使凭据随后到期也返回成功。专用错误 SAVE_FAILED、RESULT_EXPIRED、FLOW_CONFLICT。配额耗尽仍可保存。

**API-008 流程事件。** kind 限 UPLOAD_START、LIST_SHOWN、RECIPE_SHOWN。上传开始请求 {} 或 {"previousFlowId":"旧流程 UUID"}，按本账户 F 创建或复用流程，重拍／重选另开 F 并结束旧流程。后两类需 operationId，菜谱展示还需 resultId。展示时发送，断网时保留原操作标识幂等补报，校验来源操作已成功交付或识别完成。幂等键为账户所拥有的 F 与 kind，按流程每类首个有效事件计数。成功示例 {"recorded":true}，重复有效事件同样返回成功。专用错误 FLOW_CONFLICT、KEY_CONFLICT。其余产品事件由服务端随事务记录。

### 操作决策与分类对照

| 当前状态 | CANCEL（仅 action） | ACCEPT（仅菜谱，携带候选 R 与 baseVersion） |
| --- | --- | --- |
| RUNNING | 截止前转 CANCELLED，已达截止转 TIMEOUT | 尚无候选，FLOW_CONFLICT |
| CANDIDATE | 截止前取消，否则 TIMEOUT，释放占用并使候选失效 | 校验当前占用、版本及截止，成功原子切换；达到截止返回 GENERATION_TIMEOUT |
| DELIVERED | 返回原终态 | 同一已提交决策返回原交付回执，即使截止已过也不再次交付或覆盖当前版本 |
| FAILED / TIMEOUT / CANCELLED | 200 返回原 state，重复调用不再变更 | TIMEOUT 返回 GENERATION_TIMEOUT，其他终态 FLOW_CONFLICT |

识别操作仅接受 CANCEL，识别 TIMEOUT 后取消读取原终态，API-003 原调用及重放仍返回 RECOGNITION_TIMEOUT。识别的 DELIVERED 回执只返回 state 与 operationId，无菜谱字段。ACCEPT 的 R、baseVersion 与原候选或已提交决策不同返回 KEY_CONFLICT，缺字段、识别传 ACCEPT、CANCEL 携带候选字段返回 INVALID_INPUT。每次决策只在原操作上生效，迟到确认回执不得作为新展示。

API-008 的三类客户端事件统一由服务端赋 reason 为空串，落库键为 (flow_id,event_kind,reason)，拒绝客户端传入 reason。previousFlowId 必须与 F 不同，引用不存在或跨账户均返回 RESOURCE_UNAVAILABLE。验证后再事务性建新流程及关旧流程；重复关闭本账户已关闭流程为幂等成功。已存在的 F 重报 UPLOAD_START 只复用首个事件，不得据重报关闭另一条流程。

| 005/006 分类 | 公开错误 | 010.event_kind / reason |
| --- | --- | --- |
| QUOTA，USER_CALL，scope=USER/GLOBAL | 429 PERSONAL_LIMIT / GLOBAL_LIMIT | BLOCKED / USER 或 GLOBAL |
| QUOTA，INTERNAL_RETRY | 502 RECOGNITION_FAILED / GENERATION_FAILED | 对应阶段失败 / QUOTA |
| MODEL、NETWORK、VALIDATION、STORAGE | 对应阶段 502 | 对应阶段失败 / 同名 failure_category |
| TIMEOUT | 对应阶段 504 | 对应阶段失败 / TIMEOUT |
| CANCELLED | 决策接口返回已取消 | 不写失败或超限事件 |

### 待确认事项

| 影响 | 建议默认值 | 负责人 | 最晚节点 |
| --- | --- | --- | --- |
| 鉴权和结果恢复期限 | 固定会话 24 小时，结果 30 分钟 | Len | 04 定稿前与 03 对齐 |
| 上传兼容、解码资源 | JPEG／PNG，8 MiB、1600 万像素 | Len | 04 定稿前真机实测确认 |
| 端到端预算及确认丢包 | 安全余量先以 1500 毫秒试测，覆盖传输、确认及渲染，按实测调整 | Len | 04 定稿前定值，09 验收 |
