# 今天吃啥 部署与运维

> 版本：v1.2\
> 状态：已定稿\
> 最后更新：2026-12-27\
> 评审：Trae 完成首轮评审与关闭复核，08 的两处补改已完成。Cooper 终审通过，Len 于 2026-12-25 确认定稿。 整合评审按 Cooper 裁决修订，Trae 复核已关闭（INT-001 至 INT-012）。CHG-008 修订待复核。\
> 关联文档：[产品需求](./01-prd.md)、[技术架构](./02-architecture.md)、[数据库设计](./03-database.md)、[接口](./04-api.md)、[后端规范](./05-backend-standards.md)、[任务](./08-tasks.md)、[验收](./09-testing-acceptance.md)、[变更记录](./CHANGELOG.md)

## 1. 环境说明

| 环境 | 用途 | 隔离 |
| --- | --- | --- |
| 开发 | 本地开发与替身验证 | 测试凭据与合成素材。 |
| 测试与封闭内测 | 契约、迁移、真机与内测 | 自动化使用独立 MySQL 8 测试库，内测使用独立账号、配置、库与私有对象命名空间，按批准名单开放。 |
| 生产 | Phase 3 审核后上线 | 独立凭据、数据库与对象空间，单独授权。禁用测试开关。 |

AppID、HTTPS 域名、证书、请求域名配置、小程序及服务器域名备案归 Len 协调。登记适用要求、回执、有效期、负责人及核验日期。微信类目、用户隐私指引、AI 内容要求及内测和公开适用范围由 Len 核实。生产开放以 Phase 2 内容安全生效和审核通过为门禁。

内测准入用受控部署配置维护，使用环境独立的访问开关与匿名内部账户标识批准名单。Len 审批名单和开关版本，运维负责人发布并核验所有入口加载了同一版本，记录生效时间和审批引用。认证并映射内部账户之后校验已批准账户。未准入或开关关闭时，API-001 不签发会话，已持有会话的后续请求返回 04 的 INTERNAL_ACCESS_DENIED；两种情况都不创建流程、上传、模型调用或保存。允许保留登录时的账户映射。客户端停留入口未准入状态。关闭时停止新请求并按 TASK-020 清理。配置存入受控环境目录，不作为 03 新表。

## 2. 部署架构与流程

从单 Spring Boot 服务、单 MySQL 8 和私有对象存储起步。HTTPS 入口限制请求暴露范围，数据库与对象存储通过受控网络访问。客户端仅使用业务 API，数据库只允许服务、迁移和受控运维角色所需访问。服务和脚本分别设最小权限。上传及同步操作的入口、客户端和下游超时配置按 04、09 对齐，禁止网关自动重放模型请求。

CI 用 Java 21、锁定 Spring Boot 补丁及 Maven Wrapper 从干净库迁移到目标版本，导入种子，运行 Test 与 MySQL 8 IT、契约验证和打包。检查升级与脚本中断恢复。保留测试报告、脚本摘要、版本与产物，任一组缺失或失败阻断合入及部署。运行账号无迁移修改权。运维审批后用专用账号按 TBL-015 执行受控 SQL，STARTED 残留按 05 核实后恢复。

## 3. 配置与环境变量

