# 07 · Hospital AI Agent 集成可行性分析（本文为核心交付）

> 当前维护版：2026-12-08；范围为当前工作区（包含尚未提交的只读工具代码）。源码是事实依据；历史行号可能已变化。

## 方案实施状态（原建议与现状分开）

已选择独立 Spring Boot agent-service，通过 HTTPS 调医院 API，透传用户 JWT，不直连医院 MySQL/Redis。原医院 JWT 和关键患者身份修复已实施；四个只读工具层已实现并通过自动测试。

原审计提出的“原系统完全零改动”“Agent 复制 Redis Token 解析”“固定 UUID token 验证”不再适用。当前医院系统已改造 JWT，Agent 不读医院 Redis。

2026-12-09 增量：已接入 DeepSeek 结构化意图识别，并新增 `/api/agent/chat` 单次只读编排，从医院目录解析真实科室和医生后执行查询，缺参或歧义时追问。实现与测试维护在 [Agent 资产](../agent/README.md)。创建/取消预约工具、模型自主多步工具循环、会话、确认令牌、幂等、数据库及限流仍是计划。提交前重查号源不能替代医院事务内的原子扣减；开启写工具前应验证并发约束。

本文保留最初架构建议作为背景；新增模块的唯一当前实现清单在 [docs/agent](../agent/README.md)。

<details>
<summary>迁移前审计原文（历史依据，不代表当前实现）</summary>

# 07 · Hospital AI Agent 集成可行性分析（本文为核心交付）

> 目标场景：患者用自然语言表达就医需求 → Agent 理解意图 → 查询真实科室/医生/排班 → 展示可选号源 → 用户选择 → **明确确认** → 重新检查号源 → 调用原挂号业务完成预约 → 返回结果。
> 本文所有"现有能力"均以源码为依据；"计划新增"明确标注，不代表已实现。

---

## 1. 三类能力划分

### 1.1 可以直接复用（已有稳定 Service / API）

| 能力 | 复用点 | 依据 |
|---|---|---|
| 查询科室 | `DepartmentController.getAllDepartments()` → `DepartmentService.getAllDepartmentTree()` | `GET /api/departments/all` |
| 查询医生 | `DoctorController.getDoctorsByDept()` → `DoctorService.getDoctorVOByDeptId()` | `GET /api/doctor/dept/{deptId}` |
| 查询排班/号源 | `PatientScheduleController.getAvailableSchedules()` → `ScheduleService.getAllSchedules(...,"open")` | `GET /api/patient/schedules/available`；`ScheduleDetailVO` 字段齐全 |
| 查询预约记录 | `PatientAppointmentController.getAppointmentsByPatient()` → `AppointmentService.getAppointmentsByPatientId()` | `GET /api/patient/appointment/list` |
| 创建预约 | `PatientAppointmentController.createAppointment()` → `AppointmentService.createAppointmentByPatient()` | `POST /api/patient/appointment/create` |
| 取消预约 | `PatientAppointmentController.cancelAppointment()` → `AppointmentService.cancelAppointment(id,pid,1)` | `PUT /api/patient/appointment/cancel` |
| 身份解析 | `TokenUtil.extractToken()` / `resolveUserIdFromToken()` | `util/TokenUtil.java` |
| 审计 | `AuditLogService.recordLog()` | `service/impl/AuditLogServiceImpl.java` |
| 通知 | `NotificationEmailService.*`（预约后自动发邮件，Agent 无需重复） | `service/NotificationEmailService.java`（`@Service` 类） |
| 前端对话 UI | `AIConsultation.vue`（聊天窗口/报告卡片/marked 渲染） | `frontend/src/views/AIConsultation.vue` |

### 1.2 需要轻量扩展

| 能力 | 扩展内容 | 原因 |
|---|---|---|
| Agent 身份透传 | 新增 Agent 侧 `UserTokenContext`（ThreadLocal/Reactor Context），调用后端时透传原始 token | 后端靠 token 识别用户 |
| 号源二次校验 | 在确认后重新调 `GET /api/patient/schedules/{scheduleId}` 校验 `availableSlots>0` | 防并发抢号 |
| 幂等控制 | 新增 `agent_request_id` 幂等键（Agent 侧去重表/Redis） | 防 LLM 重试导致重复挂号 |
| 结构化就诊信息 | 组合 `GET /api/departments/{id}` + `/api/rooms/dept/{id}` + `/api/fee/type_amount` 做聚合 Tool | 无单一接口 |
| 会话持久化 | 新增 Agent 自己的 `agent_session`/`agent_message` 表 | 原 AI 模块无服务端持久化 |
| 审计标注 | 在 `AuditLogCreateDTO.message` 加 `agent:` 前缀，或扩展字段 | 区分人工/Agent 操作 |
| 工具级鉴权 | Agent 侧校验 token 对应的 `status=verified`、`booking_status=enabled`（可复用 `UserService.selectStatusByUserId`） | 后端 create 虽校验，但 Agent 应提前拦截给友好提示 |

