# 04 · 核心业务流程还原

智能问诊支持在对话内查看科室与医生卡片，展开医生公开简介，并进入对应医生的排班页。从该入口返回时恢复原对话。问诊与预约回复均使用 Vue 文本渲染，支持换行和加粗。

> 当前维护版：2026-12-08；范围为当前工作区（包含尚未提交的只读工具代码）。源码是事实依据；历史行号可能已变化。

## 当前认证与预约流程

```text
账号密码/验证码 → 原 LoginController 校验 → JwtTokenService 签发
→ 前端 localStorage → Axios Authorization Header
→ JwtAuthenticationFilter 验签/issuer/exp/role → SecurityContext(JwtUser)
→ URL 角色授权 → 旧 Controller 通过 TokenUtil 再解析 JWT
→ userId 查询患者 → 原 AppointmentService
```

创建预约现在无条件以当前用户对应患者覆盖客户端 patientId；改约、日期列表、详情、可否改约和备注同样使用服务端推导身份。Controller 尚未全面迁移为直接读取 SecurityContext。支付、退号、通知、候补业务内核沿用原实现；没有因 JWT 获得并发防超卖能力。

医患 WebSocket 流程默认不运行。新增 Agent 只读查询流程见 [Agent 模块](../agent/README.md)，创建/取消工具和用户确认流程尚未实现。

<details>
<summary>迁移前审计原文（历史依据，不代表当前实现）</summary>

# 04 · 核心业务流程还原

> 所有流程均按实际源码方法调用顺序还原，标注行号/方法名。未找到的环节明确标记"未找到"。

---

## A. 用户认证流程

### A.1 登录（✅ 已实现）

```mermaid
sequenceDiagram
    participant FE as Vue 前端
    participant LC as LoginController
    participant CS as CaptchaService
    participant US as UserService
    participant R as Redis
    participant OS as OnlineStatusService
    participant AL as AuditLogService

    FE->>LC: POST /api/auth/login {account,password,roleType,captchaId,captchaCode}
    LC->>CS: verifyGraphCaptcha(captchaId, captchaCode)
    CS->>R: 校验图形验证码
    R-->>CS: true/false
    alt 验证码错误
        LC-->>FE: Result(401,"验证码错误或已过期")
    else 通过
        LC->>US: getOne(username OR email OR phone = account)
        US-->>LC: User
        LC->>LC: BCryptPasswordEncoder.matches(password, user.password)
        LC->>LC: roleType 与 user.roleType 比对
        LC->>LC: doctor 角色额外校验 status != unverified
        LC->>LC: token = UUID.randomUUID()
        LC->>R: SET auth:token:{token}=userId (7 days)
        LC->>R: SET auth:user-token:{userId}=token (7 days)
        LC->>OS: markPatientOnline/markDoctorOnline
        LC->>AL: recordLog(userId, login)
        LC-->>FE: Result(200, {token, roleType, patientId|doctorId, email, status})
    end
```

**代码依据**：`controller/LoginController.java:55-162`（方法 `login`）；密码校验 `:96-99`；token 生成 `:117`；Redis 写入 `:121-124`；角色分支 `:135-150`。

### A.2 Token 校验与身份获取（✅ 已实现，非 JWT）

```
TokenUtil.extractToken(authHeader, tokenParam)
  ├─ Header 以 "Bearer " 开头 → 去掉前 7 位
  └─ 否则取 ?token= 参数
TokenUtil.resolveUserIdFromToken(token)
  └─ Redis GET "auth:token:" + token → Long userId
```

**代码依据**：`util/TokenUtil.java:23-48`。**没有** JWT 签名校验、没有过期时间自解析（过期靠 Redis TTL 7 天）、没有权限声明（claims）。

### A.3 权限判断（❌ 未实现真正的后端鉴权）

- `config/SecurityConfig.java:19-41`：`authorizeHttpRequests` 中 `/api/auth/**`、`/api/captcha/**`、`/public/**`、`/error` permitAll，**`/api/**` 也 permitAll**，`anyRequest().permitAll()`；`csrf/disable`、`formLogin/disable`、`httpBasic/disable`。
- 角色判断散落在 Controller 内（如 `createAppointment` 检查 `status=verified`），**没有基于 Spring Security 的 `@PreAuthorize`/角色拦截**。
- CORS：`config/SecurityConfig.java:49-68` 用 `allowedOriginPatterns` 放行 localhost/127.0.0.1/10.*/192.168.*/172.16.* 及 HTTP 本地，支持局域网访问；`WebMvcConfig.java` 也有 CORS 配置（重复）。
- `config/RedisInitializer.java:17-33`：**每次启动写入硬编码测试 token**（admin/patient 各一），生产环境若不禁用等于留后门。

