# 09 · 技术风险、待验证问题与人工确认清单

患者主动预约已在事务中锁定患者和排班，仍需测试环境 MySQL 进行末号竞争与多患者并发回归。Agent 预约及患者操作的确认码使用单实例内存，重启或跨实例时需重新查询。运营数据分析和周报已增加合成数据/模拟接口验证记录；真实 DeepSeek 端到端联调待完成。运营周报按源表当前状态生成日汇总，历史源记录变化后需要重新回补对应日期。

> 当前维护版：2026-12-12；范围为当前工作区。源码是事实依据；历史行号可能已变化。

## 当前风险跟踪

| 问题 | 当前状态 | 剩余工作 |
| --- | --- | --- |
| UUID+Redis 认证 | 已迁移 JWT | 短期 Token 无撤销；手写 JWT 仍需加强验证测试 |
| 全 API permitAll | 已替换为基础角色链 | 公开路径没有方法限制，部分写路径仍可能匿名；需收紧 |
| 固定测试 Token | 不再注入且不再接受 UUID | 历史 Redis 键本轮未清理 |
| 关键预约 patientId 越权 | 已改为服务端推导 | 验证其他入口和 Service 归属检查；不代表全部 IDOR 已修复 |
| WebSocket 身份伪造 | 默认停用入口 | 遗留实现未修复；不可直接恢复 |
| 医生病历/患者资源授权 | 仅基础角色规则 | 逐接口归属与医患关系验证 |
| 号源并发超卖 | 本轮未修复 | 写工具开放前验证事务/条件扣减 |
| 敏感配置/证书私钥入库 | 本轮未做历史治理 | 外置与轮换由独立任务处理，文档不得抄录敏感值 |
| 原 AI 幻觉/日志隐私 | 本轮未改造 | 后续工具结果约束与最小化日志 |
| Agent HTTPS PKIX | 本地专用 truststore 已联调成功 | 更换后端证书/机器需重新配置；JVM级 truststore可能影响其他HTTPS服务 |
| Agent 患者业务能力 | 本地代码已扩展为患者查询、历史与确认操作流程 | 当前未提交变更未重新验证；需回归患者隔离、确认码重放、状态变化，并用真实医院数据联调 |
| 运营分析与周报 | 实时分析包含质量检查和指标计算；周报包含定时及手动回补日级 ETL | 合成 MySQL 和模拟 HTTP 已覆盖主要口径；仍需在目标环境确认调度、权限、DeepSeek 与源数据质量 |

其他部署、业务状态、找回密码和数据问题沿用历史待验证项；没有本轮证据不能标记解决。下一步建议优先收紧医院公开路径的 HTTP 方法，再扩大 Agent 对外能力。

<details>
<summary>迁移前审计原文（历史依据，不代表当前实现）</summary>

# 09 · 技术风险、待验证问题与人工确认清单

> 状态说明：🔴 高 ｜ 🟡 中 ｜ 🔵 低；"待验证"= 当前代码库无法确认，需实际运行/询问团队。

---

## 1. 技术风险清单

### 1.1 并发与数据一致性

| # | 风险 | 级别 | 证据 | 影响 | 建议 |
|---|---|---|---|---|---|
| 1 | **号源超卖** | 🔴 | 全库无 `@Version`/`FOR UPDATE`/分布式锁；`AppointmentServiceImpl:114,125,228` 读-改-写 | 并发挂号可把 `available_slots` 扣成负数，一号多卖 | 改为 `UPDATE schedules SET available_slots=available_slots-1 WHERE schedule_id=? AND available_slots>0`，检查影响行数 |
| 2 | **号源与订单数无对账** | 🟡 | 有多个定时任务但无号源对账；状态双写 | 异常后数据漂移 | 加日终对账任务 |
| 3 | **支付超时任务状态语义不完整** | 🟡 | `task/AppointmentScheduledTask.handleExpiredAppointments()` 每分钟扫描并释放号源，但只置 `appointment_status=cancelled`，**未置 `payment_status=expired`** | 统计/对账口径不一致 | 补充置 `payment_status=expired` |
| 4 | **`status='full'` 不自动更新** | 🔵 | `ScheduleServiceImpl` 无 `setStatus("full")` | 展示层依赖 `availableSlots` 而非 status | 统一口径 |
| 5 | **候补转正与取消竞态** | 🟡 | `cancelAppointment` afterCommit 触发 `processWaitlistConversion`，与新建预约并发 | 候补占用刚释放的号 | 事务/锁统一 |

