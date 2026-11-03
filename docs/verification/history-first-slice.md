# 第一批工程验证记录

验证日期：2026-10-29（Asia/Shanghai）。范围为基础工程与告警/Incident切片，不代表完整MVP或生产验收。

| 检查 | 结果 | 证据与限制 |
|---|---|---|
| Maven编译/打包 | 通过 | Java21.0.12、Maven3.9.12、Spring Boot3.5.16 |
| Java格式 | 通过 | mvn spotless:check，google-java-format1.22.0 |
| 后端集成测试 | 26/26通过 | 23项H2回归 + 3项真实MySQL引擎/全链路事务回滚/外键验证 |
| 后端行覆盖率 | 90.20% | alert-service JaCoCo，460/510行；构建门禁≥80% |
| 前端类型和构建 | 通过 | vue-tsc + Vite，使用nvm已安装Node22.23.2 |
| 前端lint | 通过 | 无警告 |
| API客户端单测 | 13/13通过 | src/api.ts行/分支/函数覆盖100%，不代表完整UI |
| 拦截数据浏览器测试 | 3/3通过 | Edge，登录/详情/状态操作/退出、空数据、移动视口 |
| 真实浏览器联调 | 通过 | scripts/smoke.mjs真实运行Java、H2、Vite和Edge，无API拦截 |
| 重启持久化 | 通过 | 重启Java后Incident仍为ACKNOWLEDGED，version=1，时间线3条 |
| 代码和安全审查 | 已复查 | 跨scope恢复串联、框架4xx被改写500、Outbox字段大小写问题均修复并回归 |
| 静态凭据模式扫描 | 未发现真实密钥 | 源码和脚本未匹配常见私钥/API Key模式；测试假凭据仅测试profile |
| npm依赖审计 | 0已知漏洞 | 官方npm registry；不等于Java依赖CVE扫描 |
| Java依赖树 | 已输出 | verification/dependency-tree.txt |
| 本机MySQL验收 | 通过 | phpStudy Pro MySQL8.0.12；专用账号、Flyway迁移、1000次幂等/50实例并发、真实浏览器及重启验证均通过，详见本次记录 |
| 真实MQ/通知/AI | 未实现 | 本地Outbox消费不能替代RocketMQ、钉钉/企微或LLM集成 |

## 关键后端回归

1000次相同业务事件不同nonce投递保留1000条delivery、1条alert_event、1条outbox、1个Incident。50个并发实例同组聚合为1个Incident与50条关联。不同环境、集群和命名空间独立聚合。

验证了HMAC篡改、过期时间窗、nonce重放、字段错误、超大正文、同事件内容冲突、跨scope恢复更新；验证了重复消费、并发ACK只成功一次、完整调查/缓解/返回调查链、无验证不能关闭、401/403对象授权、404/405/415状态保持。

故障注入在真实消费完成写库后抛异常，确认Incident/关联/时间线/processed_event全部回滚，重试成功；连续5次失败进入DLQ，后续不自动重试。测试WARN是主动注入的异常，不是未修复失败。

## 可重复执行

~~~powershell
mvn spotless:check verify
# 下列命令需先进入nvm Node22会话，前端依赖需npm ci安装。
node scripts/smoke.mjs
cd oncall-web
npm run build
npm run lint
npm run test:coverage
npm run e2e
~~~

真实联调脚本需要本机空闲18081/15174端口、JAVA_HOME指向Java21、已安装Edge。随机凭据只传入测试子进程，不输出；H2测试数据留在系统临时目录oncall-smoke-*，不写入业务数据库；finally停止脚本自己的Java/Vite/浏览器进程。当前已完成的测试进程均已停止。

JaCoCo详细报告可通过 alert-service/target/site/jacoco/index.html 查看；Surefire结果位于 alert-service/target/surefire-reports。构建产物已被.gitignore忽略。

## 使用的开发资源与剩余校验

使用ECC springboot-patterns / verification-loop技能，planner、tdd-guide和code-reviewer子代理，以及common/java/typescript/vue开发规范。审查结果已合入实现。当前执行器未提供ECC会话Hook运行记录，因此不宣称已执行session-end或写入ECC全局记忆。

待补：数据库不可用注入、跨消费者并发、完整依赖CVE扫描、RocketMQ/通知/Gateway/Nacos、生产身份/审计及后续PRD阶段。当前目录未初始化Git，变更审查基于新增文件；未提交、推送或发布。

## phpStudy 初始化脚本（2026-10-29）