---

## B. 预约挂号流程（✅ 核心已实现）

### B.1 从查询排班到创建预约

```mermaid
sequenceDiagram
    participant P as 患者/Agent
    participant D as DepartmentController
    participant DOC as DoctorController
    participant PS as PatientScheduleController
    participant PA as PatientAppointmentController
    participant AP as AppointmentServiceImpl
    participant DB as MySQL
    participant RM as Redis

    P->>D: GET /api/departments/all
    D-->>P: 科室树
    P->>DOC: GET /api/doctor/dept/{deptId}
    DOC-->>P: 医生列表
    P->>PS: GET /api/patient/schedules/available?deptId&startDate&endDate
    PS->>DB: getAllSchedules(status=open) + filter availableSlots>0
    PS-->>P: ScheduleDetailVO[]（含 doctorName/roomName/fee）
    P->>PA: POST /api/patient/appointment/create {scheduleId, notes?} + token
    PA->>RM: resolveUserIdFromToken(token)
    PA->>DB: selectStatusByUserId(userId) 必须 verified
    PA->>DB: 若 patientId 空 → 按 userId 查 patientId 并回填
    PA->>AP: createAppointmentByPatient(param) [@Transactional]
    AP->>DB: 12 项校验（见下）
    AP->>DB: INSERT appointment (pending/unpaid, queueNumber=0, expire=+30min)
    AP->>DB: UPDATE schedule.available_slots = available_slots - 1
    AP-->>PA: Appointment
    PA->>AL: 审计 create/appointment
    PA-->>P: Result<Appointment>
    Note over AP,DB: afterCommit → CompletableFuture 异步发邮件
```

### B.2 `createAppointmentByPatient()` 的 12 项校验（代码顺序）

| # | 校验 | 代码位置 | 失败信息 |
|---|---|---|---|
| 1 | 患者存在 | `:82-85` | 患者信息不存在 |
| 2 | 用户存在 | `:87-90` | 用户信息不存在 |
| 3 | `bookingStatus != disabled` | `:93-109` | 含禁号类型/原因/解禁时间的消息 |
| 4 | 抢号间隔 ≥ 60 秒 | `:112`、`:254-292` | 过于频繁，累计 3 次警告将限号 |
| 5 | 排班存在 | `:114-117` | 排班不存在 |
| 6 | `status == open` | `:120-122` | 该排班已停诊 |
| 7 | `availableSlots > 0` | `:125-127` | 号源已满 |
| 8 | 同排班无 `pending/booked` 预约 | `:130-137` | 请勿重复挂号 |
| 9 | 同排班无 `waiting` 候补 | `:140-147` | 已在候补队列 |
| 10 | 同日同时段无其他预约 | `:149-164` | 该时段已有预约 |
| 11 | 该排班无 `cancelled` 记录 | `:166-174` | 退号后禁止再约此排班 |
| 12 | 号别存在 + 计算费用 | `:177-201` | 号别类型不存在 |

### B.3 并发控制、事务、重复预约分析

