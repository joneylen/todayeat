# 一期食材图库和菜谱成品图库

2026-12-30，按负责人恢复的一期范围执行。图片目录与配额来源为既有微信云开发环境 `todayeat-dev-d8goa4p68ec12693a`。只使用原有 `todayeat-dev` Compose 的 `todayeat-server`、`todayeat-node`、`todayeat-redis` 和 `todayeat-mysql`，图库表已迁入原 `todayeat` 库。小程序沿用 `apps/miniapp/target/phone-preview`。

## 首批清单与登录前基线

| 项目 | 目标 | 成功生成 | 复核入库 | 待处理 |
| --- | ---: | ---: | ---: | ---: |
| 不同食材 | 50 | 0 | 0 | 50 |
| 不同家常菜 | 10 | 0 | 0 | 10 |

[首批 60 项](../deploy/gallery/phase1-images.json)包含番茄、鸡蛋、小葱、土豆及酸辣土豆丝。原库食材字典当前有 11 项常见调味食材；清单优先选取其中适合独立展示的 10 项，食材查找沿用原字典的精确别名映射。

| 项目 | 核对结果 |
| --- | --- |
| 历史环境与赠送生图包 | 2026-12-29 的同环境历史记录显示总额 100,000 张、已用 0、剩余 100,000 张。仅作历史记录 |
| 本次控制台检查 | Orca 浏览器和 Edge 已有环境书签均跳转至「登录控制台」。当前包有效期、账户余额及模型在该账号下的实际抵扣待核对 |
| 官方一期业务可用模型 | 本次按成长计划二期的官方使用指南接入微信云函数 `cloudbase` provider 的 `hy-image-v3.5-preview` 用户身份调用 |
| 实际生图调用数 | 0。付费操作 0 次，真实生成与扣量耗时无样本 |
| 已落库及复核的真实代表图 | 0。下列两张图来自模拟器的缺图夹具 |

