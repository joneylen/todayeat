# 今天吃啥 任务拆解与排期

> 版本：v1.2\
> 状态：已定稿\
> 最后更新：2026-12-27\
> 评审：Trae 完成首轮评审与关闭复核，08 的两处补改已完成。Cooper 终审通过，Len 于 2026-12-25 确认定稿。 整合评审按 Cooper 裁决修订，Trae 复核已关闭（INT-001 至 INT-012）。CHG-008 修订待复核。\
> 关联文档：[SDD](./00-sdd-guide.md)、[产品需求](./01-prd.md)、[架构](./02-architecture.md)、[库表](./03-database.md)、[接口](./04-api.md)、[后端](./05-backend-standards.md)、[小程序](./06-miniapp-standards.md)、[管理端](./07-admin-standards.md)、[验收](./09-testing-acceptance.md)、[部署运维](./10-deployment-ops.md)、[变更记录](./CHANGELOG.md)

## 1. 拆解原则

按 00 先过文档门禁再写业务代码。备案、外部材料核实和选型准备可尽早启动。任务表的依赖为完成依赖，阶段门禁另按 §4 执行。验收凭证关联 TC、结果和复测记录，接口与库表编号沿用 03、04。表中每项仅列一个签收角色。Len 在各任务启动前完成实名指派，并将责任清单关联至本节，其他参与端按交付范围协作。状态初始待办，已完成部分以相应评审或验收凭证更新。

## 2. 任务清单

| 编号 | Phase | 任务与追溯 | 签收角色 | 依赖 | 完成标准 |
| --- | --- | --- | --- | --- | --- |
| TASK-001 | 0 | 00–10 定稿、00 审批证据及整合复核 | Len | — | TC-001 |
| TASK-002 | 1 前置 | AppID、HTTPS 域名与请求域名配置（开发及真机接入所需，REQ-001/002） | 运维 | — | TC-002 配置与联网 |
| TASK-003 | 1 前置 | 多模态模型选型评测、发送证据和用量（REQ-003/004/006，API-003 至 005，TBL-006） | 后端 | 001 | TC-003，提交 Len 核准的评测报告 |
| TASK-004 | 1 | 后端初始化，锁定补丁、实编、SQL 迁移及 CI（05、TBL-015） | 后端 | 001 | TC-004 |
| TASK-005 | 1 前置 | 联调前导入版本化种子（REQ-003/004，TBL-011 至 013） | 后端 | 001、004 | TC-005 |
| TASK-006 | 1 | 微信会话、账户归属与内测准入拒绝（REQ-001，API-001，TBL-001/002，04 INTERNAL_ACCESS_DENIED，10 §1） | 后端 | 002、004 | TC-006，并按 04、10 拒绝未准入且不签发会话 |
| TASK-007 | 1 | 流程及原图上传、过期与清理（REQ-002，API-002/008，TBL-003/004） | 后端 | 002、004 | TC-007、TC-008 |
| TASK-008 | 1 | 模型网关、日桶、预扣、重试及更正（REQ-006，API-003 至 005，TBL-005/006/007/014） | 后端 | 003、004、006 | TC-009、TC-010、TC-011 |
| TASK-009 | 1 | 同步识别与结构化菜谱、交付、换一道、超时只读核对、识别互斥及确认页恢复（REQ-003/004，API-003 至 006、API-009，TBL-003/005/008/011 至 013） | 后端 | 005、007、008 | TC-012、TC-013、TC-014、TC-015、TC-025，并落实 04 API-009、识别占用与最终确认清单恢复 |
| TASK-010 | 1 | 手动保存与跨会话重放（REQ-005，API-007，TBL-003/008/009） | 后端 | 006、009 | TC-016 |
| TASK-011 | 1 | 真实展示与产品统计、指标只读查询和导出脚本、失败及超限分类（REQ-002 至 006，API-008，TBL-010） | 后端 | 007、008、009、010 | TC-017 |
| TASK-012 | 1 | 小程序工程、登录、内测未准入、权限、选图及上传（REQ-001/002，API-001/002/008） | 小程序 | 001、002 | TC-006、TC-007、TC-018，并实现未准入入口、彻底退出回入口和切后台保留当前页 |
| TASK-013 | 1 | 小程序识别纠错、预算、候选确认、超时核对、确认页恢复、换一道与保存（REQ-003 至 006，API-003 至 009） | 小程序 | 001、012 | TC-012、TC-014、TC-015、TC-016、TC-017、TC-018、TC-019，并落实超时后先核对、过期或改食材回确认页 |
| TASK-014 | 1 | 联调、真机和封闭内测，确认额度及安全余量（REQ-001 至 006） | 测试 | 002、005–013、015、019 | TC-002 两段、TC-018、TC-019、TC-020、TC-021，提交联调、真机及内测结果 |
| TASK-015 | 1 | 私有部署、恢复演练、容量评测、周期清理、对账扫描、更正执行脚本及内测准入开关核验（02 §7、05、10，TBL-004/014/015） | 运维 | 002、004、007–013 | TC-020、TC-027，并核验未准入账户被 04 拒绝 |
| TASK-016 | 2 | 管理端及权限、内容安全、完整限流和成本、历史能力（01 §3、07） | Len | Phase 1 门禁 | TC-022 |
| TASK-017 | 3 | 审核、公开发布、种子用户验证（01 §3、09 §4） | Len | Phase 2 门禁 | TC-023 |
| TASK-018 | 4 | 增长需求立项与评审（00 §7） | Len | Phase 3 门禁 | TC-024 |
| TASK-019 | 1 前置 | 小程序与服务器域名备案、类目、隐私与 AI 要求核实（REQ-001/002） | Len | — | TC-002 外部资质证据 |
| TASK-020 | 1 | TASK-014 签收后关闭准入、完成退出清理与留证（02 §7、10） | 运维 | 014 | TC-026 |

