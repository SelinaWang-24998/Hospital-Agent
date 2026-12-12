# Agent 服务资产

更新时间：2026-12-11。`agent-service` 是独立 Spring Boot 服务，通过医院 HTTP API 复用原有业务，不直接访问医院数据库或 Redis，也不保存管理员凭证。

## 已实现模块

| 模块 | 实现 |
| --- | --- |
| 意图分析 | `POST /api/agent/intent` 将用户原文发送给 DeepSeek，返回受限意图、结构化参数和简短回复 |
| 多轮对话 | DeepSeek 组合十项患者工具，根据实际结果生成回复与操作选项。前端回传最近四个问题和查询条件 |
| 模型请求 | 使用独立 DeepSeek `RestClient`、配置的代理和 JSON 输出模式，校验意图白名单及返回字段 |
| 中文命令行客户端 | `agent-service/agent-intent.mjs` 将 JSON 请求体编码为 UTF-8，供 PowerShell 测试 |
| 患者业务工具 | 查号、查价和挂号，处理本人预约、候补及院方调整，查看本人通知摘要 |
| 医生号源状态 | 医生卡片先显示查询范围内可预约医生，再列满号可候补医生和暂无排班医生；满号时段可在卡片上确认候补 |
| 页面入口 | 电子病历、实名认证、个人资料、修改密码、挂号须知和科室导览 |
| 运营数据分析 | 管理员可按自然日分析排班和预约；源数据质量检查、指标计算及图表导出由医院后端与前端配合完成 |
| 院务运营周报 | 医院后端定时或按管理员指定日期回补日级科室指标，Agent 根据周报数据回答自然语言问题 |
| 医院 API 边界 | `HospitalApiClient` 只访问固定医院 API 路径，按请求透传用户凭证 |
| 数据保护 | 只读工具过滤医生联系方式、患者身份和预约备注等字段 |

意图识别由 DeepSeek 根据完整语句判断，提取科室、医生、症状或日期参数。意图接口仅返回识别结果，不自动执行医院查询工具或提交预约。

## 运行和测试意图

首次运行前，在 `agent-service/src/main/resources/application-local.yml` 配置自己的 DeepSeek API Key。可从 `application-local.example.yml` 复制模板。模板默认启用 `127.0.0.1:7890` HTTP 代理，请按本机代理地址调整。Agent 默认监听 `http://localhost:8090`。

在一个 PowerShell 窗口启动 Agent 服务：

```powershell
cd .\agent-service
mvn spring-boot:run
```

在另一个 PowerShell 窗口进入 `agent-service` 目录，用以下命令测试。将示例问题替换成需要验证的中文句子：

```powershell
node .\agent-intent.mjs '问题'
```

例如：

```powershell
node .\agent-intent.mjs '有什么科室啊'
node .\agent-intent.mjs '明天还有内科号儿吗'
node .\agent-intent.mjs '我预约了什么时候的号儿'
```

客户端会输出接口返回的 JSON。可检查 `intent` 和 `parameters` 是否符合输入含义。模型服务、API Key 或代理不可用时，客户端会显示 HTTP 错误或连接错误。

## 意图接口

本地自动化测试使用模拟 DeepSeek 响应。真实模型验证使用上述 Node 命令。意图类型、参数约定及示例见 [接口与患者工具清单](02-api-and-tools.md)。

## 患者身份与确认

科室、医生、可预约排班和挂号费可匿名查阅。患者专属工具要求当前 Bearer 凭证，由医院后端验证有效期、角色和数据归属。患者需在页面选择具体记录和操作并确认，医院服务负责最终提交。

科室结果保留树形结构，医生结果不返回电话和邮箱，预约结果不返回患者 ID、姓名和备注。当前工具返回完整列表，尚无分页或数量截断。

只读调试入口的参数、响应字段、错误和本地验证见 [只读工具手册](../runbooks/agent-read-tools.md)。医院后端的授权与联调状态见 [风险记录](../codebase-audit/09-risks-and-open-questions.md)。

运营数据分析与周报的数据来源、指标口径、质量规则和两种加载方式见[运营数据处理说明](operations-data-pipeline.md)。分析助手实时读取源表并返回结果；周报将每日结果写入 MySQL 汇总表。

## 会话和部署

登录患者的预约挂号问答由医院后端存入 MySQL。刷新或重新登录后加载最近 30 轮，可按页查看更早的问答。恢复的历史包含问题、回复和时间，继续提问时带上最近四个问题。操作卡片及确认码由实时查询生成。后端启动时执行幂等建表脚本 `db/agent-chat-history.sql`；脚本依赖医院用户表已存在。

## 当前变更说明（2026-12-11）

- 患者 Agent 查询和操作能力通过当前患者 Bearer 凭证转发至医院 API。取消预约、修改备注、院方改期确认、确认知悉停诊、加入和取消候补均要求一次性确认码，并在提交前重新读取目标记录校验状态。
- 登录患者的完整问答由医院后端按 JWT 用户 ID 隔离保存。历史接口关闭缓存；问答文本保存失败时当前回复仍返回页面，并标记记录状态。
- 修改密码从已登录个人资料进入，使用医院原有修改密码接口；改密页要求旧密码及新密码。
- 医生号源卡片对重复候补排班按 waitId 合并展示，合并重复记录上的操作确认码。
- 本轮代码的数据库及真实模型联调尚未验证；详见 [变更记录](../CHANGELOG.md) 与 [风险记录](../codebase-audit/09-risks-and-open-questions.md)。

## 测试完整查询

重启新版 Agent，并启动医院后端；若使用 HTTPS，按部署环境配置 Java 信任库。在 `agent-service` 目录运行：

```powershell
node .\agent-chat.mjs '有什么科室啊'
node .\agent-chat.mjs '内科有什么专家'
node .\agent-chat.mjs '明天还有内科号儿吗'
```

`status=completed` 表示查询完成，真实结果在 `data`；`needs_clarification` 表示需要补充条件，候选项在 `candidates`。原有 `node .\agent-intent.mjs '问题'` 仍只测试意图。本人预约的登录凭证输入方法见[运行手册](../runbooks/agent-read-tools.md)。
