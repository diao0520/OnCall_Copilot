# 只读工具与统一 Evidence

本轮完成服务目标目录、六类只读工具协议、工具执行账本、统一证据和固定安全诊断计划。它是 I3 工具/Evidence 基础层，不是完整自适应 Agent Graph、审批或恢复验证引擎。

## 已连接与未连接

| 工具 | 当前本机状态 | 来源与限制 |
|---|---|---|
| query_metrics | 真实当前 JVM 堆内存快照 | SELF；PARTIAL/CURRENT_SNAPSHOT_ONLY，不冒充10分钟历史指标 |
| health_check | 真实注册的 /actuator/health | SELF；当前状态不等于历史恢复验证 |
| get_deployment | 真实构建版本与进程启动时间 | SELF；不能据此断言发布者或部署变更历史 |
| search_knowledge | 已发布授权知识检索 | 原Dense/关键词路径，绑定文档/版本/切片 |
| query_traces | 连接器已实现，本机OAP未配置 | 返回NOT_CONFIGURED，没有编造Trace |
| search_logs | 连接器已实现，本机Loki未配置 | 返回NOT_CONFIGURED，没有编造日志 |

HTTP指标支持Prometheus固定query_range；本机没有真实Prometheus，SELF指标可用。远端Prometheus/Loki/SkyWalking只通过本地HTTP契约测试，不宣称真实业务平台已连通。

## 配置与接口

本机已开启ONCALL_TOOLS_ENABLED=true，登记oncall-alert-service/dev的SELF目标，健康地址固定为本机8080。SELF必须是当前应用名和配置环境，不能拿OnCall JVM的指标冒充order-service的数据。

管理员可在事件详情→AI诊断→服务工具目标配置中管理；普通用户不能配置URL。GET/POST `/api/v1/tool-targets`按service/environment保存，更新需expectedVersion；变更记TOOL_TARGET_UPDATED审计。HTTP目标必须为服务端ONCALL_TOOLS_ALLOWED_HOSTS列出的明确IP字面量；默认空，DNS主机名不允许，避免重解析绕过。健康路径只允许/actuator/health、/health、/healthz，禁止userinfo/query/fragment、metadata/link-local地址和跳转。外部接口认证尚未支持，不得把密钥塞入URL。

每次执行先复核Incident权限、目标启用及版本；请求时间窗最多30分钟，拒未来，limit最多100，指标selector固定，日志词按字面量转义。HTTP完整响应5秒截止、最多256KiB；工具层另有有界线程池和5秒预算。调用不包数据库长事务，只有开始/完成记账短事务。

GET `/api/v1/diagnoses/{id}/tool-calls`返回调用阶段/状态/窗口/实际观测/单位/耗时；GET `/evidence`（同诊断路径）返回统一证据。数据源origin与调用status分别显示；未配、超时、失败不能算成功，无结果时界面标明无可用观测。日志、Trace与目标配置摘要需脱敏，不保存原始服务响应正文。

## 诊断与撤回

开启工具时固定计划为知识检索与最多5类观测，最多每工具1次；全部有审计和阶段SSE。它不包含模型自主多轮选择或检查点恢复，后续可在此协议上扩展Graph。存在未配置/失败/仅快照的工具时返回PARTIAL，仍可查看已有证据和报告；无知识继续返回人工核查清单，不调用模型猜根因，但可展示已读取的工具事实。

有知识和工具证据时使用incident-readonly-evidence-v1，Schema只列本次真实引用ID；模型只输出原4个结构字段，knowledgeSources/toolSources由服务端生成。toolInputEvidenceIds记录实际送入模型的全部工具输入，不能只复核模型挑选引用的部分；任一输入失效后整份报告隐藏。知识授权按活动发布版本/有效期独立复核，目标禁用不会误撤仍授权的知识引用。

取消后停止下一工具；迟到响应不能恢复结果。Session失败、取消、租约过期和调用后权限撤销均结束RUNNING账本，保存安全码并清空未授权观察。锁顺序统一session→call。工具关闭时维持旧知识报告5字段契约；旧评测脚本明确关闭工具，避免更换评分分母。

## 验证结果

后端293项全通过，0失败/错误/跳过，行覆盖4027/4504=89.41%；前端42项单测、17项模拟浏览器测试通过。真实脚本 `node scripts/tool-evidence-real-smoke.mjs`使用独立H2、18096/15178、随机Milvus集合，实测真实JVM/健康/构建版本、Embedding/Milvus、本地LLM和浏览器；目标禁用后整报告和观测隐藏、operator越权拒绝。当前工具不全，真实报告正确标PARTIAL。测试未读取.env、未碰生产8080/MySQL、未发企业微信，临时资源已清理。

详见 [真实验收](verification/tool-evidence-real-smoke.json)、[开发验证](verification/readonly-tools-development.json)、[数据库](verification/tool-evidence-database.json)。V15/V16新增tool_target/tool_call/tool_evidence，实际项目表33张、字段279、外键24，全部InnoDB及中文注释。后端已更新并保持正式通知开启，本轮未创建新生产告警或群消息。

远端真实联调仍需登记业务服务和其Prometheus、SkyWalking OAP、Loki地址及服务映射；OAP时区通过ONCALL_TOOLS_SKYWALKING_ZONE配置，默认UTC。未接通前始终诚实返回未配置。

## 协议依据

[Prometheus API](https://prometheus.io/docs/prometheus/latest/querying/api/)、[Loki HTTP API](https://grafana.com/docs/loki/latest/reference/loki-http-api/)、[SkyWalking查询协议](https://github.com/apache/skywalking-query-protocol/blob/master/trace.graphqls)。连接器固定查询模板，不接受自由PromQL、LogQL、GraphQL或任意URL。