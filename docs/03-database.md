# 今天吃啥 数据库设计

> 版本：v1.2\
> 状态：已定稿\
> 最后更新：2026-12-27\
> 关联文档：[SDD](./00-sdd-guide.md)、[产品需求](./01-prd.md)、[技术架构](./02-architecture.md)、[变更记录](./CHANGELOG.md)\
> 评审：Trae 首轮评审及复核完成（35 条全部关闭），Cooper 终审通过，Len 于 2026-12-25 确认定稿。 整合评审按 Cooper 裁决修订，Trae 复核已关闭（INT-001 至 INT-012）。CHG-008 修订待复核。

## 1. 设计约定

MySQL 8 / InnoDB，库 todayeat，utf8mb4。规范名、别名、外部标识使用二进制区分的比较规则。表、列用小写蛇形命名。以下 ID 表示 BINARY(16)，由应用分配 UUID，接口传标准 UUID 字符串。时间 T 为 UTC DATETIME(3)，业务日 DATE 按 Asia/Shanghai。N 为 INT UNSIGNED，S 为 VARCHAR(64)，H 为 BINARY(32)。字段缺省为 NOT NULL、无默认值，由写入方显式提供；问号表示 NULL DEFAULT NULL，等号表示数据库默认值。每表含 created_at T DEFAULT CURRENT_TIMESTAMP(3)。PK、UK 分别为主键、唯一键。

## 2. ER 关系

一个账户可有多会话、多流程。一次选图创建一个流程，一个流程至多关联一个成功上传对象，含多个操作。每次模型操作有一至两次实际发送机会，一个操作至多交付一个菜谱结果。个人和全局计数共享桶结构。一个流程有一个当前版本，用户手动保存后产生独立快照。事件与账本通过流程或操作关联，但按各自用途清理。字典规范项可有多个别名，白名单只引用已审核的规范项。

## 3. 表结构清单

| 表编号与名称 | 用途 | 上游 |
| --- | --- | --- |
| TBL-001 account | 微信身份映射 | REQ-001 |
| TBL-002 session_token | 自有会话 | REQ-001 |
| TBL-003 flow | 图片选择、识别计时与版本 | REQ-002 至 REQ-005 |
| TBL-004 image_object | 对象引用与清理 | REQ-002、REQ-003 |
| TBL-005 operation | 受理、幂等与截止 | REQ-003、REQ-004、REQ-006 |
| TBL-006 model_attempt | 预扣与发送证据 | REQ-006 |
| TBL-007 quota_bucket | 日额度计数 | REQ-006 |
| TBL-008 pending_recipe | 短期可信结果 | REQ-004、REQ-005 |
| TBL-009 saved_recipe | 主动保存记录 | REQ-005 |
| TBL-010 metric_event | PRD §8 指标 | REQ-002 至 REQ-006 |
| TBL-011 ingredient | 食材规范名 | REQ-003、REQ-004 |
| TBL-012 ingredient_alias | 规范名及别名匹配入口 | REQ-003、REQ-004 |
| TBL-013 seasoning | 白名单成员 | REQ-004 |
| TBL-014 ledger_correction | 按证据更正尝试归属与状态 | REQ-006 |
| TBL-015 schema_version | 受控 SQL 的执行记录 | 技术支撑，02 §2、05 迁移门禁 |

CHG-033 沿用 TBL-008 和 TBL-009 的 JSON 字段及结构。待交付结果正文可存整桌 `dishes` 与人数、道数区间，历史正文仍可读。每条保存快照继续存单菜正文和该次确认清单。TBL-009 的 `result_id` 在第一道使用结果凭据 R，其他道使用 R 与稳定 `dishId` 派生的快照 UUID。API-007 的路径、版本校验和响应继续使用 R。

## 4. 字段、状态与清理

以下保留期限与清理约束已确认。到期先拒绝业务读取，再按索引分批清理。技术引用按账户与标识联合校验，在事务内维护。不同期限的表独立清理，禁止级联删除已保存快照或未对账账本。

