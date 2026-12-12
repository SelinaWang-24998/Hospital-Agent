# 01 · 业务模块资产盘点

> 当前维护版：2026-12-08；范围为当前工作区（包含尚未提交的只读工具代码）。源码是事实依据；历史行号可能已变化。

## 当前业务模块变化

| 原医院模块 | 当前状态 |
| --- | --- |
| 登录认证 | LoginController 签发短期 JWT，TokenUtil 不再读 Redis Token 映射 |
| 接口权限 | SecurityConfig 无状态认证；管理员、医生工作台、患者接口基础角色控制已接入，匹配顺序和方法限制仍需加固 |
| 患者预约 | 创建/改约覆盖入参 patientId；按日期、详情、可否改约、备注查询从当前凭证推导患者；复用原 AppointmentService |
| 医患消息 | ChatController、ChatWebSocketHandler 仅 legacy-chat Profile 注册；WebSocketConfig 不注册端点；前端入口/路由移除 |
| 原 AI 问诊 | 保留原文本问答，现要求登录；不等于新增 Agent 工具调用 |
| 其他医院业务 | 本轮未全量复审；沿用下方原审计资产，不代表权限问题全部修复 |

新增 Agent 服务独立记录在 [Agent 模块](../agent/README.md)。

<details>
<summary>迁移前审计原文（历史依据，不代表当前实现）</summary>

# 01 · 业务模块资产盘点

> 状态标记约定：✅ **已实现且代码可确认** ｜ ◐ **部分实现** ｜ 🟡 **仅接口/骨架** ｜ 📄 **仅在文档中提及** ｜ ❌ **未找到相关实现** ｜ ❓ **待验证**
> 所有路径相对项目根 `sxyy/`；类名/方法名均来自实际源码。

---

## 模块总览表

| # | 模块 | 核心代码入口 | 完成状态 | Agent 复用价值 |
|---|---|---|---|---|
| 1 | 用户注册/登录/认证 | `LoginController`、`UserServiceImpl`、`TokenUtil` | ✅（token 为 UUID+Redis，非 JWT） | 中（鉴权需透传 token） |
| 2 | 患者信息管理 | `PatientController`、`PatientServiceImpl` | ✅ | 低（敏感数据，谨慎） |
| 3 | 医生信息管理 | `DoctorController`、`DoctorServiceImpl`、`AdminDoctorAccountController` | ✅ | **高**（query_doctors） |
| 4 | 科室管理 | `DepartmentController`、`DepartmentServiceImpl` | ✅ | **高**（query_departments） |
| 5 | 医生排班管理 | `ScheduleServiceImpl`、`AdminScheduleController`、`DoctorScheduleController` | ✅ | **高**（query_available_schedules） |
| 6 | 预约挂号 | `PatientAppointmentController`、`AppointmentServiceImpl` | ✅ | **高**（create_appointment） |
| 7 | 退号/取消预约 | `PatientAppointmentController.cancelAppointment`、`AppointmentServiceImpl.cancelAppointment` | ✅ | **高**（cancel_appointment） |
| 8 | 改约/自动调剂 | `AppointmentServiceImpl.updateAppointment`、候补转正 | ✅ | 中（Agent 慎用） |
| 9 | 候补队列 | `WaitlistController`、`WaitlistServiceImpl` | ✅ | 中 |
| 10 | 支付/退款 | `PaymentServiceImpl`、`FeeController` | ◐（第三方调用为模拟） | 低 |
| 11 | 在线问诊 | `ChatWebSocketHandler`、`ChatController` | ✅ | 中（不适合 Function Tool） |
| 12 | AI 智能问诊 | `AIConsultationController`、`AIConsultationServiceImpl` | ◐（普通 LLM，无 Agent） | 需重构 |
| 13 | 3D 室内导航 | `frontend/src/components/HospitalNavigator.vue` | ✅（纯前端） | 低 |
| 14 | 病历管理 | `MedicalRecordController`、`PatientMedicalRecordController` | ✅ | 低（隐私） |
| 15 | 管理后台 | `Admin*Controller`、`StatisticsController` | ✅ | 低 |
| 16 | 通知/邮件 | `NotificationController`、`NotificationEmailService` | ✅ | 低 |
| 17 | 审计日志 | `AuditLogAspect`、`AuditLogController` | ✅ | 中（复用审计） |
| 18 | 定时任务 | `task/AppointmentScheduledTask`、`ScheduleCreateTask`、`UserBanTask` | ✅（cron 配置待确认） | 低（Agent 不直接调用） |

