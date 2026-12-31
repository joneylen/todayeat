# 今天吃啥 接口文档

> 版本：v1.2\
> 状态：已定稿\
> 最后更新：2026-12-27\
> 关联文档：[SDD](./00-sdd-guide.md)、[产品需求](./01-prd.md)、[技术架构](./02-architecture.md)、[变更记录](./CHANGELOG.md)\
> 评审：Trae 首轮评审及复核完成（35 条全部关闭），Cooper 终审通过，Len 于 2026-12-25 确认定稿。 整合评审按 Cooper 裁决修订，Trae 复核已关闭（INT-001 至 INT-012）。CHG-008 修订待复核。
>
> 数据映射：[数据库设计](./03-database.md)

## 1. 通用约定

HTTPS，环境主机由 10 定义，统一前缀 /api/v1。除上传文件外请求与响应均为 UTF-8 JSON。字段名 lowerCamelCase，ID 为 UUID 字符串，时间为 UTC RFC 3339 字符串，毫秒为非负整数。下文 F、O、R 分别代表真实的流程、操作和结果 UUID；示例仅列成功响应的 data 对象。字段默认必填，标「可选」者可省略。

成功响应为 {"code":"OK","requestId":"…","data":{}}，错误为 {"code":"FLOW_CONFLICT","requestId":"…","message":"当前操作状态已变化","retryable":false}。requestId 由服务端生成用于排障。retryable 仅说明临时故障可恢复，模型调用是否新发由幂等键及操作状态决定。所有接口除登录外均要求 Authorization: Bearer <token>。令牌使用不透明随机值，固定有效期为 24 小时，服务端仅存摘要。每次请求校验会话和对象归属。内测环境在认证并解析账户之后校验 10 的开关与批准名单，未准入返回 INTERNAL_ACCESS_DENIED。会话过期后同账户重新登录再恢复操作；该恢复只适用于进程仍在的会话内重登。杀进程或退出小程序后再进不携带中途页上下文。

### 错误码

错误响应在顶层附带可选 operationId。已受理模型操作的 OP_RUNNING、PERSONAL_LIMIT、GLOBAL_LIMIT、阶段 502/504 均必带该字段；鉴权、格式及受理前冲突错误省略。例：{"code":"GENERATION_TIMEOUT","requestId":"…","operationId":"O","message":"生成超时","retryable":true}。06 以稳定 code 映射页面，message 仅用于脱敏兜底，不承载业务参数。预算内网络中断时用原 Idempotency-Key 重送获取同一操作结论。识别、首次生成或换一道超时后，第一次再操作改走 API-009，不得用同键 POST 重送充当核对。提交新键的 retryOf 引用该 operationId。示例中的短标识仅用于阅读。

| HTTP / code | 对外处理与指标 |
| --- | --- |
| 400 INVALID_INPUT | 类型、清单数量、名称或版本字段无效，调整输入。 |
| 401 LOGIN_CODE_INVALID / SESSION_EXPIRED | 重新取得微信 code 或重新登录。 |
| 403 INTERNAL_ACCESS_DENIED | 已认证账户未获内测准入，或内测开关关闭。停留入口未准入状态，不签发或不继续业务会话能力，无流程、上传、模型或保存写入。 |
| 503 LOGIN_UNAVAILABLE / SERVICE_UNAVAILABLE | 登录上游暂时不可用或内部服务故障，提示稍后重试。 |
| 404 RESOURCE_UNAVAILABLE | 无记录或非本人资源，统一提示不可用。 |
| 409 FLOW_CONFLICT / KEY_CONFLICT / OP_RUNNING | 版本或状态已变化、幂等键输入不一致、原操作尚在处理。最后一种可用原键重送。同一流程已有进行中的识别时，不同键的新识别返回 FLOW_CONFLICT。 |
| 410 IMAGE_EXPIRED / RESULT_EXPIRED | 原图过期则重拍或重选创建新流程。结果过期则回确认页，按最终确认清单和原图有效性恢复。 |
| 413 IMAGE_TOO_LARGE / 415 IMAGE_UNSUPPORTED | 体积或像素超限／格式或解码失败，重新选图。 |
| 503 UPLOAD_FAILED / SAVE_FAILED | 保留原流程或结果，原键重试。 |
| 429 PERSONAL_LIMIT / GLOBAL_LIMIT | 用户主动调用被拦，按流程和类别去重进入超限率，同时耗尽优先个人。 |
| 502 RECOGNITION_FAILED / GENERATION_FAILED | 对应阶段失败。模型故障、校验失败、内部重试被配额拦截均在服务端记录原因，后一种不计超限率。 |
| 504 RECOGNITION_TIMEOUT / GENERATION_TIMEOUT | 关闭本次预算，已发送调用照计。保留原图重试入口或清单；换一道超时保留当前菜谱。用户再次操作前先走 API-009 只读核对，核对不计次。 |

