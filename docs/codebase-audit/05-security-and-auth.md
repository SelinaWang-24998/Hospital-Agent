# 05 · 认证与安全资产盘点

Agent 预约确认码绑定当前 Bearer 凭证的摘要，一次性领取后由医院创建接口验证患者身份。支付复用原患者支付流程。

患者确认取消预约、修改备注、提交或取消候补及处理院方改期时，Agent 绑定当前凭证和医院返回的具体记录，提交前重新查询并比较状态快照。候补创建在医院后端覆盖请求 patientId，预约费用详情与重算校验当前患者的预约归属。问答历史通过医院 JWT 身份取 userId，查询和写入均以此隔离；真实数据库隔离验收待进行。

> 当前维护版：2026-12-12；源码是事实依据；历史行号可能已变化。

## 当前认证实现

已核对 LoginController、TokenUtil、SecurityConfig、RedisInitializer、JwtTokenService、JwtAuthenticationFilter、患者预约 Controller 及前端 main.js。

- 登录使用现有密码/验证码流程，签发 HS256 JWT；sub=userId，role 来自数据库，并含 iss、iat、exp、jti。默认有效期2小时，JWT_SECRET 配置占位符，不在本文记录密钥。
- JWT 由 JDK HMAC 与 Jackson 实现，没有引入 jjwt；校验签名、issuer、exp 和角色。没有 Refresh Token、撤销列表或即时强制下线。
- Filter 从 Authorization Bearer 读取 JWT，构造 ROLE_ADMIN/DOCTOR/PATIENT 并放入 SecurityContext；会话为 STATELESS。
- TokenUtil 保留为旧 Controller 适配器，再次验 JWT；不查询 Redis。不能声称所有业务已从 SecurityContext 直接取身份。
- RedisInitializer 不再是启动组件，不注入固定 Token；未清除历史 Redis 键。
- 前端全局 Axios 自动带 token，401 清理部分登录字段并提示/跳转；当前请求拦截器没有排除登录、验证码或外部 URL，仍需完善凭证发送范围和过期状态恢复。

## 已实施授权与边界

院务周报和回补使用已有管理员角色规则。周报 Agent 先读取医院授权接口，再把问题及经聚合的科室指标交给模型。

运营数据分析使用相同的管理员角色规则。医院后端检查原始记录，向 Agent 返回字段元数据、质量计数和科室汇总。模型根据分析问题与科室目录选择预定义工具。

数据分析和周报的医院端接口均位于 `/api/admin/**`，由当前 SecurityConfig 要求 `ADMIN`；Agent 使用管理员当前凭证调用医院接口，Agent 本身不持有管理员 Token。接口路径与处理方式见[02接口清单](02-api-inventory.md)。

精确路径规则见 [02接口清单](02-api-inventory.md)。管理员/统计/日志、医生工作台、患者接口有基础角色门禁。患者预约创建、修改及关键查询以 JWT 对应用户查询 patientId，客户端参数被覆盖或忽略。

**尚未全面加固：** 公共路径规则没有 HTTP 方法约束，/api/doctor/{id}、/api/departments/{id} 可覆盖同路径写操作；默认 authenticated 仅要求登录；医生资源归属、其他患者接口需进一步验证。传 appointmentId 查询改约号源时由 Controller 校验预约归属。

## 消息功能状态

ChatController 与 ChatWebSocketHandler 使用 legacy-chat Profile，默认不注册。WebSocketConfig 不注册 /ws/chat，前端聊天路由/导航移除。遗留身份伪造设计只是停用，并未修复；不可直接启用遗留 Profile 当作安全恢复。

## 新增服务的身份边界

Agent 问答通过医院患者接口写入 MySQL。读写接口由医院校验 JWT 并使用当前账号 ID，历史响应禁用缓存。

Agent 不持有医院签名密钥或管理员 Token；只读工具透传调用者 Header，由医院校验凭证。Agent 自身没有 JWT 验签过滤器；公开工具允许匿名，私人工具仅做 Bearer 形式预检查再调用受保护医院 API。证书信任不等于 JWT 授权。详见 [Agent 接口](../agent/02-api-and-tools.md)。

<details>
<summary>迁移前审计原文（历史依据，不代表当前实现）</summary>

# 05 · 认证与安全资产盘点

> **最重要的结论先行**：本项目**没有 JWT**。所谓 token 是 `UUID.randomUUID()` 写入 Redis 的随机串。Spring Security 虽在依赖中，但配置为**全部放行**。这意味着 Agent 集成时必须显式设计身份传递与校验链路，现有后端**不会**替 Agent 拦截越权请求。

