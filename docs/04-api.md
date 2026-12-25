# 今天吃啥 接口文档

> 版本：v1.1\
> 状态：已定稿\
> 最后更新：2026-12-25\
> 关联文档：[SDD](./00-sdd-guide.md)、[产品需求](./01-prd.md)、[技术架构](./02-architecture.md)\
> 评审：Trae 首轮评审及复核完成（35 条全部关闭），Cooper 终审通过，Len 于 2026-12-25 确认定稿。 整合评审按 Cooper 裁决修订，Trae 复核已关闭（INT-001 至 INT-012）。
>
> 数据映射：[数据库设计](./03-database.md)

## 1. 通用约定

HTTPS，环境主机由 10 定义，统一前缀 /api/v1。除上传文件外请求与响应均为 UTF-8 JSON。字段名 lowerCamelCase，ID 为 UUID 字符串，时间为 UTC RFC 3339 字符串，毫秒为非负整数。下文 F、O、R 分别代表真实的流程、操作和结果 UUID；示例仅列成功响应的 data 对象。字段默认必填，标「可选」者可省略。

成功响应为 {"code":"OK","requestId":"…","data":{}}，错误为 {"code":"FLOW_CONFLICT","requestId":"…","message":"当前操作状态已变化","retryable":false}。requestId 由服务端生成用于排障。retryable 仅说明临时故障可恢复，模型调用是否新发由幂等键及操作状态决定。所有接口除登录外均要求 Authorization: Bearer <token>。令牌使用不透明随机值，固定有效期为 24 小时，服务端仅存摘要。每次请求校验会话和对象归属。会话过期后同账户重新登录再恢复操作。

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

**API-002 上传。** 路径 F 为本次选图生成的 UUID，先用 API-008 登记 UPLOAD_START。multipart/form-data 仅含 file 二进制。单图接受 JPEG 或 PNG，最多 8 MiB、1600 万像素，有界解码确认真实格式并去元数据。上传限制按 §3 末尾的真机验证任务检查。200 示例 {"flowId":"F","version":0,"expiresAt":"2027-01-01T00:00:00Z"}。先检查 F 已由 API-008 建立且属于本账户，否则返回 RESOURCE_UNAVAILABLE；CLOSED 返回 FLOW_CONFLICT；已有图片过期返回 IMAGE_EXPIRED；其余情况下同文件内容复用成功结果，不同内容返回 KEY_CONFLICT。并发胜者登记对象，失败写入的孤立对象由清理任务处理。到期后原图禁读，重拍／重选换 F。专用错误 IMAGE_TOO_LARGE、IMAGE_UNSUPPORTED、UPLOAD_FAILED、IMAGE_EXPIRED、KEY_CONFLICT、FLOW_CONFLICT。

**API-003 至 API-005 共用同步调用契约。** Idempotency-Key 为客户端本次操作的 UUID，绑定账户、F、操作类型及规范化输入。服务端另返 operationId。通信重送复用原键，进行中返回 OP_RUNNING，终态复用成功或原失败，已过交付期限的候选返回对应超时。键冲突返回 KEY_CONFLICT。用户明确重试、换一道才用新键，每次仍走配额判定。流程只允许一个占用当前版本的菜谱操作。个人／全局超限、操作冲突、幂等冲突适用于这三个接口。

- 服务端记录识别的 receivedAt 和 responseAt，差值向上取整为毫秒。首次生成处理上限为 max(0, 30000 − 最近有效识别服务端耗时 − 安全余量)。识别、主动重试生成、换一道的上限为 30000 毫秒减安全余量。每段以服务端收件时刻起算。共用可选请求字段 clientElapsedMs 仅为校验参考。响应 budgetRemainingMs 表示响应发出时服务端剩余时长，不能在客户端据此延长本地截止。
- 客户端从上传后发起识别到清单可编辑、从点击生成到菜谱可见分别使用单调时钟计时。首次两段合计最多 30 秒，用户编辑耗时排除。内部重试、确认交付及渲染均须留在可见预算内。客户端截止后丢弃迟到结果，并以原操作提交取消。原操作在预算内才接受实时响应。确认已经提交而实时响应迟到时，按下述重同步契约恢复服务端当前版本。