以下各接口共用 INVALID_INPUT、SERVICE_UNAVAILABLE；需鉴权的接口另共用 SESSION_EXPIRED、RESOURCE_UNAVAILABLE、INTERNAL_ACCESS_DENIED。禁止向前端返回 openid、供应商原文、对象地址、内部堆栈或秘密。计次只发生于实际发送模型请求；单次用户请求最多两次。只读核对不计次。额度查询未单设接口，用户按本次请求的实际判定得到超限原因。

## 2. 接口清单

| 编号 | 方法与路径 | 作用 | REQ | TBL |
| --- | --- | --- | --- | --- |
| API-001 | POST /sessions | 微信登录 | REQ-001 | TBL-001、TBL-002 |
| API-002 | POST /flows/{F}/image | 上传原图 | REQ-002 | TBL-003、TBL-004 |
| API-003 | POST /flows/{F}/recognitions | 同步识别 | REQ-003、REQ-006 | TBL-003 至 TBL-007、TBL-010 |
| API-004 | POST /flows/{F}/recipes | 首次生成及主动重试 | REQ-003、REQ-004、REQ-006 | TBL-003、TBL-005 至 TBL-008、TBL-010 至 TBL-013 |
| API-005 | POST /flows/{F}/replacements | 换一道 | REQ-004、REQ-006 | 同 API-004 |
| API-006 | PUT /flows/{F}/operations/{O}/decision | 确认菜谱交付或取消识别／菜谱操作 | REQ-003、REQ-004 | TBL-003、TBL-005、TBL-008 |
| API-007 | PUT /saved-recipes/{R} | 手动保存 | REQ-005 | TBL-003、TBL-008、TBL-009、TBL-010 |
| API-008 | PUT /flows/{F}/events/{kind} | 上传开始、清单或菜谱实际展示 | REQ-002 至 REQ-004 | TBL-003、TBL-005、TBL-008、TBL-010 |
| API-009 | GET /flows/{F}/lookups/{requestKey} | 按原请求键只读核对操作结论 | REQ-003、REQ-004 | TBL-003、TBL-005、TBL-008 |

## 3. 接口详情

**API-001 登录。** 请求 {"code":"微信临时凭证"}。后端调用 code2session 并按应用与用户标识唯一映射账户。认证并映射账户之后校验内测准入。未准入返回 403 INTERNAL_ACCESS_DENIED，不签发令牌；允许保留本次身份映射这一既有登录副作用，不创建会话、流程、上传、模型调用或保存。200 示例 {"token":"不透明会话令牌","expiresAt":"2026-12-26T00:00:00Z"}。登录可签发独立会话，丢包后重新获取 code，沿用同一账户。失败停留入口，重试成功进入图片选择。专用错误 LOGIN_CODE_INVALID、LOGIN_UNAVAILABLE、INTERNAL_ACCESS_DENIED。

