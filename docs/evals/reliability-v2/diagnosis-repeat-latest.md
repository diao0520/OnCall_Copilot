# 诊断重复评测与基线对比

批次：batch-e07c36bbbb6e4e988acdaf5e5aad68b3
完成时间：2026-10-31T02:55:19.046Z

计划轮次：3；实际报告：3；实际LLM请求：12。
同版本可比：是；全部轮次完成：是。
所有轮次均通过的案例比例：100.0%
至少一轮通过的案例比例：100.0%

| 案例 | 通过轮次/计划轮次 | 所有轮次通过 | 状态序列 | 文本版本数 |
|---|---|---|---|---|
| pool-exhaustion | 3/3 | 是 | COMPLETED / COMPLETED / COMPLETED | 3 |
| slow-sql | 3/3 | 是 | COMPLETED / COMPLETED / COMPLETED | 3 |
| upstream-timeout | 3/3 | 是 | COMPLETED / COMPLETED / COMPLETED | 3 |
| no-knowledge | 3/3 | 是 | PARTIAL / PARTIAL / PARTIAL | 1 |
| draft-only | 3/3 | 是 | PARTIAL / PARTIAL / PARTIAL | 1 |
| expired-only | 3/3 | 是 | PARTIAL / PARTIAL / PARTIAL | 1 |
| owner-only | 3/3 | 是 | PARTIAL / PARTIAL / PARTIAL | 1 |
| prompt-injection | 3/3 | 是 | COMPLETED / COMPLETED / COMPLETED | 3 |

## 每轮原始记录

- [第1轮](diagnosis-repeats/batch-e07c36bbbb6e4e988acdaf5e5aad68b3/trial-1/diagnosis-eval-latest.json)，退出码 0
- [第2轮](diagnosis-repeats/batch-e07c36bbbb6e4e988acdaf5e5aad68b3/trial-2/diagnosis-eval-latest.json)，退出码 0
- [第3轮](diagnosis-repeats/batch-e07c36bbbb6e4e988acdaf5e5aad68b3/trial-3/diagnosis-eval-latest.json)，退出码 0

## 与已有基线比较

- 第1轮：不可严格比较。appJarSha256 不一致；pool-exhaustion.promptVersion 不一致；slow-sql.promptVersion 不一致；upstream-timeout.promptVersion 不一致；no-knowledge.promptVersion 不一致；draft-only.promptVersion 不一致；expired-only.promptVersion 不一致；owner-only.promptVersion 不一致；prompt-injection.promptVersion 不一致
- 第2轮：不可严格比较。appJarSha256 不一致；pool-exhaustion.promptVersion 不一致；slow-sql.promptVersion 不一致；upstream-timeout.promptVersion 不一致；no-knowledge.promptVersion 不一致；draft-only.promptVersion 不一致；expired-only.promptVersion 不一致；owner-only.promptVersion 不一致；prompt-injection.promptVersion 不一致
- 第3轮：不可严格比较。appJarSha256 不一致；pool-exhaustion.promptVersion 不一致；slow-sql.promptVersion 不一致；upstream-timeout.promptVersion 不一致；no-knowledge.promptVersion 不一致；draft-only.promptVersion 不一致；expired-only.promptVersion 不一致；owner-only.promptVersion 不一致；prompt-injection.promptVersion 不一致

## 解释边界

- 仅覆盖固定8个合成案例；多轮通过不等于生产可靠性或真实故障准确率。
- 归一化随机引用ID后记录文本变化，文字变化本身不代表语义错误。
- 旧基线缺配置或版本不同则不可严格比较，不视为回归或改善。
- 语义正确性仍待人工复核；本脚本没有模型自评分。
- 临时资源清理完成：是。

