# 企业微信通知通道

Incident创建时由主业务事务调用NotificationTasks.enqueue(incidentId)，以incidentId+INCIDENT_CREATED唯一键创建任务。任务不会直接访问网络；事务回滚时任务一起回滚，重复消息不会重复创建通知。

## 配置

默认oncall.notification.enabled=false，仅保存任务、不发送。启用时必须配置官方企业微信机器人HTTPS地址，格式为 https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=机器人密钥。密钥只通过本机环境配置提供，不写入代码、任务表或管理接口返回值。生产发送器拒绝非官方主机、HTTP、自定义端口、额外查询参数、userinfo和fragment，并禁止HTTP重定向。

配置prefix为oncall.notification；enabled、wecom-webhook由主应用映射环境变量。min-interval-seconds默认3（允许2～60），lease-seconds默认30（15～300），request-timeout-seconds默认5（1～10），connect-timeout-seconds默认3（1～5）。3秒默认节流对应单通道约20次/分钟；降低间隔前需核对企业微信实际配额。启用通道会开始处理已积压的PENDING任务，应先检查队列和演示数据。

## 发送与可靠性

数据库以notification_channel_gate行锁跨进程节流，再在短事务内将一个任务改为CLAIMED并写入lease与随机claim token。HTTP发生在事务之外，避免慢外部系统持有数据库行锁。成功回写必须匹配claim token，过期租约不能覆盖新状态。

只有HTTP200且响应JSON的errcode为0才标SENT。明确失败按2、4、8、16、32秒等有限退避重试，最多5次后DLQ。未收到可靠回执的超时、异常响应和进程死亡后的过期CLAIMED均为DELIVERY_UNCERTAIN，停止自动重发。队列不宣称Exactly Once；已经送达但回执丢失时必须由管理员先核实。

NotificationTasks.queryTasks()只返回任务状态、重试数、时间和脱敏错误码；retry(id)仅允许DLQ明确失败任务回到PENDING，拒绝对DELIVERY_UNCERTAIN直接重发。管理HTTP入口由主应用执行ADMIN鉴权及写请求头校验。

消息为text类型，来自Incident编号、标题、SEV、服务和环境等受控字段，按UTF-8限制为1800字节，不插入任意链接或执行内容。

## 本地验证与真实通道边界

NotificationFlowTest覆盖业务事务、重复创建、发送后不重发、HTTP不持业务事务、两个worker争抢与跨实例节流、5次失败DLQ、送达不确定停发、过期租约和UTF-8字节限制。WeComSenderTest验证官方地址限制、HTTP与errcode组合、异常脱敏，并使用本机HTTP stub执行真实JDK HttpClient收发。

本地stub不代表企业微信真实群消息已发送；未配置真实机器人且未获发送授权时保持disabled。真实通道验收需要用户提供机器人地址并明确授权发送测试通知。

## 2026-10-31 真实单条企业微信测试

用户已提供机器人地址并授权测试。地址仅保存到本机被Git忽略的.env，不回显到文档或报告。独立WeComProbe通过可执行包PropertiesLauncher启动，复用实际WeComSender，但不启动Spring、数据库和NotificationWorker；单次发送且不重试。

本次实际发送1条带测试编号的中文文本，官方接口返回HTTP200、errcode=0；记录为SENT/OK。最终是否在目标群可见仍需用户查看。回执留存于本地 `docs/verification/wecom-probe.json`（执行产物，不入库），不包含机器人地址或key。正式通知保持false，历史PENDING任务前后均10条，未被本次工具消费。

~~~powershell
# 只检查配置，不发送
./scripts/test-wecom.ps1
# 显式单条发送，不启用正式通知队列
./scripts/test-wecom.ps1 -Send
# 其他环境首次需要构建工具时（仍不发送）
./scripts/test-wecom.ps1 -Build
~~~

该命令每运行一次-Send最多发送一条；本次已发出，无需为确认而重复运行。状态DELIVERY_UNCERTAIN时先到群核实，不自动重发。未收到有效进程JSON会保存固定安全结果，避免旧成功残留；报告路径预先验证，非法路径不会启动发送。可用-ReportPath指定项目内JSON报告，仅用于独立验证。
## 2026-10-31 正式通知启用

用户已确认单条机器人消息收到，并同意处理历史任务后开启正式通知。本机 `.env` 现在为 `ONCALL_NOTIFICATION_ENABLED=true`，后端运行于127.0.0.1:8080，RocketMQ实际发布/消费已启动。其他新环境仍默认关闭。

已逐条核实10条历史PENDING均为dev联调/烟测数据且attempts=0。在channel gate锁及逐任务锁保护的同一事务中，将这10条标为SUPPRESSED、保留原文/事件/时间/未发送次数，记录HISTORICAL_TEST_SUPPRESSED并写入10条NOTIFICATION_SUPPRESS审计；未删除，也未发送。未知记录或在途任务会使切换停止，事务失败不部分提交。V14仅同步状态及审计动作注释，不改历史迁移。

启用后投递1条「企业微信自动告警通知启用验证」：签名Webhook → MySQL/Outbox → 真实RocketMQ → Incident → 通知任务 → 真实企业微信，状态SENT且attempts=1；旧10条仍SUPPRESSED、attempts=0。结果留存于本地 `docs/verification/wecom-activation.json`（执行产物，不入库）。

~~~powershell
# 查看本项目后台进程
./scripts/backend-local.ps1 -Action status
# 停止本项目后端，不停止其他Java/MySQL/MQ服务
./scripts/backend-local.ps1 -Action stop
# 已构建包的后台启动（需先确保RocketMQ运行）
./scripts/backend-local.ps1 -Action start
~~~

SUPPRESSED不是发送失败，不允许走DLQ重试接口，也不会被worker重新选中；管理员仍可查询其记录。新增2项回归确认抑制不发送/不重试/可追溯，以及不阻挡新PENDING发送；通知专项25项测试通过。

正式通知开启后，不能让合成告警测试与业务通知worker共享业务库。`smoke.mjs --mysql`与`diagnosis-real-smoke.mjs`会在正式开关为true时提前拒绝共享业务库执行；H2诊断评测与独立oncall_mq_validation仍关闭通知，不会经正式队列误发测试。手动demo-alert属于明确投递新告警，会触发正常通知。