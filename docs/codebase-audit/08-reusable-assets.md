# 08 · 可复用资产清单

> 当前维护版：2026-12-08；范围为当前工作区（包含尚未提交的只读工具代码）。源码是事实依据；历史行号可能已变化。

## 当前可复用资产修订

| 原资产 | 当前复用方式 |
| --- | --- |
| AppointmentService / ScheduleService / DepartmentService / DoctorService | 继续通过医院 HTTP API 复用；不复制平行系统 |
| TokenUtil | 医院旧 Controller 的 JWT 兼容门面；不复制到 Agent 读 Redis |
| JwtTokenService / JwtAuthenticationFilter / JwtUser | 医院端签发及认证资产；不是独立 Agent 的签名服务 |
| AppointmentCreateParam.patientId | 医院服务端覆盖；将来的 Agent 写工具不提供 patientId |
| AIConsultation.vue | 可作为后续界面候选，当前没有接入新增工具 |
| ChatController / WebSocket Handler | 保留代码但默认禁用，不作为当前可运行能力 |
| 审计服务 | 保留原能力；尚无完整 Agent 工具审计链 |

新增工具、测试与启动方式见 [Agent 模块](../agent/README.md)。证书信任需按当前部署环境单独配置。下方 A/B/C 分类为原审计建议，不表示新增表或类已经实现。

<details>
<summary>迁移前审计原文（历史依据，不代表当前实现）</summary>

# 08 · 可复用资产清单

> 分类：**A = 直接复用** ｜ **B = 轻量扩展** ｜ **C = 必须新增**。
> 依据均为实际源码路径；"复用"指 Agent 项目可调用/借鉴，不代表原代码无需改动即可用于 Agent。

---

## 1. 最有价值的 10 项可复用资产（按价值排序）

| # | 资产 | 类型 | 路径 / 方法 | 复用方式 | 价值说明 |
|---|---|---|---|---|---|
| 1 | 预约创建业务内核 | A | `service/impl/AppointmentServiceImpl.java` → `createAppointmentByPatient()` | 经 `POST /api/patient/appointment/create` 调用 | 12 项校验 + 事务 + 费用计算 + 号源扣减 + 异步通知，是最完整的业务逻辑，绝不重写 |
| 2 | 号源查询 VO | A | `dto/ScheduleDetailVO.java` | 直接作为 Tool 返回结构 | 一次返回医生/科室/诊室/号别/号源全字段，Agent 展示所需信息齐全 |
| 3 | 可预约排班查询 | A | `PatientScheduleController.getAvailableSchedules()` → `ScheduleService.getAllSchedules(...,"open")` | `GET /api/patient/schedules/available` | 已按 `status=open` + `availableSlots>0` 过滤 |
| 4 | 科室树查询 | A | `DepartmentServiceImpl.getAllDepartmentTree()` / `getAvailableDepartmentTree()` | `GET /api/departments/all` | 二级树，含楼宇/楼层/诊室，天然适合 Agent 导诊 |
| 5 | 医生按科室查询 | A | `DoctorServiceImpl.getDoctorVOByDeptId()` | `GET /api/doctor/dept/{deptId}` | 含姓名（联表 users）、职称、简介 |
| 6 | 本人预约列表 | A | `PatientAppointmentController.getAppointmentsByPatient()` → `AppointmentService.getAppointmentsByPatientId()` | `GET /api/patient/appointment/list` | 已按 token 隔离，是 `query_appointment_records` 的直接实现 |
| 7 | 取消预约（含退款/号源释放/候补） | A | `AppointmentServiceImpl.cancelAppointment()` | `PUT /api/patient/appointment/cancel` | 复杂状态机已实现，Agent 只需触发 |
| 8 | Token 解析工具 | B | `util/TokenUtil.java` | Agent 侧借鉴逻辑（或让后端解析） | 统一 Header/Param 提取 + Redis 查询，避免重复实现 |
| 9 | 审计日志服务 | A/B | `service/impl/AuditLogServiceImpl.java` → `recordLog()` | 调用或复用 DTO | Agent 操作可标注来源，满足可追溯 |
| 10 | AI 对话前端 UI | B | `frontend/src/views/AIConsultation.vue` | 改造为 Agent UI | 聊天窗口、报告卡片、`marked` 渲染、跳转逻辑可复用 |

---

## 2. A 类：直接复用清单

### 2.1 业务 Service / API（零修改，通过 HTTP 调用）

