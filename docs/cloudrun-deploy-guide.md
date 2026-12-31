# 微信云托管部署与测试人员配置指南

本文对应 `todayeat-server` 云托管版本与小程序 `target/cloud` 体验包。所有密钥、AppSecret、数据库密码只在控制台填写，不写入仓库、文档、聊天或客户端。

## 1. 环境与组件

| 组件 | 位置 |
| --- | --- |
| 云托管环境 | 微信云托管 `todayeat` |
| 后端服务 | `todayeat-server`，端口 `8080` |
| 后端公网域名 | `https://todayeat-server-377033-11-1586954990.sh.run.tcloudbase.com` |
| 云托管 MySQL | 环境 `todayeat` 的 MySQL，库 `todayeat`，控制台通过「数据库管理」DMC 执行 SQL |
| 小程序 AppID | `wx3d07daa33a436854` |
| 云托管调用环境 | `todayeat-d7ggt4eagb2b40415`（`wx.cloud.callContainer`） |
| 业务云开发环境 | `todayeat-dev-d8goa4p68ec12693a`，云函数 `todayeatModel`、`todayeatGallery` |
| 小程序云托管构建 | `npm run build:miniapp:cloud`，输出 `apps/miniapp/target/cloud` |

云托管环境需与小程序关联（或配置资源复用）。体验版 JSON API 走 `wx.cloud.callContainer`，原图先经 `wx.cloud.uploadFile` 传到云托管对象存储，再把 `fileID` 交给后端。云托管默认公网域名不能配置为小程序合法域名。

## 2. 数据库准备与核对

执行以下检查，缺一项都可能导致体验版流程中断：

1. 表结构迁移 `000-schema-version` 到 `007-gallery-alias` 全部 `APPLIED`（`schema_version` 共 8 行）。
2. 基础食材种子已导入：`ingredient` 11 行、`seasoning` 11 行、`ingredient_alias` 13 行。
3. **额度策略必须有一行**，否则识别会在签发模型任务时返回 `503 SERVICE_UNAVAILABLE`，前端只显示「暂时无法完成，请重试。」：

```sql
INSERT INTO quota_policy(effective_day, user_limit, global_limit)
VALUES ('2000-01-01', 20, 200);
```

`TODAYEAT_MODEL_QUOTA_ENFORCEMENT_ENABLED=false` 只停止额度拦截，不跳过策略行读取。

4. 图库数据决定确认页和菜谱页的图片。本地现有 `gallery_image` 60 行（50 食材 + 10 菜谱，均为 `PUBLISHED`）、`gallery_image_name` 125 条别名；云库已于 2026-12-31 同步这 60 行和 125 条别名，`/api/v1/gallery/lookup` 可命中（如西红柿、青菜、尖椒、鸡蛋）。新环境部署时需迁移这两张表（保留 `cloud://todayeat-dev-d8goa4p68ec12693a...` 的 file_id），或执行图库别名种子。
5. `gallery_batch`、`gallery_batch_item` 是本地历史批次记录，云端为 0，不影响查图和业务主流程，按需迁移。
6. 运行态表（`account`、`flow`、`image_object`、`session_token`、`model_operation`、`model_attempt`、`model_task`、`quota_bucket`、`recipe_result`、`saved_recipe` 等）是各自环境运行数据；新环境不需要导入本地历史记录。

云库行数可用 DMC 查询：

```sql
SELECT GROUP_CONCAT(CONCAT(tbl, ':', n) SEPARATOR ' | ') AS counts
FROM (
  SELECT 'account' AS tbl, COUNT(*) AS n FROM account UNION ALL
  SELECT 'flow', COUNT(*) FROM flow UNION ALL
  SELECT 'gallery_batch', COUNT(*) FROM gallery_batch UNION ALL
  SELECT 'gallery_batch_item', COUNT(*) FROM gallery_batch_item UNION ALL
  SELECT 'gallery_image', COUNT(*) FROM gallery_image UNION ALL
  SELECT 'gallery_image_name', COUNT(*) FROM gallery_image_name UNION ALL
  SELECT 'image_object', COUNT(*) FROM image_object UNION ALL
  SELECT 'ingredient', COUNT(*) FROM ingredient UNION ALL
  SELECT 'ingredient_alias', COUNT(*) FROM ingredient_alias UNION ALL
  SELECT 'quota_policy', COUNT(*) FROM quota_policy UNION ALL
  SELECT 'schema_version', COUNT(*) FROM schema_version UNION ALL
  SELECT 'seasoning', COUNT(*) FROM seasoning
) x;
```

## 3. 云托管服务配置

进入「微信云托管控制台 → 环境 `todayeat` → `todayeat-server` → 服务设置 → 基础信息 → 环境变量」，在 JSON 模式维护以下变量（值从受控渠道填写）：

