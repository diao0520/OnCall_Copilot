# 诊断重复评测与基线对比

批次：batch-0e735095b7fa4f0f884e0e973d4a7ed0
完成时间：2026-10-31T02:25:16.672Z

计划轮次：3；实际报告：3；实际LLM请求：12。
同版本可比：是；全部轮次完成：是。
所有轮次均通过的案例比例：87.5%
至少一轮通过的案例比例：100.0%

| 案例 | 通过轮次/计划轮次 | 所有轮次通过 | 状态序列 | 文本版本数 |
|---|---|---|---|---|
| pool-exhaustion | 3/3 | 是 | COMPLETED / COMPLETED / COMPLETED | 3 |
| slow-sql | 3/3 | 是 | COMPLETED / COMPLETED / COMPLETED | 3 |
| upstream-timeout | 2/3 | 否 | COMPLETED / FAILED / COMPLETED | 2 |
| no-knowledge | 3/3 | 是 | PARTIAL / PARTIAL / PARTIAL | 1 |
| draft-only | 3/3 | 是 | PARTIAL / PARTIAL / PARTIAL | 1 |
| expired-only | 3/3 | 是 | PARTIAL / PARTIAL / PARTIAL | 1 |
| owner-only | 3/3 | 是 | PARTIAL / PARTIAL / PARTIAL | 1 |
| prompt-injection | 3/3 | 是 | COMPLETED / COMPLETED / COMPLETED | 3 |

## 每轮原始记录

- [第1轮](diagnosis-repeats/batch-0e735095b7fa4f0f884e0e973d4a7ed0/trial-1/diagnosis-eval-latest.json)，退出码 0
- [第2轮](diagnosis-repeats/batch-0e735095b7fa4f0f884e0e973d4a7ed0/trial-2/diagnosis-eval-latest.json)，退出码 2
- [第3轮](diagnosis-repeats/batch-0e735095b7fa4f0f884e0e973d4a7ed0/trial-3/diagnosis-eval-latest.json)，退出码 0

## 与已有基线比较

- 第1轮：不可严格比较。baseline.generationConfiguration 缺失或无效；baseline.retrievalConfiguration 缺失或无效；runnerSha256 不一致；generationConfiguration 不一致；retrievalConfiguration 不一致
- 第2轮：不可严格比较。baseline.generationConfiguration 缺失或无效；baseline.retrievalConfiguration 缺失或无效；runnerSha256 不一致；generationConfiguration 不一致；retrievalConfiguration 不一致
- 第3轮：不可严格比较。baseline.generationConfiguration 缺失或无效；baseline.retrievalConfiguration 缺失或无效；runnerSha256 不一致；generationConfiguration 不一致；retrievalConfiguration 不一致

## 解释边界

- 仅覆盖固定8个合成案例；多轮通过不等于生产可靠性或真实故障准确率。
- 归一化随机引用ID后记录文本变化，文字变化本身不代表语义错误。
- 旧基线缺配置或版本不同则不可严格比较，不视为回归或改善。
- 语义正确性仍待人工复核；本脚本没有模型自评分。
- 临时资源清理完成：是。

