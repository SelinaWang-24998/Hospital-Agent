# Hospital-Agent 文档资产

维护依据：当前仓库源码与已有审计。当前更新日期：2026-12-12。包含本地工作区实现，不等同于已发布版本。

| 模块 | 入口 | 范围 |
| --- | --- | --- |
| 原医院系统 | [codebase-audit/README.md](codebase-audit/README.md) | 保留原00–10结构，更新医院认证、接口、流程和风险 |
| 新增 Agent 服务 | [agent/README.md](agent/README.md) | 新增架构、实现边界、类清单与验证状态 |
| Agent 接口/工具 | [agent/02-api-and-tools.md](agent/02-api-and-tools.md) | 与原医院 API 分开维护 |
| 运营数据流程 | [agent/operations-data-pipeline.md](agent/operations-data-pipeline.md) | 实时分析与持久化日级 ETL 的实现、口径和边界 |
| 只读工具运行 | [runbooks/agent-read-tools.md](runbooks/agent-read-tools.md) | 参数、命令、验收 |
| 更新记录 | [CHANGELOG.md](CHANGELOG.md) | 已实现、验证与未完成事项 |

原仓库根 codebase-audit 保留不动作为迁移来源，后续文档维护在 docs。原审计历史内容折叠保存，当前正文优先；未重新核验的模块标记为历史依据，不暗示已全面安全验收。

用户要求：每次请求 commit 信息时，先按本次变更同步资产文档，再编写中文提交说明。具体工作流已写入根 AGENTS.md。此规则不表示自动提交或推送。
