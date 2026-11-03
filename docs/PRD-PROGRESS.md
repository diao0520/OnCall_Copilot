# PRD进度核对（2026-10-31）

依据根目录PRD V2.0第4、6、17～19、21节与当前源码/验收记录。当前为可运行的中期版本，尚未完成完整MVP。

| 阶段 | 当前实现 | 关键缺口 |
|---|---|---|
| I1 告警事件链路 | 签名接入、MySQL/Outbox、真实MQ、幂等聚合、Incident、真实企业微信自动通知 | 来源/规则管理、Owner路由、真实OAP联调、架构组件 |
| I2 历史知识库 | Markdown版本/权限/发布、真实Embedding/Milvus、Dense+关键词RRF、真实引用 | PDF/DOCX/TXT文件解析、Sparse/BM25、正式检索质量评测 |
| I3 Agent诊断 | 异步Session、报告/SSE、六工具协议/安全Guard/统一Evidence/固定计划，真实SELF与KB/LLM联通 | 外部业务监控实接、自适应Graph、检查点恢复及更完整预算 |
| I4 可靠处置闭环 | 可复用事务、幂等和审计基础 | 审批、工单、恢复验证、关闭约束、复盘审核回灌，核心业务未开始 |

## 不能混同的完成口径

- 当前为固定安全工具计划，FR-024的六工具协议/Guard和统一账本已实现，FR-023完整自适应Graph仍未实现。已有本机Metrics/Health/Deployment及知识四类真实证据；真实业务Prometheus/OAP/Loki尚未连接，不能称业务实时多源诊断已全部完成。
- Incident只支持认领/调查/缓解等现有迁移，恢复验证与RESOLVED/CLOSED闭环未实现。通用Markdown发布不能代替FR-031复盘流程。
- 8案三轮24/24是诊断工程/输出契约评测，不代表语义准确率，也未满足FR-021不少于50条RAG问题及Recall@K、MRR/nDCG和Dense/Sparse/Hybrid对比。关键词路径目前为SQL LIKE，不是BM25。
- 当前admin/operator Basic与范围鉴权有效，但完整账号/团队/RBAC、Token撤销、服务目录、来源/规则管理与路由未齐。
- 当前common+单Spring Boot应用，Gateway、Nacos、Redis、Spring AI Alibaba/Graph、Seata及原规格微服务拆分未实现。PRD允许先采用窄本地事务，但需明确取舍，不能宣称已完成原技术架构。
- 有requestId、健康检查和业务日志，完整Trace、MTTA/MTTR、运营看板和NFR容量/性能验收未齐；500req/s、P95、500SSE连接等没有全面达标证明。
- 最近完整后端239项、前端33单测/15浏览器测试通过，另有通知专项25项；不能换算成PRD96个TC全覆盖。

## 当前实际状态

企业微信已获授权正式启用，用户确认真实群收件；历史10条测试通知保留为SUPPRESSED并审计，新自动链路验证通知SENT/attempts1。MySQL、MQ、Milvus和Ollama已真实验证；外部模型API仅有配置/适配能力，未真实外部联调。

## 剩余工作判断

前两阶段核心链路已通，第三阶段是基础切片，第四阶段核心业务未开始。主体剩余为I3实时工具/证据/编排、整个I4，以及前两阶段管理能力和最终架构/验收补齐，不是仅剩部署收尾。没有37个FR及AC逐项验收表，不能给有依据的精确百分比或剩余日期。

建议顺序：服务目录与只读工具/Evidence → 受控诊断Graph与工具SSE → 人工审批和幂等工单 → 恢复验证与复盘回灌 → 多格式/管理能力/架构与完整验收。自动生产修复明确不属于MVP，不能把未做自动重启或任意SQL当作本期缺陷。
## 工具基础层进度更新（2026-10-31）

上述I3缺口中的六工具协议、Tool Guard、受控目标目录、统一Evidence、审计和工具SSE基础已补齐；SELF指标/健康/构建版本及知识路径已实测，HTTP监控连接器本地契约测试通过。外部Prometheus/OAP/Loki实际联调、多轮自适应Graph与检查点恢复仍待完成。现有诊断为固定安全计划，不能称完整Agent Graph。数据库现为33表279字段24外键；阶段仍为I3推进中，I4核心业务尚未开始。见[工具说明](READONLY-TOOLS.md)。