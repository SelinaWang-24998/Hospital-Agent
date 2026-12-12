# 06 · 现有 AI 能力盘点与 Agent 判定

> 当前维护版：2026-12-08；范围为当前工作区（包含尚未提交的只读工具代码）。源码是事实依据；历史行号可能已变化。

## 当前 AI 能力边界

原 backend 的 AIConsultation 仍是 DeepSeek 文本对话，HTTP 路径现要求登录；前端 /consultation 尚未改造成业务 Agent。

新增 agent-service 已有四个确定性只读工具与真实医院 HTTP 适配。尚未实现 LLM 调用、Function Calling、Tool Schema、会话记忆、确认门禁或写工具，因此不能将当前骨架描述为完整自主 Agent。新增资产单独见 [Agent 模块](../agent/README.md)。

<details>
<summary>迁移前审计原文（历史依据，不代表当前实现）</summary>

# 06 · 现有 AI 能力盘点与 Agent 判定

---

## 1. AI 能力总表

| 能力 | 状态 | 代码依据 |
|---|---|---|
| DeepSeek Chat Completions 接入 | ✅ 已实现 | `service/impl/AIConsultationServiceImpl.java` |
| 医疗导诊 System Prompt | ✅ 已实现（硬编码） | `AIConsultationServiceImpl.java:42-85` |
| 多轮对话（前端 history） | ✅ 已实现（无状态） | `AIConsultationServiceImpl.java:93-103`、`AIConsultation.vue:158-161` |
| 结构化输出（report + department） | ✅ 部分实现（字符串解析 ```json） | `AIConsultationServiceImpl.java:128-143` |
| 前端报告卡片 + 跳科室 | ✅ 已实现 | `AIConsultation.vue:35-49`、`:207-209` |
| AI 问答审计 | ✅ 已实现 | `AIConsultationController.java:57-73` |
| Function Calling / Tool Use | ❌ 未找到 | 请求体仅 `model`/`stream`/`messages`（`:37-40`） |
| RAG / 知识库检索 | ❌ 未找到 | 无向量库依赖、无 embedding、无文档检索 |
| 服务端对话持久化 | ❌ 未找到 | 无 chat_ai 相关表；仅 `logs` 审计 |
| 上下文管理/压缩 | ❌ 未找到 | history 全量透传，无 token 计数 |
| 超时/重试/熔断 | ❌ 未找到 | `new RestTemplate()` 默认配置，`catch(Exception)` 吞异常 |
| 流式输出 | ❌ 明确关闭 | `requestBody.put("stream", false)`（`:39`） |
| 其他 LLM（Gemini） | ◐ 仅配置残留 | `application-local.properties` 有 `gemini.api.key/url`，**代码中未找到使用** |

---

## 2. 现有 LLM 调用链全景

```mermaid
graph TD
    FE["AIConsultation.vue<br/>sendMessage()"] -->|"POST /api/consultation/chat<br/>{message, history[]}"| CTL["AIConsultationController.chat()"]
    CTL -->|"chat(request)"| SVC["AIConsultationServiceImpl.chat()"]
    SVC -->|"构造 messages[]"| PROMPT["systemPrompt（硬编码）<br/>科室/楼层/专家目录<br/>要求输出 ```json{report,department}"]
    SVC -->|"RestTemplate.postForEntity"| DS["DeepSeek<br/>https://api.deepseek.com/chat/completions<br/>model=deepseek-chat"]
    DS -->|"choices[0].message.content"| PARSE["解析 ```json 块<br/>setReport / setRecommendedDepartment"]
    PARSE --> RESP["ConsultationResponse<br/>{reply, report, recommendedDepartment}"]
    RESP --> CTL
    CTL -->|"auditLogService.recordLog"| LOG[("logs 表<br/>resource_type=ai_consultation")]
    CTL --> FE
    FE -->|"立即挂号 → /department?recommend=科室名"| DEPT["Department.vue<br/>（人工继续操作，未自动挂号）"]
```

---

## 3. Prompt 内容与数据结构

### 3.1 System Prompt 结构（`AIConsultationServiceImpl.java:42-85`）

```
你是圣心医院预约挂号系统的智能导诊助手。你的目标是收集患者的症状信息并提供初步分析。
如果信息不足，请继续追问。如果你有足够的信息，请提供一份总结报告并推荐一个合适的科室。
当你准备好给出报告时，请在最后以 JSON 格式输出，格式如下：
```json
{"report": "...", "department": "..."}
```
请始终使用中文回答。