| 配置组及候选键 | 用途与校验 |
| --- | --- |
| TODAYEAT_WX_APP_ID、TODAYEAT_WX_APP_SECRET | 按环境绑定微信应用；缺配置阻止服务启动。 |
| TODAYEAT_DB_URL、TODAYEAT_DB_USER、TODAYEAT_DB_PASSWORD | MySQL 连接、账号、密码；迁移与运行使用不同身份。 |
| TODAYEAT_OPENID_LOOKUP_KEYS、TODAYEAT_OPENID_LOOKUP_WRITE_VERSION | 支持按 03 双读和统一切写，受控保留仍有账户使用的旧版本。 |
| TODAYEAT_OBJECT_ENDPOINT、TODAYEAT_OBJECT_BUCKET、TODAYEAT_OBJECT_ACCESS_KEY、TODAYEAT_OBJECT_SECRET_KEY | 私有读写、删除与生命周期，凭据按角色分离。 |
| TODAYEAT_MODEL_ENDPOINT、TODAYEAT_MODEL_ID、TODAYEAT_MODEL_KEY | 模型适配与认证。上线前核对发送证据及用量能力。 |
| TODAYEAT_QUOTA_CONFIG_PATH、TODAYEAT_QUOTA_CONFIG_VERSION、TODAYEAT_BUDGET_SAFETY_MS | 前两项指向并校验审批发布的版本化配置。安全余量为非负整数毫秒，按 09 验收定值。 |
| TODAYEAT_PRICE_CONFIG_PATH、TODAYEAT_PRICE_VERSION | 指向版本化计价文件，含币种、用量单位、模型及已确认的十进制单价。 |
| TODAYEAT_CLEANUP_BATCH_SIZE、TODAYEAT_CLEANUP_INTERVAL_MS | 正整数，控制单批数量和轮询间隔。 |
| TODAYEAT_INTERNAL_ACCESS_ENABLED、TODAYEAT_INTERNAL_ACCESS_OPEN、TODAYEAT_INTERNAL_ALLOWLIST_PATH | 布尔值和经批准名单的受控路径，仅用于内测环境。`TODAYEAT_INTERNAL_ACCESS_OPEN=true` 时跳过名单校验，允许全部已登录微信账户进入业务接口，仅用于体验版测试，正式发布前必须关闭。 |

运维负责人在部署配置落地时，将本节配置键与 05 的类型化配置对象对齐并验证。会话 24 小时、结果 30 分钟、原图 7 天为契约常量，清理调度不得改变它们。秘密由部署密钥配置注入，不进入仓库、镜像、日志或客户端。轮换按审批、版本并行、验证、淘汰记录执行。泄露时吊销受影响凭据、切换新值、核查调用和数据范围，必要时暂停入口并由 Len 确认恢复。

额度配置使用受控版本文件，记录版本号、内容摘要、Asia/Shanghai 生效业务日、个人及全局限额。申请经 Len 审批后发布，支持预装下一日版本。各实例启动校验预期配置版本和摘要，按业务日选择唯一有效项，跨日切换前由运维核对一致性。配置不全或版本不一致时暂停模型发送并告警，保留已有菜谱的展示及保存路径。当日新建和已冻结桶均使用当日版本。回退作为未来业务日的新版本发布，不覆盖既有桶。发布与回退演练执行 TC-009。

### 3.1 首批会话工程配置

- `TODAYEAT_OPENID_LOOKUP_KEYS` 使用逗号分隔的 `版本:Base64编码密钥`，每把密钥解码后至少 32 字节，写版本必须在清单中。生产值由受控渠道注入。
- 准入文件每行一个内部账户 UUID，可留空行。部署时原子替换文件，业务请求重新读取名单。开关默认关闭，开关变更通过运维发布应用配置。名单有误时拒绝业务能力，进入服务不可用分类。
- 在隔离库用单独迁移账号执行 `java -jar todayeat-server-0.1.0-SNAPSHOT.jar migrate`。迁移核验使用 `CREATE TEMPORARY TABLES` 权限。用经确认的 `TODAYEAT_SEED_AUTHOR`、`TODAYEAT_SEED_LICENSE_NOTE` 执行同一 JAR 的 `seed` 命令。切换到无 DDL 权限的运行账号启动应用。
- 小程序构建从受控环境读取 `TODAYEAT_MINIAPP_APP_ID` 和 `TODAYEAT_MINIAPP_API_BASE`。后者是批准的 HTTPS 主机加 `/api/v1`。执行 `npm run build:miniapp` 后导入 `apps/miniapp/miniprogram/`。仓库默认 AppID 为 `touristappid`，API 基址留空。

### 3.2 本地会话联调