### 1.2 认证与授权

| # | 风险 | 级别 | 证据 | 影响 |
|---|---|---|---|---|
| 6 | **后端全放行** | 🔴 | `SecurityConfig.java:23-36` 全部 permitAll | 管理端、审计、统计接口匿名可访问 |
| 7 | **测试 token 后门** | 🔴 | `RedisInitializer.java:22-27` 每次启动注入固定 token | 生产可被用于越权 |
| 8 | **WebSocket 身份伪造** | 🔴 | `ChatWebSocketHandler.java:72-91` 仅 URL 参数 | 冒充医生/患者 |
| 9 | **裸 patientId 接口 IDOR** | 🔴 | `PatientAppointmentController` 的 `detail`/`update`/`list/{patientId}/date`/`can-update`/`update-notes` | 可查改他人预约 |
| 10 | **token 非 JWT 且无签名** | 🟡 | `LoginController:117`、`TokenUtil` | 依赖 Redis 可用性；无法本地验签 |
| 11 | **敏感凭据明文入库** | 🔴 | `application-deepseek.properties`、`application-local.properties`、`docker-compose*.yml`、`.env.example` | 密钥泄露、资损 |
| 12 | **审计日志泄露** | 🟡 | `/api/logs` 匿名可读 | 操作轨迹/IP 泄露 |

### 1.3 AI 与 Agent

| # | 风险 | 级别 | 证据 | 影响 |
|---|---|---|---|---|
| 13 | **LLM 虚构科室** | 🔴 | AI prompt 硬编码科室；输出无校验 | 导诊错误 |
| 14 | **无 Function Calling/RAG** | 🟡 | `AIConsultationServiceImpl` 仅文本 | 当前无真实业务能力，Agent 需重建 |
| 15 | **无超时/重试** | 🟡 | `new RestTemplate()` 默认 | 请求挂起 |
| 16 | **Prompt Injection** | 🟡 | 症状文本直入 prompt | 可被诱导越权/乱答 |
| 17 | **AI 问答含隐私入日志** | 🟡 | `AIConsultationController:57-73` 写 `logs.message` | 健康数据泄露 |
| 18 | **医疗免责声明缺失** | 🟡 | prompt 无"非诊断"约束 | 合规风险 |

### 1.4 部署与工程

| # | 风险 | 级别 | 证据 | 影响 |
|---|---|---|---|---|
| 19 | **prod 镜像构建必然失败** | 🔴 | `backend/.dockerignore` 排除 `target`，但 `Dockerfile.prod:5` `COPY target/*.jar` | 生产 compose 无法构建后端镜像 |
| 20 | **HTTPS/HTTP 配置冲突** | 🟡 | `application.properties` 8443+SSL；`application-docker.properties` 8080；`HttpsRedirectConfig` 强制 8080→8443；nginx 代理 `backend:8080` | 容器间可能协议不匹配 |
| 21 | **DeepSeek 配置靠 @PropertySource 显式加载** | 🔵 | `BackendApplication.java:8` 有 `@PropertySource("classpath:application-deepseek.properties")`，故各环境均能读到 key；**但 key 明文入库**（已列入风险 #11） | 配置可用，但密钥泄露风险高 |
| 22 | **测试配置缺失** | 🔵 | `@ActiveProfiles("test")` 但无 `application-test.properties` | 测试不稳定 |
| 23 | **无 CI/CD** | 🟡 | 未找到 GitHub Actions/Jenkinsfile | 无自动构建验证 |
| 24 | **DDL 幂等性** | 🔵 | `hospital.sql:464-471` 直接 `DROP INDEX` | 首次初始化可能报错 |
| 25 | **未应用补丁** | 🟡 | 根目录 `add-aes-secure-storage.patch` | 用途不明，可能涉及安全存储 |

---

## 2. 待验证问题（代码库无法确认）