---

## 1. 用户注册、登录与身份认证

| 维度 | 内容 |
|---|---|
| 功能说明 | 图形验证码 + 邮箱验证码注册患者、密码登录（BCrypt 校验）、角色区分（admin/doctor/patient）、状态校验、登录态写入 Redis。 |
| Controller | `controller/LoginController.java`：`POST /api/auth/login`、`POST /api/auth/sendEmailCode`、`POST /api/auth/register/patient`；`controller/CaptchaController.java`：`GET /api/captcha/graph`；`controller/UserAccountController.java`（找回密码/改密）。 |
| Service | `UserServiceImpl`（注册实现）、`CaptchaServiceImpl`（验证码）、`OnlineStatusServiceImpl`（在线状态）、`LoginServiceImpl`（**遗留，未被 LoginController 使用**）。 |
| Mapper | `UserMapper.java`（`findByUsername`、`selectStatusByUserId`）、`UserVerificationMapper.java`。 |
| Entity | `pojo/User.java`（`@TableName("users")`，字段 `roleType`/`status`/`bookingStatus`）、`pojo/Patient.java`、`pojo/UserVerification.java`。 |
| DTO | `dto/PatientRegisterParam.java`、`dto/UserParam.java`。 |
| 数据表 | `users`、`user_verifications`、`patients`。 |
| 权限 | 登录/注册接口在 `SecurityConfig` 中 `permitAll`；业务接口靠 Controller 手工校验 token。 |
| 完成状态 | ✅ 已实现。**注意**：`LoginController.login()` 实际自行完成校验，未调用 `LoginService.login()`；token 是 `UUID.randomUUID()`（`LoginController.java:117`），**不是 JWT**。 |

**调用关系（登录）**：
```
LoginController.login()
  → CaptchaService.verifyGraphCaptcha()        [Redis 校验图形码]
  → UserService.getOne(username/email/phone)   [查 users]
  → BCryptPasswordEncoder.matches()            [密码校验]
  → roleType 与 user.roleType 比对             [角色校验]
  → UUID 生成 token
  → StringRedisTemplate.set("auth:token:"+token, userId, 7 DAYS)   [写 Redis]
  → StringRedisTemplate.set("auth:user-token:"+userId, token, 7 DAYS)
  → OnlineStatusService.markPatientOnline / markDoctorOnline        [在线状态]
  → AuditLogService.recordLog()                [审计]
  → Result<Map> 返回 token / roleType / patientId 或 doctorId
```

**关键判断**：`TokenUtil.resolveUserIdFromToken()` 只是 `Redis GET auth:token:{token}`（`util/TokenUtil.java:35-48`）。因此 token 无签名、无 self-contained 声明，**Agent 必须原样透传用户 token**，不能自行签发。

---

## 2. 患者信息管理

| 维度 | 内容 |
|---|---|
| 功能说明 | 按 token 获取本人档案、更新本人档案（含姓名/性别/电话/邮箱/学号/身份类型/病史/紧急联系人等）、身份证采集字段（`idNumber` 在 `UserVerification`）。 |
| Controller | `controller/PatientController.java`：`GET /api/patient/profile`、`PUT /api/patient/profile/update`。 |
| Service | `service/impl/PatientServiceImpl.java`（`getPatientByUserId`、`updatePatientInfo`）。 |
| Mapper | `mapper/PatientMapper.java`。 |
| Entity | `pojo/Patient.java`、`pojo/User.java`。 |
| DTO | `dto/PatientUpdateParam.java`。 |
| 数据表 | `patients`、`users`。 |
| 权限 | 从 token 解析 userId 后定位 patientId，**本人隔离**。 |
| 完成状态 | ✅ 已实现。 |

