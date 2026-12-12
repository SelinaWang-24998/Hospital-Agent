# 03 · 数据库资产设计

> 当前维护版：2026-12-12；源码是事实依据；历史行号可能已变化。

## 当前数据库资产状态

医院端新增 `agent_chat_history`，以 user_id 外键关联 users，并保存问答文本和创建时间；用户删除时级联清理。`db/agent-chat-history.sql` 使用 `CREATE TABLE IF NOT EXISTS`，由 Spring SQL 初始化在应用启动时执行。确认目标数据库已有 users 表且账号具备建表权限后方可部署。userId 与 patientId/doctorId 仍通过原关联字段查询，不能混用。

Redis 继续用于原验证码、缓存等业务，但登录不再写 auth:token:* / auth:user-token:*，旧残留键不再参与认证。本轮未删除 Redis 数据。

运营周报新增 `operations_daily_run` 与 `operations_daily_department`。前者以 `work_date` 主键标记已完成处理的日期，后者以 `(work_date, dept_id)` 主键保存预约数、取消数、总号源和占用号源。医院后端按日事务重建目标分区，供周报读取；分析助手不写这些汇总表，按请求读取源表。DDL 见 `backend/src/main/resources/db/operations-daily.sql`，流程见[运营数据处理说明](../agent/operations-data-pipeline.md)。

Agent 当前没有独立数据库或 Redis 实例；问答历史由医院后端存放在医院数据库。操作确认码仍保存在 Agent 单实例内存中，见 [Agent 状态](../agent/README.md)。下方数据库结构为历史审计，本轮没有重跑 DDL 审计。

<details>
<summary>迁移前审计原文（历史依据，不代表当前实现）</summary>

# 03 · 数据库资产设计

> 依据：`backend/src/main/resources/db/hospital.sql`（470 行 DDL）、`hospital_data.sql`（1301 行初始化数据，**本文不导出其中任何真实/测试数据**）、`db/DB_design.md`、`pojo/` 下实体、`mapper/` 与 `resources/mapper/*.xml`。
> 引擎：`ENGINE=InnoDB DEFAULT CHARSET=utf8mb4`。
> 说明：建表脚本开头有 `SET FOREIGN_KEY_CHECKS = 0` 并在删除旧表后恢复，重复执行会**先删表再建**（`hospital.sql:1-35`）。生产复用时必须注意这一点。

---

## 1. 数据表清单（24 张）