### 1.3 必须重新开发（原项目未实现）

| 能力 | 说明 |
|---|---|
| LLM Agent 编排 | 意图识别、槽位填充、多轮追问、工具选择、ReAct/plan-execute 循环 |
| Function Calling 层 | 工具 schema 定义（JSON Schema）、工具注册表、调用解析器、结果回填 |
| 工具后端适配层 | 把 HTTP REST 包装为 `ToolExecutor`，含 token 透传、超时、错误归一化 |
| 号源展示与选择确认 | 结构化展示候选号源、用户点选、最终信息确认门禁 |
| 服务端 LLM Client | 带超时/重试/流式/限流/密钥隔离的 DeepSeek（或其他模型）客户端 |
| RAG 知识库（可选） | 用 DB `departments`/`doctors` 生成科室知识，替代硬编码 prompt |
| 会话与上下文管理 | 服务端存储对话、上下文摘要、token 预算控制 |
| 安全护栏 | Prompt injection 防护、输出校验（科室/医生/号源必须来自工具结果）、敏感信息过滤 |
| Agent 专属测试 | 工具单测、流程集成测试、并发挂号测试 |

---

## 2. Agent Tool 设计（6 个核心 Tool）

### 2.1 总览

| 工具名 | 用途 | 认证 | 用户确认 | 一致性风险 |
|---|---|---|---|---|
| `query_departments` | 查科室树 | 否 | 否 | 低 |
| `query_doctors` | 按科室查医生 | 否 | 否 | 低 |
| `query_available_schedules` | 查可预约号源 | 否 | 否 | **中**（号源实时变化） |
| `query_appointment_records` | 查本人预约 | **是** | 否 | 低 |
| `create_appointment` | 创建预约 | **是** | **是** | **高**（并发/重复） |
| `cancel_appointment` | 取消预约 | **是** | **是（强制）** | **高**（状态/退款） |

### 2.2 工具详细定义

#### Tool 1：`query_departments`

- **用途**：把用户的"我牙疼/看心脏"映射为可挂号科室。
- **参数**：
  | 参数 | 类型 | 必填 | 说明 |
  |---|---|---|---|
  | `keyword` | string | 否 | 名称/症状关键词，Agent 侧做匹配；后端无搜索参数时拉全量树 |
- **对应 API**：`GET /api/departments/all`（`DepartmentController.getAllDepartments()`）。
- **返回**：`Result<List<DepartmentTreeVO>>` → `deptId`/`deptName`/`building`/`floor`/`room`/`children`。
- **认证**：否。
- **确认**：否。
- **风险**：低；但需防止 LLM 虚构科室——**只返回工具结果中的科室**，不在 prompt 中硬编码列表。

#### Tool 2：`query_doctors`

- **用途**：查询某科室的出诊医生及简介。
- **参数**：
  | 参数 | 类型 | 必填 | 说明 |
  |---|---|---|---|
  | `deptId` | integer | **是** | 来自 Tool 1 的 `deptId` |
- **对应 API**：`GET /api/doctor/dept/{deptId}`（`DoctorController.getDoctorsByDept()` → `DoctorService.getDoctorVOByDeptId()`）。
- **返回**：`Result<List<DoctorVO>>`：`doctorId`/`doctorName`/`title`/`bio`/`deptId`。
- **认证**：否。
- **确认**：否。
- **风险**：低；`DoctorVO` 的姓名来自 `DoctorServiceImpl.getAllDoctorsWithNameAndDept()` 联表 users。

#### Tool 3：`query_available_schedules`

- **用途**：查询指定科室/医生在日期范围内的可约号源。
- **参数**：
  | 参数 | 类型 | 必填 | 说明 |
  |---|---|---|---|
  | `deptId` | integer | 否 | 二选一至少填一个 |
  | `doctorId` | integer | 否 | 同上 |
  | `startDate` | date (YYYY-MM-DD) | 否 | 默认今天（后端逻辑） |
  | `endDate` | date | 否 | `available-schedules` 默认 +7 天；`doctor/{id}` 变体默认 +14 天 |
  | `timeSlot` | integer | 否 | 0=上午,1=下午,2=晚上 |
  | `appointmentTypeId` | integer | 否 | 号别 |