| 表 | 字段、键及状态 | 保留与清理 |
| --- | --- | --- |
| 001 | id ID PK，app_id S，openid_lookup H（服务端带密钥摘要，支持相等查找），lookup_key_version N，UK(app_id,lookup_key_version,openid_lookup)。有效账户以行存在表示。内测批准名单不入库，按 10 用内部账户标识校验。 | 内测期间保留，经核实的删除请求或内测结束后 7 天内按 10 清理。 |
| 002 | token_hash H PK，user_id ID，expires_at T，revoked_at T?。有效条件为未撤销且未到期。 | 固定 24 小时有效，到期或撤销后次日批删。 |
| 003 | id ID PK（客户端选图时生成，全局唯一），user_id ID，state S（NEW/UPLOADED/EDITABLE/CLOSED），last_recognition_id ID?，recognition_ms N?，active_op_id ID?，current_result_id ID?，version N=0，updated_at T。active_op_id 同时表示进行中的识别占用或占用当前版本的菜谱操作，同一流程同一时刻至多一个。当前结果可在流程已关闭后自然过期。 | 最后活动后 30 天批删，已保存结果独立保留。 |
| 004 | flow_id ID PK，object_key VARCHAR(255)? UK，file_hash H，mime S，byte_size N，uploaded_at T，expires_at T，state S（READY/DELETE_PENDING/DELETED）。 | 上传成功起保留 7 天，满 7 天禁读并进入自动清理，删除对象确认后置空键并保留清理状态至流程清除。删除失败保留键重试，扫描孤立对象。 |
| 005 | id ID PK，user_id ID，flow_id ID，kind S（RECOGNIZE/GENERATE/RETRY/REPLACE），request_key ID，input_hash H，items_hash H?（最终清单摘要），recognition_id ID?，retry_of ID?（前次生成操作），base_version N，result_id ID? UK，result_expires_at T?，state S（RUNNING/CANDIDATE/DELIVERED/FAILED/TIMEOUT/CANCELLED），received_at T，deadline T，response_at T?，outcome S?，failure_category S?，blocked_scope S?，blocked_by S?，payload JSON?（恢复用候选食材或最终清单），UK(user_id,request_key)。 | 元数据 30 天，清单仅保留当前操作所需，最长 30 分钟后置空。 |
| 006 | id ID PK，user_id ID，operation_id ID，seq TINYINT UNSIGNED，CHECK(seq IN (1,2))，state S（CHECKED/RESERVED/SENDING/SENT/RELEASED/UNKNOWN/BLOCKED），bucket_day DATE，send_epoch N=0（每次领取新权递增），intent_at T?，sent_at T?，evidence_ref S?，evidence_type S?，evidence_at T?，outcome S?，failure_category S?，blocked_scope S?，blocked_by S?，model S，timing JSON?（分段毫秒），usage_data JSON?，amount DECIMAL(16,6)?，currency CHAR(3)?，price_version S?，validation S?，updated_at T，UK(user_id,operation_id,seq)。已确认发出的终态仍用 SENT，结果在 outcome。 | 终结后 90 天，UNKNOWN 或未释放预扣保留至对账终结再起算。 |
| 007 | bucket_day DATE，scope S（USER/GLOBAL），owner_id ID（全局用保留的全零 UUID），limit_count N，reserved N=0，sent N=0，PK(bucket_day,scope,owner_id)。 | 窗口结束后 90 天且关联占用已结清方可批删。 |
| 008 | id ID PK（服务端结果凭据），user_id ID，flow_id ID，operation_id ID UK，base_version N，state S（CANDIDATE/CURRENT/INVALID），final_items JSON，recipe JSON，expires_at T。recipe 含菜名、配料角色与用量、自备标记、顺序步骤和配料引用。 | 自签发起 30 分钟。保存窗口只适用于 CURRENT，候选仍受 005.deadline 约束。失效立即禁用，清理任务按 expires_at 或 INVALID 每批整行删除；005 另存 result_id 和 result_expires_at 用于归属与过期提示。保存失败不续期，009 独立。 |
| 009 | user_id ID，result_id ID，final_items JSON，recipe JSON，PK(user_id,result_id)。快照结构同 008，行存在即已保存。 | 内测期间保留，按核实的删除请求或内测结束后 7 天内清理。无图片引用。 |
| 010 | flow_id ID，event_kind S，reason S（无分类时空串），PK(flow_id,event_kind,reason)。event_kind 取 UPLOAD_START/LIST_SHOWN/CONFIRM/RECIPE_SHOWN/SAVED/RECOGNIZE_START/GENERATE_START/CALL_REQUEST/STAGE_FAIL_RECOGNIZE/STAGE_FAIL_GENERATE/UPLOAD_FAIL/BLOCKED。 | 事件首次写入时间起 90 天后删除。不写用户、内容或凭据。 |
| 011 | id ID PK，canonical S UK，seed_version S，source VARCHAR(160)，license_note VARCHAR(160)。行存在即启用。 | 全部有效种子随版本保留，变更经评审和迁移。 |
| 012 | match_name S PK，ingredient_id ID，seed_version S。含规范名自身，因此所有匹配词共享唯一命名空间。 | 同 011，退役词随版本事务更新。 |
| 013 | ingredient_id ID PK，seed_version S。行存在表示该规范项具有白名单资格。 | 同 011，只按已批准名单变更。 |
| 014 | correction_id ID PK（审批单幂等键），attempt_id ID，actor_id S，reason S，old_state S，new_state S，old_day DATE，new_day DATE，evidence_ref S，evidence_type S，evidence_at T。创建时间为更正时间。 | 仅追加，与 006 采用相同的结案后 90 天保留期限，按 attempt_id、created_at 建索引。 |
| 015 | version S PK，checksum H，state S（STARTED/APPLIED），applied_at T?。 | 随数据库保留，按版本查询，退役时随库归档。 |

