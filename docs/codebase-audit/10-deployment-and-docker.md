# 10 · 部署架构与 Docker 部署资产盘点

> 当前维护版：2026-12-08；范围为当前工作区（包含尚未提交的只读工具代码）。源码是事实依据；历史行号可能已变化。

## 当前本地运行增量

当前开发沿用 backend HTTPS 8443、Agent HTTP 8090、Vue HTTPS 5173；Docker 不作为前置条件。本轮未验证 Docker 构建或部署，不能将旧 Docker 问题标记已解决。

Agent 访问后端 HTTPS 时需按部署环境配置 Java 信任库，只导入公开证书，不传后端私钥。JVM 全局 trustStore 会影响其他 HTTPS 连接；应确认 DeepSeek 等外部服务的公共 CA 信任仍可用，或将医院专用信任限定在医院客户端。

使用外部 truststore 且正确传参时，升级 JDK 本身不必重新导入同一证书。更换证书或迁移机器需检查有效期、SAN、信任链及文件路径。配置说明不代表当前进程监听状态。

<details>
<summary>迁移前审计原文（历史依据，不代表当前实现）</summary>

# 10 · 部署架构与 Docker 部署资产盘点

> 本节严格区分：**配置中声明的** vs **文档中描述的** vs **Git 历史能证明的** vs **无法从当前代码库确认的**。
> 原则：**Docker Compose 文件存在 ≠ 部署成功；镜像构建成功 ≠ 容器正常运行；容器启动 ≠ 前后端/数据库连通；本地能跑 ≠ 已上云服务器。**
> 脱敏：不记录任何口令、邮箱账号、Token、私钥内容；仅记录配置项名称与用途。

---

## 1. 当前部署架构概览

```mermaid
graph TD
    U["用户浏览器"] -->|":8081 (dev) / :80 (prod)"| FE["frontend 容器<br/>nginx:1.27-alpine"]
    subgraph Docker Compose 网络
        FE -->|"/api → backend:8080<br/>/static → backend:8080<br/>/ws → backend:8080 (Upgrade)"| BE["backend 容器<br/>eclipse-temurin:17-jre<br/>SPRING_PROFILES_ACTIVE=docker"]
        BE -->|"JDBC :3306"| MY[("mysql 容器<br/>mysql:8.0<br/>外部 3307:3306")]
        BE -->|"Redis :6379"| RD[("redis 容器<br/>redis:7-alpine<br/>外部 6379:6379")]
        MY -->|"初始化挂载"| SQL1["hospital.sql → /docker-entrypoint-initdb.d/01_schema.sql"]
        MY -->|"初始化挂载"| SQL2["hospital_data.sql → /docker-entrypoint-initdb.d/02_data.sql"]
        BE -->|"Volume"| VOL[("verification_uploads<br/>/data/uploads/verifications")]
    end
    BE -.->|"外部 API"| DS["DeepSeek API"]
    BE -.->|"SMTP"| MAIL["邮件服务器"]
```

- 编排工具：Docker Compose（`docker-compose.yml` 开发版、`docker-compose.prod.yml` 生产版）。
- 服务数：4（backend / frontend / mysql / redis）。
- 网络：Compose 默认网络（**未自定义 network 段**），容器间用服务名互认。
- 卷：3 个命名卷（`mysql_data`、`redis_data`、`verification_uploads`）。
- 数据库初始化：通过 MySQL 官方镜像的 `/docker-entrypoint-initdb.d/` 机制执行两个 SQL 文件（**仅在数据卷为空时首次执行**）。

---

## 2. Docker 文件清单及作用

