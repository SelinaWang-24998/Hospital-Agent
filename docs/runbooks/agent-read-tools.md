# Agent 第一阶段：只读业务工具

以当前筛选条件能匹配五条预约的患者登录，输入“查我最近两条预约”“接着看”，应分别返回第 1–2 条和第 3–4 条，再继续时只剩一条。

依次输入“明天内科有号吗”“神经内科”，核对日期和科室。也可询问某科医生擅长的方向，从医生卡片进入排班再返回，检查此前对话。

测试整周选号时，在智能问诊的预约挂号模式输入“帮我挂12.18那周神经内科的号”（日期需在可预约范围内）。有可用号源时，对话显示条数并自动打开弹窗。选择日期、时段、号别或医生，核对剩余排班和挂号费，再点击“确认预约并去支付”。可先关闭弹窗，在同一条回复中点“选择号源”重新打开。

预约验收请重启 backend、agent-service 和 frontend。用已认证测试患者进入“智能问诊 → 预约挂号”，输入“帮我挂这周内科的号”，选择有余号的排班并点击“确认预约并去支付”。关闭弹窗后可继续支付或去“我的预约”查看。点击确认将创建实际待支付记录。仅测试识别可运行 `node .\agent-intent.mjs '问题'`，仅查号源可运行 `node .\agent-chat.mjs '帮我挂这周内科的号'`。Docker Compose 从 DEEPSEEK_API_KEY 环境变量读取模型密钥。

Agent 通过 HospitalApiClient 调用医院业务。/chat 支持多轮工具调用，/intent 可独立验证模型识别。

## 自然语言查询

重启新版 Agent，保持医院后端和 DeepSeek 配置可用。若医院后端使用 HTTPS，需按部署环境为 Agent 配置 Java 信任库；JVM 全局 trustStore 会影响其他 HTTPS 连接。进入 `agent-service`：

```powershell
# 只检查 LLM 意图与参数
node .\agent-intent.mjs '问题'

# 执行完整只读查询，Node 自动编码 UTF-8
node .\agent-chat.mjs '有什么科室啊'
node .\agent-chat.mjs '内科有什么专家'
node .\agent-chat.mjs '明天还有内科号儿吗'

# 使用当前患者登录返回的 JWT，不带 Bearer 前缀
$env:AGENT_PATIENT_TOKEN = Read-Host '输入当前患者 JWT'
try {
    node .\agent-chat.mjs '我预约了什么时候的号儿'
} finally {
    Remove-Item Env:AGENT_PATIENT_TOKEN -ErrorAction SilentlyContinue
}
```

检查 status、parameters、data、candidates、options 和 related。询问父科室号源时可选择分科，个人记录需携带患者凭证。

模型根据公开目录及排班摘要组织回复。本人预约提供统计与就诊星期，明细展示在患者页面。

## 接口契约

| 工具 | Agent GET 路径 | 参数 | 医院 GET 路径 |
| --- | --- | --- | --- |
| query_departments | /api/agent/tools/departments | 无 | /api/departments/all |
| query_doctors | /api/agent/tools/doctors | deptId，正整数，必填 | /api/doctor/dept/{deptId} |
| query_available_schedules | /api/agent/tools/schedules | deptId 或 doctorId 至少一个；startDate、endDate 可选 | /api/patient/schedules/available |
| query_appointment_records | /api/agent/tools/my-appointments | 不接受查询参数；必须提供患者 Bearer JWT | /api/patient/appointment/list |

前三项为公开查询；如果提供 Authorization，将原样透传。本人预约必须携带凭证，身份、有效期、角色及数据归属由医院后端验证。Agent 不通过解码未验证的 JWT 决定身份，也不会将 JWT 作为工具参数或返回字段。

日期按 Asia/Shanghai 计算，格式 yyyy-MM-dd。默认查询今天起7天；可查询范围为今天至今天+29天，结束日期不得早于开始日期。非法参数返回400且不会调用医院 API。

成功结构：`{"code":200,"tool":"query_departments","data":[]}`。空数组表示真实查询无结果；医院 HTTP 200 中的业务失败不会伪装为空成功。

科室、医生、排班和预约字段按白名单返回。排班 fee 表示号别原价。医院接口返回完整列表，Agent 在筛选后分页展示本人预约。

## 本地验证

先确保 backend 与 agent-service 的 HTTPS 信任配置符合当前部署环境，再启动服务。

```powershell
$agentUrl = 'http://localhost:8090'
Invoke-RestMethod "$agentUrl/api/agent/tools/departments" | ConvertTo-Json -Depth 12

# 使用上一条真实响应中的科室 ID
$deptId = Read-Host '输入真实科室 ID'
Invoke-RestMethod "$agentUrl/api/agent/tools/doctors?deptId=$deptId" | ConvertTo-Json -Depth 8
Invoke-RestMethod "$agentUrl/api/agent/tools/schedules?deptId=$deptId" | ConvertTo-Json -Depth 8

# 在本机输入新登录获得的患者凭证，不要将它提交或贴入日志
$patientToken = Read-Host '输入当前患者 JWT'
Invoke-RestMethod "$agentUrl/api/agent/tools/my-appointments" -Headers @{Authorization="Bearer $patientToken"} | ConvertTo-Json -Depth 8
```

人工验收：对照原系统查看科室、医生、排班与本人预约；用两个患者分别查询，应各自只返回本人记录；管理员或医生 Token 查询本人患者预约应被医院后端拒绝；附加 patientId 应返回400。

## 错误与测试

连接超时5秒、读取超时15秒；禁用自动重定向，避免将用户凭证带到其他地址；不自动重试。上游401/403保留相应HTTP语义，连接或TLS失败返回502，超时返回504，错误响应不回显上游原始日志或凭证。

```powershell
cd agent-service
mvn test
```

自动测试使用受控 HTTP 响应验证请求路径、参数、凭证透传、字段过滤、非法输入与错误映射；运行时代码仍调用真实医院服务。自动测试不替代本地真实数据联调。

启动类在 `src/main/java/org/example/hospitalagent/AgentApplication.java`；不要将手写源码放到 `target/generated-sources`，该目录属于构建产物。