**复用提示**：Agent 创建预约时若前端不传 `patientId`，`PatientAppointmentController.createAppointment()` 会自行按 userId 查 patientId（`:84-92`）——**这是 Agent 应避免伪造 patientId 的关键依据**。

---

## 3. 医生信息管理

| 维度 | 内容 |
|---|---|
| 功能说明 | 全量/按科室查医生（含姓名、职称、简介）、医生账号增删改、状态启停、重置密码、简介修改申请与审核。 |
| Controller | `controller/DoctorController.java`：`GET /api/doctor/list`、`GET /api/doctor/{id}`、`GET /api/doctor/doctorId/{id}`、`GET /api/doctor/dept/{deptId}`、`POST /api/doctor/bio/request` 等；`controller/AdminDoctorAccountController.java`：`GET /api/admin/doctors/list`、`POST /add`、`PUT /update/{id}`、`PUT /reset-password/{id}`、`GET /bio/pending`、`POST /bio/review/{requestId}`。 |
| Service | `service/impl/DoctorServiceImpl.java`：`getAllDoctorsWithNameAndDept()`、`getDoctorVOByDeptId(Integer deptId)`、`getDoctorByDoctorId()`；`service/impl/DoctorAccountServiceImpl.java`。 |
| Mapper | `mapper/DoctorMapper.java` + `resources/mapper/DoctorMapper.xml`（联表姓名/科室）。 |
| Entity/DTO | `pojo/Doctor.java`、`dto/DoctorVO`（未在 list 中单列，见 `DoctorServiceImpl` import）、`dto/DoctorAccountDTO.java`、`dto/DoctorQueryDTO.java`、`pojo/DoctorBioUpdateRequest.java`。 |
| 数据表 | `doctors`、`users`、`departments`、`doctor_bio_update_request`。 |
| 权限 | 查询类 `permitAll`；管理类靠前端路由控制 + token（后端无强制角色校验，见 05）。 |
| 完成状态 | ✅ 已实现。 |
| 复用价值 | **高**：`GET /api/doctor/dept/{deptId}` 是 `query_doctors` 的直接候选。 |

---

## 4. 科室管理

| 维度 | 内容 |
|---|---|
| 功能说明 | 二级科室树查询（`available`/`all`）、科室增删改、空科室与可用区域查询、创建科室同时建诊室。 |
| Controller | `controller/DepartmentController.java`：`GET /api/departments/available`、`GET /api/departments/all`、`GET /api/departments/{id}`、`GET /api/departments/available-areas`、`POST /api/departments/create-with-rooms`、`PUT /{id}`、`POST /delete/{id}`。 |
| Service | `service/impl/DepartmentServiceImpl.java`：`getAvailableDepartmentTree()`、`getAllDepartmentTree()`（`buildDepartmentTree()` 按 `parentDeptId` 构造树）、`getAvailableAreas()`、`createDepartmentWithRooms()`。 |
| Mapper | `mapper/DepartmentMapper.java`、`mapper/ConsultationRoomMapper.java`。 |
| Entity/DTO | `pojo/Department.java`、`pojo/ConsultationRoom.java`、`dto/DepartmentTreeVO.java`、`dto/DeptAreaDTO`、`dto/DeptCreateParam`。 |
| 数据表 | `departments`（`parent_dept_id` 自关联）、`consultation_rooms`。 |
| 权限 | 查询 `permitAll`；管理操作无强制角色校验。 |
| 完成状态 | ✅ 已实现。 |
| 复用价值 | **高**：`GET /api/departments/all` 返回树结构，是 `query_departments` 的直接候选。 |

---

## 5. 医生排班管理

