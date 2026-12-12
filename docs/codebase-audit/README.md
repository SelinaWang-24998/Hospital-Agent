# 原医院系统资产索引

本目录以原 codebase-audit 为基础维护 backend/frontend 当前状态。2026-12-08 已定向复核 JWT、权限、患者预约、聊天停用和相关前端；未重新做全库审计。每篇先列当前修订，历史原文折叠保留，历史认证列不得当作现行接口契约。

- [00-project-overview.md](00-project-overview.md)
- [01-business-modules.md](01-business-modules.md)
- [02-api-inventory.md](02-api-inventory.md)
- [03-database-design.md](03-database-design.md)
- [04-core-business-flows.md](04-core-business-flows.md)
- [05-security-and-auth.md](05-security-and-auth.md)
- [06-ai-capabilities.md](06-ai-capabilities.md)
- [07-agent-integration-plan.md](07-agent-integration-plan.md)
- [08-reusable-assets.md](08-reusable-assets.md)
- [09-risks-and-open-questions.md](09-risks-and-open-questions.md)
- [10-deployment-and-docker.md](10-deployment-and-docker.md)

新增 Agent 独立记录在 [../agent/README.md](../agent/README.md)。仓库根 codebase-audit 保留为来源快照，后续只维护 docs 下版本。

<details>
<summary>迁移前审计原文（历史依据，不代表当前实现）</summary>

# 圣心医院智慧医疗平台 · 代码库资产盘点文档

> 本目录是对 `sxyy` 工作区的**只读代码审计**产出，目的是为后续开发独立的 **Hospital AI Agent** 提供可复用资产地图。
> 审计未修改任何原项目业务代码，未执行部署命令，未连接数据库，未记录任何真实密钥/口令/患者隐私数据。

---

## 一句话总结

圣心医院平台是 **Vue 3 + Spring Boot 3.5.6 单体应用**（MySQL + Redis + WebSocket + DeepSeek），业务链路完整（科室→医生→排班→预约→退号→候补→支付→在线问诊），但 Spring Security 全放行、token 非 JWT、号源无并发锁、AI 模块是普通 LLM 调用而非 Agent、Docker 生产配置存在构建阻断。开发预约 Agent 应做**独立服务 + HTTP 复用现有 API + 透传用户 token**。

---

## 文档索引与阅读顺序

| 顺序 | 文档 | 内容 | 适合谁读 |
|---|---|---|---|
| 1 | [00-project-overview.md](00-project-overview.md) | 技术栈、目录结构、后端分层、模块关系、启动方式、测试覆盖 | 全体 |
| 2 | [01-business-modules.md](01-business-modules.md) | 17 个业务模块的功能/代码位置/调用关系/完成状态 | 架构、后端 |
| 3 | [02-api-inventory.md](02-api-inventory.md) | 28 个 Controller 的完整 API 清单，8 类重点接口判定 | Agent 开发、后端 |
| 4 | [03-database-design.md](03-database-design.md) | 26 张表、ER 图、预约/排班模型、状态语义、一致性问题 | 后端、DBA |
| 5 | [04-core-business-flows.md](04-core-business-flows.md) | 认证/预约/退号/AI 问诊/在线问诊的时序图与逐项分析 | 全体 |
| 6 | [05-security-and-auth.md](05-security-and-auth.md) | Redis Token（非 JWT）、权限模型、越权/IDOR 风险、Agent 身份传递方案 | 安全、架构 |
| 7 | [06-ai-capabilities.md](06-ai-capabilities.md) | 现有 DeepSeek 接入、Prompt、上下文、Agent 能力判定 | AI 开发 |
| 8 | [07-agent-integration-plan.md](07-agent-integration-plan.md) | **核心**：能力三分、6 大 Tool 设计、架构对比、流程设计、风险 | Agent 开发、架构 |
| 9 | [08-reusable-assets.md](08-reusable-assets.md) | 可直接复用/需扩展/需新增的代码资产清单，最小复用集 | Agent 开发 |
| 10 | [09-risks-and-open-questions.md](09-risks-and-open-questions.md) | 技术风险、待验证问题、需人工确认事项 | 全体、决策者 |
| 11 | [10-deployment-and-docker.md](10-deployment-and-docker.md) | Docker 架构、容器关系、最后一次部署尝试还原、可复现性评估 | 运维、架构 |

**建议阅读路径**：先看 `00` 建立全局认知 → `04` 理解真实流程 → `07` 看 Agent 方案 → `08`/`02`/`03` 查具体资产 → `05`/`09`/`10` 评估风险。

---

## 关键结论速览

### 1. 最有价值的 10 项可复用资产