- **对应 API**：`GET /api/patient/schedules/available`（推荐，参数简单）或 `GET /api/patient/appointment/available-schedules`（参数更全）。
- **返回**：`Result<List<ScheduleDetailVO>>`，含 `scheduleId`/`doctorName`/`doctorTitle`/`workDate`/`timeSlotName`/`roomName`/`appointmentTypeName`/`maxSlots`/`availableSlots`/`bookedSlots`/`status`。
- **认证**：否。
- **确认**：否。
- **风险**：**中** —— 号源实时变化，展示结果可能过期；返回给 LLM 前应裁剪字段（去掉 `createdAt`/`updatedAt`），并限制条数防 token 爆炸。

#### Tool 4：`query_appointment_records`

- **用途**：查询当前用户本人的预约记录（"我挂过什么号"）。
- **参数**：
  | 参数 | 类型 | 必填 | 说明 |
  |---|---|---|---|
  | （无业务参数） | — | — | 用户身份完全由 token 决定 |
  | `token` | string | **是（隐式）** | 从会话上下文注入 Header |
- **对应 API**：`GET /api/patient/appointment/list`（`PatientAppointmentController.getAppointmentsByPatient()`）。
- **返回**：`Result<List<AppointmentInfoDTO>>`。
- **认证**：**是**（手工校验 token→userId→patientId）。
- **确认**：否。
- **风险**：低；**禁止**调用 `/api/patient/appointment/list/{patientId}/date` 等裸 patientId 接口。

#### Tool 5：`create_appointment`

- **用途**：在用户确认后创建预约。
- **参数**：
  | 参数 | 类型 | 必填 | 说明 |
  |---|---|---|---|
  | `scheduleId` | integer | **是** | 来自 Tool 3 的结果 |
  | `notes` | string | 否 | 备注 |
  | `patientId` | — | **禁止传** | 后端从 token 回填（Controller :84-92） |
  | `token` | string | **是（隐式）** | Header |
  | `confirmToken` | string | **是** | Agent 侧一次性确认令牌（见 2.3） |
- **对应 API**：`POST /api/patient/appointment/create` → `AppointmentService.createAppointmentByPatient()`。
- **返回**：`Result<Appointment>`（含 `appointmentId`/`queueNumber=0`/`appointmentStatus=pending`/`paymentStatus=unpaid`/`expireTime`）。
- **认证**：是；且 `status=verified`。
- **确认**：**必须**（用户明确确认 + Agent 二次校验）。
- **风险**：**高** —— 并发超卖、重复挂号、LLM 幻觉 scheduleId；必须做二次查号与幂等。

#### Tool 6：`cancel_appointment`

- **用途**：取消当前用户本人的预约。
- **参数**：
  | 参数 | 类型 | 必填 | 说明 |
  |---|---|---|---|
  | `appointmentId` | integer | **是** | 来自 Tool 4 |
  | `cancelReason` | string | 否 | 取消原因 |
  | `token` | string | **是（隐式）** | Header |
  | `confirmToken` | string | **是** | 一次性确认令牌 |
- **对应 API**：`PUT /api/patient/appointment/cancel` → `AppointmentService.cancelAppointment(id,pid,1)`。
- **返回**：`Result<String>`。
- **认证**：是；后端校验归属 + 状态。
- **确认**：**强制**（退号触发退款、号源释放、候补转正，且**退号后不可再约该排班**）。
- **风险**：**高** —— 重复取消、已支付退款、误操作；Agent 应在执行前向用户展示预约详情并二次确认。
- **新增需求**：原系统无 `confirmToken` 机制，这是 Agent 侧新增。

### 2.3 关于"用户确认"的实现方式（新增设计）

原系统没有确认令牌。建议 Agent 侧实现（不修改原后端）：

```
1. Agent 展示最终预约信息（科室/医生/日期/时段/号别/费用）
2. 用户回复"确认" → Agent 生成 confirmToken = HMAC(sessionId, appointmentIntent, TTL=120s)
3. 调用 create_appointment 时强制校验 confirmToken
4. confirmToken 一次性消费（Redis SETNX + TTL）
```

---

## 3. 推荐集成架构：方案 B（独立 Agent 服务）

### 3.1 方案对比

