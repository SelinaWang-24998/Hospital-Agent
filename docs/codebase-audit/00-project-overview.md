# 00 · 项目整体架构概览

> 当前维护版：2026-12-08；范围为当前工作区（包含尚未提交的只读工具代码）。源码是事实依据；历史行号可能已变化。

## 当前项目状态

仓库包含原医院 `backend`、Vue `frontend` 和独立 `agent-service`；根 `pom.xml` 聚合两个 Java 模块。医院业务继续使用原数据库、Controller/Service/Mapper。Agent 新增资产见 [独立模块](../agent/README.md)，不计入本篇原医院资产统计。

原医院登录已从 UUID+Redis 切换为 HS256 JWT，默认2小时；Filter 建立 SecurityContext，TokenUtil 兼容旧调用。HTTP API 已有基础角色控制，但存在路径匹配和归属检查待完善项，见 [安全现状](05-security-and-auth.md)。医患聊天默认禁用；原 AIConsultation 仍为文本问答。

原医院 HTTPS 配置为8443，Vue 为5173；Agent 默认8090。配置值不等同于进程已运行。下方历史文件数量、日志和部署结果不代表当前版本重新扫描或运行验证。

<details>
<summary>迁移前审计原文（历史依据，不代表当前实现）</summary>

# 00 · 项目整体架构概览

> 本文档基于对 `sxyy` 工作区源码的逐文件扫描得出。所有结论均标注了代码依据（相对路径 + 类名/方法名）。
> **扫描基线时间点**：当前工作区状态（Git 分支 `main`，最新提交 `91001b8 fix: 去掉跨域访问限制`，2025-12-29）。
> **脱敏声明**：本文不记录任何真实密钥、邮箱账号、数据库口令或患者隐私数据；配置文件仅记录配置项名称与用途。

---

## 1. 一句话结论

圣心医院智慧医疗平台是一个 **Vue 3 前端 + Spring Boot 3 单体后端** 的校园医院预约挂号系统，采用 **Redis Token 会话 + MyBatis-Plus + MySQL** 的经典分层架构，业务覆盖注册认证、科室/医生/排班、预约挂号、退号改约、候补队列、支付（模拟）、在线问诊（WebSocket）、AI 智能导诊（DeepSeek）与 3D 楼层导航。它是**单体应用，不是微服务**；AI 模块是**普通 LLM 单次调用，不是 Agent**。

---

## 2. 技术栈与版本（代码依据）

### 2.1 后端（`backend/pom.xml`）

| 分类 | 依赖 | 版本 | 用途 |
|---|---|---|---|
| 框架 | Spring Boot Starter Parent | `3.5.6` | 基础框架（`<parent>`） |
| 语言 | Java | `17` | `<java.version>17</java.version>` |
| Web | spring-boot-starter-web | 继承 | REST API |
| 安全 | spring-boot-starter-security | 继承 | 引入但未做鉴权（见 05 文档） |
| 安全 | spring-security-crypto | `6.1.0` | BCrypt 密码哈希 |
| ORM | mybatis-plus-spring-boot3-starter | `3.5.11` | Mapper/CRUD |
| 数据库 | mysql-connector-java | `8.0.33` | MySQL 驱动 |
| 连接池 | druid | `1.2.20` | 数据源 |
| 缓存 | spring-boot-starter-data-redis | 继承 | Token/验证码/在线状态 |
| 消息 | spring-boot-starter-websocket | 继承 | 在线问诊 |
| 邮件 | spring-boot-starter-mail | 继承 | 通知邮件 |
| 校验 | spring-boot-starter-validation | 继承 | 参数校验依赖（业务中少用） |
| AOP | spring-boot-starter-aop | 继承 | 审计日志切面 |
| 验证码 | easy-captcha (whvcse) | `1.6.2` | 图形验证码 |
| 工具 | commons-lang3 | `3.14.0` | 字符串工具 |
| 工具 | Lombok | 继承 | `@Data` 等 |
| 热重载 | spring-boot-devtools | runtime/optional | 开发期 |
| 测试 | spring-boot-starter-test | test | 测试依赖 |

> 注意：**未引入** Spring AI、LangChain4j、任何 LLM SDK、任何 MQ（Kafka/RabbitMQ）、任何分布式锁组件（Redisson）、任何 API 网关/注册中心。DeepSeek 通过原生 `RestTemplate` 调用。

### 2.2 前端（`frontend/package.json`）

