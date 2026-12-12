# Agent 接口与患者工具清单

## 管理员运营数据分析

`POST /api/agent/operations-analysis` 接收 `question` 和可选的 `from`、`to`。日期留空使用上一个完整自然周，问题留空生成概览。医院后端核验管理员身份并返回数据质量报告与科室日汇总。Agent 可选择指标概览、逐日趋势、科室排名或前后期比较。返回的统计数值、图表数据和结论均由服务端基于通过检查的数据计算。

管理员进入「数据统计与分析 → 数据分析助手」运行分析，也可下载包含图表、结果、结论和质量明细的 HTML 报告。质量检查覆盖排班和预约记录，字段名称与类型来自 JDBC 元数据。缺失、重复和异常记录按质量报告中的计数排除。号源利用率与取消率用汇总分子除以汇总分母，分母为零时留空。分析读取源数据，周报读取按日汇总数据。

本功能属于请求触发的实时分析：后端读取源表并在内存中校验和汇总，结果返回页面；不会将这次分析写入目标汇总表。与周报的持久化日级 ETL 区别见[运营数据处理说明](operations-data-pipeline.md)。

## 管理员运营周报

`POST /api/agent/operations-weekly/chat` 接收 `question` 和可选 `weekStart`。Agent 使用管理员当前凭证读取医院周报。DeepSeek 从问题提取周次、指标、排序、科室和条数，并从实际数据中选择关注点。服务端计算排名和环比差值。响应包含 `reply`、`report` 和 `findings`。操作流程见 [院务运营周报手册](../runbooks/operations-weekly.md)。

周报底层由医院后端的定时/回补任务抽取源数据，按日清洗汇总后幂等写入 MySQL；周报接口只读汇总表。详见[运营数据处理说明](operations-data-pipeline.md)。

登录患者查询可预约排班时，结果含 confirmToken。点击具体卡片后以同一 Bearer 凭证调用 `POST /api/agent/appointments/confirm`，JSON 仅传 confirmToken。确认码两分钟有效，单实例内一次消费。Agent 复查排班，医院校验患者身份并创建预约。成功返回 appointmentId，前端打开医院支付弹窗。

预约挂号对话将排班列表汇总为条数并打开选择弹窗。日期、时段、号别和医生筛选项按当前查询结果联动；选定唯一排班后确认预约。关闭弹窗后可从原查询消息重新打开。列表目前一次返回全部匹配排班，尚未分页。

## 对话工具

正式对话通过 DeepSeek 的 tools/tool_calls 选择和组合十项工具，每轮最多执行六次。模型根据工具摘要生成 reply 和 options。最后一项结果在 data，前序结果在 related。预约、候补和通知明细由患者页面展示，模型接收查询范围、计数及预约页的就诊星期。

`POST /api/agent/chat` 接收 `{ "message": "..." }`，可选 `Authorization: Bearer <当前患者JWT>`。原文交给 DeepSeek；凭证仅传给医院接口，不发给模型。

响应结构：

```json
{
  "code": 200,
  "status": "completed",
  "intent": "query_departments",
  "parameters": {},
  "reply": "未查询到符合条件的科室（包含下属科室）。",
  "data": [],
  "candidates": []
}
```

上例表示医院实际返回空目录。查询完成的 `status` 为 `completed`；缺参、名称歧义、查无指定实体、日期不清楚或超出范围时返回 `needs_clarification`，`reply` 说明需补充什么，`candidates` 给出匹配项，`data` 为空。查询失败按 HTTP 错误返回，不伪装为完成。

| 意图 | 编排方式 |
| --- | --- |
| query_departments | 读取真实科室树；无名称列出全树，有名称返回匹配科室及其子树 |
| query_doctors | 按科室（含下属科室）或姓名查询 `/api/doctor/list`，并按查询日期范围附加可预约排班和满号候补时段。查询日期默认今天起 7 天。医生卡片按可预约、已满可候补、暂无排班分组。满号时段携带患者确认码。聊天工具将医生公开简介和最多三个时段摘要交给模型，优先推荐有号源的医生。 |
| query_available_schedules | 科室名解析为真实 ID，父科室逐个查询全部后代并按 scheduleId 去重；医生姓名从医生目录解析，重名时追问，指定科室时在科室范围内匹配 |
| query_appointment_records | 只透传当前请求的 Bearer 凭证，调用本人预约工具 |
| manage_appointments | 从本人预约中筛选可处理的记录。action 可选 cancel、reschedule、edit_notes、pay、review_changes。院方改期可接受或拒绝，停诊可确认知悉 |
| query_waitlist_schedules | 查询已满排班和剩余候补名额，可按科室、医生、日期筛选。患者选择具体排班后确认加入 |
| query_waitlist_records | 查询本人候补记录及排队位置。等待中的记录可取消 |
| query_notifications | 查询本人院内邮件通知的标题、时间和发送状态 |
| query_fees | 查询公开的号别与挂号费 |
| open_patient_page | 提供个人资料、实名认证、电子病历、修改密码、挂号须知或科室导览的固定页面入口 |
| unknown | 返回模型澄清回复，不查询医院 |