| 问题 | 结论 | 依据 |
|---|---|---|
| 号源数量如何维护 | `schedules.available_slots` 读-改-写（`-1`） | `:228-230` |
| 是否存在并发控制 | ❌ **未找到**：无 `@Version`、无 `SELECT ... FOR UPDATE`、无 `synchronized`/锁、无 Redis 原子扣减。仅 `@Transactional` 保证单个事务内原子性，但两个并发事务可能同时读到同一 `availableSlots` | 全代码库检索 |
| 是否使用数据库事务 | ✅ `@Transactional` 标注在 `createAppointmentByPatient()`（`:78`）、`cancelAppointment()`（`:373`）、`payAppointment()`（`:716`）、`updateAppointment()`（`:476`）等 20 个类 | — |
| 是否有重复预约校验 | ✅ 同排班 + 同日同时段 + 候补重复 + 退号禁约，共 4 层（见上表 #8-#11） | `:129-174` |
| 是否有时间段锁定机制 | ⚠️ 部分：有"同日同时段"冲突校验，但**无跨请求的时间段临时锁**；号源扣减非原子 | `:154-164` |
| 预约失败如何处理 | 抛 `RuntimeException`，被 Controller `catch` 返回 `Result.error(message)`；事务回滚（`@Transactional` 默认对 RuntimeException 回滚）；审计切面只在成功时记录 | `PatientAppointmentController:109-113`、`AuditLogAspect:65-74` |
| 支付超时 | `expire_time = now+30min`（`:210`）；**有**定时任务 `task/AppointmentScheduledTask.handleExpiredAppointments()`（每分钟）扫描 `selectExpiredUnpaidAppointments()`，置 `cancelled` + 恢复号源 + 候补转正 + 发邮件；但未置 `payment_status=expired` | `:210`、`task/AppointmentScheduledTask.java:64-118` |

> **给 Agent 的结论**：创建预约前必须"重新查号源 → 立即提交"，且后端需补数据库级条件更新（`UPDATE schedules SET available_slots=available_slots-1 WHERE schedule_id=? AND available_slots>0`，检查影响行数）才能安全承接 Agent 的高频调用。

---

## C. 退号流程（✅ 已实现）

```mermaid
sequenceDiagram
    participant P as 患者/Agent
    participant PA as PatientAppointmentController
    participant RM as Redis
    participant AP as AppointmentServiceImpl
    participant PS as PaymentService
    participant DB as MySQL
    participant WL as WaitlistService

    P->>PA: PUT /cancel?appointmentId&cancelReason + token
    PA->>RM: token → userId → patientId
    PA->>DB: getById(appointmentId)
    PA->>PA: 校验 patientId 归属 / 状态非 cancelled/completed
    PA->>AP: cancelAppointment(id, patientId, 1) [@Transactional]
    AP->>DB: 再查 appointment；再次校验归属（cancelType==1）
    AP->>AP: 重复取消/已退款校验
    alt 已支付 (payment_status=paid)
        AP->>PS: createRefund(appointmentId, "用户取消预约自动退款")
        AP->>AP: Thread.sleep(1000) 模拟第三方退款
        AP->>PS: processRefundSuccess(refundId)
        AP->>DB: updateStatusOnly(appointmentStatus=cancelled)（不覆盖 payment_status）
    else 未支付
        AP->>DB: updateById(appointmentStatus=cancelled, paymentStatus=unpaid)
    end
    AP->>DB: schedule.available_slots + 1
    AP->>DB: recalculateQueueNumbers(scheduleId)（若已支付）
    AP-->>PA: true
    Note over AP,WL: afterCommit → waitlistService.processWaitlistConversion(scheduleId)
    PA->>PA: 审计 delete/appointment
    PA-->>P: Result.success("预约取消成功")
```

**代码依据**：`controller/PatientAppointmentController.java:123-188`；`service/impl/AppointmentServiceImpl.java:373-472`。

**关键观察**：
- 退号后该排班被永久禁止再次预约（#11 校验）——Agent 在引导重新挂号时应提示换排班。
- 已支付退款是**模拟**（`Thread.sleep(1000)`），真实资金安全需人工确认。
- 号源释放后再触发候补转正，可能出现"释放的号被候补立刻占用"，Agent 展示的实时号源需要重新查询。

---

## D. AI 问诊流程（◐ 普通 LLM 调用，**不是 Agent**）

```mermaid
sequenceDiagram
    participant FE as AIConsultation.vue
    participant CTL as AIConsultationController
    participant SVC as AIConsultationServiceImpl
    participant DS as DeepSeek API
    participant AL as AuditLogService

    FE->>FE: sendMessage() 组装 history（前端内存）
    FE->>CTL: POST /api/consultation/chat {message, history} + token(可选)
    CTL->>SVC: chat(request)
    SVC->>SVC: 构造 systemPrompt（硬编码科室/专家目录）
    SVC->>SVC: messages = [system, ...history(role映射 model→assistant), user]
    SVC->>DS: RestTemplate.postForEntity(apiUrl, {model,stream:false,messages}, String)
    DS-->>SVC: choices[0].message.content
    SVC->>SVC: 若含 ```json → 解析 report/department，从 reply 中剥离
    SVC-->>CTL: ConsultationResponse{reply, report, recommendedDepartment}
    CTL->>AL: recordLog(userId, ai_consultation, "问:... | 答:...")
    CTL-->>FE: ResponseEntity<ConsultationResponse>
    FE->>FE: 展示报告卡片；"立即挂号" → router.push('/department?recommend=科室名')