**操作与尝试。** 005.RUNNING 为进行中，CANDIDATE 可确认交付，DELIVERED 表示识别成功或结果已确认。FAILED 对应业务失败或主动请求超限，TIMEOUT 对应阶段超时，CANCELLED 表示已取消。006.CHECKED、RESERVED、SENDING、SENT、RELEASED、UNKNOWN 分别对应待检查、已预扣、待发送、已发送、未发送已回滚、发送未知。BLOCKED 表示配额拒绝的未发送终态。003 从 NEW 经上传变成 UPLOADED，识别返回可编辑清单后变成 EDITABLE，重选关闭旧流程为 CLOSED。识别受理时以 active_op_id 占用该流程，终态事务按原操作 ID 释放。识别 TIMEOUT、FAILED 或 CANCELLED 之后，迟到成功不得把 state 改回 EDITABLE，也不得改写 last_recognition_id。只读核对按 user_id 与 request_key 读取 005，无行表示未受理，不插入操作。

**终态和分类。** 005、006 的 outcome 取 SUCCESS、FAILURE、TIMEOUT、CANCELLED、BLOCKED，未得结论时为空。failure_category 取 MODEL、NETWORK、VALIDATION、STORAGE、TIMEOUT、QUOTA、CANCELLED，成功或进行中为空。006.validation 取 PASS、SCHEMA、ELIGIBILITY、STEP_CLOSURE、TEXT_REFERENCE，未校验为空。额度拒绝时 006 置 BLOCKED、outcome=BLOCKED、failure_category=QUOTA。两表同步记录 blocked_scope=USER/GLOBAL（同时耗尽选 USER）、blocked_by=USER_CALL/INTERNAL_RETRY，其余情况两字段为空。主动被挡时 005.FAILED/outcome=BLOCKED，只写 010.BLOCKED，reason 取 USER 或 GLOBAL，对外 429。内部重试被挡时 005.FAILED/outcome=FAILURE，只写对应阶段失败，reason=QUOTA，对外 502。模型、网络、校验、存储的最终阶段失败以相同 failure_category 作 reason，对外 502；阶段超时 reason=TIMEOUT，对外 504。取消不计阶段失败，正常事件 reason 为空串。阶段失败及超限事件在对应终态事务内幂等写入；开始、确认、展示和保存事件按下文触发点记录。

**指标写入。** API-008 受理写 UPLOAD_START，清单或菜谱实际展示后写 LIST_SHOWN 或 RECIPE_SHOWN。API-002 上传失败写 UPLOAD_FAIL，reason 取 SIZE、FORMAT、NETWORK、STORAGE、EXPIRED。客户端可见但服务端未收到的传输失败只作诊断，复传沿用原流程。服务器首次受理 API-003 至 005 时写 CALL_REQUEST 及相应 RECOGNIZE_START 或 GENERATE_START，即使随后因额度拦截、取消或超时也保留分母。相同请求重放和内部重试不新增分母。API-004 通过清单校验并受理用户确认时写 CONFIRM。保存提交写 SAVED。仅 API-008 的展示事件可补报，服务端校验实际展示版本的操作归属；按 01 §8 以流程去重，分类按流程和 reason 去重。终态的 BLOCKED 只统计主动请求超限。