| 分类 | 依赖 | 版本 | 用途 |
|---|---|---|---|
| 框架 | vue | `^3.5.18` | UI 框架 |
| 构建 | vite | `^7.0.6` | 构建工具 |
| 路由 | vue-router | `^4.5.1` | 页面路由 |
| 状态 | pinia | `^3.0.3` | 状态管理（当前仅存 `counter.js`） |
| HTTP | axios | `^1.12.2` | 后端调用 |
| 3D | three | `^0.181.2` | 3D 楼层导航 |
| 图表 | echarts | `^6.0.0` | 统计大屏 |
| Markdown | marked | `^17.0.1` | AI 回答渲染 |
| JWT | jwt-decode | `^4.0.0` | 前端解码 token（实际 token 是 UUID，见 05） |
| 开发 | @vitejs/plugin-basic-ssl | `^2.1.0` | 本地 HTTPS 自签名证书 |
| 运行 | Node.js | `^20.19.0 \|\| >=22.12.0` | `engines` 字段声明 |

### 2.3 基础设施

| 组件 | 版本/镜像 | 依据 |
|---|---|---|
| MySQL | `mysql:8.0` | `docker-compose.yml` / `docker-compose.prod.yml` |
| Redis | `redis:7-alpine` | 同上 |
| Nginx | `nginx:1.27-alpine` | `frontend/Dockerfile`、`frontend/nginx.conf` |
| 构建 JDK | `maven:3.9-eclipse-temurin-17` | `backend/Dockerfile` 构建阶段 |
| 运行 JRE | `eclipse-temurin:17-jre` | `backend/Dockerfile` 运行阶段 |
| Node 构建 | `node:20-alpine` | `frontend/Dockerfile` 构建阶段 |

> **版本风险点**：`backend/backend.log` 显示一次实际本地启动使用的是 **Java 21.0.2**（本地环境与 pom 声明的 Java 17 不一致）；`pom.xml` 声明 Java 17。待验证：生产构建环境的一致性。

---

## 3. 目录结构与职责

```
sxyy/                                   # 项目根
├── backend/                            # Spring Boot 单体后端
│   ├── pom.xml                         # 依赖与构建
│   ├── Dockerfile                      # 多阶段构建（含 mvn package）
│   ├── Dockerfile.prod                 # 仅 COPY 预构建 jar
│   ├── .dockerignore                   # 排除 target/ 等
│   ├── backend.log                     # 一次本地启动日志（非容器）
│   ├── scripts/generate-keystore.cmd   # SSL 证书生成脚本
│   └── src/
│       ├── main/
│       │   ├── java/org/example/backend/
│       │   │   ├── BackendApplication.java      # 启动类
│       │   │   ├── controller/    (28 个)        # HTTP 入口
│       │   │   ├── service/       (26 个接口)    # 业务接口
│       │   │   ├── service/impl/  (23 个实现)    # 业务逻辑
│       │   │   ├── mapper/        (24 个)        # 数据访问接口
│       │   │   ├── pojo/                         # 数据库实体
│       │   │   ├── dto/                          # 请求/响应对象
│       │   │   ├── config/        (9 个)         # 安全/WebSocket/HTTPS/Redis 等
│       │   │   ├── audit/         (2 个)         # 审计注解 + AOP 切面
│       │   │   ├── task/          (3 个)         # 定时：预约过期/自动排班/禁号解禁
│       │   │   └── util/                         # TokenUtil / IdCardValidator / AESUtil / EmailAPI
│       │   └── resources/
│       │       ├── application.properties        # 主配置（含 HTTPS）
│       │       ├── application-{local,docker,deepseek}.properties
│       │       ├── server.p12                     # SSL 密钥库（凭据，不记录内容）
│       │       ├── mapper/*.xml                   # 复杂 SQL（3 个文件）
│       │       └── db/
│       │           ├── hospital.sql              # 建表 DDL（470 行）
│       │           ├── hospital_data.sql          # 初始化数据（1301 行）
│       │           └── DB_design.md               # 数据库设计说明
│       └── test/java/org/example/backend/ (3 个测试类)
├── frontend/                           # Vue 3 SPA
│   ├── package.json / vite.config.js
│   ├── Dockerfile / Dockerfile.prod / nginx.conf / .dockerignore
│   └── src/
│       ├── views/        (约 25 个页面)  # 路由级页面
│       ├── components/   (约 35 个组件)  # 复用组件
│       ├── stores/api.js               # 前端 API 封装
│       ├── router/index.js             # 路由表
│       └── assets/                     # CSS/图片
├── docker-compose.yml                  # 开发编排（源码构建）
├── docker-compose.prod.yml             # 生产编排（预构建产物）
├── .env.example                        # 环境变量样例（仅键名，值已脱敏）
├── 排班系统README.md / 测试说明.md      # 业务/测试说明文档
├── add-aes-secure-storage.patch        # 未应用的补丁文件（见 09）
└── docs/codebase-audit/                # 本次审计产出（本文所在目录）
```