```

**代码依据**：`controller/AIConsultationController.java:31-76`；`service/impl/AIConsultationServiceImpl.java:33-155`（prompt 构造 `:42-85`，history `:93-103`，API 调用 `:118`，JSON 解析 `:128-143`）；`frontend/src/views/AIConsultation.vue:142-209`。

### 逐项回答用户关注点

| 关注点 | 结论 | 依据 |
|---|---|---|
| Controller 如何接收请求 | `@RequestBody ConsultationRequest` + 可选 Header/Param token | `AIConsultationController.chat` |
| 如何调用 DeepSeek | `new RestTemplate()` 直接 POST 到 `deepseek.api.url`，Header `Authorization: Bearer <key>` | `AIConsultationServiceImpl:30,110-118` |
| Prompt 如何构造 | system prompt 硬编码约 40 行，内含各科室位置/专家名单；要求输出 ` ```json {"report","department"} ``` ` | `:42-85` |
| 是否多轮对话 | ✅ 支持，但**history 由前端内存维护**并随每次请求回传；后端无状态 | `AIConsultationServiceImpl:93-103`；前端 `AIConsultation.vue:158-161` |
| 是否保存聊天记录 | ❌ 无业务表；只有 `logs` 审计（问/答各截断 500 字） | `AIConsultationController:57-73` |
| 是否保留上下文 | 仅当次请求携带的 history；刷新页面即丢失；无服务端会话 | 同上 |
| 模型响应处理 | 取 `choices[0].message.content`；正则/字符串查找 ` ```json ` 块解析；解析失败则整段作为 reply | `:121-146` |
| 超时/异常处理 | ⚠️ 无连接池/超时配置（`new RestTemplate()` 默认无限等待风险）；`catch(Exception)` 返回英文错误文本；无重试、无熔断 | `:148-154` |
| Function Calling / 工具调用 / RAG / 知识库 | ❌ **全部未找到**。无 tools 字段、无 function_call、无向量库、无知识库检索；科室信息是编译期字符串 | 全代码库检索 |
| 是否 Agent | ❌ **不是**。它是"无状态单轮 LLM 包装"：无目标规划、无工具执行、无环境交互、无反馈循环。仅返回推荐科室名，**不调用挂号 API** | 综合以上 |

---

## E. 在线问诊流程（✅ 已实现，身份机制薄弱）

```mermaid
sequenceDiagram
    participant FE as ChatPatient/ChatDoctor
    participant WS as ChatWebSocketHandler (/ws/chat)
    participant CS as ChatSessionService
    participant CM as ChatMessageService
    participant OS as OnlineStatusService (Redis)
    participant DB as MySQL

    FE->>WS: 连接 ws://host/ws/chat?userId=&role=
    WS->>WS: parseQueryParams 取 userId/role
    WS->>WS: onlineSessions.put("role:userId", session)
    WS->>OS: markDoctorOnline / markPatientOnline
    FE->>WS: TextMessage(ChatMessageDTO JSON)
    WS->>WS: readValue → DTO；校验 senderId/senderType
    WS->>OS: refreshPresence
    alt 有 sessionId
        WS->>CS: getById(sessionId) → doctorId/patientId
    else 无 sessionId
        WS->>CS: getOrCreateSession(doctorId, patientId, appointmentId)
    end
    WS->>DB: INSERT chat_message（saveMessage）
    WS->>DB: 审计 consultation（消息截断 500 字）
    WS->>FE: 回显发送者
    WS->>FE: 推送接收者（若在线；离线仅存库）
    FE->>WS: 关闭 → afterConnectionClosed → markOffline
```

**代码依据**：`config/ChatWebSocketHandler.java:71-98`（连接）、`:101-207`（消息）、`:220-234`（关闭）、`:236-251`（推送）；`config/WebSocketConfig.java:15-19`（注册 `/ws/chat`，`setAllowedOrigins("*")`）；`controller/ChatController.java`（REST 辅助接口）；表 `chat_session`/`chat_message`。

