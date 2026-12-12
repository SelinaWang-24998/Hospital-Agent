# IntelliJ IDEA Maven 仓库与 Agent HTTPS 信任库排障手册

> 适用范围：Hospital-Agent 的 `backend` 与 `agent-service` 本地开发环境。
>
> 目标：避免 IDEA、命令行 Maven 使用不同本地仓库造成依赖“明明下载过却找不到”，并让独立 Agent 服务能够安全调用使用自签名 HTTPS 证书的医院后端。

## 1. 两类问题与最终结论

本项目曾同时出现两类表面上不相关的问题：

1. IDEA 打开 `agent-service/pom.xml` 后，所有 Spring Boot 依赖标红，无法运行 `AgentApplication`。
2. Agent 服务调用 `https://localhost:8443` 的医院后端时，Java 报 `PKIX path building failed`。

两者的正确处理边界如下：

| 现象 | 根因 | 正确修复 |
| --- | --- | --- |
| IDEA 找不到 `spring-boot-starter-parent`、`spring-boot-starter-web`、`spring-boot-maven-plugin` | IDEA 配置了错误或不完整的 Maven 本地仓库 | 让 IDEA 使用与已能运行项目一致的本地仓库：`C:\Users\<用户名>\.m2\repository` |
| Agent 调医院后端时出现 `PKIX path building failed` | Agent 使用的 JDK 不信任医院后端的自签名证书 | 导出医院后端公钥证书，导入 Agent 专用 truststore，并在 Agent JVM 中显式指定该 truststore |
| Agent 启动时出现 `problem accessing trust store` | truststore 路径、密码或类型不正确 | 先用 `keytool -list` 验证 truststore，再修正 JVM 参数 |

不要用“信任所有 HTTPS 证书”的代码绕过 TLS 校验；这会让 Agent 无法验证它连接的是否为真实医院后端。

---

## 2. IDEA Maven 设置：推荐基线

路径：

```text
File
→ Settings
→ Build, Execution, Deployment
→ Build Tools
→ Maven
```

本机推荐配置：

| 设置项 | 推荐值 | 说明 |
| --- | --- | --- |
| Maven 主路径 | `D:\Download\Maven\apache-maven-3.9.8-bin\apache-maven-3.9.8` | 与命令行使用同一 Maven 版本，减少 Maven 行为差异。 |
| 脱机工作 | **不勾选** | 初次导入或缺失依赖时必须允许 Maven 下载。 |
| 用户设置文件 | 默认 `C:\Users\<用户名>\.m2\settings.xml` | 不强制覆盖为 Maven 安装目录中的 `conf\settings.xml`，除非已确认该文件有效。 |
| 本地仓库 | `C:\Users\<用户名>\.m2\repository` | 必须与已成功构建/运行项目的本地依赖缓存保持一致。 |
| “重写本地仓库” | 勾选 | 明确固定 IDEA 使用上述本地仓库。 |
| 使用 `.mvn/maven.config` | 勾选 | 让项目自己的 Maven 配置参与构建。 |

### 为什么仓库路径很重要？

Maven 不会自动合并多个本地仓库。若命令行曾下载依赖到：

```text
C:\Users\<用户名>\.m2\repository
```

但 IDEA 被设置为：

```text
D:\Download\Maven\Jar Packages
```

那么 IDEA 会把第二个目录当成唯一的本地仓库。只要其中没有完整的 Spring Boot 父 POM 或依赖元数据，IDEA 就会显示“找不到依赖”，即使命令行项目能够正常工作。

### Maven 配置修改后的固定动作

1. 点击 `Apply` 和 `OK`。
2. 打开右侧 **Maven** 工具窗口。
3. 点击 **Reload All Maven Projects**（循环箭头）。
4. 等待同步完成后再判断 `pom.xml` 是否仍标红。
5. Maven 依赖恢复后，再右键 `AgentApplication.java` 选择 `Run 'AgentApplication.main()'`。

### Maven 同步仍失败时

不要只看 `pom.xml` 的红线。打开 IDEA 的 Maven / Event Log，找到**第一条**实际下载错误，例如：

```text
Could not transfer artifact ...
```

再根据错误处理网络、代理、镜像或证书问题。常见的顶层“找不到依赖”只是后果。

---

## 3. Agent 与医院后端的 HTTPS 链路

本地服务拓扑：

```text
Vue / 浏览器 (https://localhost:5173)
        ↓
Agent 服务 (http://localhost:8090)
        ↓  HTTPS + 用户 JWT
医院后端 (https://localhost:8443)
```

医院后端的 HTTPS 证书来自：

```text
backend/src/main/resources/server.p12
```

它是本地自签名证书。浏览器可以手动点击“继续访问”，但 Java 服务端 HTTP 客户端不会弹窗；Agent 的 JDK 必须显式信任该证书。

### 3.1 创建 Agent 专用 truststore

以下命令在 PowerShell 中执行。路径和密码仅为示例，真实密码不要提交到 Git。

```powershell
cd D:\Files\internship\agent\Hospital-Agent

$certDir = "$env:USERPROFILE\.hospital-agent\certs"
$backendKeystore = "D:\Files\internship\agent\Hospital-Agent\backend\src\main\resources\server.p12"
$backendCert = "$certDir\hospital-backend.pem"
$agentTruststore = "$certDir\agent-truststore.p12"

New-Item -ItemType Directory -Force -Path $certDir

keytool -exportcert `
  -rfc `
  -alias server `
  -keystore $backendKeystore `
  -storetype PKCS12 `
  -storepass changeit `
  -file $backendCert

keytool -importcert `
  -noprompt `
  -alias hospital-backend-local `
  -file $backendCert `
  -keystore $agentTruststore `
  -storetype PKCS12 `
  -storepass <本地truststore密码>
```