**API-003 识别。** 路径 F，请求 {}。成功 200 示例 {"operationId":"O","version":0,"items":["鸡蛋"],"budgetRemainingMs":21000}。items 为候选字符串数组，空数组仍可手动补录。当前识别结果可编辑时报告 LIST_SHOWN。version 取自 003.version，新流程为 0，识别不改变版本，只有成功交付菜谱才递增。识别超时、最终失败或图片过期分别返回 RECOGNITION_TIMEOUT、RECOGNITION_FAILED、IMAGE_EXPIRED。未过期原图可在同 F 用新键重新识别并从零计时。

**API-004 生成。** 请求 {"recognitionId":"O","items":["鸡蛋"],"version":0}，主动重试用新 Idempotency-Key 并另给可选 retryOf（前次失败或超时的生成操作 ID）。服务端检查最近有效识别、清单及版本；retryOf 必须对应本账户流程、同清单且已终结。recognitionId 须等于未关闭流程的 last_recognition_id，对应 DELIVERED 识别且 payload 仍在 30 分钟窗口内；同 F 重新识别成功替换旧 ID。ID 格式错误返回 INVALID_INPUT，非本人引用返回 RESOURCE_UNAVAILABLE，本流程已过期或失效返回 FLOW_CONFLICT，提示重新识别。retryOf 写入 005.retry_of，比对前次同识别、同清单摘要；引用失效或非可重试终态返回 FLOW_CONFLICT。主动重试独立从 30 秒起算，重新判定两类额度。version 使用最近一次 API-003 或 API-006 返回的当前版本。识别结果为空但成功展示时仍可补录。输入去首尾空白、去重，保留 1–20 项，02 §4.2 的每项 20 字在接口层按 Unicode 码点计（组合序列逐码点计，09 验证 20/21 边界），拒绝空项和纯符号。服务端剩余预算小于等于零时，受理操作随即置 TIMEOUT 并返回 504 GENERATION_TIMEOUT 和 operationId，模型零调用、零计次。识别本身达到截止点则返回 RECOGNITION_TIMEOUT；已成功识别但首次生成预算耗尽，仍可用 retryOf 单独重试。生成失败／超时保留最终清单，错误 GENERATION_FAILED、GENERATION_TIMEOUT。

API-004 和 API-005 的成功响应均为候选结果，例如：

```json
{"operationId":"O","resultId":"R","baseVersion":0,"finalItems":["鸡蛋"],"expiresAt":"2026-12-25T00:30:00Z","budgetRemainingMs":8000,"recipe":{"name":"水煮蛋","ingredients":[{"key":"egg","name":"鸡蛋","role":"MAIN","amount":"1 个","bring":false},{"key":"water","name":"清水","role":"SEASONING","amount":"500 毫升","bring":true}],"steps":[{"text":"将鸡蛋放入清水中煮熟。","ingredientKeys":["egg","water"]}]}}
```

resultId 为服务端分配的不透明 UUID，经 HTTPS 在 JSON 和带鉴权的资源路径传递，独立于操作标识。finalItems 为最终确认清单快照，recipe.ingredients 为实际菜谱配料。候选 ACCEPT 必须在 005.deadline 前完成条件切换；达到截止即超时，未交付候选不可保存。expiresAt（自签发起 30 分钟）只限制已交付 CURRENT 结果的首次保存，不延长 ACCEPT 窗口。baseVersion 为候选所基于的版本。ingredients 每项 key 在菜谱内唯一，amount 必填，bring 只对最终清单外的白名单调味料为真。steps 非空，数组顺序即操作顺序。服务端按 02 §4.2 检查正文和引用后才签发结果。

**API-005 换一道。** 请求 {"resultId":"R","version":1}。version 必须等于 003.version，新操作受理后以 active_op_id 占用该版本，RUNNING 和 CANDIDATE 阶段均保持占用。同键 RUNNING 返回 OP_RUNNING，同键 CANDIDATE 在期限内重放候选；不同键竞争返回 FLOW_CONFLICT。终态事务按原操作 ID 释放占用。baseVersion 即受理时的 version。服务端从当前有效结果取同一份最终清单，拒绝客户端置换清单。成功结构同 API-004，resultId 为新值；API-006 确认成功前保留旧版本。失败／超时保留当前菜谱。专用错误 RESULT_EXPIRED、FLOW_CONFLICT、GENERATION_FAILED、GENERATION_TIMEOUT。