### 逐项回答关注点

| 关注点 | 结论 | 依据 |
|---|---|---|
| 连接 | `ws://{host}/ws/chat?userId={id}&role={doctor\|patient}` | `ChatWebSocketHandler` 类注释 `:31`、`:72-98` |
| 消息发送 | 前端 `sendMessageApi()` 是空实现（仅 `console.warn`），真实发送走 WebSocket | `frontend/src/stores/api.js:96-103` |
| 消息接收 | `handleTextMessage()` 解析 DTO、持久化、双向推送 | `:101-207` |
| 用户身份识别 | ⚠️ **仅靠 URL 参数 userId + role**，无 token 校验、无会话绑定；任何人可伪造他人身份连接 | `:73-91` |
| 在线状态管理 | `ConcurrentHashMap<String,WebSocketSession> onlineSessions` + `OnlineStatusService`（Redis） | `:58,87-96` |
| 消息持久化 | ✅ `chat_message`（`content`/`content_type`/`is_read`/`file_url`） | `:158-165` |
| 未读数/会话关闭 | REST `/api/chat/messages/read`、`/session/close` | `ChatController` |

---

## F. 后台定时任务流程（✅ 已实现，此前易遗漏）

在 `task/` 包下发现 3 个 `@Component` 定时任务类（此前 Glob 100 条上限导致初次扫描遗漏，已复核确认）：

| 类 | 方法 | cron | 作用 |
|---|---|---|---|
| `task/AppointmentScheduledTask` | `handleExpiredAppointments()` | `0 * * * * ?`（每分钟） | 过期未支付订单→`cancelled`+恢复号源+候补转正+邮件；未置 `payment_status=expired` |
| 同上 | `sendAppointmentReminders()` | `0 0 15 * * ?`（每天 15:00） | 次日就诊提醒邮件 |
| 同上 | `handleExpiredWaitlistSimple()` | 每分钟 | 过期候补→`failed`+邮件 |
| 同上 | `processAvailableSlotsWaitlist()` | `0 */5 * * * ?`（每 5 分钟） | 扫描有号排班→自动候补转正 |
| 同上 | `handleFrequentBookingViolations()` | 每分钟 | 24h 内≥3 次抢号警告→禁号 48 周（代码含 bug：`"'disabled"` 多一个引号） |
| 同上 | `cleanupOldWarnings()` | `0 0 2 * * ?`（每天 02:00） | 清理 7 天前警告 |
| 同上 | `handleExpiredAppointment()` | 每分钟 | `booked` 过期未就诊→`no_show`+邮件 |
| `task/ScheduleCreateTask` | `createSchedule()` | `0 * * * * ?`（每分钟，注释却写每周五） | 自动生成下周排班（普通/专家/特需号规则） |
| `task/UserBanTask` | `checkNoShowViolations()` | 每分钟 | 3 个月内≥2 次爽约→禁号 12 周 |
| 同上 | `checkFrequentCancelViolations()` | 每分钟 | 1 周内≥3 次取消→禁号 4 周 |
| 同上 | `autoUnbanExpiredUsers()` | 每分钟 | 自动解禁到期用户 |

> **确认**：`@EnableScheduling` 已在 `BackendApplication.java:9` 启用，因此以上定时任务**确实会运行**。
> **多实例风险**：这些是进程内内存调度，若 backend 部署多副本，任务会重复执行（重复发邮件/重复扣分）。

---

## G. 流程完整性对照表

| 流程 | 完成状态 | 最大缺口 |
|---|---|---|
| A 认证 | ✅（token 非 JWT） | 后端无强制鉴权；测试 token 写死 |
| B 预约 | ✅（业务规则完整） | 无并发锁 |
| C 退号 | ✅ | 退款为模拟；退号后禁约同排班 |
| D AI 问诊 | ◐ | 非 Agent；无 RAG/工具/持久化；硬编码科室 |
| E 在线问诊 | ✅ | 身份可伪造 |
| F 定时任务 | ✅ 已实现（`@EnableScheduling` 已启用） | cron 与注释不符；多实例部署会重复执行 |

---

**下一篇**：`05-security-and-auth.md` — JWT 真相、角色权限、越权与 IDOR 风险、Agent 身份传递建议。


</details>