| 维度 | 内容 |
|---|---|
| 功能说明 | 批量/单日创建排班（按星期几与时间片）、改排班（换诊室/时段/号源数/状态）、停诊、临时加号、冲突检测、按科室/医生/条件查询、排班详情（含医生姓名/职称、科室、诊室、号别）。 |
| Controller | `controller/AdminScheduleController.java`（`/api/admin/schedules/**`）、`controller/DoctorScheduleController.java`（`/api/doctor/schedules/**`）、`controller/PatientScheduleController.java`（`/api/patient/schedules/available`、`/all`、`/{scheduleId}`）、以及 `PatientAppointmentController` 中 4 个号源查询接口。 |
| Service | `service/impl/ScheduleServiceImpl.java`：`batchCreateSchedules()`、`createSchedules()`、`updateSchedule()`、`addExtraSlots()`、`checkDoctorScheduleConflict()`、`recommendAlternativeSchedules()`、`getAllSchedules()`、`getDepartmentSchedules()`、`getDoctorSchedulesByDoctorId()`、`convertToDetailVO()`。 |
| Mapper | `mapper/ScheduleMapper.java`、`mapper/ScheduleExceptionMapper.java`、`mapper/DoctorLeaveMapper.java`。 |
| Entity/DTO | `pojo/Schedule.java`、`pojo/ScheduleException.java`、`pojo/DoctorLeave.java`、`dto/ScheduleDetailVO.java`、`dto/ScheduleCreateParam.java`、`dto/ScheduleUpdateParam.java`、`dto/AddExtraSlotsParam.java`。 |
| 数据表 | `schedules`、`schedule_exceptions`、`doctor_leaves`、`consultation_rooms`。 |
| 权限 | 查询 `permitAll`；创建/修改/停诊/加号无后端角色校验。 |
| 完成状态 | ✅ 已实现。 |
| 复用价值 | **最高**：`ScheduleDetailVO` 已包含 Agent 展示号源所需的全部字段（医生姓名/职称、科室/诊室、日期时段、`availableSlots`/`bookedSlots`、号别）。 |

**排班号源口径**：
- `maxSlots`（最大号源）− `availableSlots`（剩余）= `bookedSlots`（已约，`convertToDetailVO()` 计算）。
- `timeSlot`：`0=上午 / 1=下午 / 2=晚上`（`ScheduleServiceImpl.getTimeSlotName()`）。
- 唯一约束：`UNIQUE(doctor_id, work_date, time_slot, room_id)`（`hospital.sql:141`）。

**自动排班任务（✅ 已实现，易被忽略）**：`task/ScheduleCreateTask.java` 的 `createSchedule()` 自动生成下周排班，规则写在类注释（普通号 10 个/专家号 5 个/特需号 2 个，随机专家日、诊室轮换、避免医生 3 天内连班等），最终调用 `ScheduleService.createSchedules()` 落库。
> ⚠️ **注释与实现不一致**：注释写"每周五早上8点执行"，实际注解是 `@Scheduled(cron = "0 * * * * ?")` —— **每分钟执行一次**；依靠 `hasSchedulesInWeek()` 检查该周已有排班则跳过，实际效果是"每分钟检查、若无则创建"（在 Git 历史 `d90be26 fix:自动排班` 相关）。这是明显的配置瑕疵，待团队确认。

---

## 6. 预约挂号（核心）

| 维度 | 内容 |
|---|---|
| 功能说明 | 患者选号源→创建预约（`pending`/`unpaid`）→30 分钟内支付→`booked`；含禁号/频率/重复/时段冲突/候补去重/退号禁约等校验；事务内扣减号源，提交后异步发邮件。 |
| Controller | `controller/PatientAppointmentController.java`：`POST /api/patient/appointment/create`、`GET /list`、`GET /available-schedules`(4 个变体)、`PUT /update`、`PUT /pay`、`GET /detail`、`GET /can-update`、`PUT /update-notes`。 |
| Service | `service/impl/AppointmentServiceImpl.java`：`createAppointmentByPatient()`（`:@Transactional`）、`computeFinalFee()`、`payAppointment()`、`updateAppointment()`、`getAppointmentsByPatientId()`。 |
| Mapper | `mapper/AppointmentMapper.java`、`resources/mapper/AppointmentMapper.xml`（`selectAppointmentsByPatientId` 等）。 |
| Entity/DTO | `pojo/Appointment.java`、`dto/AppointmentCreateParam.java`（仅 `patientId`/`scheduleId`/`notes`）、`dto/AppointmentUpdateParam.java`、`dto/AppointmentInfoDTO.java`。 |
| 数据表 | `appointments`、`schedules`、`patients`、`users`、`appointment_types`、`banned_users`、`booking_warnings`、`waitlist`。 |
| 权限 | token 必需；`user.status` 必须 `verified`；`user.bookingStatus` 不能 `disabled`。 |
| 完成状态 | ✅ 已实现（业务规则最完整的模块）。 |
| 复用价值 | **最高**：`createAppointmentByPatient()` 是 `create_appointment` 的直接复用点。 |