**幂等与恢复。** input_hash 对定序 UTF-8 JSON 数组 [flow_id,kind,recognition_id,retry_of,base_version,source_result_id,final_items] 取 SHA-256，无值用 null，UUID 用小写标准表示。final_items 按 04 去首尾空白并稳定去重，保持提交顺序与可见文本。客户端耗时不参与摘要。items_hash 单独对同一清单数组取摘要。005.retry_of 必须指向同账户、同流程、同识别、同清单摘要的失败或超时生成操作；清单正文清除后仍可用新提交清单比对摘要，但识别操作须在有效期内。关联记录已清理则拒绝重试。F 唯一键冲突后重读归属，跨账户返回 RESOURCE_UNAVAILABLE；同账户同输入复用，换图占用旧 F 返回 KEY_CONFLICT。最终确认清单的权威来源依次为：生成受理时写入 005.payload 并绑定 items_hash 的确认快照；菜谱交付后 008.final_items；保存成功后 009.final_items。识别返回的候选清单不是最终确认清单。008 自签发起 30 分钟，到期后首次保存失效；最终确认清单能否沿用，以 last_recognition_id 对应识别仍为 DELIVERED 且 payload 仍在 30 分钟窗口为准。008 正文清理后，005 仍保留 result_id、result_expires_at 与 items_hash 供过期判定和重试比对。recipe.ingredients 是含角色、用量及需自备标记的配料表。

**证据与身份。** 证据类型取 OUTBOUND_HANDOFF、PROVIDER_RECEIPT、NOT_SENT。适配器记录可复核的出站交接记录或提供方回执的受控索引键（1–64 位 ASCII 字母、数字、下划线或连字符）与时间；预分配请求号本身不能证明发送。授权值守以 attempt_id、索引键和时间核对 10 所管的证据记录，证据至少覆盖未结案期，不留原始响应。账户查找用 HMAC-SHA-256。轮换时所有实例先支持同一组新旧查找密钥，再统一切换写版本；登录按所有有效版本查找，同事务迁移命中旧版本的账户，唯一键冲突重读并核对归属。禁止旧写实例与新写实例并行开户。无明文可离线重算，旧版本仍有关联账户时保留受控查找能力。

脱敏应用日志保留 14 天，由 10 轮转清除。流程留存不足以支持较长的账本对账时，006 的证据引用、日桶键和账户内部 ID 独立可查。禁止将供应商原始响应作为证据正文。

## 5. 索引与事务

除上表主键和唯一键外，002 建 (user_id)、(expires_at)，003 建 (user_id,updated_at)、(updated_at)，004 建 (state,expires_at)，005 建 (flow_id,state)、(deadline)，006 建 (state,updated_at)、(bucket_day,user_id)，007 以主键日期前缀清理，008 建 (flow_id,state)、(expires_at)，009 建 (user_id,created_at)，010 建 (event_kind,created_at,flow_id)，012 建 (ingredient_id)。001、011、013 的等值匹配使用已列键。按日期统计以各事件首次发生日为准，流程跨日漏斗按开始上传日圈选同一批流程。

1. 按 005 的账户及请求键抢占操作，再以 006 唯一键插入或取回尝试。同键不同输入拒绝。涉及多表时只锁所需行，统一按 003 → 005 → 006 → 007。每次计数事务先锁尝试行，再按日期升序、同日 USER 后 GLOBAL 的顺序逐行初始化并 SELECT FOR UPDATE 锁定桶。桶缺失时以唯一主键执行并发安全插入，按上海业务日选择同一生效版本的额度配置，建桶时冻结 limit_count。当日改配置次日生效，包括当日首次创建的个人桶。配置缺失拒绝发送。
2. 两桶均满足 reserved + sent < limit_count 时同事务各加一 reserved，并更新 CHECKED → RESERVED。否则两桶不动，按 §4 提交拦截终态、分类与事件。在同一锁序检查当前桶是否因跨日 UNKNOWN 冻结。冻结属于临时不可用，按 SERVICE_UNAVAILABLE 处理，计数不变且不记额度超限。领取发送权时复查冻结状态、截止与日期，跨日锁齐新旧桶，释放旧预扣并尝试新预扣；新日不足则提交释放并标记 BLOCKED，按 §4 记录拦截。条件更新 RESERVED → SENDING 恰好一行才可在提交后发送。发送权由尝试 ID、send_epoch、bucket_day、操作截止共同限定。适配器在交接边界核对有效权标及业务日，权标在当地午夜或操作截止中较早时点失效。能证明未发送时撤销旧权并迁移后再申请；状态未知时禁止重新领权。
3. 有发送证据时同事务将两桶 reserved 各减一、sent 各加一，置 SENT。证明未发送只释放一次。SENDING 宕机或证据不明转 UNKNOWN，保留两桶占用，禁止重发。UNKNOWN 归属未明时冻结受影响日期及范围的桶新增发送并告警，配置与对账恢复按 10 执行。确知日期后按同一锁序归集到实际日并追加 014，发现异常跨日实发须留事件并处置，不能以事后迁移替代发送前额度检查。计数不能为负。死锁只重试未提交的本地事务。
4. 识别、交付及保存锁同一 003 行。识别受理时若 active_op_id 已指向未终结操作，同键返回原操作，不同键拒绝新识别。确认交付校验 active_op_id、截止和 base_version 后切换 current_result_id 并递增 version。重复确认读取原操作状态。识别或菜谱操作进入 DELIVERED、FAILED、TIMEOUT 或 CANCELLED 时，仅当 active_op_id 仍等于该操作才释放占用。已释放或已替换后的迟到写入不得恢复占用、切换版本或覆盖 last_recognition_id。保存先查同账户 009，再核验当前 008；插入 009 与 SAVED 事件同事务。唯一键碰撞返回该账户已有记录，更新版本不能使旧结果被首次保存。