[历史赠送包用量截图](./scheme-b-gift-usage-after-2026-12-29.png) · [当前控制台登录证据](./gallery-evidence/cloudbase-console-login.png) · [官方成长计划与计费说明](https://docs.cloudbase.net/ai/ai-inspire-plan) · [微信云函数生图说明](https://docs.cloudbase.net/ai/image-model/wx-server-sdk)

## 2026-12-30 登录后核对

在绑定环境 `todayeat-dev-d8goa4p68ec12693a` 的「套餐用量 → 资源包管理」读到「系统下发 / 混元生图」，生效时间为 2026-12-29 14:28:26，到期时间为 2027-06-29 14:28:26（控制台当地时间）。首试前累计用量卡显示总额 100,000 张、已使用 0 张、剩余 100,000 张、已过期 0 张。「AI → 生图模型」只列出 `hy-image-v3.5-preview`，其套餐抵扣状态为「暂不支持」，页面说明云开发暂不售卖生图模型。官方文档明确该模型可用成长计划赠送生图，并允许直接使用云开发控制台在线体验。 [官方使用指南](https://docs.cloudbase.net/ai/ai-inspire-plan-guide) · [来源治理公告](https://docs.cloudbase.net/ai/ai-inspire-plan-usage-governance)

负责人切换方案后，控制台仅用于额度读数。「番茄」旧控制台样图没有登记到 MySQL，也不计入新批次交付。接口使用 `phone-preview → todayeatGallery → hy-image-v3.5-preview` 当前用户身份，统一 1024×1024。食材图使用既有评估照片 `img-02-tomato.jpg` 作为摄影风格参考，图片使用「AI示意图」水印。新试单前控制台累计显示已用 0、剩余 100,000 张。

| 接口试单 | 云端结果 | 函数内至下载图片耗时 |
| --- | --- | ---: |
| 鸡蛋 | 云函数初始配置 3 秒导致超时，返回 `-504003`。只读恢复得到 `OUTCOME_UNKNOWN`，锁仍保留，没有重发 | 无成功回执 |
| 小葱 | 已转存，图片混入香菜，状态为 `REJECTED`，不参与前端查图 | 15.782 秒 |
| 酸辣土豆丝 | 已转存并通过菜名和画面核对，状态为 `PUBLISHED` | 17.120 秒 |
| 土豆 | 已转存并通过单品核对，状态为 `PUBLISHED` | 11.887 秒 |

图库函数在原开发环境通过官方配置接口提高到 180 秒，CLI 读回为 `Active`、`180`。临时配置入口已经移除。预览命中的图库文件为下列长期文件 ID。

- 土豆 `cloud://todayeat-dev-d8goa4p68ec12693a.746f-todayeat-dev-d8goa4p68ec12693a-1586954990/todayeat-gallery/c63099db6e23d51a23e8091ee1369df390f2faee5194fcab48f3f685d5af066a.jpg`。 [土豆原图](./gallery-evidence/api-pilot-potato.jpg)
- 酸辣土豆丝 `cloud://todayeat-dev-d8goa4p68ec12693a.746f-todayeat-dev-d8goa4p68ec12693a-1586954990/todayeat-gallery/9f16b682ed4ea32c2b9d0df530c3fe841a482d20694babc351de1d1425ec600d.jpg`。 [酸辣土豆丝原图](./gallery-evidence/api-pilot-potato-dish.jpg)

16:55（北京时间）资源包管理显示已用 1 张、余 99,999 张。16:59 刷新成长计划累计卡后仍为 1 张。17:01 刷新后为已用 4 张、余 99,996 张、已过期 0 张，与切换前隔离的 1 张控制台样图和接口成功转存的 3 张对齐。接口产出中 2 张复核入库，另 1 张拒绝。计数对齐后开始补量。 [该模型仅抵扣成长计划资源包](https://docs.cloudbase.net/http-api/ai-model/hy-image-generation)

### 真实查图验证

- 原有 LAN 预览代理加入 `POST /api/v1/gallery/lookup` 白名单，沿用预览会话验证。运维生成、复核及批次接口未向 LAN 代理开放。
- 指定 `phone-preview` 模拟器以替身驱动烹饪步骤，图库读请求走真实 LAN 代理、服务端和云存储。确认页仅命中土豆，菜谱页命中酸辣土豆丝。切换到未收录的香葱煎蛋后返回空结果并展示通用占位。这 3 次读取没有生成调用。两张云图在预览中解码为 1024×1024。 [确认页命中](./gallery-evidence/confirm-api-hit.png) · [菜谱页命中](./gallery-evidence/recipe-api-hit.png)
- 现有后端对每类各连续读取 3 次，命中同一文件 ID。混入相似名称或另一类别名称时未串图。普通会话读运维批次返回 403。
- 后续按名入库的番茄图来自同一预览云函数。审核时校验其 SHA-256 与已排除的旧控制台图片不同。 [接口番茄原图](./gallery-evidence/api-batch-tomato.jpg)

## 验收证据

- 指定预览包经微信开发者工具模拟器编译，以替身识别和菜谱响应走拍照入口、确认食材、酸辣土豆丝及换成香葱煎蛋。共 3 次只读查图、0 次生图；按钮与菜谱正文可用。 [确认页](./gallery-evidence/confirm-placeholder.png) · [菜谱页](./gallery-evidence/recipe-placeholder.png)
- 新增迁移 `006-gallery` 状态为 `APPLIED`。服务端 12 项通过，包括原库单事务回滚夹具，覆盖食材精确别名、菜名精确匹配、同名两类隔离、批次重放、仅复核后可读和运维权限。测试后图库和批次表均为 0 条。
- 在现有 `todayeat-server` 上执行真实 HTTP 请求。酸辣土豆丝首查 66 ms、重复查 9 ms，4 项食材查 14 ms，均为缺图；未登录读取返回 401，普通会话提交批次和查询批次状态均返回 403。上述请求零生图。
- 指定预览包 29 项适用前端测试通过。专测普通构建空环境的 1 项用例与绑定环境的指定包不同，按预览模式跳过。
- 云函数替身 3 项通过，覆盖赠送额度门禁、并发同键防重、持久回执恢复、上传中断后无自动再调用。云函数通过本地依赖加载检查，解析版本为 `wx-server-sdk 4.0.3-beta.2`、`@cloudbase/ai 2.32.0`、`cos-nodejs-sdk-v5 2.15.4`。真实生图和云端角色、存储权限联调待完成。

## 受限批处理

1. 控制台选择已绑定环境，读取成长计划生图包的资源类型、有效期、当前余额及实际适用模型。先提交最多 2 项试批，串行调用。核对控制台的赠送包实际增量、活动规则和可用余额，再开放余下清单。用量未更新或存在收费可能时暂停。
2. 后端运维配置 `TODAYEAT_GALLERY_OPERATOR_ID`（独立获准的账号 UUID）、`TODAYEAT_GALLERY_OPERATOR_KEY`（至少 32 字符）、`TODAYEAT_GALLERY_CLOUD_KEY`（独立签名密钥，至少 32 字符），以及 `TODAYEAT_GALLERY_FILE_PREFIX`（`cloud://<env>.<bucket>/todayeat-gallery/`）。运维密钥仅交给受限请求使用。
3. 在相同的开发环境部署 `todayeatGallery` 事件云函数，Node.js 18 或更新版本，超时至少覆盖模型和转存，建议 180 秒。使用微信身份入口，配置 `TODAYEAT_GALLERY_ENV`、`TODAYEAT_GALLERY_OPERATOR_OPENID`、同一 `TODAYEAT_GALLERY_CLOUD_KEY`、既有 bucket 与 region（`TODAYEAT_GALLERY_BUCKET`、`TODAYEAT_GALLERY_REGION`）、官方模型图片域名精确列表 `TODAYEAT_GALLERY_IMAGE_HOSTS`。SCF 运行角色通过平台临时凭证访问既有 COS，允许检查 bucket 版本控制，并对图库前缀读取、以条件写入标记；存储前缀 `todayeat-gallery-state/` 仅供服务端访问。版本控制应为关闭状态。小程序会话仅需读取 `todayeat-gallery/` 对象，并且不能写入。先用不生图的读取和权限检查验证绑定 bucket、角色和持久文件 ID 格式。
4. 只有核实当前赠送包后才配置 `TODAYEAT_GALLERY_FREE_EVIDENCE` 和 `TODAYEAT_GALLERY_FREE_UNTIL`，将核对记录与模型相对应。云函数仅接受未来 24 小时内的截止时间，到时停止新生成。运营以实际赠送包有效期与核验时间上限两者中较早的值为准。
5. 在既有 Node 容器使用 `deploy/gallery/operator.cjs`。通过环境提供运维会话、密钥（`TODAYEAT_GALLERY_SESSION`、`TODAYEAT_GALLERY_OPERATOR_KEY`）及指定预览包中已授权微信身份的自动化入口（`TODAYEAT_GALLERY_PREVIEW_WS`）。分别执行 `submit <批次 UUID> <清单 JSON>`、`status <批次 UUID>`、`run <批次 UUID> <数量>`，试批用小清单和对应数量。运营命令只把限时任务票交给指定小程序运行时，运维会话和密钥停留在容器。检查候选成品与菜名或食材名一一对应，使用 `approve <图片键>` 或 `reject <图片键>` 回写复核结果。
6. 相同批次 UUID 可用相同内容恢复，同一名称和类别已发布项会从新执行中跳过。中途中断时先运行 `recover <批次 UUID> <数量>` 查持久回执，不触发生成。收到 `OUTCOME_UNKNOWN` 的项须以函数请求日志和赠送包明细核对；保留该项的占用标记。候选图片转存完成后仅保存 CloudBase 文件 ID，模型临时 URL 不写入记录；查图需要时换取访问地址。
7. 复核拒绝或已人工对账为未成功的任务，可在开发环境为指定图片键设置 `TODAYEAT_GALLERY_RETRY_KEYS`，经运维核对后在原库将对应未发布项重新排队。云函数对每个启用键使用单独的 `-r1` 占位、回执和图文件，保留初次产物与回执，并限制补试为一次。已入库项不会进入该流程。

[CloudBase 云存储 SDK](https://docs.cloudbase.net/storage/sdk) · [COS 禁止覆盖写入的适用条件](https://cloud.tencent.com/document/product/436/7749) · [云函数运行角色](https://cloud.tencent.com/document/product/583/47933)

## 2026-12-30 晚间接续补齐

### 续跑前核对

- 控制台只用 Edge 已登录会话只读查看绑定环境「套餐用量 → 资源包管理」：`pkg-xmv0jf08-ai-inspire-free` 为系统下发、使用中的混元生图包，生图个数总额 100,000 张、已用 45 张、生效 2026-12-29 14:28:26、到期 2027-06-29 14:28:26；AI Token 包总额 1,000,000,000、已用 164,120，不影响生图额度。
- 45 张与已发生调用完全对齐：切换前控制台样图 1 张 + 首试成功转存 3 张（小葱、土豆、酸辣土豆丝）+ 首批 41 张（40 张入库食材与西葫芦被拒候选）。鸡蛋与香菇两次 `OUTCOME_UNKNOWN` 当时均未计费。
- `gallery_image` 共 60 项：已发布 41 食材 + 1 菜谱；未发布 5 项待生成食材（香菜、鲫鱼、鸡胸肉、鸡腿、黄瓜）、9 项待生成菜谱、2 项拒绝（小葱、西葫芦）、2 项未决（鸡蛋、香菇）。
- 只读回查云函数：香菇（2026-12-30 17:13 曾返回 `OUTCOME_UNKNOWN`）复得 `OUTCOME_UNKNOWN`，占用标记仍在但无可用回执文件，维持占位、不重发生图；鸡蛋复得 `NOT_STARTED`，无占用标记、未开始生成，符合一次补试条件。
- 已部署 `todayeatGallery` 的 `runtime.private.json` 与预览包同哈希，含 3 个补试键（鸡蛋、小葱、西葫芦各一个），云函数为 `Active`、超时 180 秒、运行时 `Nodejs20.19`，赠送截止时间尚在有效期内。

### 生成、转存与入库

- 19:07 在原库将鸡蛋、小葱、西葫芦三个未发布项重新排队（状态回 `QUEUED`，清空旧候选字段）。西葫芦初次被拒候选另存 [复原件](./gallery-evidence/rejected-zucchini-attempt1.jpg)，小葱初次被拒候选见既有 [首试文件](./gallery-evidence/api-pilot-scallion-rejected.jpg)；两次补试分别使用启用键的 `-r1` 占用、回执和文件，首件产物仍保留在云存储。
- 19:08–19:13 沿用既定路径：既有 devtools 自动化端口驱动 `phone-preview` 小程序身份调用 `todayeatGallery` 云函数，云函数按用户身份调用 `hy-image-v3.5-preview`，1024×1024，食材传入统一风格参考图，生成后立即转存云存储并取得长期 fileID；运维经既有 `todayeat-server` 受限批次接口收取回执入库。运行清单见 [批次输出](./gallery-evidence/gallery-batch-run-2.log)。香菇按只读恢复返回 `OUTCOME_UNKNOWN` 记录后跳过。
- 本次 17 次成功生成全部进入 `REVIEW`：8 张食材（小葱、西葫芦、香菜、鲫鱼、鸡胸肉、鸡腿、鸡蛋、黄瓜）与 9 张菜谱（可乐鸡翅、宫保鸡丁、清炒西兰花、番茄炒蛋、红烧肉、蒜蓉空心菜、青椒肉丝、鱼香茄子、麻婆豆腐）。
- 质检：逐张换取临时地址下载并校验 1024×1024、JPEG 格式，生成联系表目检。三张联系表见 [新食材 8 张](./gallery-evidence/review-08-ingredients.jpg)、[菜谱 8 张](./gallery-evidence/review-09-recipes.jpg)、[麻婆豆腐](./gallery-evidence/review-10-recipe.jpg)，对应哈希与文件 ID 见 [食材清单](./gallery-evidence/review-08-ingredients.json)、[菜谱清单一](./gallery-evidence/review-09-recipes.json)、[菜谱清单二](./gallery-evidence/review-10-recipe.json)。17 张均与名称一一对应、带「AI示意图」水印，全部 `PUBLISHED`。

### 库存与用量结果（香菇补试前）

| 项目 | 清单目标 | 已发布 | 说明 |
| --- | ---: | ---: | --- |
| 不同食材 | 50 | 49 | 香菇未决占位，补试后为 50，见下节 |
| 不同家常菜 | 10 | 10 | 全部完成 |

- 全量云存储复核：59 个已发布 fileID 均可通过既有预览运行时换取访问地址并下载，全部为 1024×1024，59 个 SHA-256 互不相同；小葱、西葫芦、鸡蛋的 fileID 为 `-r1` 文件。清单见 [全量清单](./gallery-evidence/gallery-image-manifest.json)，库内快照见 [最终表](./gallery-evidence/gallery-image-final.tsv)。
- 番茄库内哈希前缀 `e55a1d9008008291`，与排除的旧控制台样图 `b156c60b…` 不同；本批 59 张均无该哈希，既有证据 [番茄接口原图](./gallery-evidence/api-batch-tomato.jpg)、[土豆](./gallery-evidence/api-pilot-potato.jpg)、[酸辣土豆丝](./gallery-evidence/api-pilot-potato-dish.jpg) 与库内哈希逐一相符。
- 查图验证：50 个食材名精确查询命中 49 个（仅香菇未命中），10 个菜名全部命中；每类连续 5 次查询返回完全相同的文件 ID，跨类别查询为空，普通会话查询批次返回 403。查图仅读库，查询前后库内 `MAX(updated_at)` 不变（服务器时间 2026-12-30 11:15:49.371 UTC）。结果见 [查询核验](./gallery-evidence/lookup-verification.json)。
- 现有 `phone-preview` 预览复核：以替身识别与菜谱响应走拍照入口，图库读请求经真实 LAN 代理到既有服务端与云存储；确认页按食材名命中鸡蛋、小葱、番茄、土豆，香菇保持通用占位；菜谱页按菜名命中番茄炒蛋；换一道香葱煎蛋无图占位。共 3 次查图、0 次生成调用。见 [确认页新命中](./gallery-evidence/confirm-new-hit.png)、[菜谱页新命中](./gallery-evidence/recipe-new-hit.png)。
- 用量读数：运行前（19:00）刷新为已用 45 张、剩余 99,955 张；运行后（19:22–19:23）资源包页刷新及整页重载仍显示已用 45 张（页面快照见 [读数](./gallery-evidence/quota-reading-2026-12-30-1923.txt)）。控制台「用量明细」标注用量产生时间与抵扣口径相差约 1 小时到 1 天，17 张新图预计将累计至 62 张、剩余 99,938 张，待平台结算刷新后复核。本次 17 次调用全部走已核实的系统下发混元生图包抵扣路径，无付费入口，未切换模型、计费或平台。
- 未决项：香菇（`968032ac…`）占用标记保留、无回执文件、控制台 45 张用量未计入该项生成；按约定不重复生图，保持占位，食材图库当前 49/50。

### 香菇一次性补试（收尾）

- 负责人追加任务后，先将香菇记录与旧请求留痕写入 [香菇补试说明](./gallery-evidence/mushroom-retry-note.md)：首次尝试于 17:13 返回 `OUTCOME_UNKNOWN`，库内请求字段均为空，旧占用标记保留在云存储，不计费。
- 仅将香菇一条未发布记录在原库从 `DISPATCHED` 重排为 `QUEUED`（其余 59 条已发布记录未改动，服务器 `MAX(updated_at)` 仍为 2026-12-30 11:15:49.371 UTC，直至本次补试批准）。既有 `todayeatGallery` 按原流程重新部署，`TODAYEAT_GALLERY_RETRY_KEYS` 增加香菇键共 4 个，部署哈希与预览包一致，`Active`、180 秒、`Nodejs20.19`，赠送截止时间仍在有效期内。代码未改动，未新建或重建容器。
- 19:30 经既有受限批次接口仅运行香菇一项：生成并立即转存，状态进入 `REVIEW`，文件为独立 `-r1` 对象；19:31 目检通过后批准 `PUBLISHED`。
  - fileID：`cloud://todayeat-dev-d8goa4p68ec12693a.746f-todayeat-dev-d8goa4p68ec12693a-1586954990/todayeat-gallery/968032aca1110db8fbd00f2c844fca3adec3035b89e7569e1b4229897cf07d0a-r1.jpg`
  - 请求 ID：`9c4d47e5-11e4-4a73-996d-d3ae704d3d01`，函数内耗时 13,441 ms，操作总耗时 17,596 ms
  - 实测 1024×1024 JPEG，SHA-256 `520c85fb3e3db1949923693fdec31155c09e0757db7143ed5aa27ece466f61b2`；联系表与原件见 [香菇联系表](./gallery-evidence/review-11-mushroom.jpg)、[香菇原件](./gallery-evidence/api-retry-mushroom-r1.jpg)、[香菇清单](./gallery-evidence/review-11-mushroom.json)、[运行回执](./gallery-evidence/gallery-batch-run-3.log)。
- 结果：已发布 50 张食材 + 10 张菜谱（60/60）。全量复核 60 个 fileID 全部可下载且为 1024×1024，60 个 SHA-256 互不相同；原 59 张 fileID、requestId、哈希与补试前逐一相同，`-r1` 文件为小葱、西葫芦、鸡蛋、香菇；排除样图哈希仍不存在。清单见 [全量清单](./gallery-evidence/gallery-image-manifest.json)，库内快照见 [最终表](./gallery-evidence/gallery-image-final.tsv)。
- 查图复核：50/50 食材名命中（香菇按名命中 `-r1` 文件），10/10 菜名命中，连续 5 次结果一致，跨类别为空，普通会话查批次 403；查图前后库内 `MAX(updated_at)` 保持 2026-12-30 11:31:11.983 UTC 不变（查图不写库、不触发生成）。见 [查询核验](./gallery-evidence/lookup-verification.json)。
- 现有 `phone-preview` 预览复核：替身拍照流程经真实 LAN 代理查图，确认页按名命中鸡蛋、小葱、香菇、番茄、土豆（5 张均验证 1024×1024），菜谱页命中番茄炒蛋，换一道香葱煎蛋保持无图占位；共 3 次查图、0 次生成调用。见 [确认页含香菇命中](./gallery-evidence/confirm-mushroom-hit.png)、[菜谱页终验](./gallery-evidence/recipe-final-hit.png)。
- 用量读数：最近一次可核对读数为运行后（19:22–19:23）刷新及整页重载仍显示混元生图已用 45 张、余 99,955 张，控制台注明抵扣口径延迟约 1 小时到 1 天；本次 17 张批量与香菇 1 张补试合计 18 次成功调用，预计结算后累计 63 张、余 99,937 张。收尾时 Edge 会话正被负责人占用，未再强行刷新页面；三次调用均走同一系统下发混元生图赠送包，无付费入口，未切换模型或计费。

## 2026-12-30 别名（多名称）匹配

负责人反馈确认页识别出西红柿、青菜、尖椒时显示占位，但图库已有番茄、上海青、青椒的已发布图。本次为现有 60 张图补齐一张图多个叫法的查询与维护能力，不新增生图调用，不修改任何现有图片或 fileID。

### 数据模型与初始化

- 迁移 `007-gallery-alias`（`apps/server/src/main/resources/db/schema/007-gallery-alias.sql`）新增 `gallery_image_name(image_key, kind, name, created_at)`：主键 `(image_key, name)` 使同一张图重复挂同一别名幂等；唯一键 `(kind, name)` 保证同一类别下一个名称只指向一张图。应用层同时在设置别名、提交新主名时拒绝与另一张图主名或别名冲突；名称以 NFC 规范化并限长 64 个字符；`gallery_image.name` 保留主名。原库 `schema_version` 已记录 007 `APPLIED`，经迁移引擎校验结构及校验和一致。
- 首版同义词清单在 [gallery-aliases.json](../apps/server/src/main/resources/db/seed/gallery-aliases.json)，由服务端 `seed-gallery`（`GalleryAliasSeed`）幂等写入原库：共 60 条图目、125 条别名（食材 109 条、菜谱 16 条），其中白萝卜、冬瓜、牛肉按“宁可不加”原则保留空列表；避开了油、辣椒、萝卜等泛指词，辣椒粉只对应辣椒面、辣椒末等，不与青椒互串。第二次重跑写入 0 条，确认幂等。实际映射见 [已应用清单](./gallery-evidence/gallery-image-aliases-applied.tsv)。
- 必含对应均已覆盖：番茄←西红柿、洋柿子；上海青←青菜、油菜、小油菜；青椒←尖椒、菜椒、柿子椒；土豆←马铃薯、洋芋；香菜←芫荽；西葫芦←角瓜；鸡胸肉←鸡胸、鸡胸脯肉；筒骨←猪筒骨、大骨；豆腐干←香干、豆干；盐←食盐；醋←陈醋、米醋、香醋；料酒←黄酒；淀粉←生粉；白糖←砂糖、绵白糖；番茄炒蛋←西红柿炒鸡蛋、西红柿炒蛋、番茄炒鸡蛋。

### 查询与运维接口

- `POST /api/v1/gallery/lookup` 按 `kind` 与 NFC 名称匹配主名或别名，仅返回 `PUBLISHED`；食材仍先走既有 `ingredient_alias` 归一（生抽、老抽→酱油）再匹配；查询只读，不写库、不触发生图。
- 新增运维接口 `PUT /api/v1/gallery/images/{key}/names`（请求体 `names`）与 `GET /api/v1/gallery/images/{key}/names`，沿用独立运维账号与 `X-Gallery-Operator-Key`；普通会话或缺少运维密钥返回 403。只能给已存在的 `gallery_image` 设置，不能创建图库任务、改变状态或触发生图。

### 验证结果

- 后端测试：在原库单事务回滚夹具运行 `GalleryExistingDatabaseTest` 与新增 `GalleryAliasDatabaseTest`，覆盖主名命中、别名命中、多别名同图、同名跨类别隔离、重复挂名与同图自身主名幂等、另一图主名/别名冲突 409、未命中不返回、非 `PUBLISHED` 不命中、不存在图片 404、普通会话读写别名 403、设置别名不新增批次/任务且状态不变、NFC 规范化、食材字典 canonical、查图前后时间戳不变。全部 13 项测试通过，日志见 [后端测试](./gallery-evidence/alias-backend-tests.log)。
- 原 `todayeat-server` 实测（[HTTP 核验](./gallery-evidence/alias-http-verify.json)）：西红柿命中番茄 `…/bc86b66f…jpg`、青菜命中上海青 `…/4a9b77c6…jpg`、尖椒命中青椒 `…/76072e37…jpg`；番茄炒蛋、西红柿炒鸡蛋、西红柿炒蛋、番茄炒鸡蛋四个名称返回同一菜谱 fileID `…/7632da50…jpg`；生抽、老抽、酱油返回同一 `…/346a8233…jpg`；芫荽（香菜）、角瓜（西葫芦）、大骨（筒骨）、马铃薯（土豆）、香干（豆腐干）、黄酒（料酒）、生粉（淀粉）、砂糖（白糖）、陈醋（醋）、食盐（盐）、鸡胸（鸡胸肉）均命中对应已发布图。未收录的香葱煎蛋与未收录食材返回空列表；食材查询菜名、菜谱查询食材名均返回空；同一批名称连续 5 次查询结果完全一致；查图前后 `gallery_image` 仍为 50 食材 + 10 菜谱 `PUBLISHED`，`MAX(updated_at)` 保持 2026-12-30 11:31:11.983 UTC，未产生生成调用。
- 现有 `phone-preview` 预览复测：替身识别返回西红柿、青菜、尖椒，确认页经真实 LAN 代理与既有服务端查图后显示番茄、上海青、青椒三张原图（均 1024×1024），不再是叶子占位；菜谱页以西红柿炒鸡蛋命中番茄炒蛋图；换一道香葱煎蛋仍无图占位。共 3 次查图、0 次生成调用。见 [确认页别名命中](./gallery-evidence/confirm-alias-hit.png)、[菜谱页别名命中](./gallery-evidence/recipe-alias-hit.png)。
- 数据保持不变：`gallery_image` 60 条已发布图与 fileID 未动，仅新增 `gallery_image_name` 125 条别名；未新建或重建任何容器，未修改现有图库记录，未提交、未推送。