**`createAppointmentByPatient()` 校验清单（代码顺序，`AppointmentServiceImpl.java:79-248`）**：
1. 患者存在 → 2. 用户存在 → 3. `bookingStatus != disabled`（否则带禁号详情抛错）→ 4. 抢号间隔 ≥60 秒（`checkBookingInterval()`，违规记 `booking_warnings`）→ 5. 排班存在 → 6. `status == open` → 7. `availableSlots > 0` → 8. 同排班 `pending/booked` 不重复 → 9. 同排班候补 `waiting` 不重复 → 10. 同日同时段无其他 `pending/booked`（`EXISTS` 子查询）→ 11. 该排班无 `cancelled` 历史（退号后禁约）→ 12. 号别存在 → 13. 计算费用（学生 95%/教师 90%/教工 85%，`computeFinalFee()`）→ 14. insert（状态 `pending`/`unpaid`，`queueNumber=0`，`expireTime=+30min`）→ 15. `availableSlots-1` → 16. `afterCommit` 异步发邮件。

**并发控制观察**：全代码库检索 `@Version`/`FOR UPDATE`/`synchronized`/`@Lock` → **均无命中**。号源扣减是「先 `selectById`，内存 `setAvailableSlots(n-1)`，再 `updateById`」的读-改-写模式，虽有 `@Transactional`，但**无数据库级乐观锁/悲观锁**，高并发下存在超卖风险（见 09）。

---

## 7. 退号及取消预约

| 维度 | 内容 |
|---|---|
| 功能说明 | 患者主动取消（带原因）、已支付自动退款、号源释放、队列号重算、触发候补转正。管理员强制取消（`cancelType=2`）单独处理。 |
| Controller | `controller/PatientAppointmentController.java`：`PUT /api/patient/appointment/cancel`（:123-188）；`controller/AdminLeaveController.java`：`POST /api/admin/leaves/cancel`（管理员取消排班，级联处理）。 |
| Service | `service/impl/AppointmentServiceImpl.java`：`cancelAppointment(appointmentId, patientId, cancelType)`（:373-472，`@Transactional(rollbackFor=Exception.class)`）。 |
| Mapper | `AppointmentMapper.updateStatusOnly()`、`recalculateQueueNumbers()`、`ScheduleMapper`。 |
| Entity/DTO | `pojo/Appointment.java`、`pojo/Refunds.java`、`pojo/Payments.java`。 |
| 数据表 | `appointments`、`schedules`、`refunds`、`payments`、`notifications`。 |
| 权限 | Controller 层先按 token 查 patientId，校验 `appointment.patientId == patientId`，再校验状态非 `cancelled/completed`；Service 层再次校验。 |
| 完成状态 | ✅ 已实现。 |
| 复用价值 | **高**：`cancel_appointment` 候选，但必须保留「本人校验 + 状态校验」。 |

**退款分支**：`wasPaid == true` → `paymentService.createRefund()` → `Thread.sleep(1000)`（模拟第三方退款）→ `processRefundSuccess()` → `updateStatusOnly()`（不覆盖 `payment_status`）→ 释放号源 + `recalculateQueueNumbers()` → `afterCommit` 触发候补转正。

---

## 8. 改约与自动调剂