以下是本院详细的科室、地点及专家信息，请根据这些信息进行精准导诊：
【内科】(圣心楼) - 老年病科 / 风湿免疫科 / 高血压科 / 呼吸内科 / 内分泌科 / 神经内科（含诊室号与专家擅长）
【外科】(圣心楼) - 骨科 / 功能神经外科 / 心脏外科 / 神经外科 / 烧伤整形科 / 普胸外科
【儿科】(圣心楼) - 小儿内科 / 小儿外科
【妇产科】(圣心楼) - 妇科
【医技】(圣心楼) - 核医学科
否则，请正常对话。
```

**关键观察**：
- prompt 中的科室名、诊室号、专家名单是**编译期硬编码字符串**，与数据库 `departments`/`doctors` 表**没有联动**。
- prompt 长度很大（约 40 行中文），每次请求都全量发送，token 成本与延迟较高。
- 推荐科室以**中文名称**返回（如"呼吸内科"），前端用它做路由 query；若名称与数据库 `dept_name` 不完全一致，无法定位。

### 3.2 请求/响应 DTO

- `dto/ConsultationRequest.java`：`message`（当前问题）、`history[]`（`role`: user/model；`content`）。
- `dto/ConsultationResponse.java`：`reply`、`report`、`recommendedDepartment`。
- 角色映射：前端的 `model` 在发给 DeepSeek 时转换为 `assistant`（`:99`）。

---

## 4. "普通 LLM 调用" vs "Agent" —— 明确判定

| Agent 核心特征 | 现有 AI 模块 | 结论 |
|---|---|---|
| 目标规划 / 任务分解 | 无；仅按 prompt 问答 | ❌ |
| 工具调用（Function Calling） | 无 tools 参数；不调用任何业务 API | ❌ |
| 环境感知 / 读取真实业务数据 | 只读硬编码 prompt；不查数据库 | ❌ |
| 动作执行（写操作） | 无；推荐科室后由用户手动挂号 | ❌ |
| 反馈循环 / 自我修正 | 无；单次 HTTP 请求-响应 | ❌ |
| 记忆 / 状态 | 仅前端内存 history；无服务端持久化 | ❌ |
| 多步推理链 | 由 LLM 内部完成，系统无编排 | ❌ |

> **判定：`AIConsultationServiceImpl` 是一个普通的 LLM 包装 Service（RAG-less、Tool-less、Stateless），不具备 Agent 能力。**
> 它甚至不是"智能体"，因为它不能查询医院的真实排班、不能创建预约、不能访问任何工具。
> 后续 Hospital AI Agent 应视为**全新开发**，现有 AI 模块仅可作为"导诊 prompt 文本"和"前端对话 UI"的参考资产，而非可复用的 Agent 框架。

---

## 5. 现有 AI 模块的可复用点（诚实评估）

| 资产 | 可复用性 | 说明 |
|---|---|---|
| `AIConsultationServiceImpl` 的 prompt 文本 | ◐ 可参考 | 科室/专家目录可作为 RAG 知识库的初始素材，但需与 DB 对齐 |
| `ConsultationRequest/Response` DTO | ◐ 可扩展 | `history` 结构可沿用到 Agent 对话接口 |
| `AIConsultationController.chat()` 审计模式 | ✅ 可复用 | `AuditLogService.recordLog()` 的调用方式可复用 |
| 前端 `AIConsultation.vue` 对话 UI | ✅ 可复用 | 聊天窗口、报告卡片、`marked` 渲染可直接改造为 Agent UI |
| `goToRegistration()` 跳转逻辑 | ◐ 需替换 | 应改为 Agent 的"查询号源 → 展示 → 确认"流程 |
| DeepSeek 调用代码 | ❌ 不建议直接复用 | 无超时、无重试、硬编码 key；Agent 应新建带重试/超时/流式/工具调用的 LLM Client |

---

## 6. 现有 AI 模块的风险与限制

| # | 风险 | 证据 | 影响 |
|---|---|---|---|
| 1 | **模型可能虚构科室/专家** | 推荐来自 LLM 自由文本；无校验是否在 `departments` 表存在 | 用户被导向错误科室 |
| 2 | **Prompt 与 DB 不同步** | 硬编码科室目录；DB 中科室可增删改（`DepartmentController`） | 推荐过时信息 |
| 3 | **API Key 泄露** | `application-deepseek.properties` 明文入库并进入 Git 历史 | 资损/滥用 |
| 4 | **无超时/无重试** | `new RestTemplate()` 默认；`catch(Exception)` 返回英文错误 | 请求挂起、体验差 |
| 5 | **无输入安全** | 症状文本直接进 prompt；无 prompt injection 防护 | 可被诱导输出越权内容 |
| 6 | **医疗合规** | 无免责声明、无"非诊断"提示校验 | 医疗风险 |
| 7 | **审计含隐私** | 问/答内容（最多 500 字）写入 `logs.message` | 敏感健康数据入日志 |
| 8 | **无鉴权和限流** | token 可选；无频率限制 | 滥用/成本失控 |

---

## 7. 从现有 AI 模块到 Agent 的能力差距（Gap 分析）

```mermaid
graph LR
    subgraph 现有
        E1["单轮 LLM 问答"]
        E2["硬编码科室 prompt"]
        E3["前端内存 history"]
        E4["返回科室名 → 手动挂号"]
    end
    subgraph 需要新增 (Agent)
        N1["意图识别 + 槽位填充"]
        N2["Function Calling 工具注册"]
        N3["真实 DB 查询（科室/医生/号源）"]
        N4["多步编排 + 用户确认门禁"]
        N5["服务端会话 + 上下文管理"]
        N6["号源二次校验 + 幂等"]
        N7["重试/超时/流式/防护"]
    end
    E1 --> N1
    E2 --> N3
    E3 --> N5
    E4 --> N4
```

**结论**：Hospital AI Agent 需要**从零构建** Agent 编排层，但**完全复用**原系统的业务 Service/API 作为工具后端。详见 `07-agent-integration-plan.md`。

---

**下一篇**：`07-agent-integration-plan.md` — Agent 集成架构、6 大 Tool 设计、流程与风险。


</details>