006 增建 (bucket_day,state,user_id)，005 对 result_id 的唯一索引支持本人过期定位。日桶删除须同时满足留存期已满、reserved=0、对应日及范围无 RESERVED/SENDING/UNKNOWN 尝试。014 在锁定 006、按序锁齐相关桶后，同事务记录证据、前后值并更新状态及计数。已确认发送的跨日更正只迁移归属，个人与全局各自跨日合计守恒；UNKNOWN 核实后仅执行一次原预扣的确认或释放。更正记录本身永不产生新调用计次。相同 correction_id 和内容重放返回原结论，异内容拒绝。

## 6. 初始化数据

首版种子清单由项目组自编，按版本记录来源、编制人和许可。依据 02 已确认的十一项规范名录入 011、013，包括盐、食用油、酱油、醋、料酒、白糖、淀粉、胡椒粉、花椒、辣椒粉、清水。012 将生抽、老抽指向酱油。葱、姜、蒜、新鲜辣椒可作为普通食材，不能列入 013。字典外自由文本仍可精确匹配。

在联调前完成导入，并核对版本记录及使用许可。导入程序先检查归一后的名称冲突、悬空别名及白名单差集，再以稳定标识在单事务按 011 → 012 → 013 写入。相同版本重跑应内容一致；内容变化须新版本。联调前核对十一项与两项别名，模拟失败验证无半批次数据。

### TBL-016 一期图库（REQ-007）

`gallery_image` 用 SHA-256（类别和 NFC 规范化名称）作为主键，保留 `kind`、`name`，状态 `QUEUED`、`DISPATCHED`、`REVIEW`、`PUBLISHED`、`REJECTED`，并存持久化 `file_id`、模型请求标识、耗时和更新时刻。`gallery_batch` 按 UUID 固定批次输入摘要。`gallery_batch_item` 用批次 UUID 和图片键作为联合主键，同图可由多批复用。表定义见 `006-gallery.sql`。

`gallery_image_name`（007，`007-gallery-alias.sql`）保存一张图库记录除主名外的别名：`image_key`、`kind`、`name`（NFC 规范化、最长 64 字符）、`created_at`；主键 `(image_key, name)` 保证同图重挂同名幂等，唯一键 `(kind, name)` 保证同一类别下一个名称只指向一张图。应用层在设置别名与提交新图主名时同时校验不得与另一张图的主名或别名冲突；`gallery_image.name` 保留为主名。查图按 `kind` 隔离并只返回 `PUBLISHED`。首版同义词清单在 `apps/server/src/main/resources/db/seed/gallery-aliases.json`，由服务端 `seed-gallery` 命令（`GalleryAliasSeed`）幂等写入现有库；清单覆盖现有 60 张图，共 125 条别名，无常见别名的白萝卜、冬瓜、牛肉保留空列表。

CHG-036 自动补图凭据使用不同签名用途，入库仅插入缺失的 `RECIPE` 并置 `PUBLISHED`。网上照片的 `provider_request_id` 保存 `commons:<页面ID>` 以追溯来源。云存储按图片键保留自动补图占用及结果，客户端回执丢失后可在下次打开时找回同一张图。现有批次的手工状态转换继续适用。

CHG-037 同样为缺失且符合识别范围的 `INGREDIENT` 自动发布。食材名使用现有字典，类别参与图库键和回执校验，同名菜谱与食材图各自占用和发布。