TC-002 保留 09 的用例编号，在本任务表分段签收。

- **配置与联网（TASK-002）**。核对开发环境的 AppID、HTTPS 域名与请求域名配置，验证接入所需的网络连通性。TASK-006、TASK-007、TASK-012 的接入前置条件以本段通过为准。
- **外部资质证据（TASK-019）**。核对备案、类目、隐私与 AI 要求的适用证据和开放范围。TASK-014 须同时满足两段，联调时再按 09 完成真机登录与 HTTPS 上传验证。

## 3. 阶段与相对顺序

Phase 0 完成文档评审和跨文档核对。Phase 1 启动工程、资质和模型评测，后端与小程序按 04 并行实现，联调前完成种子导入。关键路径为工程与双端实现汇合 → TASK-015 私有部署与恢复演练 → 私有联调和真机验证 → 通过内测准入门禁 → 封闭内测 → TASK-020 退出清理 → Phase 1 门禁。TASK-019 的外部事项并行推进，只约束适用的真机联调、内测与发布门禁。TASK-008 从独立适配器评测 TC-003 取得已核准的方案、证据和样例。TASK-003 不依赖已实现的应用或真机链路，完整 30 秒验证由 TASK-014 的 TC-019 完成。选型未通过时可先用替身实现接口，接入真实模型须等方案核准。Phase 2–4 依序按门禁推进。

## 4. 里程碑与门禁

| 里程碑 | 可进入下一步的证据 |
| --- | --- |
| 规范就绪 | TASK-001 通过，归档 00 审批证据、01–10 评审结论与整合修订复核结果。 |
| 联调就绪 | 技术验证、种子导入与双端实现就绪，TASK-015 部署通过，TASK-019 真机联调适用要求可核对。 |
| 内测就绪 | TASK-014 在联调完成后检查真机主链路、异常、配额、安全余量、超时核对、确认页恢复和内测批准，未准入账户不能进入选图，通过才开启封闭内测。 |
| Phase 1 结束 | TASK-014 内测结果与缺陷归档，TASK-020 退出清理通过，阶段结束时统一签收 TC-026 和 09 的 Phase 1 门禁。 |
| 补全、上线及增长 | 依序取得 TC-022、023、024 结果。 |

| 后续任务 | 执行要求 | 负责人 | 节点 |
| --- | --- | --- | --- |
| 并行人力与验收责任 | 按表中唯一签收角色实名指派，按依赖排期 | Len | 各任务启动前 |
| 备案及真机联调入口 | 立即查状态，以实际回执和许可决定排期 | Len | 真机联调前 |
| 09 验收用例对齐 | 本次按任务约束不改 09。CHG-008 的 API-009、确认页恢复、识别互斥和内测未准入须另文补入 09 后再作为验收门禁 | Len | 文档复核关闭前 |

## 5. 首批工程与会话执行记录

2026-12-28，分支 `joneylen/phase1-dev` 从主干 `f44c19b` 实施。自动化使用隔离容器、`todayeat_it` 测试库、合成配置和微信替身。

| 任务 | 本地证据 | 待签收内容 |
| --- | --- | --- |
| TASK-004 / TC-004 | Java 21.0.12.1、Spring Boot 4.0.10、Maven Wrapper 3.3.4 固定 Maven 3.9.16、MySQL 8.4.13。空库、从 001 升级、重跑、STARTED 恢复、结构及摘要失配停止均通过。新增 GitHub Actions 工作流。 | 托管 CI 检查和工程签收。 |
| TASK-005 / TC-005 | `seasoning-001` 两次导入结果一致：11 项白名单、13 条名称映射（含生抽、老抽），别名冲突时全批回滚。 | 确认编制人和使用许可，导入联调库。 |
| TASK-006 / TC-006 | API-001 新登录、凭证错误、上游故障、并发开户、密钥轮换、账户隔离、24 小时到期和撤销通过。未准入只保留身份映射，撤回名单立即拦截已有会话。 | TASK-002 的批准配置和真机、真实微信；F／O／R 越权随对应接口测试。 |
| TASK-012 / TC-006、TC-007、TC-018 | Node.js 22.24.0、npm 10.9.9、TypeScript 5.9.3、微信 API 类型 5.3.2。登录失败与重试、403 专用状态、内存会话、选图、取消与权限提示通过替身测试。 | 微信开发者工具原生运行、真机生命周期和设备矩阵、图片处理、上传及 PUT multipart 验证。 |
| TASK-015 | 只读核查仓库部署资料和 Docker 上下文。已确认本机开发资源可用，未取得获授权的封闭内测目标、访问方式、HTTPS 主机、隔离数据配置或已批准名单。 | 依 §2 推进前置任务后，验证部署、DNS/TLS、真实准入、恢复和容量。 |