**API-002 上传。** POST 的路径 F 为本次选图生成的 UUID，先用 API-008 登记 UPLOAD_START。本地与预览构建中，微信小程序使用 wx.uploadFile，multipart/form-data 仅含 file 二进制。云托管体验构建先用 wx.cloud.uploadFile 把原图传到云托管对象存储，再以 JSON `{"fileId":"cloud://…"}` 提交同一路径；后端按该 fileID 读取对象后执行相同校验。单图接受 JPEG 或 PNG，最多 8 MiB、1600 万像素，有界解码确认真实格式并去元数据。上传限制按 §3 末尾的真机验证任务检查。200 示例 {"flowId":"F","version":0,"expiresAt":"2027-01-01T00:00:00Z"}。先检查 F 已由 API-008 建立且属于本账户，否则返回 RESOURCE_UNAVAILABLE；CLOSED 返回 FLOW_CONFLICT；已有图片过期返回 IMAGE_EXPIRED；其余情况下同文件内容复用成功结果，不同内容返回 KEY_CONFLICT。并发胜者登记对象，失败写入的孤立对象由清理任务处理。到期后原图禁读，重拍／重选换 F。专用错误 IMAGE_TOO_LARGE、IMAGE_UNSUPPORTED、UPLOAD_FAILED、IMAGE_EXPIRED、KEY_CONFLICT、FLOW_CONFLICT。

**API-003 至 API-005 共用同步调用契约。** Idempotency-Key 为客户端本次操作的 UUID，绑定账户、F、操作类型及规范化输入。服务端另返 operationId。预算内通信重送复用原键，进行中返回 OP_RUNNING，终态复用成功或原失败，已过交付期限的候选返回对应超时。此时若原键尚无操作，同键重送只完成该次原请求的首次受理。键冲突返回 KEY_CONFLICT。用户明确重试、换一道才用新键，每次仍走配额判定。超时后的第一次再操作不得用同键 POST 重放充当核对；须先调用 API-009。原请求未受理时，API-009 返回未受理且不创建操作。流程只允许一个占用当前版本的菜谱操作，并且同一时刻只允许一个识别操作。个人／全局超限、操作冲突、幂等冲突适用于这三个接口。

- 服务端各操作以自己的收件时刻起算。识别为 30 秒减安全余量，首次生成、主动重试、换一道及换一批均为 55 秒减安全余量。当前安全余量 1.5 秒，对应处理上限 28.5 与 53.5 秒。任务票签名绑定该操作截止时间。共用可选请求字段 clientElapsedMs 仅为校验参考。响应 budgetRemainingMs 表示服务端剩余时长，不能延长客户端截止。
- 客户端使用单调时钟分别计时，识别上限 30 秒，每次出菜上限 55 秒。识别和用户编辑耗时不占用后续生成。内部重试、确认交付及渲染均须留在操作预算内。客户端截止后丢弃迟到结果，并以原操作提交取消。确认已提交而实时响应迟到时，按下述契约恢复服务端当前版本。

**API-003 识别。** 路径 F，请求 {}。成功 200 示例 {"operationId":"O","version":0,"items":["鸡蛋"],"budgetRemainingMs":21000}。items 为候选字符串数组，空数组仍可手动补录。当前识别结果可编辑时报告 LIST_SHOWN。version 取自 003.version，新流程为 0，识别不改变版本，只有成功交付菜谱才递增。受理时若该流程已有进行中的识别，同键返回 OP_RUNNING，不同键返回 FLOW_CONFLICT。识别超时、最终失败或图片过期分别返回 RECOGNITION_TIMEOUT、RECOGNITION_FAILED、IMAGE_EXPIRED。识别超时后，用户再次点原图重新识别时先走 API-009；仅当核对结论为未受理、超时、确定失败或已取消且无可用结果后，仍停在超时态，用户再次操作才可用新键重新识别并从零计时。原图须仍未过期。迟到识别成功不得覆盖已释放占用后的流程状态。

