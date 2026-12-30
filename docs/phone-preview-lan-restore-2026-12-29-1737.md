# 局域网预览代理恢复（2026-12-29 17:37）

电脑以太网地址是 `192.168.1.2/24`，网关 `192.168.1.1`，网卡配置为 Public。恢复前 `192.168.1.2:18081` 已停止，仅 `127.0.0.1:18080` 在听。本轮在保留终端中重新拉起原代理，没有新建服务、计划任务、环境或公网入口，也没有改配额或调用模型。

## 当前监听

- 后端：`127.0.0.1:18080`，健康检查 `http://127.0.0.1:18080/actuator/health` 返回 UP
- 代理：仅 `192.168.1.2:18081`，进程命令为 `deploy/phone-preview.cjs 192.168.1.2 24 18081`
- 保留终端：`phone-preview-proxy`，`--keep-open`
- `127.0.0.1:18081` 和 `192.168.1.2:18080` 均不可达

## 手机可先做的无模型探测

手机需与电脑同一 `192.168.1.0/24` 网段。这些请求不调用模型：

- `GET http://192.168.1.2:18081/api/v1`：本机探测返回 `404 RESOURCE_UNAVAILABLE`，说明代理已接到请求并拒绝非业务路由
- `POST http://192.168.1.2:18081/api/v1/sessions`，正文 `{"code":"local-phone-preview"}`：本机探测返回 `200 OK`
- `POST` 同一地址、正文 `{"code":"local-approved"}`：`401 LOGIN_CODE_INVALID`
- 未授权上传：`401 SESSION_EXPIRED`
- `GET http://192.168.1.2:18081/actuator/health`：`404 RESOURCE_UNAVAILABLE`

当日配额仍为用户 `39/40`、全局 `39/240`。

## 防火墙

只读检查没有找到 `18081` 或 Todayeat 入站规则。当前用户不是管理员，不能添加规则。若手机探测不到上述地址，需要管理员只放行同一子网：

```powershell
New-NetFirewallRule -DisplayName "Todayeat dev phone preview TCP 18081" -Direction Inbound -Protocol TCP -LocalAddress 192.168.1.2 -LocalPort 18081 -RemoteAddress 192.168.1.0/24 -Action Allow -Profile Public
```

不要放行其他网段，也不要把 `18080` 暴露到局域网。

## 预览码

本轮没有重出二维码。最近一张业务码是 `docs/phone-preview-qr-2026-12-29-172843.jpg`。若该码已过期扫不开，再重出预览码。
