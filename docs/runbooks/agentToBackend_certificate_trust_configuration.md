# 本地 Agent 到医院后端的 HTTPS 证书信任配置

## 用途与适用范围

本文档解决独立 `agent-service` 通过 HTTPS 调用原医院后端时的本地证书信任问题。

当前本地调用链为：

```text
浏览器 / Vue 前端
        ↓
agent-service，http://localhost:8090
        ↓ HTTPS，携带当前用户 JWT
医院后端，https://localhost:8443
```

医院后端使用本地开发自签名证书。浏览器中的 Vite 代理可以配置为忽略本地自签名证书，但 Java 的 `RestClient` 默认会校验证书链。因此，必须让运行 `agent-service` 的 JVM 明确信任医院后端的公开证书。

本方案创建 **Agent 专用 truststore**，不修改操作系统证书库，也不修改全局 JDK 的 `cacerts`。

## 安全边界

| 文件 | 作用 | 是否可提交到 Git |
| --- | --- | --- |
| `backend/src/main/resources/server.p12` | 医院后端 HTTPS 身份凭证，包含私钥 | 不应提交到公开仓库 |
| `hospital-backend.pem` | 从后端导出的公开证书，不含私钥 | 可按团队策略保存，但本地开发无需提交 |
| `agent-truststore.p12` | Agent JVM 的本地信任库 | 不提交 |
| truststore 密码 | 解锁 Agent 信任库 | 不提交、不截图、不写进源码 |

禁止通过“信任所有证书”、关闭 Hostname Verification 或在 Agent 代码中跳过 TLS 校验来解决问题。这样会让 Agent 无法确认它实际连接的是可信医院后端。

## 前置条件

1. 医院后端已配置 HTTPS，并使用 `server.p12` 在 `https://localhost:8443` 启动。
2. 后端启动日志包含 `Tomcat started on port 8443 (https)`。
3. Agent 与医院后端运行在同一台开发机，Agent 的基础地址为 `https://localhost:8443`。
4. 当前 JDK 可使用 `keytool`。可通过以下命令确认：

```powershell
keytool -help
```

## 一次性初始化

以下命令在 PowerShell 中执行。请根据实际仓库位置调整 `$projectRoot`。

```powershell
$projectRoot = 'D:\Files\internship\agent\Hospital-Agent'
$certDir = "$env:USERPROFILE\.hospital-agent\certs"
$backendKeystore = "$projectRoot\backend\src\main\resources\server.p12"
$backendCertificate = "$certDir\hospital-backend.pem"
$agentTruststore = "$certDir\agent-truststore.p12"

New-Item -ItemType Directory -Force -Path $certDir
```

### 1. 导出医院后端公开证书

`server.p12` 的 alias 当前为 `server`。执行下列命令导出 PEM 格式的公开证书：

```powershell
keytool -exportcert `
  -rfc `
  -alias server `
  -keystore $backendKeystore `
  -storetype PKCS12 `
  -file $backendCertificate
```

`keytool` 会提示输入医院后端 keystore 密码。请从本地后端配置或团队的安全配置来源获取它，不要将密码写入命令历史或文档。

检查导出结果：

```powershell
Get-Content $backendCertificate -TotalCount 3
```

预期包含：

```text
-----BEGIN CERTIFICATE-----
```

### 2. 创建 Agent 专用 truststore 并导入证书

执行：

```powershell
keytool -importcert `
  -alias hospital-backend-local `
  -file $backendCertificate `
  -keystore $agentTruststore `
  -storetype PKCS12
```

首次运行时，`keytool` 会要求设置 truststore 密码。请使用只在本地保存的密码；当出现 `Trust this certificate? [no]:` 时，输入 `y`。

验证证书已导入：

```powershell
keytool -list `
  -keystore $agentTruststore `
  -storetype PKCS12 `
  -alias hospital-backend-local
```

应该看到一个 `trustedCertEntry` 条目。

## 每次通过 PowerShell 启动 Agent

PowerShell 环境变量只在当前窗口有效。因此每次新开终端运行 `agent-service` 时，都需要设置下面三个 JVM 参数。

```powershell
cd D:\Files\internship\agent\Hospital-Agent\agent-service

$truststore = "$env:USERPROFILE\.hospital-agent\certs\agent-truststore.p12"
$truststorePassword = Read-Host '请输入 Agent truststore 密码'

$env:HOSPITAL_BASE_URL = 'https://localhost:8443'
$env:JAVA_TOOL_OPTIONS = "-Djavax.net.ssl.trustStore=$truststore -Djavax.net.ssl.trustStorePassword=$truststorePassword -Djavax.net.ssl.trustStoreType=PKCS12"

Write-Host "Using truststore: $truststore"
mvn spring-boot:run
```