**代码规模**：`backend/src` 下共 **195 个 Java 文件**（含测试 3 个），其中 Controller 28、Service 接口 26、ServiceImpl 23、Mapper 24、POJO 23、DTO 46、Config 9、Task 3、Audit 2、Util 5。另有 3 个定时任务类（`task/AppointmentScheduledTask.java`、`task/ScheduleCreateTask.java`、`task/UserBanTask.java`）在分层图中未单列，详见 01/04。

---

## 4. 后端分层结构与实际职责

```mermaid
graph TD
    FE["Vue 3 前端<br/>(axios /api + WebSocket /ws)"]
    NG["Nginx<br/>反向代理 /api /static /ws"]
    FE --> NG

    subgraph SpringBoot["Spring Boot 单体后端 (backend:8080)"]
        CTL["Controller 层 (28)<br/>接收请求 / 手动解析 Token / 参数校验"]
        SVCI["Service 接口 (26)"]
        SVCIM["Service Impl (23)<br/>业务规则 / 事务"]
        AOP["AuditLogAspect<br/>AOP 审计（非 GET）"]
        MAPPER["Mapper (24)<br/>MyBatis-Plus + XML"]
        CFG["Config (9)<br/>Security / WebSocket / HTTPS / Redis"]
        UTIL["TokenUtil<br/>Redis Token 解析"]
    end

    NG --> CTL
    CTL --> UTIL
    CTL --> SVCIM
    AOP -.拦截.-> CTL
    SVCIM --> MAPPER
    MAPPER --> MYSQL[(MySQL 8.0)]
    UTIL --> REDIS[(Redis 7)]
    CFG --> SVCIM

    AISVC["AIConsultationServiceImpl<br/>RestTemplate"] --> DS["DeepSeek API<br/>(外部)"]
    CTL --> AISVC

    WS["ChatWebSocketHandler<br/>/ws/chat"] --> MAPPER
```

### 4.1 各层实际职责与观察到的问题

| 层 | 实际职责 | 代码依据 | 值得注意的设计 |
|---|---|---|---|
| **Controller** | 接收请求、手动从 Header/Param 提取 token、手工校验身份与状态、调用 Service、返回 `Result<T>` | `PatientAppointmentController.java`、`LoginController.java` | **鉴权逻辑大量重复写在 Controller 内**（每个方法都写一遍 `extractToken`→`resolveUserIdFromToken`→查 patientId），缺少统一拦截器；部分接口完全不校验（见 05） |
| **Service 接口/实现** | 核心业务规则、事务边界（20 个类使用 `@Transactional`）、跨 Mapper 编排 | `AppointmentServiceImpl.java`、`ScheduleServiceImpl.java`、`WaitlistServiceImpl.java` | 存在跨层依赖：Controller 直接注入 `UserMapper`（`PatientAppointmentController.java:45`），绕过 Service 访问数据层 |
| **Mapper** | MyBatis-Plus `BaseMapper` 泛型 CRUD + 3 个 XML 存放复杂统计/联表 SQL | `mapper/*.java`、`resources/mapper/{Appointment,Doctor,AuditLog}Mapper.xml` | XML 与注解混用 |
| **POJO / DTO** | POJO 对应表（`TableName`），DTO 承担请求参数与响应 VO（混在一个包） | `pojo/`、`dto/` | 存在 `DoctorVO`/`DoctorAccountDTO` 等多个相似对象 |
| **Config** | Security、WebSocket、HTTPS 跳转、CORS、Redis 初始化、异步线程池、文件存储 | `config/` | `RedisInitializer` 在每次启动时写入硬编码测试 token（见 05/09）；`SecurityConfig` 全放行 |
| **Audit** | AOP 切面拦截所有 Controller 的非 GET 请求写 `logs` 表 | `audit/AuditLogAspect.java` | 部分 Controller 又手工写审计日志，存在**双重记录** |

---

## 5. 模块依赖关系