验证 truststore：

```powershell
keytool -list `
  -keystore $agentTruststore `
  -storetype PKCS12 `
  -storepass <本地truststore密码> `
  -alias hospital-backend-local
```

如果这条命令失败，先不要启动 Agent；优先修正 truststore 路径、密码或类型。

---

## 4. IDEA 中固定 Agent JVM 参数

Agent 服务需要固定使用自己的 truststore。配置路径：

```text
Run
→ Edit Configurations...
→ AgentApplication / hospital-agent-service
```

### VM options

将下列内容填到 **VM options**，替换为本机路径和密码：

```text
-Djavax.net.ssl.trustStore=C:\Users\<用户名>\.hospital-agent\certs\agent-truststore.p12 -Djavax.net.ssl.trustStorePassword=<本地truststore密码> -Djavax.net.ssl.trustStoreType=PKCS12
```

### Environment variables

在 **Environment variables** 添加：

```text
HOSPITAL_BASE_URL=https://localhost:8443
```

`HOSPITAL_BASE_URL` 表示 Agent 调用医院后端的目标地址；它不是浏览器访问的前端地址。

### 参数含义

| JVM 参数 | 作用 |
| --- | --- |
| `javax.net.ssl.trustStore` | Agent JDK 用来验证远端 HTTPS 证书的 truststore 文件。 |
| `javax.net.ssl.trustStorePassword` | 打开该 truststore 的密码。 |
| `javax.net.ssl.trustStoreType=PKCS12` | 明确文件格式，避免 JDK 按默认 JKS 解析。 |

### 绝不提交的内容

以下内容只能保存在本机 Run Configuration、系统环境变量或未追踪配置中：

- truststore 密码；
- JWT_SECRET；
- DeepSeek API Key；
- 数据库、Redis、邮箱密码；
- 登录 JWT / Bearer Token。

truststore 文件建议放在：

```text
C:\Users\<用户名>\.hospital-agent\certs\
```

不要放到 Git 仓库中。

---

## 5. 标准启动与验证顺序

### 启动顺序

```text
1. backend（IDEA，JDK 17）
   └─ https://localhost:8443

2. agent-service（IDEA，包含 truststore VM options）
   └─ http://localhost:8090

3. frontend（Vite）
   └─ https://localhost:5173
```

### 健康检查

浏览器访问：

```text
http://localhost:8090/api/agent/health
```

预期：

```text
hospital-agent-service is running
```

### Agent → 医院后端联通性检查

`agent-service` 的业务集成接口要求用户 JWT，这是刻意的安全设计。直接在浏览器地址栏访问：

```text
http://localhost:8090/api/agent/integration/departments
```

得到：

```json
{"code":401,"message":"需要用户 JWT","data":null}
```

说明 Agent 已启动且匿名访问被正确拒绝。

使用重新登录得到的三段式 JWT 测试：

```powershell
$token = "<从前端Local Storage复制的JWT>"

Invoke-RestMethod `
  -Uri "http://localhost:8090/api/agent/integration/departments" `
  -Headers @{ Authorization = "Bearer $token" }
```

JWT 的格式必须包含两个 `.`，即三段：

```text
header.payload.signature
```

UUID（例如 `xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx`）不是 JWT，不能用于改造后的 Agent 链路。

---

## 6. 快速故障对照表

| 现象 | 优先检查 | 预期处理 |
| --- | --- | --- |
| IDEA 的 Agent `pom.xml` 全红 | IDEA 本地仓库路径是否为 `C:\Users\<用户名>\.m2\repository` | 修正 Maven 设置并 Reload Maven Project。 |
| Agent 无法启动，`problem accessing trust store` | truststore 路径、密码、类型 | 使用 `keytool -list` 先验证文件，再检查 VM options。 |
| Agent 调医院后端报 `PKIX path building failed` | Agent JVM 是否加载了 truststore | 检查 VM options；确认 Agent 完整重启。 |
| Agent 调后端报 `No subject alternative names matching localhost found` | 后端证书 SAN | 重新生成包含 `DNS:localhost` 与 `IP:127.0.0.1` 的本地开发证书。 |
| Agent 集成接口返回 `401 需要用户 JWT` | 是否携带 Bearer JWT | 重新登录，从浏览器 Local Storage 复制三段式 JWT。 |
| Agent 集成接口带 UUID 后返回 401/500 | 是否仍使用旧 Redis UUID Token | 停止旧后端，使用 JWT 版后端重新登录。 |

---

## 7. 面试讲解版本

> Hospital-Agent 使用独立 Spring Boot Agent 服务调用原医院系统 HTTP API。原医院后端本地使用自签名 HTTPS 证书，因此 Agent 不能通过关闭 SSL 校验来绕过安全问题，而是将医院后端公钥证书导入 Agent 专用 PKCS12 truststore，并通过 JVM 参数固定加载。用户身份通过 Bearer JWT 从前端传给 Agent，再由 Agent 原样透传给医院后端；Agent 不保存管理员 Token，也不直接访问医院数据库。

> 开发环境中，我统一 IDEA 与命令行 Maven 的本地仓库，避免 IDE 使用空仓库而导致“依赖找不到”的伪代码问题。这样可以确保原医院后端、Agent 服务和前端使用一致的构建与安全配置。