| 文件 | 作用 | 关键内容 |
|---|---|---|
| `docker-compose.yml` | 开发编排 | 4 服务；前后端用源码构建；前端映射 `8081:80`；backend 暴露 `8080:8080` |
| `docker-compose.prod.yml` | 生产编排 | 4 服务；用 `Dockerfile.prod`；前端映射 `80:80`；backend 暴露 `8080:8080` |
| `backend/Dockerfile` | 后端多阶段构建 | 阶段1 `maven:3.9-eclipse-temurin-17` 执行 `mvn dependency:go-offline` + `mvn -DskipTests package`；阶段2 `eclipse-temurin:17-jre` COPY `target/*-SNAPSHOT.jar`，`ENV SPRING_PROFILES_ACTIVE=docker`，`EXPOSE 8080` |
| `backend/Dockerfile.prod` | 后端预构建镜像 | **仅** `COPY target/*.jar app.jar`，无构建阶段，依赖宿主机预先 `mvn package` |
| `backend/.dockerignore` | 后端构建上下文排除 | 排除 **`target`**、`.git`、`.idea`、`.vscode`、`*.log`、`mvnw` 等 |
| `frontend/Dockerfile` | 前端多阶段构建 | 阶段1 `node:20-alpine` `npm ci` + `npm run build`；阶段2 `nginx:1.27-alpine` COPY `dist/` 与 `nginx.conf` |
| `frontend/Dockerfile.prod` | 前端预构建镜像 | **仅** `COPY dist/ ./` + `COPY nginx.conf`，依赖宿主机预先 `npm run build` |
| `frontend/.dockerignore` | 前端构建上下文排除 | 排除 `node_modules`、**`dist`**、`.git` 等 |
| `frontend/nginx.conf` | 反向代理 | `/api/`、`/static/` → `http://backend:8080`；`/ws/` → `http://backend:8080` + Upgrade；`/` → `try_files ... /index.html`；`client_max_body_size 20m` |
| `application-docker.properties` | 后端容器配置 | DB/Redis/文件上传/邮件的环境变量占位；`server.port=${SERVER_PORT:8080}`；`server.address=0.0.0.0` |
| `.env.example` | 环境变量样例 | 仅键名，值已脱敏；含 DB/Redis/邮件等配置项 |
| `backend/scripts/generate-keystore.cmd` | SSL 证书生成脚本 | Windows 批处理，生成 `server.p12`（HTTPS 用） |

**未找到**：`.dockerignore` 在根目录（仅前后端子目录有）、`.env` 实际文件、nginx 独立 conf  beyond `frontend/nginx.conf`、任何 `deploy.sh`/`start.sh`/`build.sh`、任何 CI/CD 配置（`.github/workflows`/`Jenkinsfile`/`.gitlab-ci.yml`）。

---

## 3. Docker Compose 服务与容器关系

### 3.1 服务定义对照

| 服务 | 镜像来源 | 构建方式 | 端口映射 | 环境变量注入 | 健康检查 | 依赖 |
|---|---|---|---|---|---|---|
| backend | dev: 源码构建 / prod: 预构建 jar | `Dockerfile` / `Dockerfile.prod` | `8080:8080` | `SPRING_PROFILES_ACTIVE=docker`、`MYSQL_*`、`REDIS_*`、`UPLOAD_DIR`、`FILE_ACCESS_PATH`、`MAIL_*`、`SERVER_PORT`(dev) | 无 | mysql(healthy)、redis(healthy) |
| frontend | 源码构建 / 预构建 dist | `Dockerfile` / `Dockerfile.prod` | dev `8081:80` / prod `80:80` | 无 | 无 | backend(started) |
| mysql | `mysql:8.0` | 官方镜像 | `3307:3306` | `MYSQL_ROOT_PASSWORD`、`MYSQL_DATABASE` | `mysqladmin ping`，10s/5s/5 次/30s 启动宽限 | — |
| redis | `redis:7-alpine` | 官方镜像 | `6379:6379` | 无 | `redis-cli ping`，10s/5s/5 次 | — |

### 3.2 通信路径

- **前端 → 后端**：浏览器访问前端容器端口，Nginx 将 `/api/`、`/static/`、`/ws/` 反向代理到 `http://backend:8080`（Compose 内网 DNS）。前端 axios 使用**相对路径** `/api/...`（`frontend/src/stores/api.js`），因此**前端 API 地址可通过 Nginx 配置调整，无需重新构建前端**（前提是同域相对路径）。
- **后端 → MySQL/Redis**：通过环境变量 `MYSQL_HOST=mysql`、`REDIS_HOST=redis`（compose 默认值）解析到服务名。
- **数据库初始化**：`hospital.sql` 挂载为 `01_schema.sql`、`hospital_data.sql` 挂载为 `02_data.sql`，按文件名顺序执行。
- **文件上传**：后端写 `/data/uploads/verifications`（volume 持久化），通过 `file.access-path=/static/verifications/` 对外暴露，Nginx `/static/` 代理到后端。

---

## 4. 网络、端口、Volume、环境变量分析

### 4.1 端口

| 端口 | 服务 | 说明 |
|---|---|---|
| `8081` → `80` | frontend (dev) | 开发访问入口 |
| `80` → `80` | frontend (prod) | 生产 HTTP 入口 |
| `8080` → `8080` | backend | 后端直连端口（**同时被 Nginx 内部使用**） |
| `3307` → `3306` | mysql | 数据库外部端口（避免与本机 3306 冲突） |
| `6379` → `6379` | redis | Redis 外部端口 |