**API-004 生成。** 请求 {"recognitionId":"O","items":["鸡蛋"],"version":0}，主动重试用新 Idempotency-Key 并另给可选 retryOf（前次失败或超时的生成操作 ID）。服务端检查最近有效识别、清单及版本；retryOf 必须对应本账户流程、同清单且已终结。recognitionId 须等于未关闭流程的 last_recognition_id，对应 DELIVERED 识别且 payload 仍在 30 分钟窗口内；同 F 重新识别成功替换旧 ID。ID 格式错误返回 INVALID_INPUT，非本人引用返回 RESOURCE_UNAVAILABLE，本流程已过期或失效返回 FLOW_CONFLICT，提示重新识别。retryOf 写入 005.retry_of，比对前次同识别、同清单摘要；引用失效或非可重试终态返回 FLOW_CONFLICT。主动重试独立从 55 秒起算，重新判定两类额度。version 使用最近一次 API-003 或 API-006 返回的当前版本。识别结果为空但成功展示时仍可补录。输入去首尾空白、去重，保留 1–20 项，02 §4.2 的每项 20 字在接口层按 Unicode 码点计（组合序列逐码点计，09 验证 20/21 边界），拒绝空项和纯符号。服务端剩余预算小于等于零时，受理操作随即置 TIMEOUT 并返回 504 GENERATION_TIMEOUT 和 operationId，模型零调用、零计次。识别本身达到截止点则返回 RECOGNITION_TIMEOUT；生成预算耗尽后，可用 retryOf 发起独立重试。生成失败／超时保留最终清单，错误 GENERATION_FAILED、GENERATION_TIMEOUT。首次生成超时后，用户再次点重试生成时先走 API-009；仅当核对确认无已交付结果且原操作已不在处理中，今日菜谱页提供重新生成入口，用户再次操作才允许新键重试。

**CHG-033 整桌菜谱。** API-004 增加可选整数 `diners`（1–6），对应道数 2–3、3–4、4–5、5–6、6–7、6–7。小程序默认选择 2 人并显式传值，省略时兼容旧客户端的单菜请求。人数参与幂等输入比对，主动重试须沿用前次人数。结果返回 `dishes`、`diners`、`minDishes`、`maxDishes`，每道有 `dishId`、`name`、`ingredients`、`steps`。`recipe` 保留第一道供旧客户端读取，单菜历史结果可按一道展示。每道独立校验主料和基础调味料，生成常见家常菜，整桌菜名去重。

API-005 增加可选 `dishId`，只替换所选位置并保留其余菜，省略菜品 ID 时选择第一道。整桌刷新继续使用同一路径，请求 `{resultId,version,scope:"MENU"}`，从当前菜单沿用人数与最终清单；历史单菜可在请求提供 `diners`（默认 2）。`scope:"MENU"` 与 `dishId` 互斥。两种换菜共享版本占用、确认、取消、失败保留及 API-009 核对规则。API-007 增加可选 `dishId`，仅保存选中菜谱快照，省略时保存第一道。同一结果的不同菜独立保存和幂等重试。

API-004 和 API-005 的成功响应均为候选结果，例如：

```json
{"operationId":"O","resultId":"R","baseVersion":0,"finalItems":["鸡蛋"],"expiresAt":"2026-12-25T00:30:00Z","budgetRemainingMs":8000,"recipe":{"name":"水煮蛋","ingredients":[{"key":"egg","name":"鸡蛋","role":"MAIN","amount":"1 个","bring":false},{"key":"water","name":"清水","role":"SEASONING","amount":"500 毫升","bring":true}],"steps":[{"text":"将鸡蛋放入清水中煮熟。","ingredientKeys":["egg","water"]}]}}
```

resultId 为服务端分配的不透明 UUID，经 HTTPS 在 JSON 和带鉴权的资源路径传递，独立于操作标识。finalItems 为最终确认清单快照，recipe.ingredients 为实际菜谱配料。候选 ACCEPT 必须在 005.deadline 前完成条件切换；达到截止即超时，未交付候选不可保存。expiresAt（自签发起 30 分钟）只限制已交付 CURRENT 结果的首次保存，不延长 ACCEPT 窗口。baseVersion 为候选所基于的版本。ingredients 每项 key 在菜谱内唯一，amount 必填，bring 只对最终清单外的白名单调味料为真。steps 非空，数组顺序即操作顺序。服务端按 02 §4.2 检查正文和引用后才签发结果。

**API-005 换一道。** 请求 {"resultId":"R","version":1}。version 必须等于 003.version，新操作受理后以 active_op_id 占用该版本，RUNNING 和 CANDIDATE 阶段均保持占用。同键 RUNNING 返回 OP_RUNNING，同键 CANDIDATE 在期限内重放候选；不同键竞争返回 FLOW_CONFLICT。终态事务按原操作 ID 释放占用。baseVersion 即受理时的 version。服务端从当前有效结果取同一份最终清单，拒绝客户端置换清单。成功结构同 API-004，resultId 为新值；API-006 确认成功前保留旧版本。失败／超时保留当前菜谱。换一道超时后第一次再操作先走 API-009。专用错误 RESULT_EXPIRED、FLOW_CONFLICT、GENERATION_FAILED、GENERATION_TIMEOUT。当前结果首次保存窗口到期时，API-005 与 API-007 均返回 RESULT_EXPIRED。

