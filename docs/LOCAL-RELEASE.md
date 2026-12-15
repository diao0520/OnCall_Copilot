# 本地运行包升级与验收

本次升级覆盖现有本地功能切片，不代表全部PRD和生产NFR已验收。启动地址：前端http://127.0.0.1:5173，后端http://127.0.0.1:8080。

## 升级步骤与回退

发布前检查活动诊断/恢复/索引以及待发送通知，保存数据库一致性备份和旧JAR到忽略目录.local/release。只停止生命周期脚本明确记录且归属匹配的进程，不终止其他Java或Node服务。

候选包从独立.build-release生成，必须通过完整后端测试、前端构建和隔离真实链路验收，再复制到.build-dev运行位置。前端由scripts/frontend-local.ps1运行dist预览并代理到8080；后端由scripts/backend-local.ps1启动mysql配置。两者均仅绑定127.0.0.1。

若启动验证失败：先保存日志，再停止本次归属明确的实例，将备份JAR恢复到.build-dev，必要时恢复备份dist，然后按原配置启动。数据库备份不可自动覆盖还原；本轮V25以前已迁移，新增表不做破坏性降级。旧包回退仅供紧急恢复，仍需确认其是否能兼容当前schema与活动业务记录。

## 验收隔离

正式企业微信保持原开启状态，真实库不注入合成告警。模型规划脚本用独立H2和真实本地LLM，复盘脚本用独立H2、显式模拟监控和随机Milvus集合，关闭通知。完成后核对正式通知账本没有新增发送。

升级后对正式服务仅执行健康、登录鉴权、只读功能API和前端浏览器导航检查。工具规划开关维持原值，不因升级自动开启新的模式。正式无可用业务监控时，恢复验证UNKNOWN属于预期行为。

## 日常启动与状态

PowerShell7运行scripts/backend-local.ps1 -Action start|status|stop及scripts/frontend-local.ps1 -Action start|status|stop。依赖仍使用rocketmq-local.ps1、ollama-local.ps1、milvus-local.ps1。Vite preview用于本机验收，不等同于公网生产Web服务器。

账号与密码沿用本机.env，不写入报告；数据库备份含业务资料，应保留在本机忽略目录，不分享。最终测试数字、包摘要、运行PID及通知账本差异以docs/verification/local-release-acceptance.json为准。

## 仍待完成

真实业务Prometheus/OAP/Loki、多轮模型Graph、完整用户团队RBAC、Gateway/Nacos等目标架构、跨服务Seata、例外关闭审批、独立行动项督办、多格式知识、正式50题检索评测及容量/NFR均不因本次本地升级视为完成。

## 本次结果（2026-11-07）

474项后端、103项前端单测、33项模拟浏览器与类型/lint/build全部通过。同一发布候选包的真实本地模型诊断、真实Embedding/Milvus复盘回灌与撤回通过；监控前置明确模拟。

新版JAR已安装至.build-dev并启动，前端dist已在5173运行，正式页面登录和只读模块导航通过。数据库V25、50表473字段47外键。企业微信沿用开启，工具规划沿用关闭；通知账本升级前后不变，未新增发送。

[发布验收记录](verification/local-release-acceptance.json)。旧JAR和数据库备份保存在.local/release；本轮未做破坏性数据库降级。首次页面验收辅助脚本依赖路径及按钮定位错误已修正后重跑通过，保留真实结果，不将辅助失败归为业务故障。