**注意**：backend 容器内 `application.properties` 声明 `server.port=8443` + `server.ssl.enabled=true`，但 `application-docker.properties` 声明 `server.port=${SERVER_PORT:8080}`，compose（dev）传 `SERVER_PORT=8080`，**prod compose 未传 SERVER_PORT**（用默认 8080）。同时 `HttpsRedirectConfig` 额外开 8080 HTTP Connector 并重定向 8443。**待验证**：容器实际监听的端口与协议是否与 Nginx `proxy_pass http://backend:8080` 匹配。这是部署连通性的最大不确定性。

### 4.2 Volume 持久化

| Volume | 挂载点 | 用途 | 风险 |
|---|---|---|---|
| `mysql_data` | `/var/lib/mysql` | 数据库数据 | 有持久化；但 `hospital.sql` 的 DROP TABLE 逻辑只在首次空卷执行 |
| `redis_data` | `/data` | Redis 数据 | 有持久化；但 compose 未指定 `appendonly yes`，默认 RDB，可能丢数据 |
| `verification_uploads` | `/data/uploads/verifications` | 身份认证上传文件 | 有持久化 |

### 4.3 环境变量（仅名称，值不记录）

- 后端：`SPRING_PROFILES_ACTIVE`、`MYSQL_HOST/PORT/DATABASE/USER/PASSWORD`、`REDIS_HOST/PORT/PASSWORD`、`UPLOAD_DIR`、`FILE_ACCESS_PATH`、`MAIL_HOST/PORT/USERNAME/PASSWORD`、`SERVER_PORT`（dev）。
- MySQL：`MYSQL_ROOT_PASSWORD`、`MYSQL_DATABASE`。
- `.env.example` 提供样例键名（含明文默认口令，**已脱敏**）。
- **无 `.env` 实际文件**；生产口令需人工注入。

---

## 5. 部署环境与目标环境

### 5.1 配置中声明的目标环境

- **本地 Docker Compose**：`docker-compose.yml` 默认从 `./backend`、`./frontend` 构建，`MYSQL_HOST=mysql`、`REDIS_HOST=redis` 均为 Compose 服务名 → 面向**本机 Docker Compose**。
- **生产 Compose**：`docker-compose.prod.yml` 用 80 端口 + 预构建产物 → 面向**有公网/内网 80 端口的服务器**。
- **HTTPS 支持**：`application.properties`（8443 + SSL）、`HttpsRedirectConfig`、`server.p12`、前端 `basicSsl` 插件 → 声明了 HTTPS 意图。

### 5.2 文档中描述的部署环境

- `排班系统README.md`：全文仅出现一次 "MySQL"（无 Docker/部署/启动命令章节），**无明确部署说明**。
- `测试说明.md`：测试相关说明，非部署文档。
- Git 提交信息含"局域网"、"https强制跳转（前端/后端）"、"docker容器化" → 暗示团队曾尝试**局域网访问 + HTTPS 加密 + Docker 容器化**。

### 5.3 Git 历史能证明的部署尝试

| 提交 | 说明 | 能证明什么 |
|---|---|---|
| `7f8f2fe` / `f752d11` | `chore:docker容器化` | 曾添加 Docker 配置 |
| `05633c8` / `179330e` | `feat(数据传输加密):https强制跳转（后端/前端）` | 曾实施 HTTPS 跳转 |
| `8047407` | `fix：改成https` | 曾调整 HTTPS 配置 |
| `f442f86` | `局域网` | 曾针对局域网访问调整 |
| `790f24c` | `fix: 局域网放行` | 放宽 CORS 允许局域网 IP |
| `91001b8`（最新） | `fix: 去掉跨域访问限制` | 最近仍在调整跨域（与局域网/部署相关） |
| 分支 `https`、`backup_https`、`backup-main-before-https` | HTTPS 相关分支 | 曾尝试 HTTPS 方案并保留备份 |

**能证明**：团队确实进行了 Docker 配置编写、HTTPS 改造、局域网访问适配。
**不能证明**：镜像是否构建成功、容器是否启动、前后端是否连通、是否部署到服务器、是否公网可访问。

### 5.4 无法确认的实际部署状态

- ❓ 是否有云服务器/学校服务器，IP/域名是什么（代码中未找到）。
- ❓ 是否执行过 `docker compose up`。
- ❓ 是否公网访问过。
- ❓ `https` 分支相对 main 的最终取舍。

---

## 6. 最后一次部署尝试的阶段还原