**API-006 操作确认与取消。** 路径 F、O，请求 {"action":"ACCEPT","resultId":"R","baseVersion":0}。取消为 {"action":"CANCEL"}。ACCEPT 在锁定流程后验证归属、候选、服务端截止和版本，原子切换至当前结果。200 示例 {"state":"DELIVERED","version":1,"resultId":"R"}。CANCEL 同时适用于识别与菜谱操作。服务端主动到期转 TIMEOUT，与取消使用同一条件更新。成功示例 {"state":"CANCELLED"}。同操作相同行为重放原结论，已交付后收到取消返回已交付状态，禁止撤销已提交的保存。确认响应丢失可同键重读，截止后客户端丢弃迟到显示并保留上次页面；下次操作前按下述契约重同步并展示服务端当前有效结果。成功交付只有在客户端实际渲染后才通过 API-008 计展示。专用错误 KEY_CONFLICT、FLOW_CONFLICT、GENERATION_TIMEOUT。

**API-007 保存。** 路径 R 即结果凭据，请求 {}。当前会话解析出的账户 user_id 与 R 构成保存幂等键，对应 009 主键 (user_id,result_id)。已存记录先返回成功，否则从可信待保存结果校验归属、当前版本和有效期，服务端将 008.recipe 与 008.final_items 复制至 009 对应字段，并发切换按 03 §5 串行。200 示例 {"resultId":"R","saved":true}。写入失败原页可重试，已写成功但响应丢失用同 R 重送，即使凭据随后到期也返回成功。专用错误 SAVE_FAILED、RESULT_EXPIRED、FLOW_CONFLICT。配额耗尽仍可保存。

**API-008 流程事件。** kind 限 UPLOAD_START、LIST_SHOWN、RECIPE_SHOWN。上传开始请求 {} 或 {"previousFlowId":"旧流程 UUID"}，按本账户 F 创建或复用流程，重拍／重选另开 F 并结束旧流程。后两类需 operationId，菜谱展示还需 resultId。展示时发送，断网时保留原操作标识幂等补报，校验来源操作已成功交付或识别完成。幂等键为账户所拥有的 F 与 kind，按流程每类首个有效事件计数。成功示例 {"recorded":true}，重复有效事件同样返回成功。专用错误 FLOW_CONFLICT、KEY_CONFLICT。其余产品事件按 03 §4 随受理、终态或保存提交记录。主动 API-003 至 005 即使被额度拦截也记 CALL_REQUEST 和对应阶段分母，原键重放与内部重试不新增。API-002 服务端可观测失败记 UPLOAD_FAIL。

### 当前结果重同步

实时确认超时后，客户端在下次换一道或保存之前重放原 API-006 ACCEPT 读取既有结论。已提交的 DELIVERED 返回当时的 R、version，重放本身不改变版本。随后用原键及原输入重送该 O 对应的 API-004／005，服务端仅在 O 已交付、R 仍是当前版本且凭据有效时返回原菜谱、finalItems、operationId、resultId、version、expiresAt，附 deliveryState=DELIVERED，省略 budgetRemainingMs。正常候选响应保持原结构。这一路径不占用新的预算、发送配额或写入保存记录。若 R 已被其他交付替换，返回 FLOW_CONFLICT，并仅向本账户返回当前有效结果的同形重同步数据（错误 data），供显式恢复当前页面。无当前有效结果则按错误表处理，不下发正文。该重送必须通过原键及原输入摘要校验，再读取交付及当前版本。归属由后端依据当前会话对 F／O／R 核验，重登录后同账户可沿用原标识，异账户返回 RESOURCE_UNAVAILABLE。客户端授权裁决前不得显示恢复正文。

同步成功后展示当前有效菜谱，按实际渲染的 O 与 R 报 RECIPE_SHOWN。该事件归实际恢复展示，禁止把原超时改记为预算内成功。此前点击的保存或换一道不得迁移到新版本，待用户重新点击。

### 操作决策与分类对照

| 当前状态 | CANCEL（仅 action） | ACCEPT（仅菜谱，携带候选 R 与 baseVersion） |
| --- | --- | --- |
| RUNNING | 截止前转 CANCELLED，已达截止转 TIMEOUT | 尚无候选，FLOW_CONFLICT |
| CANDIDATE | 截止前取消，否则 TIMEOUT，释放占用并使候选失效 | 校验当前占用、版本及截止，成功原子切换；达到截止返回 GENERATION_TIMEOUT |
| DELIVERED | 返回原终态 | 同一已提交决策返回原交付回执，即使截止已过也不再次交付或覆盖当前版本 |
| FAILED / TIMEOUT / CANCELLED | 200 返回原 state，重复调用不再变更 | TIMEOUT 返回 GENERATION_TIMEOUT，其他终态 FLOW_CONFLICT |