实体名称先做精确匹配，再做包含匹配；多个候选不擅自选择。这只用于匹配模型提取的名称与医院目录，用户原文的意图仍完全交给 LLM。代码不采用模型给出的 deptId、doctorId、patientId、凭证或 URL。使用到的医院 ID 必须为合法正整数。

模型参数类型异常返回 HTTP 502。查询可预约排班时需要科室或医生，已满排班可按日期直接浏览。日期省略时默认从今天起查七天，结束日期最晚为今天后第 29 天。症状导诊按本院目录给出科室选项。

聊天请求的 context 携带最近四个问题、科室、医生、日期、选项及翻页条件。预约工具支持 recordGroup、recordOrder、就诊日期区间和 limit。默认查询今天起已预约成功的记录，按就诊时间升序；历史、指定状态和按创建时间倒序可显式指定。total 是筛选后的条数。Agent 用本人的预约记录处理游标，向模型提供筛选条件、计数和当页就诊星期，页面展示预约详情。医生推荐按本次医院目录和号源校验 ID，按有号可约优先分组。

测试命令（在 `agent-service` 中）：`node .\agent-chat.mjs '问题'`。只测试意图仍用 `node .\agent-intent.mjs '问题'`。登录凭证的环境变量用法见[只读工具手册](../runbooks/agent-read-tools.md)。

## 登录患者的对话记录

`POST /api/agent/chat` 完成一轮问答后，将问题和回复通过医院接口保存到当前患者账号。响应头 `X-Agent-History-Id` 为已保存记录的 ID。写入结果待确认时，响应仍包含本轮回复，并通过 `X-Agent-History-Status: unavailable` 通知页面。

患者页面使用 `GET /api/patient/agent-history` 获取历史，每页最多 30 轮并按时间正序展示。返回 `turns` 与 `nextBefore`，使用 `before` 参数读取更早的记录。身份由医院校验当前 JWT 后确定。数据包含问答文本和服务器记录时间，登录凭证、工具结果和确认码不持久化。

## 患者确认

预约使用 `POST /api/agent/appointments/confirm`。取消预约、修改备注、接受或拒绝院方改期、确认知悉停诊、加入或取消候补使用 `POST /api/agent/actions/confirm`。对应卡片的 `actionTokens` 将操作名映射到确认码。请求体使用 `{"confirmToken":"…"}`，修改备注另传最多 255 字的 `details`。两个确认入口使用当前 Bearer 凭证、单实例两分钟有效的一次性凭证和提交前复查。确认过期、属于其他凭证或目标状态已变更时返回 HTTP 409。

改约和支付在对话中打开医院原有弹窗，患者选择新号源或支付方式并确认。医院后端校验患者身份、记录归属和执行条件。Agent 工具调用只生成操作选项。确认结果来自具体医院业务接口。

## 意图分析

`POST /api/agent/intent` 接收 `{ "message": "..." }`，返回 `intent`、`parameters` 和 `reply`。有效输入原文会交给 DeepSeek 分析。意图仅允许 `query_departments`、`query_doctors`、`query_available_schedules`、`query_appointment_records` 或 `unknown`。该接口返回识别结果，不自动执行医院查询工具，也不提交预约。

需要配置 DeepSeek API Key，并启动 Agent 服务。进入 `agent-service` 目录后，在 PowerShell 运行以下命令测试意图。客户端会将请求体编码为 UTF-8：

```powershell
node .\agent-intent.mjs '问题'
```

例如：

```powershell
node .\agent-intent.mjs '有什么科室啊'
node .\agent-intent.mjs '明天还有内科号儿吗'
```

模型返回包含 `code`、`intent`、`parameters` 和 `reply` 的 JSON。若 `message` 只含问号和空白，接口返回 HTTP 400，并提示检查请求编码。直接调用 HTTP API 时也必须使用 UTF-8。

通过输入校验后，Agent 将原文交给 DeepSeek，并校验返回的意图和 JSON 结构。所有有效请求均需要可用的 DeepSeek 配置。模型响应结构无效时返回 HTTP 502。

