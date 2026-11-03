# 结构化输出可靠性改造结果

本轮完成固定安全原因码、真实引用Schema约束与Prompt v2，并按原题库和评分器重新运行三轮。

| 项目 | 结果 |
|---|---|
| 新版三轮案例槽位 | 24/24通过 |
| 新版三轮均通过案例 | 8/8 |
| 真实LLM请求 | 12次，每生成案例每轮仅1次 |
| 无证据/草稿/过期/私有知识 | 12次PARTIAL，均零LLM调用 |
| 后端回归 | 239项通过，行覆盖90.45% |
| 前端回归 | 33项单测、15项浏览器测试通过 |
| 旧基线 | 23/24，旧失败原样保留 |
| 企业微信/外部模型API | 关闭/未调用 |

## 改动

- 12类固定原因码区分JSON、字段、数组、文本、枚举、步骤和引用问题；消息不含原文或解析器异常。
- schema只允许本次授权引用ID，限制引用唯一性、数量和步骤范围；生成1个原因、2个步骤、1到2项限制。
- 服务端原校验继续独立执行，未接受虚构引用，也不自动修补字段或隐式重试。
- 补上步骤整数溢出和空异常码的失败降级边界；原因码按精确白名单持久化，重试不覆盖旧错误。
- 旧报告契约仍可读取；新生成Profile为incident-readonly-v2。无需新增数据库迁移。

## 证据

- [新三轮原始批次](diagnosis-repeat-latest.json)
- [第1轮](diagnosis-repeats/batch-e07c36bbbb6e4e988acdaf5e5aad68b3/trial-1/diagnosis-eval-latest.json)
- [第2轮](diagnosis-repeats/batch-e07c36bbbb6e4e988acdaf5e5aad68b3/trial-2/diagnosis-eval-latest.json)
- [第3轮](diagnosis-repeats/batch-e07c36bbbb6e4e988acdaf5e5aad68b3/trial-3/diagnosis-eval-latest.json)
- [新版本第1轮对第2轮](compare-trial1-trial2.json)、[第1轮对第3轮](compare-trial1-trial3.json)：无硬检查退步。
- [旧23/24分析](../results/diagnosis-repeat-analysis.md)与原INVALID_DIAGNOSIS_REPORT保留，不事后改分类。
- [安全原因码说明](../../DIAGNOSIS-REPORT-VALIDATION.md)、[开发验证](../../verification/diagnosis-output-reliability-development.json)。

## 解释边界

新旧使用相同题库、评分器、模型权重和生成预算，未通过重跑筛选结果。应用包与Prompt版本已变化，严格跨版本比较明确不可比；23/24与24/24仅为分版本观察，不证明统计显著改善。
原失败未保存原始响应，不能倒推出具体哪个字段失败；新的细分码使后续失败可按安全类别定位。三轮均通过也不代表真实诊断准确率或长期可靠性；人工语义复核仍待完成。
临时评测文档、随机向量集合及应用/计数代理已清理，原Milvus/Ollama保持运行。最新应用包已同步.build-dev，重启后端后生效。