识别操作仅接受 CANCEL，识别 TIMEOUT 后取消读取原终态，API-003 原调用及重放仍返回 RECOGNITION_TIMEOUT。识别的 DELIVERED 回执只返回 state 与 operationId，无菜谱字段。ACCEPT 的 R、baseVersion 与原候选或已提交决策不同返回 KEY_CONFLICT，缺字段、识别传 ACCEPT、CANCEL 携带候选字段返回 INVALID_INPUT。每次决策只在原操作上生效，迟到确认回执不得作为新展示。

### 交付与保存错误优先表

| 路径与判定顺序 | 结果 |
| --- | --- |
| API-006／007 会话、归属及参数 | 会话无效为 SESSION_EXPIRED，非本人或无法定位归属为 RESOURCE_UNAVAILABLE。缺字段或动作不支持为 INVALID_INPUT，原候选或原决策的 R／版本不匹配为 KEY_CONFLICT。 |
| API-006 可重放的已交付决策 | 返回原回执，此分支优先于候选截止、结果过期和版本切换检查。只读历史决定。 |
| API-006 进行中或候选达到 005.deadline，或原状态为 TIMEOUT | 菜谱 ACCEPT 返回 GENERATION_TIMEOUT。CANCEL 返回 TIMEOUT 原状态。期限内无候选、失去占用，或原状态为 FAILED／CANCELLED 时，ACCEPT 返回 FLOW_CONFLICT。 |
| API-007 已有本账户保存快照 | 直接成功，不再检查结果状态或期限。 |
| API-007 未保存、归属明确且结果到期或正文已按到期清理 | 返回 RESULT_EXPIRED。到期判断优先于旧版本判定。 |
| API-007 未保存、归属明确且未到期，但未交付或已被新版本替换 | 返回 FLOW_CONFLICT。依据 005 的归属、交付元数据与当前版本判定，即使候选正文已清理。 |

005 保留结果签发后的 result_expires_at 元数据，用于没有 008 正文时判定到期。对 API-006 ACCEPT 优先执行操作状态矩阵。仅进行中的操作和未交付候选检查单次预算截止，已失败或取消则返回对应终态规则。30 分钟保存期只适用于 API-007。

API-008 的三类客户端事件统一由服务端赋 reason 为空串，落库键为 (flow_id,event_kind,reason)，拒绝客户端传入 reason。previousFlowId 必须与 F 不同，引用不存在或跨账户均返回 RESOURCE_UNAVAILABLE。验证后再事务性建新流程及关旧流程；重复关闭本账户已关闭流程为幂等成功。已存在的 F 重报 UPLOAD_START 只复用首个事件，不得据重报关闭另一条流程。

| 005/006 分类 | 公开错误 | 010.event_kind / reason |
| --- | --- | --- |
| QUOTA，USER_CALL，scope=USER/GLOBAL | 429 PERSONAL_LIMIT / GLOBAL_LIMIT | BLOCKED / USER 或 GLOBAL |
| QUOTA，INTERNAL_RETRY | 502 RECOGNITION_FAILED / GENERATION_FAILED | 对应阶段失败 / QUOTA |
| MODEL、NETWORK、VALIDATION、STORAGE | 对应阶段 502 | 对应阶段失败 / 同名 failure_category |
| TIMEOUT | 对应阶段 504 | 对应阶段失败 / TIMEOUT |
| CANCELLED | 决策接口返回已取消 | 不写失败或超限事件 |


### 后续验证任务

| 任务 | 验证内容 | 节点 |
| --- | --- | --- |
| 上传兼容与限制 | 真机验证 JPEG／PNG、8 MiB、1600 万像素，覆盖支持格式、限制边界和超限提示。 | 09 验收用例定义，真机验收时执行 |
| 端到端安全余量 | 以 1500 毫秒试测，覆盖传输、交付确认和渲染，检查确认丢包及迟到响应。按实测在 09 验收中确定余量。 | 09 验收定值 |