启动日志必须显示非空路径，例如：

```text
Picked up JAVA_TOOL_OPTIONS: -Djavax.net.ssl.trustStore=C:\Users\<username>\.hospital-agent\certs\agent-truststore.p12 ...
```

如果日志显示：

```text
-Djavax.net.ssl.trustStore=
```

表示 truststore 路径没有传给 JVM。常见原因是在新的 PowerShell 窗口中引用了已失效的 `$truststore` 变量。请重新完整执行本节的变量定义和启动命令。

## IntelliJ IDEA 配置

为避免每次在终端设置环境变量，可在 IntelliJ 的 Agent 启动配置中设置 VM options：

```text
-Djavax.net.ssl.trustStore=C:\Users\<username>\.hospital-agent\certs\agent-truststore.p12
-Djavax.net.ssl.trustStorePassword=<本地 truststore 密码>
-Djavax.net.ssl.trustStoreType=PKCS12
```

位置：

```text
Run → Edit Configurations → AgentApplication / hospital-agent-service → VM options
```

VM options 与密码不应保存到共享的项目配置、截图或提交记录中。

## 验证清单

按以下顺序启动：

1. 医院后端 `backend`，监听 `8443/https`。
2. Agent 服务 `agent-service`，监听 `8090/http`。
3. Vue 前端 `frontend`，监听 `5173/https`。

首先测试 Agent 自身：

```powershell
Invoke-RestMethod -Uri 'http://localhost:8090/api/agent/health'
```

预期：

```text
hospital-agent-service is running
```

然后使用通过医院后端登录获得的有效 JWT 测试 Agent 到医院后端的转发链路：

```powershell
$token = '<当前用户登录后获得的 JWT>'

Invoke-RestMethod `
  -Uri 'http://localhost:8090/api/agent/integration/departments' `
  -Headers @{ Authorization = "Bearer $token" }
```

预期：返回医院后端的真实科室 JSON。该请求验证了：

```text
用户 JWT
→ Agent 接收并透传 Authorization Header
→ Agent 使用 HTTPS 调用医院后端
→ 医院后端返回真实业务数据
```

## 常见故障

| 现象 | 原因 | 处理方式 |
| --- | --- | --- |
| `PKIX path building failed` | Agent JVM 不信任后端自签名证书 | 确认 truststore 中已导入公开证书，且 `JAVA_TOOL_OPTIONS` 的 `trustStore` 路径非空 |
| `-Djavax.net.ssl.trustStore=` | PowerShell 变量在新窗口中失效或变量未定义 | 重新定义 `$truststore`，再设置 `JAVA_TOOL_OPTIONS` |
| `No subject alternative names matching localhost found` | 证书已被信任，但证书 SAN 不包含 `localhost` | 重建开发证书，加入 `DNS:localhost` 和 `IP:127.0.0.1` |
| `Connection refused` | 医院后端未监听 `8443`，或 Agent 配置的协议/端口错误 | 确认后端日志和 `HOSPITAL_BASE_URL` |
| `401 Unauthorized` | JWT 缺失、过期、签名无效或未正确透传 | 重新登录获得新 JWT；确认请求带有 `Authorization: Bearer <JWT>` |
| `403 Forbidden` | JWT 有效，但角色无权访问目标医院 API | 使用正确角色账号，并检查医院后端的 Spring Security 规则 |

## 何时需要重新执行一次性初始化

不需要重复导入证书的情况：

- 重启医院后端；
- 重启 Agent 服务；
- 重启电脑；
- 新开 PowerShell 窗口。

这些情况下只需确保 Agent 启动时重新带上 truststore JVM 参数。

必须重新导出并导入证书的情况：

- `server.p12` 被替换或重新生成；
- 当前证书过期；
- Agent 改为访问另一台医院后端或另一个域名/IP；
- Agent 被部署到 Docker、服务器或另一台电脑，并且该运行环境没有这份 truststore；
- 生产环境切换为正式 CA 签发的证书链。

## 面试与答辩表述

> 医院后端在本地开发环境使用 HTTPS 自签名证书。独立 Agent 服务调用医院 API 时，Java 默认不信任该证书。为了避免关闭 TLS 校验或编写“信任所有证书”的不安全代码，我从医院后端 keystore 导出公开证书，导入 Agent 专用 truststore，并通过 JVM 参数加载。这样 Agent 仍会验证医院后端身份，同时保持 Agent 仅通过 HTTP API、透传当前用户 JWT 的业务边界。
