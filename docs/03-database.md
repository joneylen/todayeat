# 今天吃啥 数据库设计

> 版本：v0.1\
> 状态：评审中\
> 最后更新：2026-12-25\
> 关联文档：[SDD](./00-sdd-guide.md)、[产品需求](./01-prd.md)、[技术架构](./02-architecture.md)\
> 评审：Trae 待评审，Cooper 裁决，Len 定稿。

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

## 4. 字段、状态与清理

除原图 7 天为已定规则，以下期限均为建议值待 Len 确认。到期先拒绝业务读取，再按索引分批清理。技术引用按账户与标识联合校验，在事务内维护。不同期限的表独立清理，禁止级联删除已保存快照或未对账账本。

| 表 | 字段、键及状态 | 保留与清理 |
| --- | --- | --- |
| 001 | id ID PK，app_id S，openid_lookup H（服务端带密钥摘要，支持相等查找），UK(app_id,openid_lookup)。有效账户以行存在表示。 | 内测期间保留，经核实的删除请求或内测结束后 7 天内按 10 清理。 |
| 002 | token_hash H PK，user_id ID，expires_at T，revoked_at T?。有效条件为未撤销且未到期。 | 固定 24 小时有效，到期或撤销后次日批删。 |
| 003 | id ID PK（客户端选图时生成，全局唯一），user_id ID，state S（NEW/UPLOADED/EDITABLE/CLOSED），last_recognition_id ID?，recognition_ms N?，active_op_id ID?，current_result_id ID?，version N=0，updated_at T。当前结果可在流程已关闭后自然过期。 | 最后活动后 30 天批删，已保存结果独立保留。 |
| 004 | flow_id ID PK，object_key VARCHAR(255)? UK，file_hash H，mime S，byte_size N，uploaded_at T，expires_at T，state S（READY/DELETE_PENDING/DELETED）。 | 上传成功起 7 天禁读，删除对象确认后置空键并保留清理状态至流程清除。删除失败保留键重试，扫描孤立对象。 |
| 005 | id ID PK，user_id ID，flow_id ID，kind S（RECOGNIZE/GENERATE/RETRY/REPLACE），request_key ID，input_hash H，base_version N，state S（RUNNING/CANDIDATE/DELIVERED/FAILED/TIMEOUT/CANCELLED），received_at T，deadline T，response_at T?，outcome S?，payload JSON?（恢复用候选食材或最终清单），UK(user_id,request_key)。 | 元数据 30 天，清单仅保留当前操作所需，最长 30 分钟后置空。 |
| 006 | id ID PK，user_id ID，operation_id ID，seq TINYINT UNSIGNED（1 或 2），state S（CHECKED/RESERVED/SENDING/SENT/RELEASED/UNKNOWN），bucket_day DATE，intent_at T?，sent_at T?，evidence_ref S?，outcome S?，model S，timing JSON?（分段毫秒），usage_data JSON?，amount DECIMAL(16,6)?，currency CHAR(3)?，price_version S?，validation S?，updated_at T，UK(user_id,operation_id,seq)。已确认发出的终态仍用 SENT，结果在 outcome。 | 终结后 90 天，UNKNOWN 或未释放预扣保留至对账终结再起算。 |
| 007 | bucket_day DATE，scope S（USER/GLOBAL），owner_id ID（全局用保留的全零 UUID），limit_count N，reserved N=0，sent N=0，PK(bucket_day,scope,owner_id)。 | 窗口结束后 90 天且关联占用已结清方可批删。 |
| 008 | id ID PK（服务端结果凭据），user_id ID，flow_id ID，operation_id ID UK，base_version N，state S（CANDIDATE/CURRENT/INVALID），ingredients JSON，recipe JSON，expires_at T。recipe 含菜名、配料角色与用量、自备标记、顺序步骤和配料引用。 | 签发起 30 分钟。切换时原版本失效，到期删除正文；保存失败不续期。 |
| 009 | user_id ID，result_id ID，ingredients JSON，recipe JSON，PK(user_id,result_id)。快照结构同 008，行存在即已保存。 | 内测期间保留，按核实的删除请求或内测结束后 7 天内清理。无图片引用。 |
| 010 | flow_id ID，event_kind S，reason S（无分类时空串），PK(flow_id,event_kind,reason)。event_kind 取 UPLOAD_START/LIST_SHOWN/CONFIRM/RECIPE_SHOWN/SAVED/RECOGNIZE_START/GENERATE_START/CALL_REQUEST/STAGE_FAIL_RECOGNIZE/STAGE_FAIL_GENERATE/BLOCKED。 | 事件首次写入时间起 90 天后删除。不写用户、内容或凭据。 |
| 011 | id ID PK，canonical S UK，seed_version S，source VARCHAR(160)，license_note VARCHAR(160)。行存在即启用。 | 全部有效种子随版本保留，变更经评审和迁移。 |
| 012 | match_name S PK，ingredient_id ID，seed_version S。含规范名自身，因此所有匹配词共享唯一命名空间。 | 同 011，退役词随版本事务更新。 |
| 013 | ingredient_id ID PK，seed_version S。行存在表示该规范项具有白名单资格。 | 同 011，只按已批准名单变更。 |