---

## 1. JWT 的生成、解析与验证 —— 实际是 Redis Token

| 项 | 用户预期（JWT） | 实际情况（代码证据） |
|---|---|---|
| 生成 | JWT 签名 | `LoginController.java:117`：`String token = UUID.randomUUID().toString();` |
| 存储 | 无状态 | `LoginController.java:121-124`：`auth:token:{token}=userId`（TTL 7 天）、`auth:user-token:{userId}=token` |
| 解析 | 解析 claims | `TokenUtil.java:35-48`：`stringRedisTemplate.opsForValue().get("auth:token:" + token)` |
| 验证 | 验签+过期 | ❌ 无验签；过期靠 Redis TTL；**无 JWT 依赖**（`pom.xml` 无 jjwt/spring-security-oauth2-jose） |
| 前端 | 携带 JWT | `jwt-decode` 在 `package.json` 中，但 token 是 UUID，**解码无意义**（待验证是否有遗留代码调用） |

**结论**：如果 Agent 团队计划用 JWT，需要新增；若沿用现状，必须复用 `TokenUtil` 与 Redis 中的 token。

---

## 2. Spring Security 与拦截器配置

### 2.1 `config/SecurityConfig.java`（实际配置）

```java
http.cors(withDefaults())
    .csrf(AbstractHttpConfigurer::disable)
    .authorizeHttpRequests(auth -> auth
        .requestMatchers("/api/auth/**", "/api/captcha/**", "/public/**", "/error").permitAll()
        .requestMatchers("/api/**").permitAll()     // ← 全部 API 放行
        .anyRequest().permitAll())                   // ← 其他也放行
    .formLogin(AbstractHttpConfigurer::disable)
    .httpBasic(AbstractHttpConfigurer::disable);
```

- **没有任何 URL 需要登录**，`SecurityFilterChain` 形同虚设。
- CORS 用 `allowedOriginPatterns` 放行 `https://localhost:*`、`http://localhost:*`、`https://10.*.*.*:*`、`https://192.168.*.*:*`、`https://172.16.*.*:*` 等（`SecurityConfig.java:49-68`）；`config/WebMvcConfig.java` 另有一套 CORS 配置（重复）。
- `AIConsultationController` 额外标注 `@CrossOrigin(originPatterns="*")`（任意来源）。
- `WebSocketConfig.registerWebSocketHandlers()` 使用 `setAllowedOrigins("*")`（任意来源）。

### 2.2 自定义组件清单

| 组件 | 路径 | 作用 | 风险 |
|---|---|---|---|
| `TokenUtil` | `util/TokenUtil.java` | 提取/解析 token | 中心化逻辑，可复用 |
| `RedisInitializer` | `config/RedisInitializer.java` | 启动时写测试 token | ⚠️ **生产后门**：硬编码 admin/patient token 每次启动注入 |
| `AuditLogAspect` | `audit/AuditLogAspect.java` | AOP 审计 | 不拦截 GET；非鉴权 |
| `HttpsRedirectConfig` | `config/HttpsRedirectConfig.java` | 8080 HTTP → 8443 HTTPS 重定向 | 与 Docker 8080 直连冲突（见 10） |

---

## 3. 用户角色与权限模型

### 3.1 角色（`users.role_type`）

| 角色 | 值 | 数据关联 | 前端入口 |
|---|---|---|---|
| 管理员 | `admin` | 仅 users 表 | `/admin/*` 路由 + `Admin*Controller` |
| 医生 | `doctor` | `doctors.user_id` | `/doctor/*` + `Doctor*Controller` |
| 患者 | `patient` | `patients.user_id` | `/patient/*` + `Patient*Controller` |

**身份状态**：`users.status`（unverified/pending/verified/rejected）控制身份认证；`users.booking_status`（enabled/disabled）控制预约资格。

### 3.2 权限判断的实际位置

| 层级 | 是否有强制鉴权 | 例子 |
|---|---|---|
| Spring Security | ❌ 全放行 | `SecurityConfig.java:23-36` |
| Controller（部分） | ◐ 手工 token 校验 | `PatientAppointmentController.createAppointment()`、`.cancelAppointment()`、`.getAppointmentsByPatient()` 等 |
| Controller（部分） | ❌ 无校验 | `updateAppointment()`、`getAppointmentDetail()`、`getAppointmentsByDate()`、`/api/admin/**`、`/api/statistics/**`、`/api/logs` |
| Service 层 | ◐ 部分归属校验 | `AppointmentServiceImpl.cancelAppointment()` 校验 `appointment.patientId == patientId`（:382-386） |
| WebSocket | ❌ 无 | `ChatWebSocketHandler.afterConnectionEstablished()` 只读 URL 参数 |