| # | 表名 | 用途 | 关键字段 | 状态/枚举字段 | 代码依据 |
|---|---|---|---|---|---|
| 1 | `users` | 用户账户 | `user_id`(PK),`username`,`password`(BCrypt),`phone`,`email`,`role_type` | `role_type`: admin/doctor/patient；`status`: unverified/pending/verified/rejected；`booking_status`: enabled/disabled（:431 ALTER） | `pojo/User.java` |
| 2 | `departments` | 科室（二级树） | `dept_id`(PK),`parent_dept_id`(自关联 FK),`dept_name`(UNIQUE),`building`,`floor`,`room` | — | `pojo/Department.java` |
| 3 | `doctors` | 医生 | `doctor_id`(PK),`user_id`(UNIQUE FK),`dept_id`(FK),`title`,`bio` | `status`: active/on-leave/retired | `pojo/Doctor.java` |
| 4 | `patients` | 患者档案 | `patient_id`(PK),`user_id`(UNIQUE FK),`patient_account`,`identity_type` | `identity_type`: student/teacher/staff；`blood_type` | `pojo/Patient.java` |
| 5 | `consultation_rooms` | 诊室 | `room_id`(PK),`dept_id`(FK),`room_name`,`building`,`floor` | — | `pojo/ConsultationRoom.java` |
| 6 | `appointment_types` | 号别 | `appointment_type_id`(PK),`type_key`(UNIQUE),`max_slots`,`fee_amount` | — | `pojo/AppointmentType.java` |
| 7 | **`schedules`** | **排班/号源** | `schedule_id`(PK),`doctor_id`,`dept_id`,`room_id`,`work_date`,`time_slot`,`appointment_type_id`,`max_slots`,`available_slots` | `status`: open/full/cancelled；UNIQUE(doctor_id,work_date,time_slot,room_id) | `pojo/Schedule.java` |
| 8 | `schedule_exceptions` | 请假/停诊/加号/调班 | `exception_id`,`schedule_id?`,`doctor_id?`,`start_date`,`end_date`,`extra_slots`,`adjusted_*` | `exception_type`: leave/cancel_all/partial_adjust/special_add；`status`: pending/approved/rejected | `pojo/ScheduleException.java` |
| 9 | `doctor_leaves` | 医生请假 | `leave_id`,`doctor_id`,`from_date`,`to_date`,`schedule_ids`(逗号分隔) | `status`: pending/approved/rejected | `pojo/DoctorLeave.java` |
| 10 | **`appointments`** | **挂号订单** | `appointment_id`(PK),`patient_id`,`schedule_id`,`dept_id`,`room_id`,`appointment_type_id`,`queue_number`,`fee_original`,`fee_final`,`booking_time`,`expire_time`,`visit_time` | `payment_status`: unpaid/paid/expired/refunded；`appointment_status`: pending/booked/cancelled/completed/no_show/pending_patient_confirm/waiting_patient_action/converted | `pojo/Appointment.java` |
| 11 | `waitlist` | 候补队列 | `wait_id`,`schedule_id`,`patient_id`,`priority`,`converted_appointment_id` | `status`: waiting/failed/converted/cancelled/processing | `pojo/Waitlist.java` |
| 12 | `payments` | 支付记录 | `payment_id`,`appointment_id`,`amount`,`method`,`trade_no` | `status`: initiated/success/failed；`method`: alipay/wechat/card/cash | `pojo/Payments.java` |
| 13 | `refunds` | 退款记录 | `refund_id`,`payment_id?`,`appointment_id?`,`amount`,`reason` | `status`: initiated/success/failed | `pojo/Refunds.java` |
| 14 | `notifications` | 邮件通知记录 | `notification_id`,`user_id`,`email`(冗余),`subject`,`content` | `status`: pending/sent/failed | `pojo/Notification.java` |
| 15 | `appointment_histories` | 预约操作历史 | `hist_id`,`appointment_id`,`action`,`actor_user_id`,`payload`(JSON) | `action`: create/cancel/modify/payment/refund/convert_from_waitlist | — |
| 16 | `appointment_audit` | 预约审计快照 | `audit_id`,`appointment_id`,`old_data`(JSON),`new_data`(JSON),`changed_by` | — | — |
| 17 | `logs` | 系统操作日志 | `log_id`,`user_id`,`action`,`resource_type`,`resource_id`,`message`,`ip` | `action`: create/update/delete/login/logout/approve/reject；`resource_type`: user/doctor/appointment/schedule/payment/refund/rule/system | `pojo/AuditLog.java` |
| 18 | `appointment_rules` | 预约规则配置 | `rule_id`,`key_name`(UNIQUE),`config`(JSON) | — | — |
| 19 | `user_verifications` | 身份认证（学生/教工） | `verification_id`,`user_id`,`identity_type`,`id_number`,`doc_url`,`rejection_reason` | `status`: pending/approved/rejected | `pojo/UserVerification.java` |
| 20 | `doctor_bio_update_request` | 医生简介修改申请 | `id`,`doctor_id`,`old_bio`,`new_bio`,`reason` | `status`: pending/approved/rejected | `pojo/DoctorBioUpdateRequest.java` |
| 21 | `medical_records` | 病历 | `record_id`,`patient_id`,`doctor_id?`,`appointment_id?`,`chief_complaint`,`diagnosis`,`treatment`,`doctor_advice`,`fee` | — | `pojo/MedicalRecord.java` |
| 22 | `chat_session` | 在线问诊会话 | `id`,`doctor_id`,`patient_id`,`appointment_id?` | `status`: active/closed | `pojo/ChatSession.java` |
| 23 | `chat_message` | 聊天消息 | `id`,`session_id`(FK),`sender_type`,`sender_id`,`content`,`content_type`,`is_read` | `sender_type`: doctor/patient/system；`content_type`: text/image/file | `pojo/ChatMessage.java` |
| 24 | `appointment_relations` | 预约关联（改约/调剂） | `id`,`source_appointment_id`(FK),`target_appointment_id`(FK),`relation_type`,`remark` | `relation_type`: MANUAL_RESCHEDULE/AUTO_REASSIGN/FOLLOWUP 等（字符串） | `pojo/AppointmentRelations.java` |

