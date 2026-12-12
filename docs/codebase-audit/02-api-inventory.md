# 02 · API 接口资产清单

患者排班列表和详情新增 fee（号别原价）。医院预约创建支持可选 expectedSchedule，在事务内核对用户看到的排班和费用。患者 Agent 问答历史由 Agent 接口经医院端 `/api/patient/agent-history` 读写；鉴权依据当前患者 JWT，详情见 [Agent API](../agent/02-api-and-tools.md)。

> 当前维护版：2026-12-12；源码是事实依据；历史行号可能已变化。

## 当前医院 API 认证规则（优先于历史表）

接口地址和 DTO 继续复用原项目；本篇只记录医院 backend。新增 Agent API 见 [Agent 接口清单](../agent/02-api-and-tools.md)。本节按当前 SecurityConfig 的匹配顺序整理。

| 路径范围 | 当前 HTTP 安全链要求 |
| --- | --- |
| OPTIONS /** | 放行 |
| /api/auth/**、/api/captcha/**、三个找回密码入口、/public/**、/error | 放行 |
| /api/departments/available、/all、/{id} | 放行（未限制 HTTP 方法） |
| /api/doctor/list、/{id}、/doctorId/{id}、/dept/{deptId} | 放行（未限制 HTTP 方法） |
| /api/rooms/**、/api/fee/type_amount、/api/patient/schedules/**、/api/patient/search | 放行 |
| /api/patient/appointment/available-schedules/**、/all-schedules/** | 放行 |
| /api/admin/**、/api/statistics/**、/api/logs/** | ADMIN |
| /api/doctor/schedules/**、/patient/**、/medical-record/** | DOCTOR，但前序单段通配规则可能覆盖具体单段路径 |
| 其余 /api/patient/**、/api/waitlist/**、/api/notifications/** | PATIENT |
| /api/verifications/review、/pending、/list | ADMIN |
| 其余 /api/verifications/**、/api/consultation/** | 已登录 |
| 其他路径 | 已登录；不等于具备业务角色/资源归属限制 |

**已知缺口：** `/api/departments/{id}` 与 `/api/doctor/{id}` 的 permitAll 不限 GET，因此同路径 PUT/DELETE 也会先命中放行。不能将“默认 authenticated”理解为所有写接口已保护。Controller 内可能另有检查，需逐项验证。

## 本次已修改接口

| HTTP / 路径 | 当前行为与兼容性 |
| --- | --- |
| GET /api/admin/operations-weekly | ADMIN。读取指定完整自然周及前一周的科室汇总及缺失日期 |
| GET /api/admin/operations-analysis | ADMIN。读取所选日期及等长前期的数据质量和科室日汇总，接受 `from`、`to` |
| POST /api/admin/operations-weekly/backfill | ADMIN。用 `from`、`to` 回补已结束自然日，最多 31 天 |

上述运营接口均位于 `/api/admin/**` 角色规则下。周报读取日汇总表，回补接口重建汇总；数据分析接口实时读取排班和预约源表并返回质量信息与科室日指标。两种数据路径的口径和 ETL 加载边界见[运营数据处理说明](../agent/operations-data-pipeline.md)。
| POST /api/auth/login | 保持 token 字段，内容变为 JWT；不写 auth:token/auth:user-token |
| POST /api/patient/appointment/create | PATIENT；JWT→userId→患者；强制覆盖请求 patientId；保留实名状态与原预约业务校验 |
| GET /api/patient/appointment/list | PATIENT；仅返回当前患者预约 |
| GET /api/patient/appointment/list/{patientId}/date | 保留旧路径，忽略路径 patientId，查询当前患者 |
| PUT /api/patient/appointment/update | 覆盖 DTO.patientId，再调用原可改约检查及 Service |
| GET /api/patient/appointment/detail | patientId 可选且不可信；按当前患者核对预约归属 |
| GET /api/patient/appointment/can-update | patientId 可选，使用当前患者调用原检查 |
| GET /api/patient/appointment/available-schedules | 普通查号可匿名。传 appointmentId 查询改约号源时校验本人归属 |
| POST /api/waitlist/create | 当前实名患者由 JWT 推导，服务端覆盖请求中的 patientId |
| GET、POST /api/patient/agent-history | PATIENT。按 JWT 账号分页读取本人问答或追加问题与回复 |
| GET、POST /api/fee/{appointmentId} | 按当前 JWT 对应的患者校验预约归属，分别查询或重算费用 |
| PUT /api/patient/appointment/update-notes | patientId 可选且被覆盖；复用原更新 Service |
| PUT /api/patient/appointment/cancel、/pay 等 | 继续按凭证推导患者，叠加 PATIENT 路径角色规则 |
| /api/chat/** | 默认 Profile 不注册 Controller；legacy-chat 可注册遗留 REST，尚未安全验收 |
| /ws/chat | 不注册 WebSocket Handler；legacy-chat 也不会自动恢复注册 |

受保护接口必须携带 `Authorization: Bearer <JWT>`。虽然旧 Controller 仍保留 token 查询参数，Filter 不读取该参数，不能用它替代 Header。HTTP 认证失败401、角色失败403；原业务 Result 仍可能以 HTTP 200 包装 code=400，应同时判断 HTTP 与业务 code。

## 原接口目录的使用方式

下方保留最初完整接口表供查找 Controller、方法和 DTO；其中“认证/风险/Agent 适配”列为迁移前历史结论，当前认证以本节和05为准，工具是否实现以 Agent 独立模块为准。后续修改具体医院接口时，更新上面的当前接口表及相关流程，不把 Agent 新接口混入医院列表。

<details>
<summary>迁移前审计原文（历史依据，不代表当前实现）</summary>

# 02 · API 接口资产清单

> 来源：扫描 `backend/src/main/java/org/example/backend/controller/` 下全部 **28 个 Controller** 的 `@RequestMapping` / `@GetMapping` / `@PostMapping` / `@PutMapping` / `@DeleteMapping` 注解。
> 统一响应包装：`dto/Result.java`（`{code, message, data}`）；AI 接口例外，直接返回 `ResponseEntity<ConsultationResponse>`。
> **认证列说明**：本项目 token 是 UUID + Redis（见 `05-security-and-auth.md`）。"手工校验" 指 Controller 内调用 `TokenUtil` 解析 Redis；`SecurityConfig` 中 `/api/**` 实际 `permitAll`，**后端没有强制角色鉴权**，"允许角色" 列反映的是前端路由与代码意图，非后端强制。

---

## 1. ⭐ Agent 重点关注的 8 类接口（用户指定）

| # | 能力 | HTTP | URL | Controller.方法 | 请求参数 | 响应 | 认证 | Service 方法 | Agent Tool 适配 |
|---|---|---|---|---|---|---|---|---|---|
| 1 | **查询科室** | GET | `/api/departments/all` | `DepartmentController.getAllDepartments()` | 无 | `Result<List<DepartmentTreeVO>>`（树，含 `deptId`/`deptName`/`building`/`floor`/`room`/`children`） | 否（permitAll） | `DepartmentService.getAllDepartmentTree()` | ✅ **直接适配** `query_departments` |
| 2 | **查询医生** | GET | `/api/doctor/dept/{deptId}` | `DoctorController.getDoctorsByDept()` | 路径 `deptId` | `Result<List<DoctorVO>>`（`doctorId`/`doctorName`/`title`/`bio`…） | 否 | `DoctorService.getDoctorVOByDeptId()` | ✅ **直接适配** `query_doctors`（按科室）；另有 `GET /api/doctor/list` 全量 |
| 3 | **查询可预约排班** | GET | `/api/patient/schedules/available` | `PatientScheduleController.getAvailableSchedules()` | `deptId?`,`doctorId?`,`startDate?`,`endDate?` | `Result<List<ScheduleDetailVO>>`（过滤 `status=open` 且 `availableSlots>0`） | 否 | `ScheduleService.getAllSchedules(...,"open")` | ✅ **直接适配** `query_available_schedules` |
| 4 | **查询剩余号源** | GET | `/api/patient/appointment/available-schedules` | `PatientAppointmentController.getAvailableSchedules()` | `deptId?`,`doctorId?`,`startDate?`,`endDate?`,`timeSlot?`,`appointmentTypeId?`,`appointmentId?` | `Result<List<ScheduleDetailVO>>`（含 `availableSlots`/`bookedSlots`） | 否 | `ScheduleService.getAllSchedules` + stream 过滤 | ✅ **直接适配**（与 #3 高度重叠，Agent 二选一即可） |
| 5 | **创建预约** | POST | `/api/patient/appointment/create` | `PatientAppointmentController.createAppointment()` | Body `AppointmentCreateParam{patientId?,scheduleId,notes?}`；Header `Authorization` 或 `?token` | `Result<Appointment>` | **是（手工校验）**：token→userId→`status=verified`→patientId 回填 | `AppointmentService.createAppointmentByPatient()` | ✅ **适配** `create_appointment`；**Agent 不应传 patientId**，让后端从 token 回填 |
| 6 | **查询患者预约记录** | GET | `/api/patient/appointment/list` | `PatientAppointmentController.getAppointmentsByPatient()` | Header/Param token | `Result<List<AppointmentInfoDTO>>` | **是（手工校验）**：token→userId→patientId | `AppointmentService.getAppointmentsByPatientId()` | ✅ **适配** `query_appointment_records`（仅本人） |
| 7 | **取消预约** | PUT | `/api/patient/appointment/cancel` | `PatientAppointmentController.cancelAppointment()` | `appointmentId`,`cancelReason?`,token | `Result<String>` | **是（手工校验）**：token→userId→patientId→`appointment.patientId==patientId`→状态校验 | `AppointmentService.cancelAppointment(id,patientId,1)` | ✅ **适配** `cancel_appointment`（需用户明确确认） |
| 8 | **医院就诊相关信息** | — | **未找到统一的"就诊信息"接口** | — | — | — | — | — | ⚠️ **不存在单一接口**。可组合 `GET /api/departments/{id}`（科室楼宇/楼层/诊室）、`GET /api/rooms/dept/{deptId}`（诊室）、`GET /api/admin/appointment-types/list`（号别费用）、`GET /api/patient/schedules/{scheduleId}`（排班详情）实现；**建议标记为新增聚合 Tool** |

### 8 项重点接口的明确判定

- **存在且可直接复用**：1、2、3、4、5、6、7。
- **不存在，需新增/组合**：8「查询医院就诊相关信息」——`SearchController.search(keyword)` 是全文搜索（`service/impl/SearchServiceImpl`），不是结构化就诊信息聚合接口。

---

## 2. 完整接口清单（按 Controller 分组）

### 2.1 认证与用户（`LoginController` `/api/auth`、`UserAccountController` `/api/user`、`CaptchaController`）

| HTTP | URL | 方法 | 请求 | 响应 | 认证 | 用途 |
|---|---|---|---|---|---|---|
| POST | `/api/auth/login` | `login` | Body `Map{account,password,roleType,captchaId,captchaCode}` | `Result<Map>`（token/roleType/patientId/doctorId…） | 否 | 登录 |
| POST | `/api/auth/sendEmailCode` | `sendEmailCode` | Body `{email}` | `Result<Void>` | 否 | 邮箱验证码 |
| POST | `/api/auth/register/patient` | `registerPatient` | Body `PatientRegisterParam` | `Result<Void>` | 否 | 患者注册 |
| GET | `/api/captcha/graph` | `getGraphCaptcha` | 无 | 图片流 | 否 | 图形验证码 |
| POST | `/api/user/sendPasswordResetCode` | `sendPasswordResetCode` | Body `Map` | `Result<Void>` | 否 | 找回密码-发码 |
| POST | `/api/user/verifyEmailCode` | `verifyEmailCode` | Body `Map` | `Result<Void>` | 否 | 校验验证码 |
| POST | `/api/user/resetPassword` | `resetPassword` | Body `Map` | `Result<Void>` | 否 | 重置密码 |
| PUT | `/api/user/changePassword` | `changePassword` | Body `ChangePasswordDTO` | `Result<Void>` | 否（**风险**：未强制 token） | 修改密码 |

### 2.2 患者档案与身份认证

| HTTP | URL | Controller.方法 | 请求 | 响应 | 认证 |
|---|---|---|---|---|---|
| GET | `/api/patient/profile` | `PatientController.getPatientProfileByToken` | token | `Result<Map>` | 手工 |
| PUT | `/api/patient/profile/update` | `PatientController.updatePatientProfile` | Body `PatientUpdateParam` + token | `Result<Void>` | 手工 |
| POST | `/api/verifications/submit` | `UserVerificationController.submitVerification` | 身份认证资料 | `Result<Map>` | 手工（待验证） |
| POST | `/api/verifications/review` | `reviewVerification` | 审核参数 | `Result<Map>` | 无强制角色校验（**风险**） |
| GET | `/api/verifications/status` | `getStatus` | token | `Result<Map>` | 手工 |
| GET | `/api/verifications/pending` | `getAllPending` | 无 | `Result<List<Map>>` | 无（**风险**） |
| GET | `/api/verifications/list` | `getAllVerifications` | 无 | `Result<List<Map>>` | 无（**风险**） |

### 2.3 科室 / 医生 / 诊室

| HTTP | URL | Controller.方法 | 响应 | 认证 | Agent 价值 |
|---|---|---|---|---|---|
| GET | `/api/departments/available` | `DepartmentController.getAvailableDepartments` | `Result<List<DepartmentTreeVO>>` | 否 | 高 |
| GET | `/api/departments/all` | `getAllDepartments` | 同上 | 否 | **高** |
| GET | `/api/departments/{id}` | `getDepartmentById` | `Result<Department>` | 否 | 中（就诊信息） |
| GET | `/api/departments/available-areas` | `getAvailableAreas` | `Result<List<DeptAreaDTO>>` | 否 | 中 |
| GET | `/api/departments/empty` / `/empty-count` | `getEmptyDepartments` / `getEmptyDepartmentCount` | `Result` | 否 | 低 |
| PUT | `/api/departments/{id}` | `updateDepartment` | `Result<String>` | 无 | 低（管理端） |
| POST | `/api/departments/delete/{id}` | `deleteDepartment` | `Result<String>` | 无 | 低 |
| POST | `/api/departments/create-with-rooms` | `createDepartmentWithRooms` | `Result<DeptCreateResult>` | 无 | 低 |
| GET | `/api/doctor/list` | `DoctorController.getAllDoctors` | `Result<List<DoctorVO>>` | 否 | 高 |
| GET | `/api/doctor/{id}` | `DoctorController` 按 userId 查 | `Result<DoctorVO>` | 否 | 中 |
| GET | `/api/doctor/doctorId/{id}` | `DoctorController` 按 doctorId 查 | `Result<DoctorVO>` | 否 | 中 |
| GET | `/api/doctor/dept/{deptId}` | `getDoctorsByDept` | `Result<List<DoctorVO>>` | 否 | **高** |
| PUT | `/api/doctor` | `addDoctor` | `Result<String>` | 无 | 低 |
| PUT | `/api/doctor/{id}` | `updateDoctor` | `Result<String>` | 无 | 低 |
| PUT | `/api/doctor/{doctorId}/update-contact` | `updateDoctorInfoBySelf` | `Result<String>` | 手工（待验证） | 低 |
| DELETE | `/api/doctor/{id}` | `deleteDoctor` | `Result<String>` | 无 | 低 |
| POST | `/api/doctor/bio/request` | `submitBioRequest`（`userId`,`newBio`） | `Result<String>` | 参数传 userId（**风险**） | 低 |
| GET | `/api/rooms/list` | `ConsultationRoomController.getAllRooms` | `List<RoomVO>` | 否 | 中（就诊信息） |
| GET | `/api/rooms/dept/{deptId}` | `getRoomsByDept` | `List<RoomVO>` | 否 | 中 |

### 2.4 排班（患者 / 医生 / 管理）

| HTTP | URL | Controller.方法 | 关键参数 | 认证 | Agent 价值 |
|---|---|---|---|---|---|
| GET | `/api/patient/schedules/available` | `PatientScheduleController.getAvailableSchedules` | deptId?,doctorId?,startDate?,endDate? | 否 | **高** |
| GET | `/api/patient/schedules/all` | `getAllSchedules` | 同上 | 否 | 中 |
| GET | `/api/patient/schedules/{scheduleId}` | `getScheduleDetail` | scheduleId | 否 | **高**（号源详情） |
| GET | `/api/patient/appointment/available-schedules` | `PatientAppointmentController.getAvailableSchedules` | deptId?,doctorId?,dates?,timeSlot?,appointmentTypeId?,appointmentId? | 否 | **高** |
| GET | `/api/patient/appointment/available-schedules/dept/{deptId}` | `getAvailableSchedulesByDept` | deptId,date,… | 否 | 高 |
| GET | `/api/patient/appointment/available-schedules/doctor/{doctorId}` | `getAvailableSchedulesByDoctor` | doctorId,dates?,… | 否 | 高 |
| GET | `/api/patient/appointment/all-schedules/doctor/{doctorId}` | `getAllSchedulesByDoctor` | doctorId,dates? | 否 | 中 |
| GET | `/api/doctor/schedules/my` | `DoctorScheduleController.getMySchedules` | token | 手工 | 低 |
| POST | `/api/doctor/schedules/leave/apply` | `applyLeave` | `LeaveApplyParam` | 手工 | 低 |
| POST | `/api/doctor/schedules/adjust/apply` | `applyAdjustment` | `ScheduleAdjustParam` | 手工 | 低 |
| GET | `/api/doctor/schedules/leave/history` | `getLeaveHistory` | `userId` 参数（**风险**） | 无 | 低 |
| GET | `/api/doctor/schedules/batch-details` | `getScheduleDetailsByIds` | `scheduleIds` | 否 | 中 |
| POST | `/api/doctor/schedules/add-extra-slots` | `addExtraSlots` | `AddExtraSlotsParam` | 无 | 低 |
| POST | `/api/admin/schedules/batchCreate` | `AdminScheduleController.createBatchSchedules` | `ScheduleCreateParam` | 无 | 低 |
| POST | `/api/admin/schedules/create` | `createSchedules` | `ScheduleCreateParam` | 无 | 低 |
| PUT | `/api/admin/schedules/update` | `updateSchedule` | `ScheduleUpdateParam` | 无 | 低 |
| DELETE | `/api/admin/schedules/{scheduleId}` | `cancelSchedule` | scheduleId,reason | 无 | 低 |
| GET | `/api/admin/schedules/list` | `getAllSchedules` | 筛选参数 | 无 | 低 |
| GET | `/api/admin/schedules/{scheduleId}` | `getScheduleDetail` | scheduleId | 无 | 低 |
| GET | `/api/admin/schedules/{scheduleId}/affected-appointments` | `getAffectedAppointments` | scheduleId | 无 | 低 |
| GET | `/api/admin/schedules/{scheduleId}/alternatives` | `recommendAlternatives` | scheduleId,limit | 无 | 低 |
| POST | `/api/admin/schedules/add-extra-slots` | `addExtraSlots` | `AddExtraSlotsParam` | 无 | 低 |

### 2.5 预约（患者端全部）

| HTTP | URL | `PatientAppointmentController` 方法 | 认证 | 二次确认语义 | Agent Tool |
|---|---|---|---|---|---|
| POST | `/api/patient/appointment/create` | `createAppointment` | 手工 + `verified` | 业务上应确认 | ✅ create_appointment |
| PUT | `/api/patient/appointment/cancel` | `cancelAppointment` | 手工 + 归属校验 | **必须确认** | ✅ cancel_appointment |
| GET | `/api/patient/appointment/list` | `getAppointmentsByPatient` | 手工 | — | ✅ query_appointment_records |
| PUT | `/api/patient/appointment/confirm-reassign` | `confirmReassign` | 手工 | **必须确认** | ❌ 不建议初期开放 |
| PUT | `/api/patient/appointment/acknowledge-cancel` | `acknowledgeCancel` | 手工 | 必须确认 | ❌ |
| PUT | `/api/patient/appointment/reject-reassign` | `rejectReassign` | 手工 | 必须确认 | ❌ |
| GET | `/api/patient/appointment/list/{patientId}/date` | `getAppointmentsByDate` | **无**（直接传 patientId）⚠️ | — | ⚠️ IDOR 风险，勿用 |
| PUT | `/api/patient/appointment/update` | `updateAppointment` | **无**（直接传 patientId）⚠️ | — | ❌ 越权风险 |
| PUT | `/api/patient/appointment/pay` | `payAppointment` | 手工 | 资金操作 | ❌ |
| GET | `/api/patient/appointment/can-update` | `canUpdateAppointment` | **无** ⚠️ | — | ❌ |
| GET | `/api/patient/appointment/detail` | `getAppointmentDetail` | 参数 patientId 比对（**无 token**）⚠️ | — | ❌ |
| PUT | `/api/patient/appointment/update-notes` | `updateNotes` | **无** ⚠️ | — | ❌ |

### 2.6 医生端患者/病历

| HTTP | URL | Controller.方法 | 认证 | 备注 |
|---|---|---|---|---|
| GET | `/api/doctor/patient/schedules-line` | `DoctorPatientController.getDoctorSchedulePatients` | 手工（待验证） | 医生叫号队列 |
| PUT | `/api/doctor/patient/{appointmentId}/completed` | `markPatientCompleted` | 手工 | — |
| POST | `/api/doctor/patient/{appointmentId}/call` | `callPatient` | 手工 | 叫号 + 15 分钟未就诊自动过号 |
| GET | `/api/doctor/patient/{patientId}/history` | `getPatientHistory` | 手工（待验证） | ⚠️  patientId 路径参数 |
| GET | `/api/doctor/patient/{patientId}/visit-records` | `getPatientVisitRecords` | 手工（待验证） | ⚠️ |
| GET | `/api/doctor/medical-record/latest/{patientId}` | `MedicalRecordController.getLatestMedicalRecord` | 手工（待验证） | 隐私 |
| GET | `/api/doctor/medical-record/past/{patientId}` | `getPatientMedicalHistory` | 手工（待验证） | 隐私 |
| POST | `/api/doctor/medical-record/new` | `createMedicalRecord` | 手工 | — |
| PUT | `/api/doctor/medical-record/{recordId}` | `updateMedicalRecord` | 手工 | — |
| GET | `/api/doctor/medical-record/history/{patientId}` | `getPatientHistory` | 手工（待验证） | 隐私 |
| GET | `/api/patient/medical-record/my-history` | `PatientMedicalRecordController.getMyMedicalHistory` | 手工 | 本人 |

### 2.7 候补 / 支付 / 通知 / 审计 / 统计 / 搜索 / AI

| HTTP | URL | Controller.方法 | 认证 | 备注 |
|---|---|---|---|---|
| POST | `/api/waitlist/create` | `WaitlistController.createWaitlist` | 手工（待验证） | 号满候补 |
| POST | `/api/waitlist/cancel/{waitId}` | `cancelWaitlist` | 手工 | — |
| GET | `/api/waitlist/my-detail` | `getMyWaitlistsDetail` | 手工 | — |
| GET | `/api/waitlist/check/{scheduleId}` | `checkWaitlist` | 否 | 队列统计 |
| GET | `/api/waitlist/fully-booked-schedules` | `getFullyBookedSchedules` | 否 | — |
| GET | `/api/fee/{appointmentId}` | `FeeController.getFee` | 否 | ⚠️ |
| POST | `/api/fee/{appointmentId}` | `calculateFee` | 否 | ⚠️ |
| GET | `/api/fee/type_amount` | `getAllAppointmentTypes` | 否 | 号别费用 |
| GET | `/api/notifications/my` | `NotificationController.getMyNotifications` | 手工 | — |
| GET | `/api/notifications/{id}` | `getNotificationDetail` | 手工（待验证） | — |
| GET | `/api/notifications/statistics` | `getStatistics` | 无 | 管理端 |
| POST | `/api/notifications/resend/{id}` | `resendNotification` | 无 | 管理端 |
| GET | `/api/notifications/pending` / `/failed` | `getPendingNotifications` / `getFailedNotifications` | 无 | 管理端 |
| GET | `/api/logs` | `AuditLogController.listLogs` | 无 ⚠️ | 审计数据泄露风险 |
| GET | `/api/logs/{id}` | `getLog` | 无 ⚠️ | — |
| POST | `/api/logs` | `createLog` | 无 | — |
| GET | `/api/statistics/*`（10 个） | `StatisticsController` | 无 ⚠️ | 管理端 |
| GET | `/api/patient/search?keyword=` | `SearchController.search` | 否 | 全文搜索，非结构化 |
| POST | `/api/consultation/chat` | `AIConsultationController.chat` | token 可选 | 普通 LLM 调用 |
| GET | `/api/chat/session` / `/messages` / `/sessions/doctor/{doctorId}` | `ChatController` | token/参数（待验证） | 会话 REST |
| POST | `/api/chat/session/close` / `/messages/read` | `ChatController` | userId 参数（待验证） | — |
| WS | `/ws/chat?userId=&role=` | `ChatWebSocketHandler`（非 Controller） | **无**（URL 参数）⚠️ | 在线问诊 |
| GET/POST/PUT/DELETE | `/api/admin/appointment-types/**` | `AppointmentTypeController` / `AdminAdjustController` | 无 | 号别管理 |
| GET/PUT | `/api/admin/profile` / `/profile/update` | `AdminController` | 手工 | — |
| GET | `/api/admin/leaves/list` / `/adjustments/list` | `AdminLeaveController` | 无 | 审核列表 |
| PUT | `/api/admin/leaves/review` / `/adjustments/{id}/review` | `AdminLeaveController` | 无 | 审核 |
| POST | `/api/admin/leaves/cancel` | `AdminLeaveController.cancelSchedule` | 无 | 强制取消排班 |
| GET | `/api/admin/doctors/**` | `AdminDoctorAccountController` | 无 | 医生账号管理 |

> 说明：表中 "手工（待验证）" 表示该方法源码中我未逐一确认 token 解析调用（已确认的方法标注为"手工"）。Agent 接入前应对每一处逐一验证。

---

## 3. 请求/响应 DTO 资产（与 Agent 直接相关）

| DTO | 用途 | 字段 | 路径 |
|---|---|---|---|
| `AppointmentCreateParam` | 创建预约入参 | `patientId`(可空,后端回填)、`scheduleId`(必填)、`notes` | `dto/AppointmentCreateParam.java` |
| `ScheduleDetailVO` | 号源展示 | `scheduleId`,`doctorId`,`doctorName`,`doctorTitle`,`deptId`,`deptName`,`roomId`,`roomName`,`workDate`,`timeSlot`,`timeSlotName`,`appointmentTypeId`,`appointmentTypeName`,`maxSlots`,`availableSlots`,`bookedSlots`,`status` | `dto/ScheduleDetailVO.java` |
| `DepartmentTreeVO` | 科室树 | `deptId`,`deptName`,`building`,`floor`,`room`,`children`… | `dto/DepartmentTreeVO.java` |
| `AppointmentInfoDTO` | 预约记录视图 | 见 `AppointmentMapper.xml` | `dto/AppointmentInfoDTO.java` |
| `ConsultationRequest/Response` | AI 问诊 | `message`+`history[]` / `reply`+`report`+`recommendedDepartment` | `dto/ConsultationRequest.java` 等 |
| `Result<T>` | 统一响应 | `code`/`message`/`data` | `dto/Result.java` |

---

## 4. API 层面的 Agent 可用性结论

```mermaid
graph LR
    subgraph 可直接封装
        A1["query_departments<br/>GET /api/departments/all"]
        A2["query_doctors<br/>GET /api/doctor/dept/{id}"]
        A3["query_available_schedules<br/>GET /api/patient/schedules/available"]
        A4["query_appointment_records<br/>GET /api/patient/appointment/list"]
        A5["create_appointment<br/>POST /api/patient/appointment/create"]
        A6["cancel_appointment<br/>PUT /api/patient/appointment/cancel"]
    end
    subgraph 建议新增/聚合
        B1["get_hospital_visit_info<br/>无对应单一接口"]
        B2["recheck_slots_before_booking<br/>复用 A3 但需强一致校验"]
    end
    subgraph 不建议暴露给 Agent
        C1["管理端 CRUD /api/admin/**"]
        C2["支付 /pay"]
        C3["带裸 patientId 的接口"]
    end
```

1. **6 个核心 Tool 均有现成接口**（见本文第 1 节）。
2. **第 8 项"医院就诊信息"不存在单一接口**，需新增聚合层或组合 4 个查询接口。
3. **认证传递**：5、6、7 必须透传用户原始 token；Agent 不能使用管理员 token 代办。
4. **越权红线**：所有带裸 `patientId`/`userId` 且无 token 校验的接口（如 `/api/patient/appointment/detail`、`/list/{patientId}/date`、`/update`）不得作为 Agent Tool。
5. **二次确认**：`create_appointment`（建议）与 `cancel_appointment`（必须）在 Agent 侧要有显式确认步骤，并对接原系统的审计日志。

---

**下一篇**：`03-database-design.md` — 24 张表、字段含义、关联关系与一致性问题。


</details>