1. `AppointmentServiceImpl.createAppointmentByPatient()` — 12 项校验 + 事务 + 号源扣减的完整挂号内核
2. `dto/ScheduleDetailVO` — 一次返回展示号源所需全部字段
3. `GET /api/patient/schedules/available` → `ScheduleService.getAllSchedules(...,"open")` — 已过滤的可约号源
4. `DepartmentServiceImpl.getAllDepartmentTree()` → `GET /api/departments/all` — 含楼宇/楼层的科室树
5. `DoctorServiceImpl.getDoctorVOByDeptId()` → `GET /api/doctor/dept/{deptId}` — 按科室查医生
6. `PatientAppointmentController.getAppointmentsByPatient()` → 本人预约列表（token 隔离）
7. `AppointmentServiceImpl.cancelAppointment()` — 退号 + 退款 + 号源释放 + 候补转正
8. `util/TokenUtil` — Token 提取与 Redis 解析的语义
9. `AuditLogService.recordLog()` — 审计留痕
10. `frontend/src/views/AIConsultation.vue` — 可改造的对话 UI

### 2. 开发预约 Agent 最少复用

- 4 个查询/写接口：`/api/departments/all`、`/api/doctor/dept/{id}`、`/api/patient/schedules/available`、`/api/patient/appointment/create`
- 加 1 个身份接口：`/api/patient/appointment/list`（验证 token + 查本人预约）
- 加 1 套身份语义：透传用户 token（不传 `patientId`，让后端回填）
- **取消预约 Tool 可延后**。

### 3. 必须新增（原项目没有）

- LLM Agent 编排（意图识别、槽位填充、追问、工具选择、确认门禁）
- Function Calling 工具注册与执行器（6 个 Tool 的 JSON Schema）
- 服务端会话/上下文持久化（原 AI 无服务端记忆）
- 幂等键 + 一次性确认令牌（防重复挂号、强制用户确认）
- 带超时/重试/流式/限流的安全 LLM Client
- Agent 专属数据表（`agent_session`/`agent_message`/`agent_confirm`/`agent_idempotency`，建在 Agent 自己库）

### 4. 当前最大的 5 项技术风险

1. **号源超卖**：无数据库级并发锁，`available_slots` 读-改-写（🔴）
2. **后端全放行 + 测试 token 后门**：Spring Security permitAll、`RedisInitializer` 注入固定 token（🔴）
3. **敏感凭据明文入库**：DeepSeek/Gemini/邮箱/DB 口令进入源码与 Git 历史（🔴）
4. **AI 非 Agent 且会虚构**：硬编码科室 prompt、无工具/无 RAG、输出无校验（🔴）
5. **生产 Docker 构建阻断**：`.dockerignore` 排除 `target` 而 `Dockerfile.prod` 依赖它；HTTPS/8080 口径冲突（🔴）

### 5. 推荐的第一阶段开发任务（P0）

1. 冻结 6 个 Tool 的 JSON Schema（基于 `02`/`07`）
2. 用患者 token 在测试环境调通「查号源 → 建预约」主链路，验证 token 透传
3. 团队决策并实施最小后端加固：号源条件更新、生产禁用测试 token、强制鉴权
4. 搭建独立 Agent 骨架（Spring Boot + LLM Client + ToolExecutor）
5. 实现查询→展示→确认→二次查号→创建的最小闭环 + 会话存储

---

## 状态标记约定（全文通用）

| 标记 | 含义 |
|---|---|
| ✅ 已实现且代码可确认 | 有完整方法体与调用链 |
| ◐ 部分实现 | 核心可用但有明显缺口（如支付为模拟、AI 无工具） |
| 🟡 仅接口/骨架 | 只有定义无实现 |
| 📄 仅文档提及 | 文档中描述但代码未找到 |
| ❌ 未找到 | 全库检索无果 |
| ❓ 待验证 | 代码库无法确认，需运行或询问团队 |

---

## 审计边界

- **只读**：未修改、删除、格式化任何原项目代码。
- **不执行**：未启动/停止容器、未执行部署脚本、未连接数据库。
- **有依据**：关键结论均给出相对路径 + 类名/方法名；不确定项标记"待验证"，不猜测。
- **脱敏**：配置文件只记录配置项名称与用途；不记录密钥、口令、邮箱账号、患者数据。
- **多模块**：前端（Vue SPA）、后端（Spring Boot 单体）、数据库、缓存、第三方服务已分别分析并说明关系（见 `00`）。

> 提示：本目录之外的原项目文件均未改动。若需将本目录纳入版本管理，请自行决定；其中所有内容均为审计结论，不含任何原业务代码副本。


</details>