另有 2 张通过 `ALTER TABLE/CREATE TABLE IF NOT EXISTS` 追加的表：`booking_warnings`（抢号警告）、`banned_users`（禁止预约），共 **26 个 CREATE 语句**（`hospital.sql:435-462`）。上文 #24 之后的两张表在清单中按追加表计入，故实际为 **26 张表**。

---

## 2. 核心 ER 关系图

```mermaid
erDiagram
    users ||--o| patients : "user_id (1:1)"
    users ||--o| doctors : "user_id (1:1)"
    users ||--o{ user_verifications : "user_id"
    users ||--o{ notifications : "user_id"
    departments ||--o{ departments : "parent_dept_id (自关联)"
    departments ||--o{ doctors : "dept_id"
    departments ||--o{ consultation_rooms : "dept_id"
    departments ||--o{ schedules : "dept_id"
    doctors ||--o{ schedules : "doctor_id"
    consultation_rooms ||--o{ schedules : "room_id"
    appointment_types ||--o{ schedules : "appointment_type_id"
    schedules ||--o{ appointments : "schedule_id"
    patients ||--o{ appointments : "patient_id"
    departments ||--o{ appointments : "dept_id"
    consultation_rooms ||--o{ appointments : "room_id"
    appointment_types ||--o{ appointments : "appointment_type_id"
    schedules ||--o{ waitlist : "schedule_id"
    patients ||--o{ waitlist : "patient_id"
    waitlist ||--o| appointments : "converted_appointment_id"
    appointments ||--o{ payments : "appointment_id"
    payments ||--o{ refunds : "payment_id"
    appointments ||--o{ refunds : "appointment_id"
    appointments ||--o{ medical_records : "appointment_id"
    doctors ||--o{ medical_records : "doctor_id"
    patients ||--o{ medical_records : "patient_id"
    doctors ||--o{ chat_session : "doctor_id"
    patients ||--o{ chat_session : "patient_id"
    appointments ||--o| chat_session : "appointment_id"
    chat_session ||--o{ chat_message : "session_id"
    appointments ||--o{ appointment_relations : "source/target"
    appointments ||--o{ appointment_histories : "appointment_id"
    appointments ||--o{ appointment_audit : "appointment_id"
    patients ||--o{ booking_warnings : "patient_id"
    users ||--o{ banned_users : "user_id"
    patients ||--o{ banned_users : "patient_id"
```

---

## 3. 预约与排班数据模型（Agent 必须理解）

### 3.1 「患者 → 预约 → 排班 → 医生/科室/诊室/号别」链路

```
patients.patient_id
   └─ appointments.patient_id  (一个患者多条预约)
        ├─ appointments.schedule_id → schedules.schedule_id
        │     ├─ schedules.doctor_id   → doctors.doctor_id → users.user_id（姓名）
        │     ├─ schedules.dept_id     → departments.dept_id（可树形）
        │     ├─ schedules.room_id     → consultation_rooms.room_id
        │     ├─ schedules.appointment_type_id → appointment_types（费用）
        │     └─ schedules.available_slots（剩余号源）
        ├─ appointments.queue_number（排队号）
        ├─ appointments.appointment_status（业务状态）
        └─ appointments.payment_status（资金状态）
```

