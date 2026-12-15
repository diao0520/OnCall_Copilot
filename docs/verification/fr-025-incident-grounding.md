# FR-025 Incident 报告证据验证

日期：2026-11-21。

## 复现

查看根目录 PRD 的 FR-025、`BUSINESS-CLOSURE.md` 和 `rag-generation-comparison-v2.json`。独立生成评测用于选取“主题相关材料不足以回答”和“引文能定位但无法证实断言”两类场景。实际复现走 `DiagnosisFlowTest#revokedKnowledgeHidesWholeReportAndEvidence` 的创建 API、Worker 和详情回读。仅发布相关 Runbook、未采集 Incident 专属观测时，旧逻辑仍将模型响应写为 `COMPLETED`。

## 自动契约

Java 21 下，在仓库根目录运行：

```text
mvn -q -pl alert-service -am "-Doncall.build.directory=.build-fr025" "-Dtest=Diagnosis*Test,Tool*Test,ReadOnlyToolConnectorTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

契约覆盖证据为空、Runbook 引文、指标来源和各字段篡改、未知及跨会话 ID、生成前知识版本失效、生成中工具证据过期、回读撤权、历史格式与 SSE 重连。最终后端运行启用真实模型试验开关，共通过 185 项，其中 2 项为报告抽样，1 项为工具规划抽样。前端在 `oncall-web` 运行 `npm test`、`npm run typecheck` 和 `npm run e2e -- e2e/diagnosis.spec.ts`，116 个单测、9 个浏览器测试通过，类型检查通过。

## 真实模型抽样

启动项目已有 Ollama 0.40.13 后，设置 `ONCALL_REAL_MODEL_TEST=true`，沿用上面的 Maven 命令并将 `-Dtest` 改为 `DiagnosisToolsFlowTest#sampleActualLocalModelThroughIncidentApi`。诊断通过 Spring Boot 的 Incident API 和数据库执行，生成使用 `qwen3:1.7b`，采集数据由测试连接器控制。

- 首轮 Runbook 样本把模拟堆内存值 `100` 和模拟健康状态 `UP` 写入建议。第二份指标样本达到输出上限，返回 `FAILED / LLM_INCOMPLETE_OUTPUT`。据此移除模型上下文中的模拟观测，缩短生成契约，并让服务端直接保留有证据的指标。抽样回归检查模拟字段不进入报告以及正确保留 2% 指标。
- 修复后两类样本均返回 `PARTIAL / DIAGNOSIS_EVIDENCE_INSUFFICIENT`，都有缺失项，无证据样本没有已确认事实。

## 人工复核

- Runbook 样本提出连接池配置假设，未绑定 Incident 证据，面板显示待验证。“核查日志”是下一步检查。现有 Runbook 仅提供一般排查背景，这份样本没有采用知识摘录。
- 指标样本的 `request_error_rate = 2%` 与证据 API 中同会话监控条目的来源、服务、窗口、实际观测时间、指标值和单位一致。观测时间略晚于查询窗口上界，样本只能据此确认采集值。连接池配置假设仍需要连接池等待数、连接超时日志或链路，以及反例才能评估归因。
- 程序可以判定引用是否在本次授权输入中、字段是否一致以及摘录是否逐字存在。引用与自由文本之间的因果关系、信号相关性、窗口代表性仍由人工判断。新报告按 `PARTIAL` 保留这些待验证项。已有合法历史报告继续按回读门禁展示。
