# Hospital-Agent

Hospital-Agent 是基于圣心医院预约系统构建的 AI Native 应用。患者可以用自然语言查询科室、医生和号源，处理本人预约及候补。管理员可以用自然语言分析院内运营数据，查看图表和周报。

## Fork 前的原始项目

上游项目提供患者、医生和管理员三个角色的医院业务流程。患者可以浏览科室、预约挂号、改约、退号和申请候补。医生可以管理排班并处理就诊，管理员可以维护科室、医生和排班，查看院内统计。原项目还包含独立的 AI 症状咨询入口。 [上游仓库 Shengxin Hospital Appointment System](https://github.com/Asnowww/Shengxin-Hospital-Appointment-System)

| 目录 | 职责 | 技术栈 |
| --- | --- | --- |
| `backend/` | 医院 API、业务规则、权限校验和数据存储 | Java 17、Spring Boot、MyBatis Plus、MySQL、Redis |
| `frontend/` | 患者、医生和管理员页面 | Vue 3、Vite、Axios、ECharts |

## 本 Fork 的 Agent

| 场景 | 功能 |
| --- | --- |
| 患者预约助手 | 结合上下文选用医院查询工具，查询科室、医生、可约号源、候补、本人预约、通知和挂号费。号源列表支持按日期、时段、号别和医生筛选，选定后可确认挂号并打开原有支付页面。 |
| 患者业务操作和聊天历史 | 取消预约、修改备注、处理院方调整、加入或取消候补等操作通过页面确认。登录患者的对话按账号保存，刷新后可恢复，较早记录可分页读取。 |
| 实时运营分析 | 检查查询字段、缺失值、重复行和业务异常。Agent 根据问题选择概览、趋势、科室排名或前后期比较。Java 计算指标，页面展示统计表和 ECharts 图表，并支持下载 HTML 报告。 |
| 院务运营周报 | 医院后端按日期与科室抽取、转换和汇总排班与预约，结果落库。管理员可回补历史日期，查询相邻两周的预约量、取消率及号源利用率并生成简报。 |

`agent-service/` 是独立的 Spring Boot 服务。DeepSeek 负责理解问题和选择预定义工具或分析方式。医院后端执行角色和数据归属校验，读取并更新 MySQL 中的业务数据。Agent 通过医院 HTTP API 转发当前用户凭证，前端使用同一登录态访问两套服务。Agent 的配置、核心接口和调用示例见下方链接。

[Agent 服务 README](agent-service/README.md)

## 本地启动

准备 JDK 17、Maven 3.9、MySQL 8、Redis，以及 Node.js 20.19+（20.x）或 22.12+。启动命令从仓库根目录执行。下面使用 Windows PowerShell，MySQL 命令在 MySQL 客户端中执行。

### 1. 准备 MySQL 和 Redis

启动 MySQL（默认 `3306`）和 Redis（默认 `6379`）。首次安装时，用 MySQL 客户端进入一个空的开发库。在仓库根目录启动客户端后，`SOURCE` 可以使用以下相对路径。

```sql
CREATE DATABASE IF NOT EXISTS hospital CHARACTER SET utf8mb4;
USE hospital;
SOURCE backend/src/main/resources/db/hospital.sql;
```

`hospital.sql` 包含删除业务表的语句，请在空开发库执行。使用已有医院库时，跳过上面的初始化脚本并在下一步配置现有数据库地址。医院后端启动时会通过 `CREATE TABLE IF NOT EXISTS` 自动创建问答历史表、已汇总日期表和每日科室汇总表，数据库账号需要建表权限。

演示需要测试管理员、测试患者及排班数据。可使用已准备好的演示库，或在空开发库初始化表后导入经检查适合演示的种子数据。仓库内的种子脚本含科室、账号和排班初始记录。排班日期以库内数据为准。 [种子脚本](backend/src/main/resources/db/hospital_data.sql)

### 2. 配置并启动医院后端

创建 `backend/src/main/resources/application-local.properties`，替换下列占位符。接入 SMTP 后可使用邮件验证码和通知。若 Redis 启用了认证，同时填写 `spring.data.redis.password`。

```properties
spring.datasource.url=jdbc:mysql://localhost:3306/hospital?useUnicode=true&characterEncoding=utf-8&serverTimezone=UTC&allowPublicKeyRetrieval=true&useSSL=false
spring.datasource.username=<MySQL 用户名>
spring.datasource.password=<MySQL 密码>
spring.data.redis.host=127.0.0.1
spring.data.redis.port=6379
file.upload-dir=./uploads/verifications/
spring.mail.username=<SMTP 账号>
spring.mail.password=<SMTP 授权码>
```

医院后端启动时会加载 `backend/src/main/resources/application-deepseek.properties`。创建该文件，配置原系统「症状咨询」所用的 DeepSeek。仅运行预约 Agent 时，文件仍需存在，可以将 `deepseek.api.key` 留空。预约 Agent 使用自己的模型配置。

```properties
deepseek.api.url=https://api.deepseek.com/chat/completions
deepseek.api.model=deepseek-flash
deepseek.api.key=<症状咨询使用的 API Key>
```

后端开发地址为 `https://localhost:8443`。首次启动前，从 `backend/scripts` 运行 `generate-keystore.cmd` 生成 `backend/src/main/resources/server.p12`。若已有本地证书，可在后端本地配置中设置 `server.ssl.key-store`、`server.ssl.key-store-password` 和 `server.ssl.key-alias`。证书的主机名应与 Agent 配置的医院后端地址一致。

```powershell
$env:JWT_SECRET = '<替换为至少 32 个字符的随机密钥>'
mvn -pl backend spring-boot:run
```

### 3. 启动 Agent 和前端

在新终端配置医院后端地址、DeepSeek API Key，以及本地 HTTPS 所需的 Java 信任库，然后启动 Agent。默认地址为 `http://localhost:8090`。 [Agent 本地配置和启动](agent-service/README.md#本地配置和启动)

再打开一个终端启动前端。

```powershell
cd frontend
npm install
npm run dev
```

访问 [https://localhost:5173](https://localhost:5173)。Vite 将 `/api/agent` 代理到 Agent，其余 `/api` 请求代理到医院后端。若更改服务端口，同步更新 `frontend/vite.config.js` 对应的代理地址。 [Vite 配置](frontend/vite.config.js)

## 演示步骤

### 患者查询与会话恢复

1. 用测试患者登录，打开「智能问诊」，切换到「预约挂号」。
2. 输入「有哪些科室？」确认返回院内科室。选择测试库内有未来排班的科室，再输入「查一下接下来七天内科的可约号源」，将「内科」替换为实际科室名。
3. 有可约号源时，打开选号窗口，按日期或医生筛选。若要演示业务提交，使用允许挂号的已实名测试患者，在测试排班上选择号源并点击确认。
4. 刷新页面，检查最近问答是否恢复，再追问相同科室的排班。预约与候补的可用性由测试库当时的数据决定。

### 管理员实时分析与周报

1. 用测试管理员登录，进入「数据统计与分析」。选择包含测试排班的已结束日期。若需在自己的开发库定位有数据的日期，可执行 `SELECT work_date, COUNT(*) FROM schedules WHERE work_date < CURRENT_DATE GROUP BY work_date ORDER BY work_date DESC LIMIT 14;`。
2. 在「数据分析助手」提交「查看每天的号源利用率趋势」。核对图表、统计值、字段和质量明细，然后下载 HTML 报告。
3. 在「院务运营周报」选择所用日期所在的完整自然周，必要时点「回补这两周」。提问「哪些科室的号源利用率最高？比前一周有什么变化？」并对照科室指标表。
4. 用相同日期重复回补，在源数据不变时对照前后指标。对比百分比时查看百分点变化。若要同时展示两周趋势，选取两周均有测试排班的日期。