**结论**：**不存在统一的 RBAC**。角色判断依赖前端隐藏菜单 + 少量 Controller 手工校验。管理端接口对匿名可访问。

---

## 4. 患者身份如何与预约记录关联

```
HTTP Header Authorization: Bearer <token>
  ↓ TokenUtil.extractToken()
  ↓ TokenUtil.resolveUserIdFromToken() → Redis GET auth:token:{token} → userId
  ↓ patientService.getOne(QueryWrapper.eq(Patient::getUserId, userId)) → patientId
  ↓ appointment.patientId == patientId 校验
```

**代码依据**：`PatientAppointmentController.java:132-162`（cancel）、`:200-220`（list）、`:240-255`（confirm-reassign）。

**关键设计**：`AppointmentCreateParam.patientId` 可为空——当为空时 Controller 从 token 自动回填（`:83-92`）。这是**防止 Agent 伪造 patientId 的正确做法**，Agent 应始终省略该字段。

---

## 5. 接口越权 / IDOR / 泄露风险清单

| # | 风险 | 证据 | 严重程度 | 建议 |
|---|---|---|---|---|
| 1 | **管理端接口匿名可访问** | `/api/admin/**`、`/api/statistics/**`、`/api/logs` 全 permitAll；`AdminController`、`StatisticsController` 无角色校验 | 高 | 加 Spring Security 角色拦截或网关 |
| 2 | **裸 patientId 接口（IDOR）** | `GET /api/patient/appointment/list/{patientId}/date`、`GET /detail?appointmentId&patientId`、`PUT /update`、`GET /can-update`、`PUT /update-notes` 均无 token 校验，仅凭参数 patientId | 高 | Agent 禁止调用；后端应改为 token 推导 |
| 3 | **患者身份审核接口越权** | `POST /api/verifications/review`、`GET /pending`、`/list` 无角色校验 | 高 | 加 admin 校验 |
| 4 | **医生简介申请可伪造 userId** | `POST /api/doctor/bio/request?userId=&newBio=` 参数直传 | 中 | 从 token 推导 |
| 5 | **WebSocket 身份伪造** | `/ws/chat?userId=&role=` 无 token；任何人可冒充医生/患者收发消息 | 高 | 连接时校验 token 并绑定 session 身份 |
| 6 | **AI 问诊无鉴权** | `POST /api/consultation/chat` token 可选，仅审计用 | 中 | 强制登录 + 限流 |
| 7 | **审计日志泄露** | `GET /api/logs`、`GET /api/logs/{id}` 匿名可读（含 IP、消息、用户 ID） | 中 | admin 专属 |
| 8 | **患者病历越权** | `/api/doctor/medical-record/**` 路径带 patientId，"手工（待验证）"校验未逐一确认 | 高（隐私） | 全部验证并绑定医生-患者关系 |
| 9 | **测试 token 后门** | `RedisInitializer` 每次启动注入固定 token | 高 | 生产用 `@Profile("!prod")` 隔离 |
| 10 | **敏感信息泄露** | 登录返回 `email`、`status`；`LoginController:206-208` 打印 Redis 验证码到控制台 | 中 | 删除调试输出 |
| 11 | **密码找回流程** | `/api/user/resetPassword` 无 token（靠邮箱码，需验证强度） | 中 | 待验证 |
| 12 | **缺参数校验** | 大量 Controller 用 `Map<String,String>` 裸收参数（`LoginController.login`）；`spring-boot-starter-validation` 引入但未在 DTO 上用 `@Valid` | 中 | 补 DTO 校验 |
| 13 | **CSRF 关闭 + CORS 宽泛** | `csrf(disable)` + `allowedOriginPatterns` 多来源 + `allowCredentials(true)` | 中 | 收紧来源 |

---

## 6. Agent 调用医院后端时的身份传递（核心建议）

### 6.1 问题

> 未来独立 Agent 服务调用医院后端时，如何传递当前用户身份，避免 Agent 用一个高权限账号替所有用户操作？

### 6.2 推荐做法：**用户 token 透传 + 后端信任链不变**