| 维度 | 方案 A：原 Spring Boot 内部模块 | 方案 B：独立 Spring Boot 服务（推荐） |
|---|---|---|
| 代码耦合 | 直接注入 Service，改动原项目 | HTTP 调用原 API，零侵入 |
| 鉴权复用 | 可复用 `TokenUtil` | 需透传 token（现有 API 已支持） |
| 事务边界 | 与业务同事务（易误用） | 跨服务，通过 API 保证 |
| 技术选型自由度 | 受 Spring Boot 3/Java17 限制 | 可独立选 LLM 框架/版本 |
| 部署 | 需重新打包原系统，风险高 | 独立容器，独立扩缩容 |
| 代码所有权 | 需改团队仓库 | 边界清晰，不改原业务代码 |
| LLM 资源隔离 | 与业务共用线程池/内存 | 独立资源，故障隔离 |
| 审计/合规 | 易混淆人工与 Agent | 独立服务便于标注与审计 |
| 开发成本 | 略低（省去 HTTP 客户端） | 略高（需写 Tool 适配层） |
| 回滚 | 困难（改动原系统） | 简单（停 Agent 容器即可） |

### 3.2 推荐理由（结合当前代码）

1. **任务约束是"不修改原业务代码"** → 方案 A 需要改 `pom.xml`、加 Controller，违反约束；方案 B 零侵入。
2. **原系统 API 足够完整**：6 个核心 Tool 均有现成 REST 接口（见 02），无需直接访问数据库。
3. **原系统鉴权是 token 透传型**：Agent 只需在 HTTP Header 带上用户 token，就能复用 `TokenUtil` 的整套逻辑，无需复制鉴权代码。
4. **原系统 AI 模块是失败样例**：`AIConsultationServiceImpl` 已证明"把 LLM 塞进单体"会导致硬编码、无状态、无工具；独立服务可干净重构。
5. **部署现状脆弱**：原系统 HTTPS/Docker 配置存在矛盾（见 10），独立 Agent 可避免被其牵连。

### 3.3 推荐架构图

```mermaid
graph TD
    U["患者浏览器/Vue"] -->|"自然语言 + 用户 token"| AG["Hospital AI Agent<br/>(独立 Spring Boot 服务)"]
    AG --> LLM["LLM (DeepSeek)<br/>Function Calling"]
    LLM -->|"tool_calls"| AG
    AG -->|"HTTP + 透传用户 token<br/>调用现有 REST API"| HIS["医院后端 Spring Boot<br/>(backend:8080)"]
    HIS --> DB[(MySQL)]
    HIS --> RD[(Redis)]
    HIS --> EM["邮件服务"]
    AG --> AGS[(Agent 会话库<br/>agent_session / agent_message)]
    AG --> AGR[(Agent Redis<br/>幂等键/确认令牌/限流)]
    AG -.->|"复用前端对话 UI"| U
```

**关键边界**：
- Agent **只通过 HTTP** 调用原医院系统，不直连 MySQL/Redis（除自己的实例）。
- 用户身份靠 **token 透传**（见 05 §6.2）。
- 原医院系统**不需要任何修改**（除非补并发锁，见 09）。

---

## 4. 预约 Agent 完整业务流程设计

```mermaid
sequenceDiagram
    actor U as 用户
    participant AG as Agent 后端
    participant LLM as LLM
    participant HIS as 医院后端

    U->>AG: "我想下周找心内科专家看看"
    AG->>LLM: 意图识别 + 槽位抽取（意图=挂号, 科室=心内科, 时间=下周）
    LLM-->>AG: slots {intent, deptKeyword, timeRange}
    AG->>AG: 缺"具体科室ID/医生" → 追问 or 直接查
    AG->>HIS: Tool query_departments
    HIS-->>AG: 科室树（心内科 deptId=…）
    AG->>LLM: 让 LLM 用工具结果消歧（不虚构）
    LLM-->>AG: 选定 deptId
    AG->>HIS: Tool query_doctors(deptId)
    HIS-->>AG: 医生列表
    AG->>HIS: Tool query_available_schedules(deptId, dates)
    HIS-->>AG: ScheduleDetailVO[]
    AG->>LLM: 生成自然语言候选号源展示
    LLM-->>U: "下周二上午 张医生 有3个号…"
    U->>AG: "选第2个"
    AG->>AG: 锁定 scheduleId + 生成 confirmToken
    AG->>U: 展示最终信息（科室/医生/日期/时段/费用）+ 请确认
    U->>AG: "确认"
    AG->>HIS: 二次校验 GET /api/patient/schedules/{scheduleId}
    alt 号源不足/排班停诊
        HIS-->>AG: availableSlots<=0 或 status!=open
        AG->>U: 告知号已被抢，推荐备选（回到展示步骤）
    else 号源充足
        AG->>HIS: Tool create_appointment(scheduleId, notes) + 用户token + confirmToken
        HIS-->>AG: Result<Appointment>（pending/unpaid, expire=+30min）
        AG->>U: 预约成功，30分钟内支付（附支付入口）
    end
```