| 部署阶段 | 状态 | 证据 | 待确认事项 |
|---|---|---|---|
| Docker 配置编写 | ✅ **已完成** | `docker-compose.yml`、`docker-compose.prod.yml`、4 个 Dockerfile、2 个 .dockerignore、`frontend/nginx.conf`、`application-docker.properties`、`.env.example` 均存在；Git `7f8f2fe`/`f752d11` 提交 | — |
| Docker 镜像构建 | ❓ **待验证**（prod 方案存在明显障碍） | 无构建日志；`backend/.dockerignore` 排除 `target` 而 `Dockerfile.prod` 依赖 `target/*.jar` → **prod 后端镜像构建预计失败**；dev 版 Dockerfile 自构建，理论上可行但未验证 | 是否成功执行过 `docker compose build` |
| 容器启动 | ❓ **待验证** | 无 `docker ps` 记录、无容器运行日志；`backend/backend.log` 是 **Windows 本地 jar 启动**（显示 `C:\Users\...\backend\target\backend-0.0.1-SNAPSHOT.jar started by patri`，Java 21，profile=local，端口 8080 http），**不是容器启动** | 是否 `docker compose up -d` 成功 |
| 前后端连通 | ❓ **待验证** | `nginx.conf` 已配置 `/api` → `backend:8080`；但 HTTPS/8080 配置冲突（见 §4.1）可能导致代理失败；无测试记录 | 实际 HTTP 请求是否成功 |
| 数据库连接 | ❓ **待验证** | compose 有 healthcheck + 两个初始化 SQL 挂载；无连接成功记录；`hospital.sql` 的 `DROP INDEX` 可能报错 | MySQL 容器是否成功初始化 |
| 完整业务测试 | ❓ **待验证** | 后端测试仅 3 个类且覆盖薄弱（见 00）；无端到端测试记录 | 是否手工验证过挂号流程 |
| 服务器部署 | ❓ **无法从当前代码库确认** | 无服务器配置、无 SSH 配置、无域名/IP 记录 | 是否部署到任何远程环境 |
| 公网访问 | ❓ **无法从当前代码库确认** | 无域名、无 HTTPS 证书申请记录（仅自签名 `server.p12`）、无访问日志 | 是否有公网入口 |

### 6.1 关于 `backend/backend.log` 的准确解读（避免误判）

- 内容：Spring Boot 3.5.6 启动日志，profile=`local`，Java 21.0.2，Tomcat 8080(http)，启动用户 `patri`，路径在 `C:\Users\...\Shengxin-Hospital-Appointment-System\backend\target\...jar`。
- **结论**：这是一次**开发者本机的 jar 启动记录**（且路径指向另一台机器的 OneDrive 目录），**不能**作为 Docker 部署或服务器部署的证据。
- 时间：2025-11-28，早于最后的 Docker/CORS 相关提交（12-26/12-29）。

### 6.2 部署成功状态与证据可信度

| 结论 | 可信度 | 依据 |
|---|---|---|
| Docker 配置文件已编写 | **高** | 文件实物 + Git 提交 |
| 团队做过容器化与 HTTPS 尝试 | **高** | Git 提交 + 分支 |
| 曾在本地以 jar 方式启动后端 | **中高** | `backend.log`（但非当前机器路径） |
| 曾在 Docker 中成功运行全栈 | **低/无法确认** | 无任何运行证据 |
| 曾部署到远程服务器/公网 | **无法确认** | 无任何证据 |

---

## 7. 当前部署可复现性评估

| 评估项 | 结论 | 说明 |
|---|---|---|
| 是否缺少必要环境变量 | ⚠️ 部分 | `.env.example` 有键名但无 `.env`；口令需用真实值替换；prod 未传 `SERVER_PORT`（用默认 8080） |
| 是否依赖团队成员本地文件 | 🔴 是 | `application-local.properties` 含本机上传目录（绝对路径）与本地 DB 账号；`server.p12` 随源码提交但需匹配口令 |
| 是否有硬编码 IP/域名/端口 | 🟡 有端口与局域网白名单 | 端口 8080/8081/3307/6379/8443 硬编码；CORS 放行 `10.*`/`192.168.*`/`172.16.*`；无硬编码公网 IP/域名 |
| 镜像是否有明确版本 | 🟡 部分 | 基础镜像有明确版本（`mysql:8.0`、`redis:7-alpine`、`nginx:1.27-alpine`、`eclipse-temurin:17-jre`）；但 compose 未给 backend/frontend 自定义 tag |
| 数据库能否通过初始化脚本恢复 | ⚠️ 有风险 | 两个 SQL 已挂载；但 `hospital.sql` 的 `DROP INDEX` 语句在首次执行可能报错；需验证 |
| Redis 能否自动启动 | ✅ 能 | 独立 redis 服务 + healthcheck |
| 前端 API 地址能否环境变量配置 | ⚠️ 受限 | 前端用相对路径 `/api`，由 Nginx 代理，可在 Nginx 层改后端地址；Vite 开发代理写死 `https://localhost:8443`（`vite.config.js`），构建后不生效 |
| 启动顺序与健康检查 | ✅ 有 | backend `depends_on` mysql/redis 均为 `service_healthy`；frontend `depends_on` backend `service_started` |
| 数据持久化风险 | 🟡 中 | 三个卷已定义；Redis 未显式开启 AOF；无备份策略 |