| 能力 | API | Service 方法 | 对应 Agent Tool |
|---|---|---|---|
| 查科室 | `GET /api/departments/all` | `DepartmentService.getAllDepartmentTree()` | `query_departments` |
| 查科室详情 | `GET /api/departments/{id}` | `DepartmentService.getDepartmentById()` | （就诊信息聚合） |
| 查医生 | `GET /api/doctor/dept/{deptId}` | `DoctorService.getDoctorVOByDeptId()` | `query_doctors` |
| 查医生列表 | `GET /api/doctor/list` | `DoctorService.getAllDoctorsWithNameAndDept()` | `query_doctors`(全量) |
| 查排班 | `GET /api/patient/schedules/available` | `ScheduleService.getAllSchedules(...,"open")` | `query_available_schedules` |
| 查号源 | `GET /api/patient/appointment/available-schedules` | `ScheduleService.getAllSchedules` + 过滤 | `query_available_schedules`(备选) |
| 查号源详情 | `GET /api/patient/schedules/{scheduleId}` | `ScheduleService.getScheduleDetail()` | 二次校验 |
| 查诊室 | `GET /api/rooms/dept/{deptId}` | `ConsultationRoomService` | 就诊信息聚合 |
| 查号别费用 | `GET /api/fee/type_amount` | `AppointmentService.getAllAppointmentTypes()` | 就诊信息聚合 |
| 查预约 | `GET /api/patient/appointment/list` | `AppointmentService.getAppointmentsByPatientId()` | `query_appointment_records` |
| 建预约 | `POST /api/patient/appointment/create` | `AppointmentService.createAppointmentByPatient()` | `create_appointment` |
| 取消预约 | `PUT /api/patient/appointment/cancel` | `AppointmentService.cancelAppointment()` | `cancel_appointment` |
| 发审计 | AOP 自动 | `AuditLogService.recordLog()` | Agent 操作留痕 |

### 2.2 DTO / VO（可直接作为 Tool Schema 参考）

- `dto/ScheduleDetailVO.java` — 号源展示
- `dto/DepartmentTreeVO.java` — 科室树
- `dto/AppointmentCreateParam.java` — 建预约入参（**注意 patientId 可空**）
- `dto/AppointmentInfoDTO.java` — 预约记录
- `dto/Result.java` — 统一响应
- `dto/ConsultationRequest.java` / `ConsultationResponse.java` — 对话结构参考

### 2.3 前端资产

- `frontend/src/views/AIConsultation.vue` — 对话 UI
- `frontend/src/stores/api.js` — 已有 API 封装模式（科室/医生/会话）
- `frontend/src/components/Navigation.vue`、`Department.vue`、`ScheduleByDepartment.vue`、`MyAppointments.vue` — 可复用的展示组件与页面

### 2.4 知识素材

- `AIConsultationServiceImpl.java:42-85` 的 system prompt 含科室/诊室/专家目录 → 可作为 RAG 初始语料（**但需与 DB 对齐**）
- `resources/db/hospital.sql` + `hospital_data.sql` → 科室/医生/排班初始化数据（**不导出真实数据**）

---

## 3. B 类：轻量扩展清单

| 资产 | 扩展点 | 扩展原因 |
|---|---|---|
| `TokenUtil.java` | Agent 侧实现等价逻辑（Header/Param 提取 + Redis GET）或直接调后端 profile 接口验证 token | 独立服务不能注入 Spring Bean，需复制或 HTTP 化 |
| `AuditLogCreateDTO` / `AuditLogService` | 在 `message` 加 `agent:` 前缀；或新增 `source` 字段（需改原表，建议先用前缀） | 区分 Agent 与人工操作 |
| `ConsultationRequest.history` | 扩展为 Agent 会话消息结构（role: user/assistant/tool） | 支持工具调用历史 |
| `AIConsultationController.chat()` 审计模式 | 复用其"解析 userId 可选、问答截断 500 字"的写法 | 保持审计风格一致 |
| `AppointmentCreateParam` | Agent 侧 Tool Schema 中**去掉 patientId**，只留 scheduleId/notes | 强制由后端从 token 回填 |
| `ScheduleDetailVO` | Tool 返回前裁剪字段（去 `createdAt`/`updatedAt`）并限制条数 | 控制 LLM token 消耗 |
| `NotificationEmailService` | 无需扩展；确认 Agent 建预约后不重复发通知 | 原链路已在 `afterCommit` 发送 |
| `RedisInitializer` | 生产环境用 `@Profile("!prod")` 禁用（**建议，不在本次修改**） | 消除测试 token 后门 |

---

## 4. C 类：必须新增清单

### 4.1 Agent 核心（全新代码）