| 用户表达 | 意图 | 参数 |
| --- | --- | --- |
| 有什么科室啊 | `query_departments` | `{}` |
| 内科 | `query_departments` | `departmentKeyword` 为“内科” |
| 内科有什么专家 | `query_doctors` | `departmentKeyword` 为“内科” |
| 明天还有内科号儿吗 | `query_available_schedules` | `departmentKeyword`、`startDate`、`endDate` |
| 我预约了什么时候的号儿 | `query_appointment_records` | `{}` |
| 感冒了挂什么号啊 | `query_departments` | `symptom` 为“感冒” |
| 医生，我头痛 | `unknown` | `symptom` 为“头痛”，回复询问是否需要科室指引 |
| 导医台在哪儿 | `unknown` | `{}` |

明确提到的科室和医生用 `departmentKeyword`、`doctorKeyword` 表示。模型按医院时区 Asia/Shanghai 解析号源日期，单日查询的 `startDate` 和 `endDate` 相同。

更新时间为 2026-12-10。Agent 默认监听 http://localhost:8090。医院接口见 [原接口资产](../codebase-audit/02-api-inventory.md)。

| GET路径 | 工具/用途 | 参数 | 身份 | 医院上游 |
| --- | --- | --- | --- | --- |
| /api/agent/health | 健康检查 | 无 | 匿名 | 无 |
| /api/agent/integration/departments | 旧联通探针（已注释停用） | 不可用 | - | - |
| /api/agent/tools/departments | query_departments | 无 | 可匿名 | /api/departments/all |
| /api/agent/tools/doctors | query_doctors | deptId正整数必填 | 可匿名 | /api/doctor/dept/{deptId} |
| /api/agent/tools/schedules | query_available_schedules | deptId或doctorId至少一个；startDate/endDate可选 | 可匿名 | /api/patient/schedules/available |
| /api/agent/tools/my-appointments | query_appointment_records | 不接受任何查询参数 | 患者JWT，由医院验证 | /api/patient/appointment/list |

日期格式yyyy-MM-dd，Asia/Shanghai；startDate默认今天，endDate默认startDate+6天。整个范围必须落在今天至今天+29天，结束不能早于开始。靠近范围末尾时应显式提供合法endDate。

工具成功：`{"code":200,"tool":"query_departments","data":[]}`。健康检查为纯文本；旧探针保留医院原始JSON字符串，未使用新工具字段白名单。正式对话通过 `/api/agent/chat` 调用工具，患者通过 `/api/agent/appointments/confirm` 确认预约。

## 输出字段

- 科室：deptId、parentDeptId、deptName、building、floor、room、递归children。
- 医生：doctorId、deptId、doctorName、deptName、title、bio。
- 排班：scheduleId、doctorId、doctorName、doctorTitle、deptId、deptName、roomId、roomName、workDate、timeSlot、timeSlotName、appointmentTypeId、appointmentTypeName、availableSlots、status。
- 本人预约：appointmentId、doctorName、doctorTitle、deptName、building、roomName、typeName、appointmentTime、bookingTime、status、feeOriginal、feeFinal。

缺失字段不补造；data必须是数组，空数组表示医院真实返回无结果。当前未校验每一项的完整字段类型，未限制结果数量。

## 错误契约

新工具错误返回 `{"code":HTTP状态,"message":"脱敏说明"}`，不包含data。

| 条件 | HTTP |
| --- | --- |
| 缺少/非法参数、日期越界、本人预约带查询参数 | 400 |
| 私人工具缺少非空Bearer凭证、医院HTTP401 | 401 |
| 医院HTTP403 | 403 |
| 医院HTTP404 / 429 | 404 / 429 |
| 连接或证书错误、无法解析响应、上游其他HTTP错误 | 502 |
| 识别到HTTP/Socket超时 | 504 |

医院HTTP200时仍检查Result.code：200成功且data为数组；400/401/403转相应HTTP错误；其他业务code转502。医院业务code与HTTP状态是两个独立层级，不能混淆。

院内角色与资源归属只由医院后端决定，Agent不会根据未验证的JWT解码结果授权。用户凭证不会添加到模型请求。模型响应只接收受限意图和 JSON 参数，不自动执行写操作。

推荐医生时，聊天响应的 `parameters.recommendedDoctorIds` 按推荐顺序返回经本轮医生目录核对的 ID。预约挂号页按此顺序展示医生卡片，点击姓名展开院内简介，右侧“挂号”进入该医生的排班页。