**关键实现对照**：
- `AppointmentServiceImpl.createAppointmentByPatient()` 从 `schedule` 复制 `deptId`/`roomId`/`appointmentTypeId` 到 `appointment`（`:190-192`）——**预约表冗余了排班的维度字段**，因此查询历史预约不依赖排班表变更。
- `ScheduleServiceImpl.convertToDetailVO()` 通过 5 次 `selectById` 关联查询拼出 `ScheduleDetailVO`（医生姓名、科室名、诊室名、号别名）——**N+1 查询**，号源列表接口的性能瓶颈。

### 3.2 号源数量如何维护

| 环节 | 代码位置 | 操作 |
|---|---|---|
| 建排班 | `ScheduleServiceImpl.createSchedules()/batchCreateSchedules()` | `availableSlots = maxSlots` |
| 创建预约 | `AppointmentServiceImpl.createAppointmentByPatient():228-230` | `availableSlots - 1`（**读-改-写，无锁**） |
| 退号 | `AppointmentServiceImpl.cancelAppointment():450-455` | `availableSlots + 1` |
| 改约-旧排班 | `AppointmentServiceImpl.updateAppointment():609-614` | `+1` |
| 改约-新排班 | `AppointmentServiceImpl.updateAppointment():631-634` | `-1` |
| 加号 | `ScheduleServiceImpl.addExtraSlots():416-419` | `maxSlots + n`、`availableSlots + n`，并写 `schedule_exceptions(exception_type=special_add)` |
| 号满 | `status` 字段 | `full` 状态在代码中被查询/显示，但**未在预约成功后自动置为 full**（`ScheduleServiceImpl` 中无 `setStatus("full")` 调用）——待验证 |
| 候补转正 | `WaitlistServiceImpl.processWaitlistConversion()` | 调用 `createAppointmentByPatient()` 间接 `-1` |

> **数据一致性风险**：`available_slots` 与 `appointments` 中 `pending/booked` 计数是**双写**关系，没有数据库约束或定期对账任务；`status='full'` 不随号源自动更新。若 Agent 展示号源，应以 `availableSlots > 0` 为准，而非 `status`。

### 3.3 状态字段语义

**`appointments.appointment_status`**（`hospital.sql:194`）：

| 值 | 含义 | 触发点 |
|---|---|---|
| `pending` | 已下单未支付 | `createAppointmentByPatient()` 初始；候补转正确认后 |
| `booked` | 挂号成功 | 支付成功后（`payAppointment` 经由 `paymentService` 相关状态更新） |
| `cancelled` | 患者/管理员取消 | `cancelAppointment()` |
| `completed` | 就诊完成 | `appointmentComplete()` |
| `no_show` | 未到诊/过号 | `appointmentPass()`、`startAutoNoShowTask()`（叫号后 15 分钟） |
| `pending_patient_confirm` | 自动调剂待患者确认 | 系统改约流程 |
| `waiting_patient_action` | 待患者知晓取消 | 系统强制取消流程 |
| `converted` | 已改约（旧预约） | `updateAppointment()` 将旧预约置此值 |

**`appointments.payment_status`**：`unpaid` / `paid` / `expired` / `refunded`。
**`users.booking_status`**：`enabled` / `disabled`（默认 `disabled`，见 `hospital.sql:431-433`）——**注意**：默认禁止预约，注册流程是否置为 enabled 待验证（关系到新用户能否挂号）。

### 3.4 权限与身份关联

- 患者身份链：`users.user_id` → `patients.user_id` → `patients.patient_id` → `appointments.patient_id`。
- Controller 的归属校验模式：`TokenUtil.resolveUserIdFromToken(token)` → `patientService.getOne(QueryWrapper.eq(Patient::getUserId, userId))` → 比对 `appointment.patientId`（`PatientAppointmentController.cancelAppointment():138-162`）。
- **职责边界**：`users` 表存登录身份，`patients` 表存业务身份；Agent 拿到的是 `userId`，必须用后端提供的映射逻辑转换，**禁止 Agent 自行猜测 patientId**。

---

## 4. 索引与约束观察