| 维度 | 内容 |
|---|---|
| 功能说明 | 患者改期/改时段（新预约 + 旧预约置 `converted` + `appointment_relations` 记录，最多 2 次）；系统停诊时自动分配替代排班（状态 `pending_patient_confirm`），患者可确认/拒绝（`confirm-reassign`/`reject-reassign`）/知晓取消（`acknowledge-cancel`）。 |
| Controller | `PatientAppointmentController.confirmReassign()`、`acknowledgeCancel()`、`rejectReassign()`、`updateAppointment()`；`AdminScheduleController` 停诊接口。 |
| Service | `AppointmentServiceImpl.updateAppointment()`（:476-675）、`confirmReassignedAppointment()`、`acknowledgeCancelledAppointment()`、`rejectReassignedAppointment()`；`ScheduleServiceImpl.recommendAlternativeSchedules()`。 |
| Mapper | `AppointmentRelationsMapper`、`AppointmentMapper`。 |
| Entity | `pojo/AppointmentRelations.java`。 |
| 数据表 | `appointment_relations`、`appointments`、`schedules`、`payments`。 |
| 完成状态 | ✅ 已实现（部分状态语义代码内有 `//TODO:是否需要?` 注释，`:1032`）。 |
| 复用价值 | 中 — Agent 初期**不应**开放改约，仅引导走人工/原前端。 |

---

## 9. 候补队列（Waitlist）

- **代码**：`controller/WaitlistController.java`（`/api/waitlist/create`、`/cancel/{waitId}`、`/my-detail`、`/check/{scheduleId}`、`/fully-booked-schedules`）、`service/impl/WaitlistServiceImpl.java`。
- **能力**：号满时排候补（队列上限 5 人，优先级 0-2，按 `priority DESC, requested_at ASC`），号源释放时 `processWaitlistConversion()` 自动转正（创建正式预约、通知、并发去重）。
- **数据表**：`waitlist`。
- **状态**：✅ 已实现。**风险**：`processWaitlistConversion()` 与 `createAppointmentByPatient()` 形成循环依赖（用 `@Lazy` 解决），且转正时绕过了禁号/频率校验的部分前置逻辑（实际调用了 `createAppointmentByPatient`，会走完整校验）。
- **Agent 价值**：中 — 当 Agent 查到号满时，可提示用户走候补，但候补创建接口需额外身份校验加强。

---

## 10. 支付与退款

- **代码**：`controller/FeeController.java`（`/api/fee/{appointmentId}`、`POST /api/fee/{appointmentId}`、`/type_amount`）、`service/impl/PaymentServiceImpl.java`、`service/NotificationEmailService.java`（**注意：它本身是 `@Service` 类，不是接口+Impl 模式**）。
- **能力**：创建支付记录、`markPaymentSuccess`（含 `tradeNo`）、退款记录、费用计算。
- **状态**：◐ **部分实现** — `AppointmentServiceImpl.payAppointment()` 中 `Thread.sleep(10)` + `String tradeNo = "TRADE-" + System.currentTimeMillis()`（`:737-739`），退款 `Thread.sleep(1000)`（`:407`），**均为模拟，未接任何真实支付网关**。
- **数据表**：`payments`、`refunds`、`appointments`。
- **Agent 价值**：低 — 不建议 Agent 直接触发支付（涉及资金与二次确认）。

---

## 11. 在线问诊（WebSocket）

| 维度 | 内容 |
|---|---|
| 功能说明 | 医生-患者实时聊天：连接登记、消息持久化、双方推送、会话创建/关闭、已读标记、在线状态、审计。 |
| Controller/WS | `config/ChatWebSocketHandler.java`（`ws://{host}/ws/chat?userId={id}&role={doctor\|patient}`）、`config/WebSocketConfig.java`（注册 `/ws/chat`，`setAllowedOrigins("*")`）、`controller/ChatController.java`（`/api/chat/session`、`/messages`、`/session/close`、`/messages/read`、`/sessions/doctor/{doctorId}`）。 |
| Service | `service/impl/ChatMessageServiceImpl.java`、`ChatSessionServiceImpl.java`、`OnlineStatusServiceImpl.java`。 |
| Mapper | `mapper/ChatMessageMapper.java`、`mapper/ChatSessionMapper.java`。 |
| Entity/DTO | `pojo/ChatMessage.java`、`pojo/ChatSession.java`、`dto/ChatMessageDTO.java`。 |
| 数据表 | `chat_session`、`chat_message`。 |
| 权限 | **身份来自 URL 查询参数 `userId`/`role`，无 token 校验**，在线状态存 Redis。 |
| 完成状态 | ✅ 已实现，但存在严重身份伪造风险（见 05）。 |
| Agent 价值 | 中 — 不属于 Function Tool 范畴；Agent 可复用会话/消息查询接口做上下文，但需注意隔离。 |