```mermaid
sequenceDiagram
    participant U as 用户(浏览器)
    participant AG as Agent 服务
    participant HIS as 医院后端(Spring Boot)
    participant R as Redis

    U->>HIS: 正常登录（/api/auth/login）
    HIS-->>U: token(UTF UUID)
    U->>AG: 自然语言请求 + 携带用户 token
    AG->>AG: 用 token 调 TokenUtil/Redis 解析 userId（或调后端 /profile 接口）
    AG->>HIS: 业务调用时原样透传 Authorization: Bearer {用户token}
    HIS->>R: auth:token:{token} → userId（现有逻辑，无需改）
    HIS-->>AG: 仅返回该用户的数据
    AG-->>U: 结果
```

**规则**：
1. Agent **永远使用最终用户的 token** 调用原后端（BFF 模式），绝不持有 admin token。
2. Agent 自身与医院后端之间用**独立服务凭据**（mTLS 或内部 API Key）做服务级认证，但这只证明"是 Agent"，不证明"是谁"——用户身份必须靠 token 传递。
3. `create_appointment` 请求体**不传 patientId**，让后端按 token 回填（利用现有 `PatientAppointmentController:83-92` 逻辑）。
4. Agent 侧禁止直接访问数据库；所有读写走 HTTP API。
5. 对 Agent 新增专用审计：在 `AuditLogCreateDTO` 中标注 `resourceType` 或 `message` 前缀 `agent:`，便于区分人工操作。
6. 若医院后端不能改：Agent 必须复用 `/api/patient/appointment/list`（带 token）等已有校验接口，绝不使用 `/detail?patientId=` 类接口。

### 6.3 需要用户二次确认的操作

| 操作 | 是否需确认 | 理由 |
|---|---|---|
| 创建预约 `create_appointment` | ✅ 建议 | 产生费用与挂号义务 |
| 取消预约 `cancel_appointment` | ✅ **必须** | 影响号源、触发候补、可能退款；退号后不可再约同排班 |
| 支付 `/pay` | ✅ 必须 | 资金操作（当前为模拟） |
| 改约/拒绝调剂 | ✅ 必须 | 状态机复杂 |
| 查询类 Tool | 否 | 只读 |

---

## 7. 敏感配置处理说明（脱敏）

以下配置项在源码中以明文出现，本文**只列名称与用途，不列值**：

| 配置文件 | 配置项 | 用途 | 风险 |
|---|---|---|---|
| `application-deepseek.properties` | `deepseek.api.key` / `.url` / `.model` | DeepSeek 调用 | 密钥明文入库（Git 历史亦存在） |
| `application-local.properties` | `spring.datasource.username/password`、`spring.mail.username/password`、`gemini.api.key/url` | 本地 DB/邮件/备用 LLM | 明文凭据 |
| `application-docker.properties` | `spring.datasource.*`、`spring.mail.*`、`REDIS_PASSWORD` 等 | 容器环境 | 默认值含真实邮箱凭据 |
| `application.properties` | `server.ssl.key-store`、`server.ssl.key-store-password` | HTTPS 证书 | 密钥库口令明文 |
| `docker-compose*.yml` / `.env.example` | `MYSQL_ROOT_PASSWORD`、`MYSQL_PASSWORD`、`MAIL_PASSWORD` 等 | 环境变量 | 默认值明文（样例值） |
| `backend/src/main/resources/server.p12` | — | SSL 密钥库文件 | 随源码提交 |

**强烈建议（本次不修改）**：所有密钥/口令移入环境变量或密钥管理；轮换已泄露的 DeepSeek/邮箱/Gemini 凭据；清理 Git 历史中的敏感值；生产禁用 `RedisInitializer` 测试 token。

---

## 8. 待验证清单

1. `/api/doctor/medical-record/**`、`/api/doctor/patient/**`、`/api/verifications/submit`、`/api/waitlist/create`、`/api/chat/**` 是否真的做了 token 校验（未逐一阅读每个方法体）。
2. 前端 `jwt-decode` 是否有实际调用点。
3. 密码找回 `/api/user/resetPassword` 的邮箱验证码强度与失效策略。
4. HTTPS 与 Docker 8080 端口组合下，生产实际用哪个端口对外（`HttpsRedirectConfig` 会开 8080 并重定向 8443，而 Docker 暴露 8080）。

---

**下一篇**：`06-ai-capabilities.md` — 现有 LLM 接入全景与 Agent 能力判定。


</details>