scripts/setup-mysql.mjs提供本地交互初始化，原生mysql客户端读取管理员密码；先预检拒绝任何已有oncall库/账号，再创建本机专用库和账号。应用随机凭据以独占方式保存到.env，管理员密码不保存。dev.ps1已支持加载.env，并处理Windows PowerShell5的UTF-8 BOM兼容。

7项脚本测试通过，覆盖已有对象拒绝、限定权限、防SQL注入、独立随机凭据、只读计划、不求值.env与进程变量优先、非法配置拒绝。运行：node --test scripts/mysql-setup.test.mjs。代码与安全只读审查已通过。

尚未实际执行建库、授权或Flyway迁移；原生mysql的Windows密码交互也仍待本机终端验证。check-mysql.mjs仅验证服务握手，不宣称账号或SQL通过。用户尚未创建专用库和账号，本轮按其要求准备脚本，没有尝试默认密码或访问其他项目库。

## phpStudy MySQL 实测完成（2026-10-29）

全程通过PowerShell7.6.5执行。已使用用户提供的管理员凭据，经原生mysql终端交互创建独立oncall库与oncall@127.0.0.1账号；管理员密码未写入项目文件，应用使用.env内独立随机凭据。SHOW GRANTS确认仅oncall.*业务授权（全局USAGE不授予操作权限），没有GRANT OPTION。

node scripts/smoke.mjs --mysql --stress执行通过，MySQL8.0.12上的Flyway V1 success=1。专用账号的只读SQL核验结果：

| 场景 | Incident状态 | 投递 | 关联有效事件 | Incident | PUBLISHED Outbox |
|---|---|---:|---:|---:|---:|
| 同业务事件重复投递 | ACKNOWLEDGED | 1000 | 1 | 1 | 1 |
| 不同ID的50个并发实例 | OPEN | 50 | 50 | 1 | 50 |

真实Edge浏览器经Vite代理完成登录、详情、认领，重启Java后状态ACKNOWLEDGED/version1/三条时间线保留。测试采用唯一smoke服务标记，未截断或删除数据库表；测试数据保留便于核对。现有8080服务未干预，测试使用18081/15174并自行清理进程。

脚本安全测试在PowerShell7下7/7通过，Vite动态端口配置的类型检查、构建和lint通过。此前H2的23项测试不等同于全部MySQL覆盖，本次仅确认上述实际执行路径；数据库宕机、跨进程消费者竞争、完整状态机异常矩阵仍需额外MySQL测试。此前‘初始化待执行’条目为准备阶段历史记录，本节为当前状态。

## InnoDB可靠性修复与最终验收（2026-10-29）

复测曾发现phpStudy全局default_storage_engine为MyISAM，V1创建的表继承该引擎，事务与行锁不成立。此前MySQL计数验收仅证明顺序处理结果，不能单独作为事务保证。本轮通过MySQL专属V2修复：13张项目表（含Flyway历史表）全部转换InnoDB，再检查并补齐7个外键。V1仅移入common目录，字节与checksum不变。H2仅加载common迁移，不执行MySQL专属V2。

最终SQL核验：InnoDB表数13，外键数7，Flyway V1/V2 success均为1；全局默认仍为MyISAM，项目Hikari连接的session默认设为InnoDB。未修改phpStudy全局配置或其他数据库。V2 DDL会隐式提交；若已有孤儿数据会拒绝补外键，应先核对数据和部分迁移状态，不能盲目repair或删除数据。

MySqlReliabilityTest三项真实MySQL测试均通过：表引擎/外键/session配置；同事务执行接入、聚合、关系、时间线、消费记录、Outbox更新后主动抛异常，确认业务数据回滚；孤儿投递被数据库外键拒绝。该测试不截断既有表，随机测试事件在回滚后不保留。原23项H2回归同时通过。最终格式/构建/覆盖率门禁通过，行覆盖460/510=90.20%。

迁移后重新运行 node scripts/smoke.mjs --mysql --stress，通过1000次重复投递、50实例并发聚合、真实浏览器认领及重启恢复。测试服务有独立smoke标记，保留测试记录供核对。为了避免Windows已运行旧JAR的重命名占用，可执行包采用alert-service-0.1.0-SNAPSHOT-exec.jar；dev.ps1和smoke脚本均已同步。

可重复执行真实MySQL测试（PowerShell7）：

~~~powershell
. ./scripts/load-env.ps1
$env:ONCALL_MYSQL_RELIABILITY_TEST = 'true'
mvn spotless:check verify
node scripts/smoke.mjs --mysql --stress
~~~

MySqlReliabilityTest默认关闭，只有显式设置上述标志才运行；实际密码来自被忽略的.env，不写入报告。数据库宕机注入、跨进程消费者竞争、完整异常矩阵及RocketMQ仍属后续工作。