**API-006 操作确认与取消。** 路径 F、O，请求 {"action":"ACCEPT","resultId":"R","baseVersion":0}。取消为 {"action":"CANCEL"}。ACCEPT 在锁定流程后验证归属、候选、服务端截止和版本，原子切换至当前结果。200 示例 {"state":"DELIVERED","version":1,"resultId":"R"}。CANCEL 同时适用于识别与菜谱操作。服务端主动到期转 TIMEOUT，与取消使用同一条件更新。成功示例 {"state":"CANCELLED"}。同操作相同行为重放原结论，已交付后收到取消返回已交付状态，禁止撤销已提交的保存。确认响应丢失可同键重读，截止后客户端丢弃迟到显示并保留上次页面；下次操作前按下述契约重同步并展示服务端当前有效结果。成功交付只有在客户端实际渲染后才通过 API-008 计展示。专用错误 KEY_CONFLICT、FLOW_CONFLICT、GENERATION_TIMEOUT。

**API-007 保存。** 路径 R 即结果凭据，请求 {}。当前会话解析出的账户 user_id 与 R 构成保存幂等键，对应 009 主键 (user_id,result_id)。已存记录先返回成功，否则从可信待保存结果校验归属、当前版本和有效期，服务端将 008.recipe 与 008.final_items 复制至 009 对应字段，并发切换按 03 §5 串行。200 示例 {"resultId":"R","saved":true}。写入失败原页可重试，已写成功但响应丢失用同 R 重送，即使凭据随后到期也返回成功。专用错误 SAVE_FAILED、RESULT_EXPIRED、FLOW_CONFLICT。配额耗尽仍可保存。RESULT_EXPIRED 时客户端回确认页，不在结果页直接重新生成。

**API-008 流程事件。** kind 限 UPLOAD_START、LIST_SHOWN、RECIPE_SHOWN。上传开始请求 {} 或 {"previousFlowId":"旧流程 UUID"}，按本账户 F 创建或复用流程，重拍／重选另开 F 并结束旧流程。后两类需 operationId，菜谱展示还需 resultId。展示时发送，断网时保留原操作标识幂等补报，校验来源操作已成功交付或识别完成。幂等键为账户所拥有的 F 与 kind，按流程每类首个有效事件计数。成功示例 {"recorded":true}，重复有效事件同样返回成功。专用错误 FLOW_CONFLICT、KEY_CONFLICT。其余产品事件按 03 §4 随受理、终态或保存提交记录。主动 API-003 至 005 即使被额度拦截也记 CALL_REQUEST 和对应阶段分母，原键重放与内部重试不新增。API-002 服务端可观测失败记 UPLOAD_FAIL。API-009 不写上述分母。

**API-009 只读核对。** 路径 F 与原 Idempotency-Key 对应的 requestKey。无请求体。本接口只按当前会话账户和 requestKey 读取 005，不创建操作，不发模型，不预扣或计次，不写 CALL_REQUEST 或阶段分母，不改变占用、版本或交付状态。200 时 data.lookupState 取 NOT_ACCEPTED、RUNNING、CANDIDATE、DELIVERED、FAILED、TIMEOUT、CANCELLED。无对应操作时 lookupState=NOT_ACCEPTED，其余字段省略。已有操作时返回 operationId、kind，以及该状态允许下发的恢复字段：识别 DELIVERED 返回 items 与 version；菜谱 DELIVERED 且结果仍为当前有效版本时返回与当前结果重同步相同的菜谱字段；FAILED 返回原阶段失败码。CANDIDATE 只表示处理中，不向超时恢复页下发候选正文。跨账户或 F 非本人返回 RESOURCE_UNAVAILABLE。requestKey 格式无效返回 INVALID_INPUT。未准入返回 INTERNAL_ACCESS_DENIED。