**消息处理链（`ChatWebSocketHandler.handleTextMessage()`）**：解析 `ChatMessageDTO` → `refreshPresence()` → 按 `sessionId` 或 `sender/receiver` 定位/创建 `ChatSession` → `saveMessage()` 持久化 → 写审计 → 回显发送者 + 推送接收者（离线仅存库，不离线推送）。

---

## 12. AI 智能问诊

| 维度 | 内容 |
|---|---|
| 功能说明 | 前端提交症状 + 历史消息，后端把**硬编码的超长科室/专家目录**拼进 system prompt，调用 DeepSeek `chat/completions`，解析回答中的 ` ```json ` 块得到 `report` + `recommendedDepartment`，前端展示「分析报告」卡片并可跳转科室页。 |
| Controller | `controller/AIConsultationController.java`：`POST /api/consultation/chat`（`@CrossOrigin(originPatterns="*")`）。 |
| Service | `service/impl/AIConsultationServiceImpl.java`：`chat(ConsultationRequest)`。 |
| DTO | `dto/ConsultationRequest.java`（`message` + `history[]`，`role` 为 `user`/`model`）、`dto/ConsultationResponse.java`（`reply`/`report`/`recommendedDepartment`）。 |
| 配置 | `application-deepseek.properties`：`deepseek.api.key`/`deepseek.api.url`/`deepseek.api.model=deepseek-chat`（**值不记录**）。 |
| 数据表 | 无业务表；仅 `AuditLogService` 写入 `logs`（`resourceType=ai_consultation`）。 |
| 权限 | token 可选，仅用于审计归属；**不校验也能调用**。 |
| 完成状态 | ◐ **部分实现** — 普通 LLM 调用已跑通；但无 Function Calling、无工具调用、无 RAG、无知识库检索、无服务端对话持久化、无超时/重试配置。 |
| Agent 价值 | **需重构** — prompt 中的科室/专家目录是硬编码字符串，与数据库 `departments`/`doctors` 表**未打通**，模型可能推荐不存在的科室名。详见 `06-ai-capabilities.md`。 |

**明确结论**：当前 AI 模块**不是 Agent**。它是「一次 HTTP 请求 → 一次 LLM 调用 → 返回文本」的无状态问答；没有规划、没有工具、没有动作执行。系统 prompt 要求模型输出 `{"report":..., "department":...}`，前端 `goToRegistration()` 用推荐科室名跳 `/department?recommend=...`，但**没有自动调用任何挂号 API**。

---

## 13. 3D 室内导航

- **代码**：`frontend/src/components/HospitalNavigator.vue`。
- **实现**：使用 `three` + `OrbitControls` + `CSS2DRenderer` 渲染楼层；`buildPath()` 用 `CatmullRomCurve3` + `TubeGeometry` 生成带电梯换层的三维路径；起点/终点通过搜索框选择。
- **数据源**：房间坐标与楼宇常量定义在前端组件内（如 `ELEVATOR_POS`、`FLOOR_WIDTH`），**未调用后端 API**（`frontend/src/stores/api.js` 无导航接口）。
- **状态**：✅ 已实现（纯前端可视化）。
- **待验证**：楼层/房间数据是否与 `departments`/`consultation_rooms` 表的 `building`/`floor`/`room` 字段一致；若不一致会出现导诊与导航位置对不上。
- **Agent 价值**：低 — 可由 Agent 返回科室楼层文本信息（`ScheduleDetailVO`/`DepartmentTreeVO` 已含 building/floor/room），但 3D 渲染留在前端。

---

## 14. 病历管理

- **代码**：`controller/MedicalRecordController.java`（`/api/doctor/medical-record/**`）、`controller/PatientMedicalRecordController.java`（`/api/patient/medical-record/my-history`）、`service/impl/MedicalRecordServiceImpl.java`、`mapper/MedicalRecordMapper.java`、`pojo/MedicalRecord.java`、`dto/MedicalRecordDTO.java`。
- **表**：`medical_records`（主诉/现病史/体检/诊断/治疗方案/医嘱/费用/复诊日期）。
- **状态**：✅ 已实现。
- **隐私**：含敏感健康数据，Agent 接入须严格最小化，默认不向 LLM 传递完整病历。

---

## 15. 管理后台与统计

- **代码**：`controller/AdminController.java`、`AdminDoctorAccountController.java`、`AdminScheduleController.java`、`AdminLeaveController.java`、`AdminAdjustController.java`、`AdminAuditLogs` 对应 `AuditLogController.java`（`/api/logs`）、`controller/StatisticsController.java`（10 个统计接口：`/doctor-appointments`、`/department-appointments`、`/schedule-utilization`、`/doctor-workload`、`/daily-new-patients`、`/schedule-coverage`、`/doctor-attendance`、`/dashboard`、`/doctor/{id}`、`/department/{id}`）。
- **表**：`logs`、`appointment_audit`、`appointment_histories`、`appointment_rules`。
- **状态**：✅ 已实现（统计 SQL 在 `AppointmentMapper.xml`/`DoctorMapper.xml`）。
- **Agent 价值**：低 — 管理端操作不应暴露给患者 Agent。

---

## 16. 通知与邮件

- **代码**：`controller/NotificationController.java`（`/api/notifications/my`、`/statistics`、`/resend/{id}` 等）、`service/impl/NotificationServiceImpl.java`、`service/NotificationEmailService.java`（`@Service` 类，通过 `util/EmailAPI.java` 发信）、`util/EmailTemplateEnum.java`、`mapper/NotificationMapper.java`。
- **表**：`notifications`（记录每封邮件的用户/邮箱/主题/内容/状态）。
- **触发点**：预约创建、支付成功、退款成功、取消、叫号、就诊完成、过号、候补创建/转正、改约——均通过 `TransactionSynchronizationManager.afterCommit()` + `CompletableFuture.runAsync()` 异步发送。
- **状态**：✅ 已实现。
- **Agent 价值**：中 — Agent 创建预约后无需自行发通知，复用原链路即可。

---

## 17. 审计日志

- **代码**：`audit/AuditLogAspect.java`（`@Around` 拦截所有 `@RestController`/`@Controller`，跳过 GET，写 `logs`）、`audit/Audit.java`（注解）、`service/impl/AuditLogServiceImpl.java`、`controller/AuditLogController.java`、`resources/mapper/AuditLogMapper.xml`。
- **状态**：✅ 已实现；但 `PatientAppointmentController.recordAudit()` 与切面重复记录，`AIConsultationController` 也手工记录，存在重复日志。
- **Agent 价值**：中 — Agent 的所有写操作应复用 `AuditLogService.recordLog()` 并标注操作来源为 `agent`，便于审计追溯。

---

## 模块完成状态汇总（诚实版）

| 状态 | 模块 |
|---|---|
| ✅ 已实现且代码可确认 | 注册登录、患者档案、医生管理、科室管理、排班管理、预约创建、退号、改约、候补、WebSocket 问诊、3D 导航、病历、管理后台、统计、通知、审计 |
| ◐ 部分实现 | AI 问诊（仅 LLM 问答）、支付/退款（第三方调用为模拟） |
| 🟡 仅骨架 | 无关键业务骨架；`LoginServiceImpl` 为遗留未接入实现 |
| 📄 仅文档提及 | 排班/README 中描述的功能均能在代码中找到对应实现，未发现纯文档功能 |
| ❌ 未找到 | 真实支付网关、真实 MQ、RAG/知识库、Function Calling、JWT 签发/校验、服务端 AI 对话持久化、测试覆盖 |
| ❓ 待验证 | 生产实际端口（8443 vs 8080）、3D 坐标与数据库一致性、HTTPS 分支差异、Docker 实际运行证据 |

---

**下一篇**：`02-api-inventory.md` — 完整 API 清单与 Agent 可用性标记。


</details>
