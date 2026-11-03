# RocketMQ 告警可靠链路

当前实现使用Apache RocketMQ5.5.1经典Java客户端（DefaultMQProducer / DefaultMQPushConsumer），同版本本机NameServer/Broker；版本已通过Apache当前发行目录与Maven官方POM核对。Spring应用使用Java21，本机Broker使用已有JDK17，各自进程运行，不修改全局JAVA_HOME。参考：[Apache发行目录](https://downloads.apache.org/rocketmq/5.5.1/)、[官方客户端POM](https://repo.maven.apache.org/maven2/org/apache/rocketmq/rocketmq-client/5.5.1/rocketmq-client-5.5.1.pom)。

## 启动（PowerShell7）

~~~powershell
# 首次准备依赖；本机已完成，可跳过
./scripts/prepare-rocketmq.ps1
./scripts/rocketmq-local.ps1 -Action start
./scripts/rocketmq-local.ps1 -Action status
# .env设置ONCALL_MESSAGING_MODE=rocketmq后启动应用
./scripts/dev.ps1 -Profile mysql
~~~

NameServer为127.0.0.1:19876，Broker为127.0.0.1:20911，告警Topic为oncall-alert-event，消费组为incident-alert-consumer。本地运行目录与PID、配置、数据、日志保存在.local/rocketmq-runtime，不提交仓库。启动器后台窗口隐藏，停止时核对本项目完整路径及Java可执行文件，拒绝按端口终止任意进程。没有Docker要求；ZIP下载不稳定时采用Maven正式发行依赖构建本机classpath。

~~~powershell
./scripts/rocketmq-local.ps1 -Action broker-stop
./scripts/rocketmq-local.ps1 -Action broker-start
./scripts/rocketmq-local.ps1 -Action stop
~~~

-JavaHome可指定本机JDK17路径。该Broker配置仅绑定本机，属于开发环境，不包含生产认证、集群高可用和完整容量配置。

## 数据和事务

Webhook只做签名/规范化/接入事务，Alert、Delivery、Outbox成功提交后返回202。MQ不可用不改变接入语义，发布任务会重试或进入发布DLQ。

发布器通过数据库短事务认领PENDING或过期PUBLISHING，写入唯一claim_token和租约，事务外调用MQ；只有SEND_OK后标记PUBLISHED。其他发送结果、超时和明确异常均允许重试，保持同一eventId。若Broker已收到但回执丢失，重复投递由消费端兜底。过期任务重领后，旧令牌不能覆盖新状态。5次发布失败后进入Outbox DLQ，管理员可给出原因重放，并保留审计记录。

消息Envelope只包含版本、事件类型、Alert聚合ID、业务eventId、发生时间和生产者，不包含敏感原始正文。消费端校验schema与本库Outbox的eventId/aggregateId对应关系，再在同事务执行聚合、Timeline、通知任务和processed_event。只有提交成功才ACK。processed_event以consumer_group+event_id唯一；聚合层另按业务eventId防重，以兼容消费组变更后重放。

新消费组从FIRST_OFFSET读取，防止消费者首次启动晚于生产者时跳过早期消息。当前聚合短事务保留数据库串行锁，优先保证本阶段多实例组唯一，吞吐优化尚需单独压测。

## 重试、隔离与死信

永久格式/schema错误写入mq_quarantine，仅保存hash、大小、固定错误码及安全消息ID，不保存恶意原文，然后ACK，避免毒消息阻塞正常告警。临时数据库故障返回RECONSUME_LATER，最多5次重试，之后由Broker进入%DLQ%消费组。Broker消费DLQ与Outbox发布DLQ是两个不同阶段。

管理员接口：GET /api/v1/admin/outbox，GET /api/v1/admin/dlq（返回本地隔离记录），POST /api/v1/admin/outbox/{id}/replay，GET /api/v1/admin/notifications，POST /api/v1/admin/notifications/{id}/retry。写请求必须包含X-OnCall-Client:web及JSON reason；仅admin可操作，重放保留原eventId，审计落库。Broker DLQ当前通过MQ管理工具和专项验收脚本查询，不宣称已提供完整Broker运维UI。

## 可重复验收

~~~powershell
nvm use 22.23.2
node scripts/smoke.mjs --mysql --rocketmq --stress
# 首次创建独立专项验证库时，管理员密码在本机交互输入
node scripts/setup-mq-validation.mjs
node scripts/mq-reliability.mjs
~~~

常规smoke使用随机smoke服务标识，验证1000重复投递、50实例、浏览器认领与重启。专项脚本使用独立oncall_mq_validation库/账号、oncall-validation-alert Topic和oncall-validation-consumer组，与已有业务消费隔离；凭据在.env.mq-validation。脚本检查目标必须为指定本机库，不截断业务表。

专项演练覆盖SkyWalking本机签名转发、真实MQ重复投递、毒消息隔离、Broker停止与恢复。消费故障通过验证库processed_event临时event_id唯一索引与单条其他组fixture标记触发，无需提升应用账号权限或修改全局数据库参数。临时索引与fixture在finally清理，各清理步骤独立执行，测试应用与代理进程自行停止；本机Broker保留便于继续开发。实际通过结果以VERIFICATION.md记录为准。

## 通知与范围

Incident创建时同事务生成通知任务，企业微信发送与事务分离。按用户要求本轮真实群通知保持关闭，本地HTTP模拟已验证成功、失败、重试和送达不确定分支。详见NOTIFICATIONS.md。SkyWalking按Apache协议做适配与签名代理，本轮未连接真实OAP；详见SKYWALKING.md。

当前只实现告警Topic，其他PRD中的Incident/诊断/工单事件Topic仍需后续阶段接入；消息投递是至少一次，不能宣称网络端到端Exactly Once。

开发脚本使用.build-dev构建输出，最终校验使用-Doncall.build.directory=.build-verification，避免与IDE默认target目录写入竞争。生产应用类只从同一构建的可执行包加载。