在开发 worktree 使用 PowerShell 执行下列命令。启动脚本复用已运行的 `todayeat-dev` MySQL、网络和构建缓存，在主库 `todayeat` 迁移及导入合成种子。测试脚本只打印健康结果、状态码和业务错误码。

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File deploy/start-local-session.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File deploy/test-local-session.ps1
docker compose -f deploy/docker-compose.yml ps
```

- 后端容器通过 `unless-stopped` 持续运行，宿主 API 为 `http://127.0.0.1:18080/api/v1`。本地配置及会话测试名单位于忽略目录 `deploy/.local-session/`。Maven 的 `local-session` profile 将替身打包到专用产物，标准包保留真实微信适配器。
- 回环开发服务可通过 `TODAYEAT_LOCAL_IMAGE_DIRECTORY` 指定私有图片目录，缺省使用现有容器内的 Java 临时目录子目录 `todayeat-local-images`。该目录随原容器保留，适用于回环合成图片验收。
- 回环服务已运行时，执行 `npm run preview:miniapp`，再用本机微信开发者工具的游客项目编译 `apps/miniapp/miniprogram/`。预览产物自动用合成允许账号发起 API-001，成功后进入拍照和相册入口。回环预览预设关闭合法域名校验，HTTP 仅允许使用 `127.0.0.1`。测试默认输出到 `apps/miniapp/target/test/`，普通构建须显式配置回环会话才会启用本地凭据。手机上的回环指向手机自身。
- 真机临时预览用 `preview:miniapp:phone` 构建独立产物，显式配置电脑的局域网 API 地址。入口通过主机临时代理取得本地合成账户会话。代理只接收电脑当前 IPv4 子网的连接，转发登录、图片上传及识别所需路由，并只接受通过该入口取得的会话和建立的流程。停止代理可关闭开发入口，正式构建仍沿用微信登录和合法域名校验。
- 本次代理只监听 `192.168.1.2:18081`，接受 `192.168.1.0/24` 的请求。关闭时读取 `deploy/.local-session/phone-preview.pid`，确认该 PID 的进程命令包含 `deploy/phone-preview.cjs` 后用 `Stop-Process -Id` 停止。如管理员另行添加了本次作用域的入站规则 `Todayeat dev phone preview TCP 18081`，同时删除该规则。
- 方案 B 仅在本地/体验构建启用 CloudBase 业务调用。回环服务用 `TODAYEAT_MODEL_MODE=cloudbase-task`，任务密钥和 AppID 只放在忽略目录或云函数环境变量。云函数 `todayeatModel` 必须保持非公开，超时需覆盖 30 秒业务预算，并配置集合 `todayeat_model_task` 的仅管理端权限。识别任务摘要绑定上传原图像素字节的 SHA-256，与小程序随后读出并交给云函数的同一文件一致；服务端去元数据后的存储字节只用于保存，不作为识别票摘要。普通构建继续正式登录，默认不打开业务云调用。
- 预览包上传时自动取得局域网会话。识别原文件达到 96 KiB 时使用 `wx.cloud.CDN` 的 `filePath` 类型。云函数把微信返回的 `vweixinf.tc.qq.com` 临时地址映射到 `https://wxapp.tc.qq.com` 的同一路径，取回原始字节并校验任务摘要。云函数记录图片读取或摘要校验失败的阶段和任务 ID，排障日志不记录完整地址或图片内容。
- 食材识别调用 `hy4-flash` 时关闭默认深度思考，使用图片和简短结构化答案。带用户身份的 CloudBase 实例使用任务的剩余时间作为模型请求超时，任务票的 30 秒总预算继续生效。SDK 连接、读取超时计为 `TIMEOUT`。日志区分模型请求、读取回答和解析 JSON 阶段，仅记录受控诊断字段。
- CHG-034 的现行业务预览中，菜谱操作客户端上限 55 秒，服务端票据 53.5 秒。生成类云函数以票据剩余时间减 3 秒设置模型 SDK 超时和函数内计时器，预留签名、回传及确认，函数外部配置仍为 60 秒。识别仍按原预算执行并保留 500 毫秒模型回传余量。客户端直连云函数等待模型，局域网代理仅转发签票及回传等单独 HTTP 请求，维持单请求 35 秒配置。
- CHG-041 为 `GENERATE`、`RETRY`、`REPLACE` 的 `deepseek-v4.1-flash` 请求显式设置 `thinking: { type: 'disabled' }`，减少结构化菜单输出前的推理耗时。沿用现有票据、模型超时和签名回传流程，[DeepSeek 思考模式参数](https://api-docs.deepseek.com/zh-cn/guides/thinking_mode/)见模型文档。
- 模型按任务类型区分：`RECOGNIZE` 固定 `hy4-flash`；`GENERATE`、`RETRY`、`REPLACE` 固定 `deepseek-v4.1-flash`（CloudBase 标识 `deepseek-v4.1-flash`，仓库既有评估已验证可用）。服务端签发任务票时把类别对应的模型写入 `model_task.model` 并以同一模型参与票签名和额度记录；云函数 `todayeatModel` 验票时按 `kind` 取期望模型并校验，生成请求使用校验后的模型名而非票外输入，错配返回 `INVALID_TASK`。小程序 `cloudbase-business` 同样按 `kind` 校验任务票模型（识别 `hy4-flash`；生成/重试/换一道 `deepseek-v4.1-flash`），错配在本地拒绝且不调用云函数；服务端已受理但客户端本地后续失败时主动 cancel 释放占用，避免遗留 `RUNNING` 操作导致下一次新键请求 `FLOW_CONFLICT`。服务端结果回传校验要求任务行模型、结果模型与类别映射三者一致，跨类型或错误模型返回 `INVALID_INPUT`。`model_task` 表结构不变；历史行保留原值，历史 `RECOGNIZE` 任务继续兼容，旧 `GENERATE`/`RETRY`/`REPLACE` 的 `hy4-flash` 已签发票按新映射拒绝并在原 30 秒预算内超时，重新发起即可。识别继续关闭深度思考，生成类任务沿用原有超时、摘要、签名和额度两桶逻辑。
- 临时个人额度豁免使用 local-session 的 `quota-override.txt`，字段为 `enabled=true`、`day=YYYY-MM-DD`、`account=<服务端批准账户 UUID>`、`mode=unlimited`。仅当账户仍在准入名单且业务日匹配时跳过该账户的个人上限判定。个人桶和全局桶继续预扣并记录发送次数，全局上限保持生效。移除配置、关闭开关或业务日结束即可收回豁免。历史桶及限额保留。
- 测试/预览阶段整体关闭额度拦截：服务端配置 `todayeat.model.quota-enforcement-enabled` 默认 `true`（也可用环境变量 `TODAYEAT_MODEL_QUOTA_ENFORCEMENT_ENABLED`）。现网现有 `todayeat-server` 通过 `deploy/.local-session/quota-enforcement.properties`（容器内 `/local/quota-enforcement.properties`）设为 `false`，由 `application-local-session.yml` 的 `spring.config.import` 加载。关闭时 `ModelQuota.reserveBuckets` 跳过个人上限、全局上限、UNKNOWN 冻结门禁和个人 override 判定，任何测试账号、任意次数都不会因额度返回 `PERSONAL_LIMIT` 或 `GLOBAL_LIMIT`；仍按原逻辑写入 `model_attempt`、`model_task`、`quota_bucket` 的预扣与发送统计，不删除表或历史数据，`model_task`/`model_attempt` 字段不变。`quota_policy` 仍保留现有 `2000-01-01` 的 20/200 策略未改。上线恢复：把该文件值改为 `true` 或删除该文件，重启现有 `todayeat-server`（或去掉环境变量覆盖）即可恢复原个人/全局限额控制；启动日志在关闭时会打印一条 `Model quota enforcement disabled; usage accounting remains active` 便于确认。
- 用启动命令加 `-MiniappSession denied` 重建产物，重新编译后应显示「暂未获得内测资格」，隐藏拍照及相册入口。重新运行默认启动命令可恢复允许版本。真实 `wx.login` 验收需要受批准 AppID、开发者权限和后续 HTTPS 环境。
- 只需暂时停用会话服务时执行 `docker compose -f deploy/docker-compose.yml stop server`。启动或停止该服务无需重建既有 `todayeat-server`、`todayeat-mysql`、`todayeat-redis` 或 `todayeat-node` 容器；本地后端只使用现有 `todayeat-server`，不再创建 `todayeat-java`。

2026-12-28 本机实测，打包、迁移和种子命令成功。宿主 Windows 回环访问返回健康 `UP`、允许账号 `200 OK`、未准入账号 `403 INTERNAL_ACCESS_DENIED`、无效测试凭证 `401 LOGIN_CODE_INVALID`。后端容器报告 healthy 和 `unless-stopped`，宿主监听为 `127.0.0.1:18080`。业务表在主库 `todayeat`。小程序 4 项自动测试通过，两种本地产物均构建成功，当前保留允许版本。微信开发者工具 2.02.0 的 CLI 返回服务端口关闭，桌面导入和页面验证待手动执行。

### 3.3 Windows 一键开发启动

在仓库根目录双击 `start-dev.cmd`。首次使用前需安装 Docker Desktop、Node.js 和微信开发者工具，按 §3.2 准备现有本地后端产物与配置。微信开发者工具需已登录、启用 CLI 服务并将 `cli.bat` 所在目录加入 `PATH`。

脚本启动 Docker Desktop（如有需要），用 `todayeat-dev` Compose 仅启动或复用 `todayeat-server`、`todayeat-mysql`、`todayeat-redis`、`todayeat-node` 四个现有容器并等待健康检查，然后在 Windows 后台启动或复用真机预览代理。代理仍使用 `18081`，仅绑定选中的 `192.168.x.x` 地址并接受该网卡所在子网的连接。脚本通过代理检查预览会话，再构建独立真机预览包并打开新二维码。手机与电脑连入同一局域网后用微信扫码。二维码保存在 `deploy/.local-session/`。

- 只启动容器和代理时运行 `./start-dev.cmd -ServicesOnly`。
- 有多张符合条件的网卡时，用 `./start-dev.cmd -LanAddress 192.168.1.2` 指定与手机同网段的电脑地址。
- 日常启动复用本地后端 JAR 和数据库，使用 `up --no-recreate` 只拉起上述四个服务并保留现有容器，不会创建 `todayeat-java`。后端代码改动仍按 §3.2 重新构建和更新服务。

### 3.4 微信云托管构建模式（CHG-047）

小程序独立构建：`npm run build:miniapp:cloud`（等价于 `node scripts/package-native.cjs --cloud`），默认输出 `apps/miniapp/target/cloud`，AppID 默认 `wx3d07daa33a436854`，云开发环境 `todayeat-d7ggt4eagb2b40415`，服务 `todayeat-server`，业务云开发环境继续为 `todayeat-dev-d8goa4p68ec12693a`（`todayeatModel` / `todayeatGallery`）。该模式与 `--local-preview`、`--phone-preview`、`--eval`、`--test` 及 `TODAYEAT_MINIAPP_LOCAL_SESSION` 互斥；其余模式产物与 `environment.js` 保持不变。构建包不写入任何 AppSecret 或密钥。

传输约定：`wx.cloud.callContainer` 用于 JSON 接口（`config.env=todayeat-d7ggt4eagb2b40415`、header `X-WX-SERVICE: todayeat-server`、最多 15 秒的容器调用超时与原有 `TIMEOUT`/`NETWORK` 映射）。`callContainer` 不支持 `filePath` multipart 且请求体限制 100 KiB，云托管默认公网域名也不能写入小程序 `uploadFile` 合法域名，因此体验版先用 `wx.cloud.uploadFile`（`config.env=todayeat-d7ggt4eagb2b40415`）把原图传到云托管对象存储，再经 `callContainer` 向 `/flows/{flowId}/image` 提交 `{"fileId":"cloud://…"}`。本地与预览构建仍使用原来的 `wx.uploadFile` multipart。基础库最低版本设为 `2.23.0` 及以上，云托管环境须与小程序完成关联或配置资源复用。

体验版登录（CHG-048）：小程序启动时自动调用 `wx.login` 获取临时码，经 `wx.cloud.callContainer` 提交到 `/api/v1/sessions`。全部 JSON 接口均携带 `/api/v1` 前缀。云托管后端按现有微信接口交换临时码，服务环境变量须配置匹配的 `TODAYEAT_WX_APP_ID` 与 `TODAYEAT_WX_APP_SECRET`，凭据仅保存在服务端。可信 openid 登录开关保持关闭。体验成员无需手动登录即可建立业务会话，仍受服务端内部准入配置约束。

图片存储（CHG-054）：云托管体验环境设置 `TODAYEAT_OBJECT_CLOUD_ENV` 与 `TODAYEAT_OBJECT_BUCKET` 后，后端用小程序 `access_token` 调用微信云存储 HTTP 接口读写对象，不再依赖容器内目录，也不开启「开放接口服务」。未配置对象存储时，仍可设置 `TODAYEAT_IMAGE_DIRECTORY` 使用容器内目录；两者都未设置时上传接口返回 `503 UPLOAD_FAILED`。

部署与测试人员配置的完整操作步骤见 [云托管部署与测试人员配置指南](cloudrun-deploy-guide.md)。

## 4. 发布与回滚

发布前核验资质和环境、留恢复点、核对迁移摘要和测试报告。部署后用测试账户验证登录、上传、识别、确认、保存与限额提示，并用未列入名单的账户验证返回 INTERNAL_ACCESS_DENIED 且无业务写入。失败时先暂停新流量，核对在途操作和账本，再按结构兼容性回退应用或在隔离恢复点验证后切换。兼容性未证实前禁止旧应用直连已迁移结构。回放业务前查明原发送状态和幂等键，UNKNOWN 遵守对账规则。每次发布记审批人、产物、迁移版本、复测和回退结论。

## 5. 监控、日志与告警

- 技术观测分别采集请求端到端与模型单次延迟、各阶段超时、两类超限、数据库连接及日桶锁等待、未知成本占比、对账积压量及最老未结案等待时长、对象和数据库清理失败和重试次数。来源依次为请求时序、006 尝试及错误分类、数据库观测、对账记录和清理任务计数。应用日志脱敏保留 14 天。阈值和通知渠道由运维配置并执行演练。
- Phase 1 产品指标通过授权只读数据库查询或导出。使用 TBL-010 按上传开始日圈选流程和观察窗口，按 01 §8 和 03 §4 触发点计算去重分子／分母及原因。调用尝试分母包含首次受理后被主动拦截、取消或超时，补报的展示只按真实渲染记录计数，缺分母显示暂无数据。授权导出记录参数、结果行数、操作者和时间。
- 个人和全局使用每日次数护栏，金额仅观测。记录用量、计价版本和币种，价格或用量缺失记未知，历史估算沿用原版本。超限仍可查看与保存已有菜谱，内测开关、批准名单版本和配额审批记录可追溯。准入拒绝单独计数，不计入调用分母或超限分子。
- 对账由授权运维扫描 UNKNOWN 和超期占用，凭 03 认可的出站交接或供应商回执核验。更正须提交尝试 ID、依据、前后状态及业务日，由独立审批人确认，执行使用 TBL-014 审批键幂等落库。更正不产生额外调用计次；未能证明的继续保留并告警，禁止补发。跨日归属未知时，冻结受影响的个人桶与全局桶新增发送。运维根据 03 的发送权日、截止和出站记录核对，登记影响日期及范围，独立审批对账完成后恢复。
- 原图自上传成功满 7 天禁读，清理任务删除并核验后清空引用。失败重跑，孤立对象按引用核对后清理。会话、待保存结果、流程、账本、指标和更正按 03 批清，未结清额度占用保留。内测结束停止入流、撤访问权，按 03 清理账户及菜谱，核对对象、数据库、导出及备份到期，提交删除清单及失败重试记录。用户删除申请按下述流程办理。

### 5.1 证据、删除与受控脚本

发送证据存放于受控私有对象空间的独立前缀。模型适配器写入脱敏记录，按 attempt_id、evidence_ref、evidence_type 和 evidence_at 定位，格式与 03 §4 一致。访问限写入服务、授权值守和审批核验人，查询及导出留审计。已结案起保留 90 天，未结案保留至核对完成再起算。禁止记录模型原始回复、秘密或照片。

删除申请通过 Len 指定的受控工单渠道提交。授权人员以当前账号控制证明或已登记的内测联系渠道核实身份，记录工单号、内部账号标识、验证结论、范围和起算时刻。已核实请求起 7 天内完成在线账户、关联内容和导出清理，内测退出按结束时刻起算。失败进入重试并由运维跟踪，接近超期报 Len。凭证记录资源类别、处理数量、时间、操作者、验证结果和备份到期日。依法或按 03 必须继续留存的对账证据限权隔离，具体适用性由 Len 核对。

| 受控脚本路径 | 使用及留证 | 任务 |
| --- | --- | --- |
| deploy/ops/metrics/ | 只读账号执行参数化查询。按批准的日期和观察窗口，导出聚合计数及比率，省略个体标识、内容及凭据。登记审批号、版本、参数、结果行数和操作者。 | TASK-011 |
| deploy/ops/cleanup/、deploy/ops/reconcile/ | 按角色执行，参数限定环境、日期和批次。对账写入须独立审批，清理及更正结果留工作记录。 | TASK-015、TASK-020 |
| deploy/ops/recovery/ | 使用恢复专用账号，仅对指定环境演练，记录版本、恢复点和核验结果。 | TASK-015 |

脚本和参数变更经评审，导出存入访问受控位置，运维负责人在首次导出前登记留存期限与批准范围。操作日志按 03 脱敏业务日志期限处理，审批和更正留证按各自类别管理。

## 6. 备份与恢复

MySQL 每日加密备份及发布前恢复点，单独保管恢复凭据，按定期演练核对 03 关键约束、额度和种子版本。原图按七天用途保留，备份和版本策略不得扩大原图可读期限。为每份备份登记创建、到期日和所有副本，自动到期销毁，失败告警。备份只供恢复授权人员使用，不能在线查询已删除对象。删除工单关联受影响备份与到期日，恢复时先在隔离环境重放删除清单。恢复到隔离环境后先清除已经到期或因删除请求应不可见的数据，再验证记录、对象引用和账本一致性。恢复操作记录版本、实测恢复点、耗时、数据量及验证人。

### 6.1 容量评测

TASK-015 在内测前执行 TC-027。运维负责人提交带部署版本、并发曲线、请求及单模型延迟、日桶锁等待、数据库连接、对象容量、超时和错误率的报告，给出可支持的内测范围、升级触发阈值及措施。Len 签收，若达不到已批准内测负载则调整容量或缩小内测规模并复测。后续超过签收阈值时重评单实例和计数方案。

| 后续任务 | 执行要求 | 负责人 | 节点 |
| --- | --- | --- | --- |
| 环境供应商、域名、备案和账号 | 单服务、单库、私有对象存储，按测试及生产隔离权限，选型和价格留档 | Len | 真机联调前核验入口 |
| CI 平台与发布审批 | 随仓库托管选择，测试和迁移双验证，审批后部署 | 运维负责人 | CI 与部署配置落地时 |
| 恢复目标与备份期限 | 每日及发布前备份，内测前做一次恢复演练，以实测确认目标和期限 | Len | 内测前完成演练并记录目标 |
| 告警阈值、对账周期与清理值守 | 内测期间每日核对，关键清理失败和对账积压告警，按 03 保留表执行 | 运维负责人 | 内测前落实阈值与值守并演练 |
| 键名及类型、证据访问和脚本导出留存 | 采用 §3／§5.1 约定，统一类型化校验与权限 | 运维负责人 | 部署配置落地时核对，首次导出前登记留存范围 |
| 删除渠道及备份到期策略 | 受控工单、七天在线清理，备份 30 天滚动到期，恢复前执行删除清单 | Len | 内测前配置并验证

运维负责人由 Len 按 08 指定唯一签收人。发布审批与对账更正审批分别登记，执行人与审批人分离。

### 一期图库（TASK-021）

仅在指定开发环境操作。先查看赠送生图包有效期、余额与模型，核实可抵扣后才执行小批。对照赠送包实际扣减后，才可授权余下批次。运维参数和恢复步骤见 [一期图库运行记录](./phase1-gallery.md)。

CHG-036、CHG-037 自动补图复用 `todayeatGallery` 与现有云存储和签名配置。`auto` 只接收业务后端为已交付菜谱或当前识别食材签发的票。自动生图使用当前微信身份的成长计划生图资源，`TODAYEAT_GALLERY_AUTO_IMAGE_ENABLED=false` 可暂停自动生图，继续从 Wikimedia Commons 查找 CC0 照片。可用 `TODAYEAT_GALLERY_COMMONS_USER_AGENT` 设置图库请求标识。云端以 `-auto` 对象与标记保存自动补图，手工批次仍按原运维流程执行。自动文件上传后下发签名凭据，后端接收即发布。
