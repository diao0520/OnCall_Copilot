# FR-008 P0 手动关联事件验收

## 接口与权限

- `GET /api/v1/incidents/{id}/relations?page=1&size=20` 分页读取有效关联；`history=true` 包含已解除记录。双方可从各自的详情查阅，另一端须在当前用户的服务和环境范围内。分页条目、总数和活动时间线在截断前过滤。
- `POST /api/v1/incidents/{id}/relations` 接收 `targetIncidentId`、`reason` 和 `Idempotency-Key`。拒绝自关联、跨环境；同环境内允许跨服务。两端都要通过作用域检查，调用者须有 `incident:write`。隐藏的对端与不存在的对端都返回 `RELATION_NOT_FOUND`。
- `POST /api/v1/incidents/{id}/relations/{relationId}/unlink` 接收 `reason`，执行同样的双端检查。重复解除返回原记录，不覆盖已审计的理由；重新关联产生新记录。创建幂等键在当前事件和操作者内复用，同键更改请求返回冲突。
- V42 创建关系及幂等记录表，为时间线绑定关系；V43 为 MySQL 明确指定 InnoDB，V44 补齐表和字段注释。关联按规范化事件对锁定，有效关系由唯一键约束；关系与双方时间线同事务。复盘持久快照不复制这类时间线，避免脱离对端权限动态检查。
- 工作台在事件详情的“关联事件”标签使用已有授权事件查询选择目标，支持查看对端及填写两种理由，提交后刷新列表与时间线。关联不改变事件或工单版本、状态，不影响同组聚合、告警明细、复发或通知。

## 验证

Java 21；以下 Maven 命令在仓库根目录运行：

```powershell
mvn -o -pl alert-service -am '-Doncall.build.directory=.build-fr008-final-h2' '-Dtest=IncidentRelationsFlowTest,AlertFlowTest,RecurrenceFlowTest,PermissionFlowTest,OwnerRoutingFlowTest,DiagnosisFlowTest,DiagnosisToolsFlowTest,PostmortemFlowTest,TicketFlowTest,NotificationFlowTest' '-Dsurefire.failIfNoSpecifiedTests=false' test
```

H2：关联 API 6 项全部通过。合并运行 185 项，183 项通过、1 项真实模型抽样跳过、1 项既有 SSE 测试偶发 `ConcurrentModificationException`。使用同一命令将 `-Dtest` 改为 `DiagnosisFlowTest` 后，诊断套件 39 项全部通过。关联验证覆盖双向读写、历史、反向并发创建、重复解除、撤权过滤、作用域和事件/工单/通知无副作用。

独立 MySQL 8.0.46（回环端口 13328）和 8.0.12（回环端口 13329）：均使用临时数据目录和 `utf8mb4 COLLATE utf8mb4_bin`，Flyway 应用至 V44。两版各通过 6 项关联 API；8.0.46 另通过 5 项数据库可靠性测试。首次使用默认排序规则时，历史迁移 V6 拒绝不兼容的外键排序规则；新建匹配库验证，未修改旧迁移。8.0.12 的时间线查询改用同层连接后通过权限复验；唯一性由唯一键保证，不依赖旧版 MySQL 是否执行 `CHECK`。

```powershell
$env:ONCALL_DB_PASSWORD = ''
$env:ONCALL_DB_URL = 'jdbc:mysql://127.0.0.1:13328/oncall_fr008_bin?connectionTimeZone=UTC'
$env:ONCALL_DB_USER = 'root'
$env:ONCALL_MYSQL_RELIABILITY_TEST = 'true'
$env:ONCALL_WEBHOOK_SECRET = 'fr008-test-only-secret-for-local-mysql'
$env:ONCALL_ADMIN_PASSWORD = 'test-admin-password'
$env:ONCALL_OPERATOR_PASSWORD = 'test-operator-password'
mvn -o -pl alert-service -am '-Doncall.build.directory=.build-fr008-mysql' '-Dtest=IncidentRelationsFlowTest,MySqlReliabilityTest' '-Dsurefire.failIfNoSpecifiedTests=false' '-Dspring.profiles.active=mysql' "-Dfr008.datasource.url=$env:ONCALL_DB_URL" '-Dfr008.datasource.username=root' '-Dfr008.datasource.password=' test
mvn -o -pl alert-service -am '-Doncall.build.directory=.build-fr008-compat' '-Dtest=IncidentRelationsFlowTest' '-Dsurefire.failIfNoSpecifiedTests=false' '-Dspring.profiles.active=mysql' '-Dfr008.datasource.url=jdbc:mysql://127.0.0.1:13329/oncall_fr008_compat?connectionTimeZone=UTC' '-Dfr008.datasource.username=root' '-Dfr008.datasource.password=' test
```

在 `oncall-web` 运行 `npm run typecheck` 和 `npm run e2e -- e2e/incident-relations.spec.ts`，类型检查和 1 条 Playwright 流程通过。浏览器测试使用受控 API 响应，后端使用实际 MockMvc 请求与数据库验证。

## P1 待验收

- 自动依赖匹配与自动关联。
- 衍生通知抑制。
- 维护静默和到期解禁。