| 表 | 索引/约束 | 评价 |
|---|---|---|
| `appointments` | PK、`idx_patient`、`idx_schedule`、`idx_booking_time`、末尾追加 `idx_patient_status_visit`、`idx_patient_status_booking`、`idx_patient_booking`（`hospital.sql:464-471`） | 较合理；但 `hospital.sql` 中 `DROP INDEX ... ON appointments` 在首次建库时会因索引不存在报错（**待验证**：MySQL 行为） |
| `schedules` | UNIQUE(doctor_id, work_date, time_slot, room_id) | 防止同医生同天同时段同诊室重复排班 |
| `departments` | `dept_name` UNIQUE；`parent_dept_id` FK ON DELETE SET NULL | 树结构安全 |
| `doctors` | `user_id` UNIQUE FK | 1:1 约束 |
| `patients` | `user_id` UNIQUE、`UNIQUE(user_id, patient_account)` | 1:1 约束 |
| `chat_session` | `idx_doctor_id`/`idx_patient_id`/`idx_appointment_id`/`idx_status` | 合理 |
| `chat_message` | `idx_session_created`、`idx_sender`、`idx_is_read` | 合理 |

---

## 5. 数据一致性问题与风险（重点）

| # | 问题 | 证据 | 影响 |
|---|---|---|---|
| 1 | **号源超卖** | 全库无 `@Version` / `FOR UPDATE` / 分布式锁；`availableSlots` 读-改-写（`AppointmentServiceImpl:114,125,228`） | 并发挂号可扣成负数，同一号源卖给多人 |
| 2 | **`schedules.status` 与 `available_slots` 不同步** | 代码中无 `setStatus("full")`；查询靠 `availableSlots>0` 过滤 | 展示层可能出现"open 但无号" |
| 3 | **支付状态机未完全代码化** | `payAppointment()` 未显式 `setAppointmentStatus("booked")`，依赖 `paymentService` 内部更新（待验证） | 支付成功后预约可能仍 `pending` |
| 4 | **`expire_time` 有定时任务但实现有瑕疵** | 定时任务**已存在**：`task/AppointmentScheduledTask.handleExpiredAppointments()`（`cron="0 * * * * ?"` 每分钟），查询 `selectExpiredUnpaidAppointments(now)` → 置 `cancelled` + 恢复号源 + 候补转正 + 发邮件。但**未把 `payment_status` 置为 `expired`**（表枚举有该值），且异常逐条吞掉 | 状态语义不完整；单实例内存调度，多实例部署会重复执行 |
| 5 | **DDL 幂等性** | `hospital.sql:464-471` 直接 `DROP INDEX` 不存在的索引 | 首次初始化可能报错 |
| 6 | **数据双写** | `appointments` 冗余 `dept_id/room_id/appointment_type_id` | 排班改诊室后历史预约指向旧诊室（有意为之但需知晓） |
| 7 | **无号源对账任务** | 存在多个定时任务（`task/AppointmentScheduledTask`、`task/ScheduleCreateTask`、`task/UserBanTask`），但**没有**对账 `available_slots` 与实际预约数的任务 | 异常后数据漂移 |
| 8 | **外键级联** | `doctors.dept_id ON DELETE CASCADE`、`patients.user_id ON DELETE CASCADE` | 删除科室/用户会连带删除医生/患者，高风险操作 |

---

## 6. Agent 调用数据的安全边界（建议）

1. Agent **只读** `schedules`/`departments`/`doctors`/`appointment_types` 用于展示；写操作只走 `AppointmentService` 的公开方法。
2. Agent **不得**直接执行 SQL，不得访问 `users.password`、`medical_records`、`user_verifications.id_number/doc_url`、`notifications.email` 等敏感字段。
3. 展示号源用 `availableSlots > 0 && status == open` 双条件，与 `PatientAppointmentController.getAvailableSchedules()` 保持一致。
4. 创建预约前 **重新查询** `ScheduleDetailVO`（`GET /api/patient/schedules/{scheduleId}`）做二次校验，因为号源可能被抢。

---

**下一篇**：`04-core-business-flows.md` — 认证/预约/退号/AI 问诊/在线问诊的完整调用链。


</details>
