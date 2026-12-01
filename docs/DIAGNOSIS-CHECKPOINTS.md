# 诊断持久检查点与执行预算

本轮实现范围为现有固定只读诊断流水线的持久化基础，不等于FR-023完整自适应Graph。模型选择下一工具、逐工具检查点、人工审批中断恢复仍待开发。

## 执行与查询

沿用POST启动诊断、GET读取进度的行为。新增GET /api/v1/diagnoses/{sessionId}/steps，先校验现有Incident范围权限，再返回ApiResponse.data；旧会话或尚未调度时data为null。

响应包含graphVersion、node、status、fencingToken、工具和模型预占额度、stepCount、额度上限、deadlineAt、version与步骤尝试。仅提供公开执行信息，不返回检查点中的模型输出、claim token、原始Prompt或私有推理。

节点为LOAD_INCIDENT、QUERY_REWRITE、RETRIEVE_KB、RUN_TOOLS、SUMMARIZE、FINALIZE。RUN_TOOLS仍代表现有固定五工具批次；单工具耗时和结果继续查原工具账本。

## 预算口径

默认最多8份工具额度、3份模型额度、8份安全计划执行额度，总期限180秒；上限由服务端验证，不能通过配置放宽至无界。工具额度包含知识检索1份和固定工具批次5份；工具关闭时不预占该批次。

预占发生在外呼前，已提交额度不退还；预占数不能当作成功数或实际调用数。已完成节点复用不重复扣额度。当前stepCount用于固定安全计划预算，不应解释为完整SELECT_TOOL循环的步数；未来自适应版本需新的graphVersion及单独验收。

环境变量：ONCALL_DIAGNOSIS_GRAPH_MAX_TOOLS、ONCALL_DIAGNOSIS_GRAPH_MAX_MODELS、ONCALL_DIAGNOSIS_GRAPH_MAX_STEPS、ONCALL_DIAGNOSIS_GRAPH_DEADLINE_SECONDS。配置记录在会话检查点，恢复不能清零。

## 恢复与安全

已提交节点可以复用，恢复时仍需复核用户、模型配置、知识与目标版本；不允许复用撤回证据生成新报告。运行中外呼结果未知时保留INTERRUPTED尝试，不能伪称恰好一次执行或静默重复调用模型。

worker采用30秒租约，并由独立守护线程每10秒在外呼期间续租，续租不超过总期限。新的领取令牌与递增fencingToken隔离旧worker；旧worker的迟到结果和清理动作不得覆盖或释放新worker的工作。

取消、失败和租约失效需终结RUNNING工具与节点记录。预算耗尽不允许再调用模型凑报告；有授权证据可给出明确受限的PARTIAL，无可信输出时FAILED。SSE只回放公开事件，重连不新建任务。

## 数据库与部署

V17/V18增加diagnosis_graph_checkpoint和diagnosis_graph_step，扩展dispatch锁的claim_token；新表含中文注释、InnoDB和会话删除级联。目标结构为35张项目表、305字段、26外键。本轮MySQL可靠性测试已实际应用V17/V18，35张项目表、305字段、26外键与中文注释检查通过。

开发与验收使用隔离H2或专用库，关闭测试通知。不向正式oncall库注入合成告警，不因开发测试向企业微信群发消息。原有运行实例不会随源代码修改自动升级。

## 后续

完整受控Graph仍需PLAN / SELECT_TOOL / CHECK_EVIDENCE、按参数与attempt去重、逐工具预算与恢复、证据覆盖度分支、受控模型选择及独立评测。审批/工单/恢复验证/复盘按[后续需求](NEXT-REQUIREMENTS.md)分批推进。

## 本轮验证（2026-11-06）

完整后端309项测试通过，0失败/错误/跳过；JaCoCo行覆盖89.49%。包括16项新增编排集成测试、4项真实MySQL可靠性检查、2项真实本地Embedding/LLM检查。前端61项单测、19项模拟浏览器与类型/lint/build通过。

验证首轮发现时间戳夹具精度差异与Ollama未启动，修正夹具并启动已部署模型后完整重跑通过。保留首轮日志，不将其视为通过。代码包已构建，当前未替换本机运行包。详见[验收记录](verification/diagnosis-checkpoints-development.json)。
