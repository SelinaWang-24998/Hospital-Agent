# Hospital-Agent · Agent 服务

`agent-service` 为医院前端提供患者预约助手、管理员运营分析和运营周报问答。它是独立的 Java 17 / Spring Boot 服务，通过医院 API 调用现有业务，通过 DeepSeek 识别问题和生成查询计划。 [项目总览和完整启动顺序](../README.md)

## 患者对话

一次对话可以组合多个已注册的工具。Agent 使用本轮医院目录解析科室或医生，按日期查询可约或满号排班，读取当前患者的预约、候补和通知信息。前端带上最近四个问题及查询条件，支持继续筛选、翻页和追问。医生卡片会优先呈现仍有号源的医生。

| 能力 | 执行方式 |
| --- | --- |
| 查询业务信息 | 查询科室、医生、号源、候补、通知、挂号费及个人预约，必要时提供对应患者页面入口 |
| 确认业务操作 | 患者选中具体记录并确认。Agent 校验与当前凭证绑定的一次性确认码，并重新读取目标状态。医院后端核验身份、归属和业务条件后执行 |
| 改约和支付 | 通过对话打开医院原有弹窗，由患者选择并确认 |
| 恢复历史 | 医院后端在 MySQL 按登录账号保存问题、回复和时间。前端默认恢复最近 30 轮，并支持分页查询更早记录 |

登录凭证只随医院 API 请求传递。确认码存在 Agent 进程内，单实例有效期两分钟，服务重启后需重新查询并选择目标。

## 管理员分析和周报

| | 运营数据分析 | 院务运营周报 |
| --- | --- | --- |
| 数据读取 | 按请求读取所选期间和等长前期的业务源表，默认上一完整自然周 | 读取 MySQL 科室日汇总，比较相邻两个完整自然周 |
| 数据处理 | JDBC 元数据识别查询字段与 SQL 类型，按规则检查缺失、重复和异常行，再按日期及科室累计有效记录 | 医院后端按日期抽取排班和预约，分别聚合号源与预约计数，按日整批替换目标表结果 |
| 模型与程序分工 | DeepSeek 选择概览、趋势、排名或比较，Java 执行固定分析方法，返回结果和质量信息 | DeepSeek 解析周次、指标、科室和排序，Java 计算排名和变化，简报基于这些汇总指标 |
| 页面结果 | 指标、结论、图表、质量明细及 HTML 报告 | 两周科室指标、变化简报与缺失汇总日期 |

周报每天 03:15（上海时间）重算最近两个完整自然周，也支持管理员手动回补最多 31 个已结束自然日。`operations_daily_department` 按日期与科室保存分子和分母，`operations_daily_run` 标记已处理日期。回补在事务中重建所选日期，同一源数据重复处理时汇总数值一致。实时分析结果随请求返回。取消率为取消数除以预约数，号源利用率为占用号源除以总号源，分母为零时显示为空。

## 本地配置和启动

先启动医院后端并确认 MySQL、Redis 已连接。Agent 需要医院后端地址、模型配置及到后端的网络连接。MySQL、Redis 和新增表均由医院后端管理。

将 `src/main/resources/application-local.example.yml` 复制为同目录下的 `application-local.yml`，按实际环境修改。Agent 默认启用 `local` profile。模板开启了 HTTP 代理，直连时把 `enabled` 改为 `false`。

```yaml
agent:
  hospital-base-url: https://localhost:8443
  deepseek-api-url: https://api.deepseek.com/chat/completions
  deepseek-model: deepseek-flash
  deepseek-api-key: "<自己的 DeepSeek API Key>"
  http-proxy:
    enabled: false
    host: 127.0.0.1
    port: 7890
```

| 配置项 | 环境变量 | 用途 |
| --- | --- | --- |
| `agent.hospital-base-url` | `AGENT_HOSPITALBASEURL` | Agent 可访问的医院后端地址 |
| `agent.deepseek-api-key` | `AGENT_DEEPSEEKAPIKEY` | DeepSeek API Key |
| `agent.deepseek-api-url` | `AGENT_DEEPSEEKAPIURL` | 模型的 Chat Completions 地址 |
| `agent.deepseek-model` | `AGENT_DEEPSEEKMODEL` | 账号可用的模型名称 |
| `agent.http-proxy.enabled` | `AGENT_HTTPPROXY_ENABLED` | 是否通过配置的 HTTP 代理访问 DeepSeek |
| `server.port` | `SERVER_PORT` | Agent 的监听端口，默认 `8090` |