### 7.1 综合回答

1. **当前部署方案是否完整？** — 配置文件层面**基本完整**（4 服务、卷、健康检查、初始化脚本齐备），但存在 **prod 构建阻断**（`target` 被 ignore）与 **HTTPS/8080 协议冲突**两处硬伤，不能认定为"完整可交付"。
2. **能否在本地通过 Docker Compose 一键启动？** — **开发版（`docker-compose.yml`）理论上可行**（多阶段构建自包含），但**未经证据验证**，且需先准备 `.env`（口令）与确认 8443/8080 冲突；**生产版（`docker-compose.prod.yml`）预计失败**：需先在宿主机 `mvn package` 与 `npm run build`，而 `.dockerignore` 又把 `target`/`dist` 排除出构建上下文。
3. **能否在新服务器上复现部署？** — **不能保证**。缺少：真实环境变量文件、预构建产物流程修正、`server.p12` 与口令匹配、HTTPS/端口口径统一、初始化 SQL 的幂等验证、以及任何部署文档。
4. **缺少哪些条件？** — 见上表及 §8 待确认清单。
5. **后续 Agent 如何接入原部署环境？** — 见 §9。

---

## 8. Agent 与现有部署环境的集成建议

1. **推荐独立部署 Agent 容器**，与医院后端 Compose **分离**：新增 `agent` 服务（或在独立 Compose 中），仅通过 `backend:8080`（同网络）或暴露的 HTTP 地址调用原后端，不共享数据库卷。
2. **网络接入**：若 Agent 容器与原后端在同一 Compose 网络，可直接用服务名 `http://backend:8080`；若分离部署，需通过反向代理暴露后端并确保防火墙/安全组允许。
3. **身份传递**：Agent 容器不持有任何高权限凭据；用户 token 由请求方透传（见 `05-security-and-auth.md` §6）。
4. **配置外部化**：Agent 的 LLM 密钥、DB 凭据全部走环境变量/密钥管理，避免重蹈原系统明文入库覆辙。
5. **不依赖原 HTTPS 口径**：Agent 调用后端时使用明确配置的内部 URL（HTTP 8080 或实际端口），不假设 8443；上线前用一次探活验证。
6. **规避 prod 构建陷阱**：若复用原 Compose，先修正 `backend/.dockerignore`（移除 `target` 排除）或改用 `Dockerfile`（源码构建版）再启动。
7. **独立持久化**：Agent 的会话/幂等/确认令牌用自己的 MySQL 库或 Redis 实例，不写入原 `mysql_data` 卷。

---

## 9. 待人工确认的问题（部署专项）

1. 是否曾真正执行过 `docker compose up`？在哪个环境（本地/服务器）？
2. `docker-compose.yml` 与 `docker-compose.prod.yml` 哪一个是团队实际使用的？
3. 生产环境下 backend 实际监听 8080 还是 8443？HTTPS 重定向是否生效？
4. 是否有 `.env` 实际文件（含真实口令）？存放位置？
5. `server.p12` 的口令与 `application.properties` 中配置项是否匹配？
6. `deepseek.api.key` 通过 `BackendApplication` 的 `@PropertySource` 从 classpath 加载（已确认），但值是明文写在 `application-deepseek.properties` 里——生产环境是否改用环境变量/密钥管理替换？（密钥轮换问题，见 09）
7. 数据库初始化 SQL 在新卷上是否能无错执行（`DROP INDEX` 问题）？
8. `https`、`backup_https`、`backup-main-before-https` 分支的最终取舍？
9. 是否有域名、公网 IP、云服务器 SSH 配置？（本文不记录任何凭据）
10. `add-aes-secure-storage.patch` 是否与部署安全相关，是否应应用？

---

**至此 00–10 全部文档完成。请回到 `README.md` 查看总索引与关键结论摘要。**


</details>