后端容器在 `/workspace/apps/server` 执行 `sh ./mvnw -B -ntp clean verify dependency:tree -DoutputFile=target/dependency-tree.txt`，输出 `BUILD SUCCESS`，2 项 Test 与 11 项 IT，失败、错误和跳过均为 0。报告及依赖树位于 `apps/server/target/`，打包产物为 `todayeat-server-0.1.0-SNAPSHOT.jar`。在同一隔离测试库用 JAR 执行 `migrate`、`seed`、`seed`，输出三条 `Database command complete`。用合成应用参数在容器内启动 JAR，健康检查返回 `UP`，空对象登录返回 400 `INVALID_INPUT`，无会话访问业务路径返回 401 `SESSION_EXPIRED`。

小程序容器在 `/workspace` 执行 `npm ci --no-audit --no-fund` 与 `npm run test:miniapp`，构建生成 `apps/miniapp/miniprogram/`，4 项测试通过、0 项失败、0 项跳过。本机检测到微信开发者工具 2.02.0。

从仓库根目录使用 PowerShell 复跑。测试账号为一次性合成配置，等 MySQL 就绪再执行后端验证。

```powershell
docker network create todayeat-phase1-dev-test
docker run --rm -d --name todayeat-phase1-dev-db --network todayeat-phase1-dev-test -e MYSQL_DATABASE=todayeat_it -e MYSQL_USER=integration -e MYSQL_PASSWORD=integration-only -e MYSQL_RANDOM_ROOT_PASSWORD=yes mysql:8.4
docker exec todayeat-phase1-dev-db mysqladmin ping --silent
docker run --rm --network todayeat-phase1-dev-test -e 'TODAYEAT_IT_DB_URL=jdbc:mysql://todayeat-phase1-dev-db:3306/todayeat_it?allowPublicKeyRetrieval=true&sslMode=DISABLED' -e TODAYEAT_IT_DB_USER=integration -e TODAYEAT_IT_DB_PASSWORD=integration-only --mount "type=bind,source=$($PWD.Path),target=/workspace" -w /workspace/apps/server maven:3.9-eclipse-temurin-21 sh ./mvnw -B -ntp clean verify dependency:tree '-DoutputFile=target/dependency-tree.txt'
docker run --rm --mount "type=bind,source=$($PWD.Path),target=/workspace" -w /workspace node:22-bookworm-slim sh -ec 'node -v; npm -v; npm ci --no-audit --no-fund; npm run test:miniapp'
docker stop todayeat-phase1-dev-db
docker network rm todayeat-phase1-dev-test
```

- 09 §2 的 TC-006 尚缺开关关闭、未准入不签发、撤回名单后业务拒绝的验收步骤。已按 04 §3、05 §4、10 §1 补自动化，09 仍按本文件 §4 后续对齐。跨账号 F／O／R 和 TC-002 两段证据分别随业务接口和真机接入验证。
- 00 §4 指向 02 的包管理工具选型，02 §2 未锁定具体工具。首批沿用现有 Node 22 容器并使用 npm workspace，CI 跟随 GitHub 托管。08 §2 的 TASK-015 仍依赖 TASK-002、004、007–013，提前交付仅含会话的隔离联调入口需要确认节点与目标。
- Len 确认真实 AppID、域名、体验成员、后端名单与受控账户核对方式、备案及隐私证据；运维确认部署目标、权限、DNS/TLS、独立数据和运行身份。模型、价格、个人和全局额度及安全余量按 02 §7、09 §2.2 和 §3 评测签收。结果核对后的页面动作及切回前台时点仍见 01 §9、06 §5。

### TASK-021 一期图库（REQ-007，API-010 至 API-012，TBL-016）

完成只读命中、通用占位、受限后端队列、同名去重和人工复核发布，按 TC-028 验证。真实批量执行以当前赠送额度和首小批实际抵扣为门禁。

CHG-036 扩展 TASK-009、TASK-021。落实家常菜优先及异步补图、默认图、唯一云存储占用、图片自动发布与后续读取，按 TC-013、TC-028 验收。

CHG-037 扩展 TASK-021 至已识别食材，以同一补图流程覆盖确认页，按 TC-028 验收。