本地后端使用自签名证书时，Agent JVM 需要信任它。从仓库根目录执行以下命令，将后端公开证书导入一份保留公共 CA 的 JDK 信任库副本。`keytool` 会提示输入相应存储的口令，优先使用实际运行 Agent 的 JDK 的 `keytool`。使用已有受信任 HTTPS 证书时可沿用 JVM 的默认信任库。

```powershell
keytool -exportcert -rfc -alias server -storetype PKCS12 -keystore backend/src/main/resources/server.p12 -file "$env:TEMP/hospital-backend.crt"
Copy-Item "$env:JAVA_HOME/lib/security/cacerts" "$env:TEMP/hospital-agent-cacerts"
keytool -importcert -alias hospital-backend-dev -file "$env:TEMP/hospital-backend.crt" -keystore "$env:TEMP/hospital-agent-cacerts"
```

确认公开证书的来源后接受导入。在启动 Agent 的终端指定这份信任库，保留路径的双引号以支持含空格的目录。

```powershell
$env:JAVA_TOOL_OPTIONS = '-Djavax.net.ssl.trustStore="{0}/hospital-agent-cacerts"' -f $env:TEMP
mvn -pl agent-service spring-boot:run
```

应用服务器正常启动后，在另一终端验证存活和到医院后端的连通性。`health` 仅检查 Agent 进程，科室接口还会读取医院目录。

```powershell
Invoke-RestMethod http://localhost:8090/api/agent/health
Invoke-RestMethod http://localhost:8090/api/agent/tools/departments
```

## 核心接口

带角色要求的接口使用 `Authorization: Bearer <当前账号 JWT>`。医院后端验证该凭证。提交请求使用 UTF-8 JSON，日期格式为 `yyyy-MM-dd`。

| 服务 | 方法及路径 | 身份 | 主要参数和返回值 |
| --- | --- | --- | --- |
| Agent | `GET /api/agent/health` | 公开 | 返回服务状态文本 |
| Agent | `GET /api/agent/tools/departments` | 公开 | 读取院内科室树，可用来检查 Agent 到医院后端的连接 |
| Agent | `POST /api/agent/chat` | 公共查询可匿名，本人记录使用患者 JWT | `message`，可选 `context`。返回 `reply`、`data`、`options`，需要补充信息时返回澄清状态 |
| Agent | `POST /api/agent/appointments/confirm` | 患者 | 提交本轮返回的 `confirmToken`，成功返回 `appointmentId` |
| Agent | `POST /api/agent/actions/confirm` | 患者 | 提交操作的 `confirmToken`，修改备注时附带 `details` |
| 医院后端 | `GET /api/patient/agent-history` | 患者 | 可选 `before`，每页最多 30 轮。返回 `turns`、`nextBefore` |
| Agent | `POST /api/agent/operations-analysis` | 管理员 | `question`，可选 `from`、`to`。`question` 可为空字符串，日期同时提供时最多 31 个已结束自然日。返回结论、统计行、图表及质量检查 |
| 医院后端 | `GET /api/admin/operations-weekly` | 管理员 | 可选 `weekStart`，指定已结束自然周的周一。返回科室指标和待汇总日期 |
| 医院后端 | `POST /api/admin/operations-weekly/backfill` | 管理员 | `from`、`to`，返回回补天数 |
| Agent | `POST /api/agent/operations-weekly/chat` | 管理员 | `question`、可选 `weekStart`。返回 `reply`、`report`、`findings` |

### 患者对话示例

在仓库根目录用随仓库提供的 Node.js 客户端发送 UTF-8 请求。请求本人记录时，在当前终端将测试患者登录取得的 JWT 放入 `AGENT_PATIENT_TOKEN`，变量只填令牌本身。

```powershell
node .\agent-service\agent-chat.mjs "有哪些科室？"
node .\agent-service\agent-chat.mjs "查一下我最近两条预约"
```

### 管理员趋势分析示例

在当前 PowerShell 中将测试管理员 Token 放入 `HOSPITAL_ADMIN_TOKEN`。日期省略时使用上一个完整自然周。需要观察有数据的日期时，在请求体中同时填入 `from` 和 `to`。

```powershell
$headers = @{ Authorization = "Bearer $env:HOSPITAL_ADMIN_TOKEN" }
$body = @{ question = "查看每天的号源利用率趋势" } | ConvertTo-Json -Compress
Invoke-RestMethod -Method Post -Uri http://localhost:8090/api/agent/operations-analysis `
  -Headers $headers -ContentType "application/json; charset=utf-8" `
  -Body ([Text.Encoding]::UTF8.GetBytes($body))
```

