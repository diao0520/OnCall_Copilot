# 诊断报告校验与结构化输出可靠性

历史错误 `INVALID_DIAGNOSIS_REPORT` 未保存模型原始响应，不能反向判定其具体失败字段。本轮新增安全原因分类和生成前约束，不自动修复报告、不放宽服务端校验、不隐式重新调用模型。

## 固定原因码

| 原因码 | 含义 |
|---|---|
| DIAGNOSIS_REPORT_EMPTY | 模型正文为空 |
| DIAGNOSIS_REPORT_TOO_LARGE | 正文超过32768字符 |
| DIAGNOSIS_REPORT_JSON_INVALID | JSON语法、重复键或非合法JSON格式 |
| DIAGNOSIS_REPORT_JSON_TRAILING | 首个JSON值后有额外JSON或破碎尾随数据 |
| DIAGNOSIS_REPORT_FIELDS_INVALID | 缺失、空或未知字段，或对象结构不符 |
| DIAGNOSIS_REPORT_ARRAY_INVALID | 数组类型或元素数量不合约束 |
| DIAGNOSIS_REPORT_TEXT_INVALID | 文本类型、空值、长度或控制字符不符 |
| DIAGNOSIS_REPORT_ENUM_INVALID | 置信/风险等级不在固定枚举中 |
| DIAGNOSIS_REPORT_STEP_ORDER_INVALID | 步骤编号非整数、超出int或不连续 |
| DIAGNOSIS_REPORT_REFERENCE_UNKNOWN | 引用不属于本次授权证据 |
| DIAGNOSIS_REPORT_REFERENCE_DUPLICATE | 同一原因中重复引用 |
| DIAGNOSIS_REPORT_EVIDENCE_INVALID | 本地证据上下文为空、重复或元数据不合法 |
| INVALID_DIAGNOSIS_REPORT | 未预期的内部校验异常；兼容旧审计记录 |

所有原因只携带固定字符串和固定中文提示，不返回模型原文、未知字段内容、用户文本、JSON解析器诊断、密钥或嵌套异常。重复JSON键保守归入JSON_INVALID，不通过解析器异常消息猜测类型。错误保存于原有error_code列，无需修改已执行数据库迁移。

Worker仅允许解析器精确白名单中的码，伪造DIAGNOSIS_REPORT_前缀或空错误码都降级为DIAGNOSIS_GENERATION_FAILED。FAILED会话没有可展示报告，手动重试创建新Session且保留原始错误，不能把失败记录覆盖成成功。前端显示固定中文解释与独立技术错误码；未知值不反射到提示正文。

## Prompt v2与生成约束

版本为 `incident-readonly-v2`。模型JSON Schema的引用ID枚举仅包含本次授权检索结果，要求唯一引用，数量不超过已有证据数。Schema属性与引用枚举顺序固定，减少跨进程顺序变化；服务端仍独立验证所有引用，不能只信服务商实现的Schema约束。

生成模板仅给1个可能原因、恰好2个人工排查步骤、1到2项限制。步骤编号范围1到2，提示明确要求分别为1、2；confidence为LOW/MEDIUM。Schema还作为系统消息中的响应协议提供给模型。只输出summary、possibleCauses、troubleshootingSteps、limitations，knowledgeSources由服务端根据已验证引用生成。

生成约束比通用报告读取契约更窄；通用Parser依然允许原来的1到3个原因、1到6个步骤和1到6个模型限制，不放宽任何原来拒绝的不合格格式。补上步骤order的大整数截断风险：必须canConvertToInt，4294967297不能按1处理。未通过报告不会自动改写字段、补造引用或重新请求LLM。

本地模型沿用temperature=0、1536输出token预算、原120秒评测超时，不通过增加调用次数换取成功。任务执行中若Prompt版本变化，按原profile检查拒绝旧任务，避免把新版本结果写入旧快照。

## 验证与可比较性

单元测试覆盖每类安全码、敏感输入不泄漏、重复键、尾随JSON、顺序与整数溢出、真实引用约束及网关单次调用。集成测试逐类验证错误持久化、新会话重试保留旧记录与伪造码拒绝。前端验证映射与原有浏览器流程。

新应用包和Prompt版本与旧基线不同，严格版本比较会明确不可比；应分别完整记录旧/新版本相同题库的多轮结果，不能将差异直接解释成统计显著改善。新版本三轮实测记录另存本地 `docs/evals/reliability-v2/`（执行产物，不入库），原23/24基线不覆盖。无论是否出现失败，都完整保留每轮结果和原因码。

本轮只检验工程契约与输出稳定性，未评估真实根因准确率、所有注入攻击或生产可靠性。企业微信和外部API继续关闭，模型输出仍仅供人工参考。

## 官方依据

[Ollama结构化输出说明](https://docs.ollama.com/capabilities/structured-outputs)说明通过JSON Schema约束输出，并建议在提示中提供响应Schema；应用仍需自行校验字段和真实引用。
错误分类分层说明：以上为报告Parser的安全原因码。网络、响应包体、空content或非stop结束可在ChatClient更早返回LLM_UNAVAILABLE、INVALID_LLM_RESPONSE、LLM_INCOMPLETE_OUTPUT等码；它们不应被重新解释成某个Parser字段错误。