核对结论与下一步：

| 可判定结果 | 服务端依据 | 客户端下一步 |
| --- | --- | --- |
| 已完成 | lookupState=DELIVERED，且识别清单或当前有效菜谱仍可恢复 | 展示服务端已有结果。替换完成前保留当前页内容。 |
| 处理中 | lookupState=RUNNING 或 CANDIDATE | 不发起新调用。可继续等待或按原键在原预算规则内恢复，禁止新键。 |
| 未受理 | lookupState=NOT_ACCEPTED | 无结果。保持超时或原恢复页，用户再次操作才允许新调用。 |
| 超时 | lookupState=TIMEOUT | 无可用新结果。保持当前内容，用户再次操作才允许新调用。 |
| 确定失败 | lookupState=FAILED | 按原失败恢复。用户再次操作才允许新调用。 |
| 已取消 | lookupState=CANCELLED | 无可用新结果。用户再次操作才允许新调用。 |
| 未知 | 核对请求失败、超时或响应无法判定 | 保持当前页，可再次核对，禁止新调用。 |

客户端发起新调用的条件同时满足：已完成一次 API-009 核对；结论不是已完成、处理中或未知；用户再次明确操作。确定失败后的主动重试仍用新键并走原配额判定。识别超时后的新识别还要求原图未过期。菜谱 DELIVERED 但首次保存窗口已到期时，不按已完成展示，改走 RESULT_EXPIRED 的确认页恢复。

### 当前结果重同步

实时确认超时后，客户端在下次换一道或保存之前重放原 API-006 ACCEPT 读取既有结论。已提交的 DELIVERED 返回当时的 R、version，重放本身不改变版本。随后用原键及原输入重送该 O 对应的 API-004／005，服务端仅在 O 已交付、R 仍是当前版本且凭据有效时返回原菜谱、finalItems、operationId、resultId、version、expiresAt，附 deliveryState=DELIVERED，省略 budgetRemainingMs。正常候选响应保持原结构。这一路径不占用新的预算、发送配额或写入保存记录。若 R 已被其他交付替换，返回 FLOW_CONFLICT，并仅向本账户返回当前有效结果的同形重同步数据（错误 data），供显式恢复当前页面。无当前有效结果则按错误表处理，不下发正文。该重送必须通过原键及原输入摘要校验，再读取交付及当前版本。归属由后端依据当前会话对 F／O／R 核验，重登录后同账户可沿用原标识，异账户返回 RESOURCE_UNAVAILABLE。客户端授权裁决前不得显示恢复正文。

同步成功后展示当前有效菜谱，按实际渲染的 O 与 R 报 RECIPE_SHOWN。该事件归实际恢复展示，禁止把原超时改记为预算内成功。此前点击的保存或换一道不得迁移到新版本，待用户重新点击。

### 最终确认清单与确认页恢复

最终确认清单以服务端绑定结果为准：API-004 受理时校验并写入该次生成操作的清单快照；API-006 交付后以 008.final_items 为准；API-007 保存成功后以 009.final_items 为准。识别 items 只是可编辑候选。换一道不得改用客户端清单，只读取当前有效结果上的最终确认清单。

最终确认清单可沿用的条件是：流程未关闭，recognitionId 仍等于 last_recognition_id，对应识别为 DELIVERED，且该识别 payload 仍在 30 分钟窗口内。菜谱首次保存窗口是 008 自签发起 30 分钟，与识别窗口分开计算。结果过期或用户改食材时，客户端回到确认页，不在结果页直接生成。

| 回确认页时的判定 | 客户端恢复 |
| --- | --- |
| 最终确认清单仍有效 | 沿用该次交付的 finalItems，可重新生成并计次。 |
| 清单失效且原图未过期 | 提示清单已失效，提供原图重新识别。 |
| 原图已过期 | 回入口，提示重选并创建新流程。 |