| 环境变量 | 用途 |
| --- | --- |
| `TODAYEAT_DB_URL`、`TODAYEAT_DB_USER`、`TODAYEAT_DB_PASSWORD` | 云 MySQL 连接 |
| `TODAYEAT_WX_APP_ID`、`TODAYEAT_WX_APP_SECRET` | 小程序登录和 `jscode2session` |
| `TODAYEAT_OPENID_LOOKUP_KEYS`、`TODAYEAT_OPENID_LOOKUP_WRITE_VERSION` | 微信 openid 到内部账户的映射 |
| `TODAYEAT_MODEL_MODE=cloudbase-task` | 模型任务票模式 |
| `TODAYEAT_MODEL_TASK_SECRET`、`TODAYEAT_MODEL_TASK_APP_ID` | 任务票签名，密钥须与 `todayeatModel` 云函数一致 |
| `TODAYEAT_MODEL_QUOTA_ENFORCEMENT_ENABLED=false` | 体验阶段关闭额度拦截（仍记账） |
| `TODAYEAT_INTERNAL_ACCESS_ENABLED=true` | 开启内测准入（名单模式） |
| `TODAYEAT_INTERNAL_ACCESS_OPEN=true` | 测试阶段跳过名单校验，所有已登录微信账户可进入业务接口；正式发布前须关闭 |
| `TODAYEAT_INTERNAL_ALLOWLIST_PATH=/app/allowlist.txt` | 容器内批准名单路径（名单模式使用） |
| `TODAYEAT_OBJECT_CLOUD_ENV=todayeat-d7ggt4eagb2b40415` | 云托管对象存储环境 ID |
| `TODAYEAT_OBJECT_BUCKET` | 云托管对象存储桶名称，从「对象存储 → 存储配置」读取 |
| `TODAYEAT_IMAGE_DIRECTORY=/tmp/todayeat-images` | 未配置对象存储时的容器内图片目录；配置对象存储后不再使用 |

另外在「微信云托管 → 云调用 → 开放接口服务」确认开关关闭：后端使用自有 AppID/AppSecret 直接调用 `api.weixin.qq.com/sns/jscode2session`，开启该开关会导致 `jscode2session` 超时或 502，登录返回 `503 LOGIN_UNAVAILABLE`。

注意：在服务设置中保存环境变量会自动触发一个 `server config change` 配置版本并发布，使用的是当前线上镜像；确认新版本上线且健康检查通过后再继续后续变更。

## 4. 后端打包与部署

### 4.1 生成部署包

部署包需要包含：

- `pom.xml`
- `src/main/`（含本次代码，例如 `CloudRunProperties.java`、`ImageStoreConfiguration.java`）
- `Dockerfile`
- `allowlist.txt`（每行一个已批准账户 UUID）

`Dockerfile` 示例（云端 Maven 构建）：

```dockerfile
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /app
COPY . /app
RUN mvn -B -q -DskipTests package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /app/target/todayeat-server-0.1.0-SNAPSHOT.jar /app/app.jar
COPY allowlist.txt /app/allowlist.txt
EXPOSE 8080
ENTRYPOINT ["java", "-Djava.security.egd=file:/dev/./urandom", "-jar", "/app/app.jar"]
```

ZIP 内路径使用正斜杠，确认包内存在 `Dockerfile`、`allowlist.txt` 和 `src/main/...`。

### 4.2 发布

1. 打开「微信云托管 → 环境 `todayeat` → `todayeat-server` → 部署发布」。
2. 选择方式选「手动上传代码包」→「压缩包（.zip）」→ 上传 zip。
3. 容器端口填 `8080`。
4. 打开「高级设置」：Dockerfile 选「有」，文件名 `Dockerfile`；备注写清本次变更。
5. 勾选「灰度发布」→「发布」。
6. 等待新版本创建、启动并通过健康检查：访问 `https://todayeat-server-377033-11-1586954990.sh.run.tcloudbase.com/actuator/health`，返回 `{"status":"UP"}`。
7. 进入「测试」步骤后点「灰度上线」→ 调整灰度流量比例到 `100%` →「结单」，确认「部署发布」总览里的「线上版本」已切换到新版本。
8. 保留上一版本（以及更早的可用版本如 `004`、`005`、`007`、`009`）供回退。

### 4.3 当前图片存储说明

体验版图片写入云托管对象存储。小程序上传原图后只提交 `fileID`，后端读取、校验并保存去元数据后的图片。实例重启或重新发布后，7 天有效期内的原图仍可读取。

## 5. 小程序构建与发布

1. 在仓库根目录执行：

```bash
npm run build:miniapp:cloud
```

产物在 `apps/miniapp/target/cloud`。

