# 告警链路架构

当前是Maven两个模块、一个Spring应用部署进程，按接入、Incident、消息、通知逻辑分层。oncall-common仅保留稳定API协议和基础错误，不共享业务Repository。RocketMQ按真实网络发布/消费。

当前采用单体单库。[ADR-0001](ADR/0001-architecture-style.md)提议按模块化单体演进，Gateway、Nacos、Seata 的长期范围待评审确认。模块划分和执行顺序分别见 [目标架构](ARCHITECTURE-TARGET.md) 与 [重构计划](ARCHITECTURE-REFACTOR-PLAN.md)。

数据访问保留 Spring `JdbcTemplate` 与手写 SQL，不引入 ORM，理由与替代方案见 [ADR-0002](ADR/0002-data-access-technology.md)；由此带来的写法约束见 [架构目标 §8.4](ARCHITECTURE-TARGET.md#84-数据访问规则adr-0002-的执行者)。

~~~mermaid
flowchart LR
  Generic[Generic HMAC] --> API[Webhook校验和整批接入]
  SW[SkyWalking静态认证] --> Bridge[本机签名代理]
  Bridge --> API
  API --> DB[(MySQL Alert / Delivery / Outbox)]
  DB --> Publisher[租约发布器]
  Publisher --> MQ[RocketMQ告警Topic]
  MQ --> Consumer[幂等事务消费者]
  Consumer --> Incident[Incident / Timeline]
  Incident --> Queue[持久化通知任务]
  Queue --> Sender[限频通知Worker]
  Sender --> Wecom[企业微信 本机已启用]
  Web[Vue工作台] --> Queries[Basic / Scope API]
  Queries --> Incident
~~~

## 一致性和故障边界

接入事务按来源行锁校验一次nonce，逐条写Delivery，业务事件采用稳定业务键幂等，同事务写Outbox。SkyWalking整批先完成校验，事务中任一冲突会回滚整批；重复投递不会重复有效事件。

Outbox认领使用短事务和claim_token/lease_until，网络发送在事务外。Broker确认SEND_OK后标记PUBLISHED；回执丢失可重发同eventId，过期租约可重领，旧令牌不能覆盖新状态。5次失败进入发布DLQ。

消费者校验schema和本库已登记Outbox的eventId/aggregateId，再以consumer_group+event_id幂等。在同事务内聚合、写时间线、通知任务和已消费标记，提交后ACK。消费事务默认10秒，并在实际借用MySQL连接上显式设置会话锁等待参数。旧MySQL的查询取消行为不能当硬墙钟SLA，故障验收采用可确定返回的约束冲突验证真实重试链路。

当前消费聚合用数据库串行锁优先保证正确性；Incident父行在signal/关联子表写入前显式FOR UPDATE，避免先取外键共享锁再升级。聚合层按已关联业务eventId再次防重，消费组更名后不会重复关系或通知任务。高吞吐仍需专项压测，未宣称生产性能。

永久格式/版本错误隔离后ACK；临时业务/数据库错误有限重试，达到上限进入Broker DLQ。发布DLQ、Broker消费DLQ和本地毒消息隔离是不同状态，不能混用。管理员重放保留eventId，必须理由并审计。只有数据库提交能证明业务副作用成功。

## 数据库与迁移

本机phpStudy MySQL8.0.12全局默认MyISAM，项目不改全局配置。mysql profile把连接SESSION默认设为InnoDB和UTC。迁移分两个目录：`db/migration/common/`（26 个文件，承载全部建表与结构变更）与 `db/migration/mysql/`（23 个文件，只做引擎、外键、注释与 CHECK 增强，不建表），合计 49 个迁移文件、声明 70 张表、67 个外键，版本号最高 V51；本机 `oncall` 库已应用到 V35，业务表 59 张（V36 起的 11 张尚未在本机应用）。

MySQL DDL隐式提交，失败可能部分完成。V4实际曾在时区边界种子失败，核对新建空表后仅修复失败登记，改用安全日期及可恢复DDL；不修改成功迁移校验和，不自动删除业务数据或盲目repair。

## 安全与范围

Basic是本机开发认证，密码在启动时BCrypt编码，前端只保存在页面内存。后台写API要求JSON和X-OnCall-Client:web，无跨域CORS；operator按服务/环境授权，可靠性管理仅admin可用。

Webhook使用原始字节HMAC和持久化nonce；签名代理仅监听本机，必须独立Bearer令牌，后端目标也限制本机。SkyWalking环境/集群/服务目录映射由来源配置控制，不相信payload自称权限。

企业微信只允许官方HTTPS固定路径、合法key、无跳转，有超时和字节上限；任务未知送达不自动重发。按用户要求真实通知关闭，无实际外发。

本机Broker只监听loopback，运行数据在.local。专项故障验证使用独立库、账号、Topic与消费组，绝不与业务消费组跨数据库混用。测试索引/marker在finally独立清理；遗留错误会报告，其他清理仍继续执行。开发与验证输出目录隔离IDE默认target。


只读工具与Evidence现采用同应用内的版本化服务目标、短事务执行账本和受控连接器，诊断以固定安全计划采集，再做有据的结构化报告。外部Trace/日志尚未配置；详见[工具层](READONLY-TOOLS.md)。