清单是否有效由客户端按最近一次成功识别或交付返回的识别标识与本地已持有的最终清单恢复；再次生成时服务端仍按 API-004 复核 last_recognition_id、30 分钟窗口和版本。008 正文已按到期清理时，API-007 仍返回 RESULT_EXPIRED，005 的 result_expires_at 与 items_hash 继续用于过期和重试比对。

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
| API-007 未保存、归属明确且结果到期或正文已按到期清理 | 返回 RESULT_EXPIRED。到期判断优先于旧版本判定。客户端按确认页恢复表处理。 |
| API-007 未保存、归属明确且未到期，但未交付或已被新版本替换 | 返回 FLOW_CONFLICT。依据 005 的归属、交付元数据与当前版本判定，即使候选正文已清理。 |

005 保留结果签发后的 result_expires_at 元数据，用于没有 008 正文时判定到期。对 API-006 ACCEPT 优先执行操作状态矩阵。仅进行中的操作和未交付候选检查单次预算截止，已失败或取消则返回对应终态规则。30 分钟保存期约束 API-007 首次保存和 API-005 换一道；到期后的确认页恢复见上文。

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

### API-010 至 API-013 一期图库（REQ-007）

- API-010 `POST /api/v1/gallery/lookup` 提交 `kind`（`INGREDIENT`、`RECIPE`）和 `names`（最多 60 项），返回命中 `items`，单项包含查询 `name` 和持久 `fileId`。仅查已发布记录，无副作用：食材先经既有 `ingredient_alias` 归一为规范名（如生抽、老抽→酱油），再在对应 `kind` 下匹配主名或 `gallery_image_name` 别名；名称按 NFC 规范化并限长 64。
- API-011 `PUT /api/v1/gallery/batches/{batchId}` 提交 `items`（每项 `kind`、`name`，最多 60 组），`GET` 读取批次逐项状态。相同 UUID 同内容可重放，内容变化返回 409；提交主名不得与同类别其他图的别名冲突。
- API-012 `POST /api/v1/gallery/jobs/{key}/{action}`。动作 `ticket` 对排队项签发短时执行票，`receipt` 接收云端签名回执，`approve` 或 `reject` 仅处理待复核项。`GET` 批次可获得进度及候选 ID。API-011/012 需要独立的运维账号和运维密钥。停用或鉴权失败返回 403，前置状态不符返回 409，参数不符返回 400。
- API-013 `PUT /api/v1/gallery/images/{key}/names` 提交 `{"names":["别名1","别名2"]}` 设置该图别名列表（替换语义，NFC 规范化、限长 64、去重；与主名相同项忽略），返回 `{key,kind,name,aliases}`；`GET /api/v1/gallery/images/{key}/names` 读取相同结构。仅能为已存在的 `gallery_image` 设置，不存在返回 404；与另一张图主名或别名冲突返回 409；不会创建图库任务、改变状态或触发生图。需要独立运维账号与 `X-Gallery-Operator-Key`，普通会话或缺少有效运维密钥返回 403。

CHG-036 扩展 API-010。`RECIPE` 可附 `resultId`，对属于会话、当前已交付且未过期的结果内的缺图菜名返回可选 `tasks`（`key`、`kind`、`name`、`expires`、`signature`）。客户端独立调用图库云函数的 `auto` 模式。响应如含回执，再随查询提交 `receipts`（最多 7 项，每项为 `{name,receipt}`）。服务端校验该菜名的持久文件 ID 和专用回执签名后幂等发布。未附结果凭据或回执的普通查询保持兼容。

CHG-037 扩展 `INGREDIENT`。可附 `recognitionId`，仅对属于会话、当前流程最近已交付且未超过 30 分钟的识别清单内的缺图食材返回 `tasks`。当展示名与字典规范名不同时，任务的 `name` 是签名规范名，`lookupName` 是原查询名。成功回执随 `INGREDIENT` 查图发布，单次最多 20 项。同类主名与别名优先查询现有图片。未附 `recognitionId` 的查询继续支持读取现有图库。

CHG-038 小程序在云任务模式中为首次生成、重试和两种换菜的初始请求预留最多 5 秒来取得受理票，包含会话获取。未取得明确响应时转只读核对。核对的客户端请求截止为 5 秒，超时可继续核对。受理票仍以 `state=TASK` 返回，端到端生成和结果确认的总预算沿用 55 秒。