| # | 问题 | 为何需要确认 | 建议验证方式 |
|---|---|---|---|
| 1 | 生产实际对外端口是 8080 还是 8443？ | HTTPS 重定向与 Docker 暴露 8080 矛盾 | 询问团队 / 查看实际部署环境 |
| 2 | `docker-compose.yml` 是否真正跑通过？ | 无构建/运行日志 | 在隔离环境尝试（本次不执行） |
| 3 | 是否有云服务器/域名部署？ | 代码无域名/IP 记录 | 询问团队 |
| 4 | 生产环境的 DeepSeek key 是否改用外部注入？ | 已确认 `@PropertySource` 从 classpath 加载明文文件（非 profile 问题），但明文入库有泄露风险 | 询问团队密钥管理方案 |
| 5 | `users.booking_status` 默认值 `disabled`，注册流程是否置 enabled？ | 影响新用户能否挂号 | 读 `UserServiceImpl.registerPatient()` 全逻辑 |
| 6 | 支付成功后 `appointment_status` 是否确实变 `booked`？ | `payAppointment()` 未显式 set | 读 `PaymentServiceImpl.markPaymentSuccess()` |
| 7 | `/api/doctor/medical-record/**`、`/api/waitlist/create`、`/api/chat/**` 是否真做 token 校验？ | 02 文档标为"待验证" | 逐方法阅读 |
| 7a | 定时任务 cron 与注释不符：`ScheduleCreateTask.createSchedule()` 注释写"每周五8点"，实际 `@Scheduled(cron="0 * * * * ?")` 每分钟 | 影响性能与排班生成时机 | 询问团队是否有意为之 |
| 8 | 前端 `jwt-decode` 是否有实际使用？ | token 是 UUID | 全局搜索前端 |
| 9 | 3D 导航坐标是否与 DB `departments`/`consultation_rooms` 的 building/floor/room 一致？ | 影响导诊—导航一致性 | 比对组件常量与 DB 数据 |
| 10 | `hospital_data.sql` 中是否含真实患者数据？ | 隐私合规 | 抽样检查（本次不导出） |
| 11 | `add-aes-secure-storage.patch` 用途？ | 可能涉及安全加固 | 读补丁头部 |
| 12 | Git `https`/`backup_https` 分支与 main 的差异？ | 判断 HTTPS 是否被回退 | `git diff main..https --stat` |
| 13 | `WebMvcConfig` 与 `SecurityConfig` 双 CORS 是否冲突？ | 可能导致预检失败 | 实际请求测试 |
| 14 | AI 问诊的 DeepSeek 账户是否有额度/限流？ | 成本与可用性 | 询问团队 |

---

## 3. 需要人工确认的决策事项

| # | 决策 | 为什么需要人决定 |
|---|---|---|
| 1 | Agent 采用方案 A（模块）还是方案 B（独立服务）？ | 本报告推荐 B，但涉及团队代码所有权与部署资源 |
| 2 | 是否允许修改原系统以补并发锁/鉴权/禁用测试 token？ | 直接决定 Agent 能否安全承接写操作 |
| 3 | 是否轮换已泄露的 DeepSeek/Gemini/邮箱凭据并清理 Git 历史？ | 需要凭据所有者操作 |
| 4 | Agent 是否接管支付？ | 资金与合规问题 |
| 5 | Agent 是否开放取消预约 Tool？ | 退号后不可再约同排班，业务影响大 |
| 6 | 是否把硬编码科室 prompt 迁移到 RAG？ | 需要知识库维护机制 |
| 7 | 部署目标：本地 Docker / 云服务器 / 学校内网？ | 决定 Agent 如何接入网络 |
| 8 | `add-aes-secure-storage.patch` 是否应用？ | 涉及安全存储方案 |

---

## 4. 风险优先级路线图

```mermaid
graph LR
    P0["P0 必须解决<br/>#1 超卖锁<br/>#6 后端鉴权<br/>#7 测试token<br/>#11 密钥泄露<br/>#19 prod构建失败"]
    P1["P1 Agent 上线前<br/>#8 WS身份<br/>#9 IDOR<br/>#13 幻觉校验<br/>#15 超时重试<br/>#21 profile注入"]
    P2["P2 持续优化<br/>#2 对账<br/>#3 超时释放<br/>#12 审计保护<br/>#16 注入防护"]
    P0 --> P1 --> P2
```

---

## 5. 本次分析的边界声明

- 本次为**只读代码审计**，未修改、删除、格式化任何原项目业务代码。
- 未执行任何部署命令、未启动/停止容器、未连接数据库。
- 所有"已实现"结论来自源码方法体，不Based on 类名/注释猜测。
- 所有敏感值（密钥、口令、邮箱、患者数据）均未在文档中记录。
- 状态为"待验证"的事项**未被推断为已完成**。

---

**下一篇**：`10-deployment-and-docker.md` — 部署架构、Docker 关系、最后一次部署尝试还原与可复现性评估。


</details>