2. 用微信开发者工具导入该目录，项目 AppID 为 `wx3d07daa33a436854`，项目名建议 `todayeat-cloud`。本地联调可关闭合法域名校验。
3. 体验版上传走 `wx.cloud.uploadFile` 与 `wx.cloud.callContainer`，不需要把云托管默认公网域名加入 `request合法域名` 或 `uploadFile合法域名`。微信公众平台不允许配置该默认域名。
4. 开发管理 → 开发设置 → 基础库最低版本设为 `2.23.0` 及以上。
5. 确认业务云开发环境 `todayeat-dev-d8goa4p68ec12693a` 已部署云函数 `todayeatModel`、`todayeatGallery` 且状态为 Active；`TODAYEAT_MODEL_TASK_SECRET` 与云函数侧一致。
6. 开发者工具中点「上传」，填写版本号（例如 `0.1.49`）和备注。
7. 微信公众平台 → 管理 → 版本管理 → 开发版本，找到刚上传版本，点「选为体验版」。

## 6. 测试人员配置

当前体验测试阶段使用 `TODAYEAT_INTERNAL_ACCESS_OPEN=true`：后端不再校验批准名单，所有完成微信登录的账户均可进入，测试人员只需在微信公众平台 → 管理 → 成员管理 → 体验成员中添加，并扫码体验版即可。

注意：前端的体验成员限制不是后端安全边界，公网 API 仍可被获得登录态或被授权入口的用户调用；正式发布前关闭 `TODAYEAT_INTERNAL_ACCESS_OPEN`，恢复名单模式并重新开启额度控制。

如需恢复名单模式：

1. 在微信公众平台添加体验成员后，让测试人员扫码完成一次登录（即使提示「暂未获得内测资格」也会写入一条 `account` 记录）。
2. 在云托管 MySQL 的 DMC 查询最新账户 UUID：

```sql
SELECT LOWER(CONCAT(
  SUBSTR(HEX(id),1,8),'-',SUBSTR(HEX(id),9,4),'-',
  SUBSTR(HEX(id),13,4),'-',SUBSTR(HEX(id),17,4),'-',
  SUBSTR(HEX(id),21,12)
)) AS account_id, created_at
FROM account
ORDER BY created_at DESC
LIMIT 20;
```

3. 把该 UUID 追加到 `allowlist.txt`（每行一个 UUID，保留已有批准账户），关闭 `TODAYEAT_INTERNAL_ACCESS_OPEN` 并设置 `TODAYEAT_INTERNAL_ACCESS_ENABLED=true`，重新生成后端 ZIP 并部署新版本。
4. 名单文件打包在镜像里，每次新增测试人员都需要重新发布后端；若后续改为数据库名单配置，可只更新数据库记录。

## 7. 常见报错定位

| 现象 | 优先检查 |
| --- | --- |
| 「无法连接云托管测试会话」/「登录失败」 | 体验包是否为 `target/cloud` 最新构建；请求前缀是否为 `/api/v1`；`TODAYEAT_WX_APP_ID`/`TODAYEAT_WX_APP_SECRET` 是否对应同一小程序；开放接口服务是否关闭；内测准入配置是否完整 |
| 「暂未获得内测资格」 | 该微信账户 UUID 未加入 `allowlist.txt`，按第 6 节查询并发布新版本 |
| 「暂时无法提交，请重试。」 | 真机先确认体验包是否已改为 `wx.cloud.uploadFile`；再查 `POST /api/v1/flows/{flowId}/image` 是否返回 `503 UPLOAD_FAILED`；对象存储是否已配置 `TODAYEAT_OBJECT_CLOUD_ENV` 与 `TODAYEAT_OBJECT_BUCKET`；「开放接口服务」须保持关闭 |
| 「暂时无法完成，请重试。」 | 查看 `model_operation` 是否为 `FAILED/MODEL`；检查 `quota_policy` 是否有有效策略行；检查 `TODAYEAT_MODEL_TASK_SECRET` 与 `todayeatModel` 云函数是否一致 |
| 确认页/菜谱页图片是占位图 | 云库 `gallery_image`/`gallery_image_name` 为空，迁移本地图库数据 |
| 云托管「运行日志」看不到请求 | 后端没有 HTTP 访问日志，运行日志只显示启动/告警；通过接口响应中的 `requestId`、数据库记录或服务监控排查 |

## 8. 发布后验收清单

- [ ] `/actuator/health` 返回 `UP`，线上版本与预期一致
- [ ] 真机或开发者工具：扫码/打开体验版自动登录成功
- [ ] 选择图片并上传 → `POST /flows/{flowId}/image` 返回 `200`
- [ ] 确认页识别成功，显示食材清单且可编辑
- [ ] 生成菜谱成功，可保存
- [ ] 非名单账户返回 `INTERNAL_ACCESS_DENIED`（「暂未获得内测资格」）
- [ ] 回滚版本可用，历史版本保留
