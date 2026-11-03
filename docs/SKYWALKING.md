# SkyWalking 告警适配

本轮适配基于Apache SkyWalking v10.2.0官方AlarmMessage及Webhook协议核对，不宣称已连接真实OAP。HTTP接入由主链路统一验签、来源启停、整批持久化和Outbox发布；适配器本身不访问数据库或外部网络。

## 官方协议依据

- [Webhook及官方JSON样例](https://github.com/apache/skywalking/blob/v10.2.0/docs/en/setup/backend/backend-alarm.md#webhook)
- [AlarmMessage字段](https://github.com/apache/skywalking/blob/v10.2.0/oap-server/server-core/src/main/java/org/apache/skywalking/oap/server/core/alarm/AlarmMessage.java)
- [DefaultScopeDefine范围编码](https://github.com/apache/skywalking/blob/v10.2.0/oap-server/server-core/src/main/java/org/apache/skywalking/oap/server/core/source/DefaultScopeDefine.java)

Webhook发送application/json数组，字段为scopeId、scope、name、id0、id1、ruleName、alarmMessage、startTime（Unix epoch毫秒）、tags（key/value对象数组）。当前AlarmMessage还可能携带hooks/expression/mqeMetricsSnapshot等元数据，本阶段不解释这些内容，也不将其中的文本或地址当作可执行指令。

官方Webhook可配置静态headers，但不会原生计算本项目每次请求所需的动态时间戳、nonce和HMAC。对接真实OAP时需要经过签名转换代理，或实现组织内受控的自定义hook；不能配置一次固定签名后长期使用。不能为了适配而关闭来源鉴权。入站原始字节必须在JSON解析前验签。

## 归一化接口

~~~java
var settings = new SkyWalkingSourceSettings("prod", "cn-east", "production");
List<GenericAlert> alerts = skyWalkingAdapter.normalize(rawBody, settings);
~~~

SkyWalkingSourceSettings还有6参数构造，最后3项为只读Map：serviceAliases、entityServices、severityByRule。Map在构造时防御性复制，单项配置最多100条，服务目标仅接受1～120位小写字母数字、点、下划线及短横线。

- SERVICE/scopeId=1：name按服务别名映射；无映射则去除首尾空白并使用Locale.ROOT转小写。含路径、空格、中文或过长的服务名必须配置显式别名，不进行猜测。
- SERVICE_INSTANCE/scopeId=2：必须用SkyWalkingAdapter.entityKey(scope,id0,id1)在entityServices中显式映射所属服务。不能把实例名直接当服务；instance输出为基于实体ID的稳定摘要，便于多实例聚合。
- 其他scope或不匹配scopeId：本阶段拒绝400；Endpoint、Relation等需要后续目录关系适配，不能丢失目标范围后随意归属服务。

环境、集群、命名空间和严重性映射都来自后端来源配置；请求体和tags中的environment/severity不能覆盖。默认severity=UNKNOWN，只有severityByRule中的显式规则映射可以设置P0/P1/P2或SEV1～SEV4。

sourceEventId使用scope/id0/id1/ruleName/startTime的长度前缀规范编码并做SHA-256，稳定且不依赖服务端投递时间。startsAt与occurredAt均使用上游startTime。协议没有恢复状态，本适配器仅生成FIRING，不将无告警、超时或文字恢复描述伪装成RESOLVED。

alarmMessage最多4000字符，title显示其前500个UTF-16代码单元且不截断Unicode代理对；消息为空时使用ruleName与name作为标题。当前GenericAlert没有description，本阶段不持久化截断部分及原始全文，不会宣称原始全文已经可审计。

## 边界与批量事务

| 边界 | 上限或策略 |
|---|---|
| 请求体 | 1 MB；入口先限制，适配器亦检查 |
| 告警批量 | 1～100条数组 |
| JSON | 嵌套最多8层，字符串最多4000，数字最多20位；重复字段或尾随JSON拒绝 |
| 告警对象 | 最多20字段 |
| 实体名称、ID | name≤500；id0/id1≤512 |
| 规则、消息 | ruleName≤160；alarmMessage≤4000 |
| tags | ≤100项，key≤64，value≤512，禁止嵌套值 |
| startTime | 必须为正整数epoch毫秒，不得比服务器时间快超过300秒 |

normalize先遍历校验整批，成功才返回不可变List。主接入服务应在同一个数据库事务中完成整批投递/事件/Outbox写入；任何一项失败回滚整批。nonce属于一次HTTP批次，只应登记一次，不能对每条事件重复消耗同一nonce。不得用逐项catch后部分202的方式掩盖失败。

适配失败统一BusinessException：HTTP400 / INVALID_SKYWALKING_ALERT。错误信息不回显原始恶意字段或载荷。来源配置本身不合法抛IllegalArgumentException供启动配置验证，不能将坏配置静默降级为其他环境。

## 验证与当前限制

SkyWalkingAdapterTest最终13项测试通过，覆盖官方双服务样例、稳定业务ID、服务/实例映射、整批拒绝、scope/id一致性、epoch毫秒类型、tag和JSON边界、只读配置、尾随JSON拒绝及Unicode安全截断。执行命令：mvn -pl alert-service -am test -Dtest=SkyWalkingAdapterTest -Dsurefire.failIfNoSpecifiedTests=false。

本机签名代理脚本scripts/skywalking-forwarder.mjs已实现，并在专项验收中临时启动，经独立Bearer令牌接收后转动态HMAC，整批接入真实MySQL/MQ。真实SkyWalking OAP尚未运行；该验证不冒充真实OAP来源联调。当前HTTP来源配置绑定环境/集群/命名空间，实体映射接口由SkyWalkingSourceSettings提供；服务实例目录的配置发布仍需后续管理层集成。