```mermaid
graph LR
    AUTH["认证/用户<br/>LoginController<br/>UserServiceImpl"] --> PAT["患者档案<br/>PatientController<br/>PatientServiceImpl"]
    AUTH --> VER["身份认证审核<br/>UserVerificationController"]
    DEPT["科室<br/>DepartmentController"] --> DOC["医生<br/>DoctorController"]
    DEPT --> ROOM["诊室<br/>ConsultationRoomController"]
    DOC --> SCHED["排班<br/>ScheduleServiceImpl"]
    ROOM --> SCHED
    TYPE["号别/费用<br/>AppointmentTypeController"] --> SCHED
    SCHED --> APPT["预约核心<br/>AppointmentServiceImpl"]
    PAT --> APPT
    APPT --> WAIT["候补队列<br/>WaitlistServiceImpl"]
    APPT --> PAY["支付/退款<br/>PaymentServiceImpl"]
    APPT --> NOTIFY["通知/邮件<br/>NotificationServiceImpl"]
    APPT --> BAN["禁号/警告<br/>UserBanService"]
    APPT --> AUDIT["审计<br/>AuditLogServiceImpl"]
    APPT --> CHAT["在线问诊<br/>ChatWebSocketHandler"]
    MR["病历<br/>MedicalRecordServiceImpl"] --> PAT
    STAT["统计<br/>StatisticsController"] --> APPT
    AI["AI 导诊<br/>AIConsultationServiceImpl"] -.仅返回科室名.-> DEPT
```

**关键结论**：预约模块 `AppointmentServiceImpl` 是系统的**业务枢纽**，被候补、支付、通知、医生叫号、统计等多个方向依赖。Agent 若复用挂号能力，最合理的落点是复用 `AppointmentService` + `ScheduleService`，而非重新实现。

---

## 6. 启动方式与运行环境（代码依据）

### 6.1 本地开发

- **后端**：`spring.profiles.active=local`（`application.properties:50`）。`application-local.properties` 含本地数据库账号与本机上传目录（值不记录）。启用 HTTPS：`server.port=8443`、`server.ssl.enabled=true`、`server.ssl.key-store=classpath:server.p12`（`application.properties:52-61`）。同时 `HttpsRedirectConfig.java` 额外开一个 8080 HTTP Connector 并重定向到 8443。
- **前端**：`npm run dev` → Vite `https: true` 端口 5173，`/api`、`/captcha`、`/ws` 代理到 `https://localhost:8443`（`frontend/vite.config.js:20-43`，`secure:false` 忽略自签名证书）。
- **注意矛盾**：`backend.log` 一次实际启动显示 `Tomcat initialized with port 8080 (http)` 且 profile=`local`，说明当时 `server.ssl` 未生效或被覆盖；与 `application.properties` 的 8443/SSL 配置不一致。**待验证**：当前 main 分支本地启动的实际端口。

### 6.2 Docker

- 开发编排：`docker-compose.yml`，4 个服务（backend/frontend/mysql/redis），源码构建。
- 生产编排：`docker-compose.prod.yml`，用 `Dockerfile.prod`（COPY 预构建 jar / dist）。
- 前端 API 通过 Nginx `proxy_pass http://backend:8080`（`frontend/nginx.conf`）访问后端，容器网络内通信。
- 详细分析见 `10-deployment-and-docker.md`。

---

## 7. 测试代码与覆盖情况

| 文件 | 类型 | 内容 | 有效性判断 |
|---|---|---|---|
| `backend/src/test/java/.../BackendApplicationTests.java` | `@SpringBootTest` | 仅 `contextLoads()` 空测试 | 冒烟测试，需连 DB/Redis 才能通过 |
| `backend/src/test/java/.../PatientProfileTest.java` | `@SpringBootTest` + `@ActiveProfiles("test")` | 患者资料更新/参数对象断言 | **风险**：资源目录无 `application-test.properties`，且测试内断言的是自己 new 出来的 DTO，未真正走 DB；断言数据（如 `13700137000`）为测试假值 |
| `backend/src/test/java/.../EmailAPITest.java` | 手工测试类 | 邮件 API 调用 | 非自动化断言 |

**结论**：**无预约/排班/并发/退号/认证相关的有效单元测试或集成测试**。核心业务链路的测试覆盖 **未找到**。这是后续 Agent 接入前必须补的一课（见 09、10）。

---

## 8. 待确认事项

1. Git 历史中 `https`、`backup_https`、`backup-main-before-https` 分支与 main 的配置差异（是否回退过 HTTPS）；待验证。
2. `add-aes-secure-storage.patch` 未应用，其用途（AES 安全存储？）需人工确认。
3. `backend.log` 仅一次本地启动记录，**不能**作为部署成功的证据（详见 10）。
4. 实际生产域名/IP 未在代码中找到（仅检出局域网 IP 段白名单，值不构成敏感凭据）。

---

**下一篇**：`01-business-modules.md` — 逐模块说明业务能力、代码位置、调用关系与完成状态。


</details>