### 4.1 每一步的责任划分

| 步骤 | 负责方 | 说明 |
|---|---|---|
| 自然语言输入 | 用户 | — |
| 意图识别/槽位填充 | **LLM** | 输出结构化 slots |
| 缺失信息追问 | **LLM + Agent** | LLM 决定问什么，Agent 管理对话状态 |
| 调用查询工具 | **Agent 后端** | 解析 tool_calls，执行 HTTP 调用 |
| 号源展示文案 | **LLM**（基于工具结果） | 只能用工具返回的数据，禁止自由编造 |
| 用户选择/确认 | **用户 + Agent** | Agent 生成 confirmToken，强制确认门禁 |
| 二次查号 | **Agent 后端 → 医院后端** | 防并发抢号 |
| 创建预约 | **医院后端** | 唯一业务权威（12 项校验 + 事务 + 扣号） |
| 返回结果 | **Agent 后端** | 格式化后返回用户 |
| 支付 | **原前端/原系统** | Agent 初期不接管资金操作 |

---

## 5. 风险与限制（重点）

| # | 风险 | 现有系统现状 | Agent 侧对策 |
|---|---|---|---|
| 1 | **用户身份对应** | token→Redis→userId；无 JWT | 透传用户 token；Agent 不存 admin token；用 `GET /api/patient/appointment/list` 验证 token 有效性 |
| 2 | **越权查询患者数据** | 后端多处裸 patientId 无校验 | Agent 只用带 token 的接口；`patientId` 永远不进 LLM context |
| 3 | **重复挂号** | 后端有 4 层校验但**无并发锁** | Agent 幂等键 + 二次查号 + 确认令牌；强烈建议后端补条件更新 |
| 4 | **模型虚构医生/科室/号源** | 现有 AI prompt 硬编码科室 | 所有展示数据必须来自 Tool 返回；输出校验（scheduleId 必须在工具结果集合中）；system prompt 明确禁止编造 |
| 5 | **必须用户确认** | 原系统无确认机制 | confirmToken 一次性门禁 + 展示最终信息 + 显式"确认" |
| 6 | **号源被抢** | 无锁，展示到提交有时间窗 | 提交前二次 `GET /api/patient/schedules/{scheduleId}`；失败则推荐备选 |
| 7 | **LLM 超时/工具失败** | 现有 `RestTemplate` 无超时 | Agent 侧全链路超时（LLM 10s、工具 5s）、重试（幂等查询可重试，写操作不重试）、降级话术 |
| 8 | **模型绕过 Service 执行 SQL** | 原系统无 SQL 执行接口 | Agent 工具白名单，**不提供任何 SQL/通用查询工具**；所有工具映射到固定 REST 端点 |
| 9 | **Prompt Injection** | 现有 AI 无防护 | 输入过滤 + 工具权限最小化 + 输出校验 + 系统提示词隔离 |
| 10 | **费用/支付** | 支付为模拟 | Agent 初期只返回"待支付"状态，支付引导到原前端 |
| 11 | **审计与隐私** | AI 问答写 logs 明文 | Agent 对话存自己的库并脱敏；不把病史/身份证送给 LLM |
| 12 | **多租户/会话串号** | token 是 UUID，无租户概念 | Agent 会话与 token 绑定，会话切换时清空 context |

---

## 6. 第一阶段实施建议（不做开发，仅规划）

1. **P0 契约冻结**：基于本文 02/03/07 的 API 与 DTO，冻结 6 个 Tool 的 JSON Schema。
2. **P0 身份链路验证**：写一个最小验证程序，用患者 token 调通 `/api/patient/appointment/list` 与 `/api/patient/appointment/create`（测试环境）。
3. **P0 后端加固（需团队确认）**：`available_slots` 条件更新 + 修正既有 `expire_time` 定时任务的状态语义（现 `task/AppointmentScheduledTask` 已每分钟扫描但未置 `payment_status=expired`）+ 生产禁用 `RedisInitializer`。
4. **P1 Agent 骨架**：独立 Spring Boot 服务 + LLM Client（超时/重试）+ ToolExecutor（透传 token）+ 6 个 Tool。
5. **P1 流程编排**：查询→展示→确认→二次查号→创建 的主链路 + 会话存储。
6. **P2 增强**：RAG 科室知识（替换硬编码 prompt）、取消预约 Tool、限流与护栏、Agent 专属审计。

---

**下一篇**：`08-reusable-assets.md` — 可复用/需扩展/需新增的代码资产清单。


</details>