脱敏应用日志建议保留 14 天，由 10 轮转清除。流程留存不足以支持较长的账本对账时，006 的证据引用、日桶键和账户内部 ID 独立可查。禁止将供应商原始响应作为证据正文。

## 5. 索引与事务

除上表主键和唯一键外，002 建 (user_id)、(expires_at)，003 建 (user_id,updated_at)、(updated_at)，004 建 (state,expires_at)，005 建 (flow_id,state)、(deadline)，006 建 (state,updated_at)、(bucket_day,user_id)，007 以主键日期前缀清理，008 建 (flow_id,state)、(expires_at)，009 建 (user_id,created_at)，010 建 (event_kind,created_at,flow_id)，012 建 (ingredient_id)。001、011、013 的等值匹配使用已列键。按日期统计以各事件首次发生日为准，流程跨日漏斗按开始上传日圈选同一批流程。

1. 按 005 的账户及请求键抢占操作，再以 006 唯一键插入或取回尝试。同键不同输入拒绝。每次计数事务先锁尝试行，再按日期升序、同日 USER 后 GLOBAL 的顺序逐行初始化并 SELECT FOR UPDATE 锁定桶。桶缺失时以唯一主键执行并发安全插入，配额配置缺失拒绝发送。
2. 两桶均满足 reserved + sent < limit_count 时同事务各加一 reserved，并更新 CHECKED → RESERVED。否则两桶不动并记录拒绝原因。领取发送权时复查截止与日期，跨日锁齐新旧桶，释放旧预扣并尝试新预扣；新日不足则提交释放并标记 RELEASED。条件更新 RESERVED → SENDING 恰好一行才可在提交后发送。
3. 有发送证据时同事务将两桶 reserved 各减一、sent 各加一，置 SENT。证明未发送只释放一次。SENDING 宕机或证据不明转 UNKNOWN，保留两桶占用，禁止重发。确知实际发送日期不同时按同一锁序归集到实际日，记录更正；归属不明保持 UNKNOWN。计数不能为负。死锁只重试未提交的本地事务。
4. 交付及保存锁同一 003 行。确认交付校验 active_op_id、截止和 base_version 后切换 current_result_id 并递增 version。重复确认读取原操作状态。保存先查同账户 009，再核验当前 008；插入 009 与 SAVED 事件同事务。唯一键碰撞返回该账户已有记录，更新版本不能使旧结果被首次保存。

## 6. 初始化数据

首版建议由项目组自行整理，依据 02 已确认的十一项规范名录入 011、013：盐、食用油、酱油、醋、料酒、白糖、淀粉、胡椒粉、花椒、辣椒粉、清水。012 将生抽、老抽指向酱油。葱、姜、蒜、新鲜辣椒可作为普通食材，不能列入 013。字典外自由文本仍可精确匹配。

导入前由 Len 核对种子清单的编制人、来源、使用许可和版本。导入程序先检查归一后的名称冲突、悬空别名及白名单差集，再以稳定标识在单事务按 011 → 012 → 013 写入。相同版本重跑应内容一致；内容变化须新版本。联调前核对十一项与两项别名，模拟失败验证无半批次数据。

### 待确认事项

| 影响 | 建议默认值 | 负责人 | 最晚节点 |
| --- | --- | --- | --- |
| 隐私、排障与对账窗口 | 按 §4 各期限，未结清占用延长至对账完成 | Len | 03 定稿前 |
| 种子许可与可重复导入 | 项目自编、版本化来源记录，联调前导入 | Len | 03 定稿前确认来源及许可 |
| 会话与结果恢复窗口 | 会话 24 小时、结果 30 分钟，与 04 联审 | Len | 03 定稿前确认存储支持，04 定稿前定值 |