| 组件 | 说明 | 建议技术 |
|---|---|---|
| Agent 应用骨架 | 独立 Spring Boot 服务 | Spring Boot 3.x / Java 17+ |
| LLM Client | 带超时/重试/流式/限流/密钥隔离 | DeepSeek OpenAI 兼容 API 或 Spring AI |
| Function Calling 注册表 | 6 个 Tool 的 JSON Schema + 执行器 | 自研或 Spring AI `@Tool` |
| ToolExecutor | HTTP 调用原后端，透传 token，错误归一化 | WebClient / RestClient |
| 意图识别与槽位填充 | Prompt + LLM 输出结构化 slots | — |
| 对话编排器 | 查询→展示→确认→二次查号→创建 | 状态机 / ReAct 循环 |
| 会话存储 | `agent_session` / `agent_message` 表 | 独立 DB 或复用 MySQL 新库 |
| 幂等与确认令牌 | Redis SETNX + TTL | Agent 独立 Redis |
| 安全护栏 | 输出校验（ID 白名单）、注入防护、敏感过滤 | — |

### 4.2 建议新增数据表（Agent 自己库，**不在原项目创建**）

| 表 | 字段（建议） | 用途 |
|---|---|---|
| `agent_session` | `session_id`,`user_id`(来自 token),`token_hash`,`status`,`created_at`,`updated_at` | 会话与用户绑定 |
| `agent_message` | `id`,`session_id`,`role`,`content`,`tool_calls`(JSON),`created_at` | 对话持久化 |
| `agent_confirm` | `confirm_token`,`session_id`,`intent`(JSON),`expires_at`,`used` | 一次性确认令牌 |
| `agent_idempotency` | `request_id`,`user_id`,`tool`,`result_ref`,`created_at` | 写操作幂等 |

### 4.3 建议原系统加固（需团队另行决策，**本次不修改**）

| 加固项 | 代码位置 | 原因 |
|---|---|---|
| 号源原子扣减 | `AppointmentServiceImpl.createAppointmentByPatient():228-230` | 防超卖（见 09） |
| `expire_time` 超时释放语义 | **已有** `task/AppointmentScheduledTask.handleExpiredAppointments()`（每分钟），建议扩展为置 `payment_status=expired` | 现有任务已释放号源但未更新支付状态 |
| 生产禁用测试 token | `config/RedisInitializer.java` | 安全后门 |
| 强制鉴权 | `config/SecurityConfig.java` | 管理端匿名可访问 |
| WebSocket 身份校验 | `config/ChatWebSocketHandler.java:72-98` | 身份伪造 |
| 敏感凭据外置 | 各 `application-*.properties`、compose | 已泄露密钥 |

---

## 5. 复用关系总图

```mermaid
graph TD
    subgraph 原医院系统[原医院系统（只读复用）]
        S1["AppointmentServiceImpl<br/>createAppointmentByPatient"]
        S2["ScheduleServiceImpl<br/>getAllSchedules"]
        S3["DepartmentServiceImpl<br/>getAllDepartmentTree"]
        S4["DoctorServiceImpl<br/>getDoctorVOByDeptId"]
        S5["TokenUtil / AuditLogService"]
        UI["AIConsultation.vue"]
        DB1[(MySQL 24+ 表)]
    end
    subgraph Agent项目[Agent 项目（新增）]
        A1["LLM Client"]
        A2["Function Calling 注册表"]
        A3["ToolExecutor（HTTP + token 透传）"]
        A4["对话编排器"]
        A5["会话/幂等/确认存储"]
        A6["安全护栏"]
        A7["Agent UI（复用 AI.vue 改造）"]
    end
    A1 <--> A4
    A4 <--> A2
    A2 --> A3
    A3 -->|HTTP| S1
    A3 -->|HTTP| S2
    A3 -->|HTTP| S3
    A3 -->|HTTP| S4
    A3 -->|HTTP| S5
    S1 --> DB1
    A4 <--> A5
    A4 --> A6
    A7 --> A4
    UI -.借鉴 UI 结构.-> A7
```

---

## 6. 最小复用集（开发第一个 Agent 只需这些）

如果只做"查询号源 → 确认 → 挂号"的最小闭环，**最少**需要复用：

1. `GET /api/departments/all`（科室）
2. `GET /api/doctor/dept/{deptId}`（医生）
3. `GET /api/patient/schedules/available`（号源）
4. `POST /api/patient/appointment/create`（挂号）
5. `GET /api/patient/appointment/list`（本人预约/验证 token）
6. `TokenUtil` 语义（透传用户 token）

**其余全部可延后**（取消预约 Tool、RAG、支付、候补、统计）。

---

**下一篇**：`09-risks-and-open-questions.md` — 技术风险、待验证问题与人工确认清单。


</details>
