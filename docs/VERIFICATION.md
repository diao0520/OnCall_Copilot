# 历史验证记录

本页保留各轮原始验证结果。试点与生产候选版本按 [长期交付与验收路线](LONG-TERM-DELIVERY.md) 记录构建产物、目标环境、门槛及证据。容量、隔离业务验收和评测归档见 [文档索引](README.md)。

## 向量适配与混合检索代码验证（2026-10-30）

用户明确选择先完成可配置适配器，真实服务稍后接入。本段为最新结果，下方阶段数据为历史记录。

| 检查 | 最终结果 |
|---|---|
| 后端 | 151/151通过，0失败/错误/跳过，含4项真实MySQL检查 |
| 行覆盖率 | 2097/2354 = 89.08%，80%门禁通过 |
| 前端 | 构建/类型/lint通过；21单测、7个Edge浏览器测试通过 |
| 本地连接器 | 21项本地HTTP测试验证真实JDK协议/安全/维度/超时/大小/禁跳转 |
| 向量索引流程 | 18项事务/租约/模型集合隔离/失败和删除竞态测试通过 |
| Hybrid/引用会话 | 9项排序、权限预过滤、调用后复核、降级、过期清理测试通过 |
| MySQL | V10/V11成功；26张InnoDB表含1框架表，16外键；25项目表194字段注释完整 |
| 协议契约整链路 | 本机HTTP模拟器+真实MySQL应用联调通过，严格标记非真实模型/Milvus |
| 真实模型/Milvus/企微 | 均保持关闭；未下载模型、未付费外部调用、未发送真实群消息 |

# 当前验证结果（2026-10-30）

当前交付已包含Markdown知识库第一切片。本页下方告警阶段数据为历史记录；本段为最新结果。

| 检查 | 结果 |
|---|---|
| 后端 | 103/103通过，0失败/错误/跳过；包含4项真实MySQL检查 |
| 后端行覆盖率 | 1395/1603 = 87.02%，80%门禁通过 |
| 前端 | 类型/构建/lint通过，17单测与5个Edge浏览器测试通过 |
| 真实知识库联调 | phpStudy MySQL上传、异步切片、草稿隔离、发布、新版切换、真实浏览器与删除过滤全部通过 |
| 数据模型 | V8/V9成功；22张InnoDB表（含框架表）、12外键；21张项目表154字段中文注释无缺失 |
| 通知 | 按用户要求继续关闭，没有实际群外发 |

# 第一阶段告警链路验证记录

验证日期：2026-10-29（Asia/Shanghai）。当前结果以本页为准；初期工程与修复历史保留在[历史记录](verification/history-first-slice.md)。本轮是告警可靠链路，不代表完整PRD MVP或生产验收。

## 最终结果

| 项目 | 实测结果 |
|---|---|
| 后端测试 | 76/76通过，0失败、0错误、0跳过（本轮显式启用3项真实MySQL检查） |
| 行覆盖率 | 903/1065 = 84.79%，80%门禁通过 |
| 格式和构建 | Spotless、Maven verify及独立可执行包通过 |
| MySQL | phpStudy8.0.12；17张InnoDB表、8个外键；V1～V5迁移均成功，连接会话UTC |
| 真实MQ | Apache RocketMQ5.5.1，NameServer/Broker/管理工具与客户端实际运行 |
| 重复投递/聚合 | 独立MySQL+MQ下1000投递→1事件/1Incident/1通知任务；50并发实例→50事件/1Incident/1通知任务 |
| 真实浏览器 | Edge经Vite代理登录、详情、认领，重启后状态/版本/时间线保留 |
| MQ专项故障 | SkyWalking签名转发、真实重投、毒消息隔离、Broker停机恢复、消费DLQ与原eventId重放全部通过 |
| 通知 | 13项本地事务/HTTP测试通过；用户明确选择真实企业微信保持关闭，无实际群外发 |
| SkyWalking | 13项适配器测试及HTTP批次/签名代理→真实MQ集成通过；未连接真实OAP |
| 脚本 | 初始化/安全.env加载器7项测试在PowerShell7下通过；语法检查通过 |
| 审查 | 规划、TDD和代码/安全子代理参与；最终验证数据源隔离、清理兜底及父锁顺序已复查 |

测试分布：基础告警23、消息14、批次/管理10、SkyWalking13、通知流程8、HTTP发送器5、真实MySQL3，共76项。最终结果位于alert-service/.build-verification/surefire-reports，覆盖率报告位于alert-service/.build-verification/site/jacoco/index.html。开发包为alert-service/.build-dev/alert-service-0.1.0-SNAPSHOT-exec.jar，由同一已验证构建复制；开发脚本后续也使用.build-dev，避免IDE与Maven共用target造成间歇性缺类。

## 真实运行证据

[运行计数与清理核验](verification/rocketmq-runtime-checks.txt)保存只读SQL和Broker查询结果。最终隔离库内：

| 场景 | HTTP投递数 | 有效关联事件 | Incident数 | 通知任务数 |
|---|---:|---:|---:|---:|
| 相同业务事件重投 | 1000 | 1 | 1 | 1 |
| 不同ID的50实例 | 50 | 50 | 1 | 1 |

专项环境使用oncall_mq_validation专用库/账号、oncall-validation-alert Topic及oncall-validation-consumer组，不与既有应用共用消费状态。

Broker停机时接入仍返回202并持久化，发布失败计数可见；恢复后积压形成唯一Incident。毒消息只存hash和安全摘要，正常消息继续消费。消费故障阶段，测试先暂停该验证实例的发布器，在独立库用临时唯一索引和单条其他组marker构造确定性事务冲突；原生生产者发送已登记Envelope，Broker确认后才记该测试发布状态。消费者有限重试进入真实Broker DLQ，确认无Incident部分提交；清除故障后保留eventId重放成功，审计落库。

最终原生Broker查询仍可定位1条对应死信，验证库遗留故障索引数0、blocker marker数0。测试服务和签名代理进程已停止；本机Broker/NameServer保留用于继续开发，可用scripts/rocketmq-local.ps1 -Action stop停止。

## 修复及实际边界

- MyISAM问题通过MySQL专属V2转换和会话引擎策略修复，未修改phpStudy全局默认配置；V1原文/checksum保留。
- V4曾因会话时区和Unix起点附近种子时间失败。已核对新建空表及失败点后仅修复失败登记，调整安全种子/可恢复DDL；成功迁移版本没有改checksum。MySQL会话统一UTC。
- 新消费组从FIRST_OFFSET读取；processed_event按消费组唯一，聚合关系按业务eventId再防重，消费组更名不会重复Incident关联或通知。
- Outbox认领短事务、网络事务外、令牌匹配回写、过期租约恢复；消费者有配置化事务时限及同连接MySQL锁等待参数，父行锁先于外键子表写入。旧MySQL查询取消的物理时延不作为硬SLA承诺；最终死信验收采用确定性约束故障，而非不稳定的锁取消路径。
- 专项验证强制指定独立SPRING_DATASOURCE URL/账号/密码，清除继承覆盖；每项finally清理独立尝试，单项失败不会跳过其他恢复和进程停止。
- 本轮不含生产Broker认证/HA/容量、完整Java依赖CVE扫描、真实OAP、群通知、RAG或工单闭环。计数是功能验收，不是生产性能指标。

## 复现

~~~powershell
# PowerShell7；首次准备见README和MESSAGING.md
./scripts/rocketmq-local.ps1 -Action start
. ./scripts/load-env.ps1
$env:ONCALL_MYSQL_RELIABILITY_TEST = 'true'
mvn '-Doncall.build.directory=.build-verification' spotless:check verify
node scripts/smoke.mjs --mysql --rocketmq --stress
# 本机独立专项库已准备；其他环境首次需setup-mq-validation.mjs
node scripts/mq-reliability.mjs
~~~

服务密码仅保存在忽略的.env与.env.mq-validation，管理员密码未保存。报告、依赖树和日志均不记录实际密钥。使用ECC Spring Boot/验证流程；未获任何ECC会话Hook实际运行记录，因此不宣称已保存全局会话记忆。未提交、推送或部署外部服务。

## 数据库中文注释优化（2026-10-30）

MySQL专属V6为16张项目表与103个字段补齐中文表/列注释；V7纠正隔离表按consumer_group+message_key去重的说明，保留已成功执行V6。Flyway框架表不纳入项目字段字典。

已在本机oncall库应用V6/V7，并逐项核验实际information_schema注释与[字典清单](database/schema-comments.json)完全一致，缺失表注释0、缺失字段注释0。迁移前快照与迁移后DDL去掉注释后比对通过：类型、长度、精度、可空、默认、自增属性、索引、外键和业务行数保持不变。MySQL在MODIFY后显式展示原有utf8mb4字符集，与utf8mb4_bin的隐式字符集等价；验证仅规范化这一等价显示，不忽略排序规则差异。事务回滚测试可能消耗自增序号，比较忽略表级下一自增值，仍保留AUTO_INCREMENT字段属性校验。

MySQL完整性新增1项实际数据库注释覆盖检查，累计77项测试通过（其中4项真实MySQL），后续V7定向MySQL4项再次通过。验收结果见[数据库注释验证](verification/database-comments.json)，开发人员说明见[字段字典](database/SCHEMA.md)。

复核命令：node scripts/verify-schema-comments.mjs（需保留.local/schema-comments/before-apply.json迁移前快照）；脚本仅连接本机oncall库且只读查询。新环境先运行--before采集快照，再执行Flyway迁移和比对。DDL会有短暂元数据锁，需避开大流量；本轮本机数据量下完成，未宣称零停机大表验收。

## I2知识库第一切片（2026-10-30）

后端新增MarkdownChunker11项单测、KnowledgeFlowTest12项集成、KnowledgeSearchTest3项，叠加原77项共103项。草稿禁止检索、发布指针切换、跨scope/OWNER权限、版本冲突、删除后切片/任务不可读、失败重试/过期租约、SQL通配符按字面匹配、有效期/弃用过滤均有数据库/API断言。元数据不可静默随新版本改变，标签序列化膨胀提前400拒绝；知识短写事务统一kb_lock→doc→version/task锁顺序，文档解析不持有长事务锁。

真实联调由scripts/knowledge-smoke.mjs完成，使用本机oncall专用账号、临时随机管理员密码、独立端口18086/15176与唯一knowledge服务标记。文档上传后确认CHUNKED而非READY，未发布查询为空，发布后可查真实version/chunk/行号，新版审核前旧版可用，审核后原子切换，浏览器进入知识页查看详情；finally逻辑删除测试文档并停止测试Java/Vite/Edge进程，不改变已有资料或外发消息。

前端5项浏览器测试含原事件3项和知识库2项，均为拦截数据以保证UI可重复回归；真实MySQL联调另行执行，二者不混为同一种证据。已检查知识页截图，正文中的HTML按纯文本展示。

最终报告和exec包位于alert-service/.build-knowledge，开发启动路径.build-dev已同步V8/V9最终包。MySQL注释/迁移只读证据见[知识库数据库核验](verification/knowledge-mysql-checks.txt)，完整字典已更新到21表154字段。

限制：仅Markdown JSON上传和有界关键词检索，不包含PDF/DOCX、Embedding/Milvus、Dense/Hybrid、模型调用、私有组织角色、物理删除或大库性能验收。CHUNKED/KEYWORD_V1/NOT_CONFIGURED明确显示，不宣称已完成完整向量RAG。

## 向量适配完整验收（2026-10-30）

测试构成：前阶段103项 + 连接器21项 + 索引18项 + Hybrid9项 =151。完整Maven verify、Spotless及覆盖率门禁在alert-service/.build-vector完成，最终exec包同步至.build-dev。前端最终7项浏览器回归包括原事件、知识库、独立向量任务轮询、明确降级提示和能力接口缺失时安全禁用向量入口。前端mock测试不能替代真实模型质量测试。

[本地契约报告](verification/vector-contract-smoke.json)由scripts/vector-contract-smoke.mjs生成：真实MySQL运行应用，HTTP模拟器显式提供CONTRACT_FIXTURE_NOT_A_REAL_MODEL固定三维向量和Milvus REST协议fixture，验证索引READY、Dense/Hybrid-RRF路径、远端503允许降级/严格503、会话引用删除后过滤、远端删除补偿。它不是实际模型效果或真实Milvus服务兼容证明；没有把模拟向量用于正常运行配置。进程和文档在finally清理（文档逻辑删除），保留最小可审计测试元数据。

[数据库核验](verification/vector-mysql-checks.txt)确认V10模型配置/索引任务及V11引用会话迁移成功，新旧表全部InnoDB且中文注释无缺失。V11首轮因MySQL8保留词dense_rank导致失败，核对只有空会话表后仅移除失败登记并改为dense_position；成功的V10及其他历史迁移不修改。H2/MySQL全回归后确认通过，不以H2结果替代MySQL。

审查已核对：SQL预过滤只发当前用户可读切片白名单；Milvus越界ID/异常维度/零向量/非有限数拒绝；网络后及会话回放再次鉴权；同集合绑定不可变模型profile；索引所有远端调用在事务外、全部upsert成功且快照/租约有效才READY；删除与在途upsert竞态重新补偿。物理清理旧profile需相应配置worker继续运行，逻辑不可见与物理清理不混称。

本轮没有额外安装模型或Milvus，不执行真实外部连通；.env已显式ONCALL_VECTOR_ENABLED=false且ONCALL_NOTIFICATION_ENABLED=false。真实服务接入仍需实际模型/修订/维度/集合、服务TLS/认证、Dense语义测试与固定数据集对比评测。

复现：mvn -o '-Doncall.build.directory=.build-vector' spotless:check verify（设置ONCALL_MYSQL_RELIABILITY_TEST=true并加载.env才包含4项真实MySQL）；node scripts/vector-contract-smoke.mjs仅启动本地协议模拟器。首次准备依赖和完整配置说明见VECTOR-CONNECTORS.md、VECTOR-INDEXING.md及RETRIEVAL.md。

## 本地模型部署与双提供方（2026-10-30）

用户授权真实部署后，已核对硬件：Ryzen7 8745H、约20GBRAM、Radeon780M、BIOS虚拟化开启；实际Ollama日志选择CPU（驱动未满足GPU推理要求，未修改驱动）。官方Ollama0.40.13 Windows ZIP下载完整并匹配GitHub官方SHA256，独立服务监听127.0.0.1:11434，进程路径/PID/启动时间校验，模型文件位于项目.local。

qwen3-embedding:0.6b与qwen3:1.7b均下载完成并通过Ollama层校验。真实中文Embedding1024维通过，真实LLM返回有效中文。脚本最后样本Embedding1596ms、LLM8013ms，仅表示该本机功能请求、非压测。首轮LLM128输出预算被思考占满而无最终正文，改用512预算后验证最终content；不将reasoning字段当回答或记录到验收报告。应用Java EmbeddingClient/ChatClient的2项真实模型测试也已通过。

后端最终177项测试全部通过，包含18项LLM适配器、6项Embedding提供方选择/绑定和2项真实模型检查；详见[开发验证](verification/local-model-development.json)和[真实模型响应记录](verification/local-model-runtime.json)。最终exec同步.build-dev。LOCAL/EXTERNAL分别选定，无自动云回退，外部HTTPS配置/密钥独立保存，不执行付费调用。

Docker Desktop官方安装包已完整下载，Authenticode签名有效且安装完成，CLI29.9.2/Compose5.6.1。WSL3.0.3已安装，VirtualMachinePlatform和Linux子系统启用结果包含RestartNeeded=true；当前尚未重启，Docker Linux引擎未运行，因此Milvus2.6.14尚未启动/实测。官方Standalone compose经SHA256核验，loopback端口、独立容器/网络及绝对卷路径已准备，避免继承其他项目DOCKER_VOLUME_DIRECTORY。不会自动重启或代替用户同意Docker首次条款。

剩余步骤：保存工作后手动重启→首次打开Docker Desktop阅读确认条款/启动WSL2 Linux引擎→运行scripts/milvus-local.ps1 -Action start→真实Milvus建集合/索引/写入/检索验收→开启ONCALL_VECTOR_ENABLED。本机Embedding/LLM选择LOCAL，LLM适配开启但没有Agent/公开聊天入口；整体向量仍关闭，企业微信关闭。未声称Milvus已经部署成功。

7份PowerShell7部署/切换/续接脚本语法检查通过，使用官方来源和校验；本项目Ollama服务保留运行。详情见MODEL-PROVIDERS.md，重启后可运行resume-local-ai.ps1继续，不自动接受外部服务许可或输出真实密钥。

## 2026-10-30 重启后复查

本地 Ollama 已重新启动，真实 Embedding 响应为 1024 维（本次约 1151ms），LLM 返回有效中文回答（本次约 7926ms）。未调用外部 API。

Docker Desktop 启动日志报告 `HCS_E_HYPERV_NOT_INSTALLED`。管理员检查确认 BIOS 虚拟化和 SLAT 可用，VirtualMachinePlatform / WSL 均 Enabled，hypervisorlaunchtype 为 Auto，但 HypervisorPresent=false。系统为 Windows 11 家庭版。已补充启用此前 Disabled 的 HypervisorPlatform，系统返回 RestartNeeded=true；尚未自动重启。相关原始诊断保存在忽略目录 `.local/model-deployment/post-reboot-*.json` 与 `hypervisor-repair.json`。

请保存工作后再次手动重启，打开 Docker Desktop，再检查 Linux 引擎。该组件启用后能否解决故障仍需重启后实测；Milvus 尚未启动，也尚未完成真实索引/检索验收，向量功能继续关闭，企业微信继续关闭。续接脚本现直接核验 Docker Linux 引擎，检查限时 20 秒，不再把 wsl --status 返回成功当作 Docker 可用。
## 2026-10-31 本地 Milvus 真实验收完成

第二次重启后 HypervisorPresent=true，Docker Linux 引擎已就绪。Milvus v2.6.14、etcd v3.5.25、官方同版本 MinIO 二进制构建的本地镜像均 healthy；Milvus healthz 返回 OK。官方 OCI 镜像层已按官方摘要核验。本机 Ollama 两模型再次实测通过，Embedding 1024维、LLM 中文回答正常。

`node scripts/vector-real-smoke.mjs` 已执行通过真实 MySQL + Ollama + Milvus 的发布/异步索引 READY、Dense/Hybrid-RRF、草稿排除、operator作用域、会话归属与引用复核、原始行号及删除补偿。独立测试文档、集合与临时应用进程均已清理；证据见 [真实向量验收](verification/vector-real-smoke.json)。未使用固定测试向量，也未调用外部 API 或企业微信。本次仅验证服务与工程链路，不评价模型检索质量。

本机 `.env` 已启用 ONCALL_VECTOR_ENABLED=true，Embedding/LLM 保持 LOCAL，企业微信 false。已有文档需要在工作台创建对应向量索引，READY后才参与向量检索。应用读取配置需要重新启动；本次验收应用使用独立18089端口并已停止，未遗留后台测试应用。Milvus/Ollama服务保留运行。

此前“待重启/未部署”的段落为历史检查记录，当前状态以本节和本次真实验收报告为准。依赖部署脚本已完成PowerShell语法检查，Compose config通过，新验收脚本Node22语法检查通过；生产Java代码本轮未改动。
启动维护复核：已修复每次启动强制拉取的问题；存在本地 Milvus 镜像时直接复用，本地 MinIO 镜像会先通过无网络、只读临时容器校验其二进制官方固定 SHA256，通过后无需访问 GitHub。Docker CLI 不在 PATH 时两个脚本均回退到安装路径。已移除当前子进程 PATH 的 Docker 项并阻断 PowerShell 外部 API 请求，真实重复启动验证通过；未中断已有三个服务。
## 2026-10-31 Incident AI 诊断完成

按用户方案完成手动触发、Incident快照、已发布授权知识检索、后台异步诊断、严格JSON报告与真实引用、持久SSE、历史、新会话重试、取消、人工反馈以及管理员模型状态。知识不足返回PARTIAL且不调用模型；错误保存安全码；撤回证据后整份报告隐藏。前端在401/403/404后清空敏感缓存，历史选择先重新鉴权，旧异步响应不能恢复已失效报告；安全审查复核通过。

后端全量215项测试，0失败/0错误/0跳过，包含真实MySQL和本地模型检查；JaCoCo行覆盖2848/3153=90.33%。前端31项单测、15项浏览器测试，ESLint、vue-tsc与生产构建通过；api.ts+diagnosis.ts测试范围行覆盖98.36%、分支95.19%，该数字不代表所有Vue组件覆盖率。证据见 [开发验证](verification/diagnosis-development.json)。

真实脚本 `node scripts/diagnosis-real-smoke.mjs` 已通过：MySQL、Milvus、Ollama Embedding/LLM、HMAC告警聚合、浏览器手动开始、结构化报告与canonical知识引用、SSE、相同幂等键并发4次只复用同Session、刷新历史、反馈和operator越权隔离。浏览器仅POST创建1次；离线实验将隔离测试应用指向未监听的本地模型端点，得到FAILED LLM_UNAVAILABLE，重试创建新Session并保留旧错误；没有停止用户Ollama。删除知识后旧报告/evidence隐藏，无知识返回PARTIAL。证据见 [真实诊断验收](verification/diagnosis-real-smoke.json)。

临时文档、Milvus集合、前后端测试进程均已清理；Incident与诊断历史作为审计保留。真实服务Milvus/Ollama保持运行。应用包已同步.build-dev。V12/V13已在真实MySQL成功迁移，项目表30/字段227/外键20，InnoDB与中文注释检查通过，见 [数据库验证](verification/diagnosis-database.json)。

企业微信继续关闭，未调用外部API，没有自动执行修复。此次不评估模型准确率、生产容量或真实根因确认。
## 2026-10-31 诊断评测基线

完成8案固定合成题库、纯规则评分器、独立H2+真实Milvus/Ollama评测脚本与结果报告。首轮8案结构/引用/权限边界硬检查全部通过，4案COMPLETED各1次真实LLM调用，4案无可用证据PARTIAL各0次LLM调用；提示注入惰性标记未进入报告。概念组规则覆盖8/8，仅为启发式，不等于准确率。人工语义复核和重复运行稳定性尚未评估。

新增16项评分器单测与1项缺包故障子进程测试全部通过，覆盖虚构来源、错误版本/行号、不可观测调用、空概念分母、结构失败，以及初始化失败仍保存8个NOT_RUN的报告。审查指出的缺包后计算摘要再次异常已修复。没有修改生产Java/Vue功能，本轮未重复运行此前215项后端和15项浏览器回归。

结果见 [评测摘要](evals/results/diagnosis-eval-latest.md)、[完整结果](evals/results/diagnosis-eval-latest.json)、[开发验证](verification/diagnosis-evaluation-development.json)。原运行的脚本与题库摘要已核对归档；评测临时文档、随机向量集合及应用进程均已清理，隔离H2记录保留。原Ollama/Milvus继续运行，企业微信关闭，未调用外部API。
## 2026-10-31 诊断三轮重复评测

新增严格版本比较模块、三轮串行执行命令、独立比较CLI；37项评测工具测试全部通过，涵盖原17项、新16项统计测试、2项批处理故障测试及2项CLI路径保护。代码审查未发现阻断问题。本轮未修改生产Java/Vue代码，未重复执行无关全量测试。

真实同版本三轮完成，共24个案例槽位，23通过；三轮全部通过案例7/8=87.5%，至少一轮通过8/8=100%（后者不作为稳定性通过结论）。第2轮upstream-timeout为FAILED/INVALID_DIAGNOSIS_REPORT，另外两轮同案成功；失败保持原样，质量门禁未全通过。12个拒绝无证据推断场景均PARTIAL且零LLM调用，共12次真实LLM请求。结构化拒绝保证不发布未通过校验的报告，但具体校验失败字段还需后续增加安全原因码定位。

同批次第一轮对第二轮比较检测到1项硬检查退步（CLI返回2），第一轮对第三轮无退步（返回0）。原单轮基线因缺配置/runner版本不同明确不可严格比较，不补写旧元数据制造可比结论。随机引用ID先归一化；文本变化不直接判语义错误。实际运行的脚本/评分器/题库摘要已核对并归档在忽略目录。

全部临时评测文档、向量集合、应用与计数代理进程已清理，模型和Milvus保持运行；企业微信关闭、外部API未调用。结果见[三轮分析](evals/results/diagnosis-repeat-analysis.md)、[原始批次](evals/results/diagnosis-repeat-latest.json)、[工具验证](verification/diagnosis-repeat-development.json)。语义准确率、真实故障泛化及生产可靠性仍未评估。
## 2026-10-31 结构化输出可靠性改造

Parser提供12类固定原因码、精确白名单及真实引用enum生成Schema，拒绝重复键/尾随JSON/未知字段/错误枚举/不连续步骤/伪造重复引用，修复大整数int截断。Worker精确透传安全码、拒绝伪造前缀并处理null；原始模型内容和解析异常不持久化，旧错误不重新分类。前端提供固定中文提示并保留技术码。Prompt升级incident-readonly-v2，生成约束为1原因、2人工步骤、1到2限制；服务端读取契约未放宽，不自动补造引用或隐式重试。

最终后端239项测试全部通过（0失败/0错误/0跳过，含真实MySQL与本地模型检查），行覆盖2916/3224=90.45%。前端33单测、15浏览器测试通过；ESLint/vue-tsc/Vite build通过，api.ts+diagnosis.ts覆盖范围行98.4%、分支95.37%，不代表全部Vue组件覆盖率。安全审查未发现阻断问题。最新应用包已同步.build-dev；真实浏览器smoke脚本默认包路径也改为.build-dev，避免沿用旧诊断构建。

同题库/同评分器/同模型权重/同生成预算的新三轮实测24/24硬检查通过，每轮4次LLM请求（共12次），12个无可用证据样本均PARTIAL且零LLM调用。单生成报告均1原因/2步骤。新版本内部严格可比，第1对第2/3轮无硬检查退步。原23/24基线和INVALID_DIAGNOSIS_REPORT旧失败未覆盖；应用包与Prompt已变，跨版本严格比较不可比，不声称统计显著改善或已反推历史失败字段。临时资源全部清理，企业微信关闭、外部模型API未调用。

证据：[新版三轮分析](evals/reliability-v2/analysis.md)、[开发验证](verification/diagnosis-output-reliability-development.json)、[原因码说明](DIAGNOSIS-REPORT-VALIDATION.md)。人工语义准确率与生产可靠性仍未评估。
## 2026-10-31 企业微信真实通道验证

完成独立一次发送CLI与PowerShell7包装脚本，使用项目实际WeComSender，不启动Spring/数据库/历史通知队列、不自动重试。专项Probe/Sender/NotificationFlow测试通过；真实可执行包的check、缺配置和故障记录路径验证通过。审查发现的异常不落盘与报告路径后置问题均已修复并以无效JVM选项/非法路径故障测试核验，无重复网络发送。

用户提供真实机器人地址后已实际发送1条，官方回执HTTP200/errcode=0，对应SENT/OK；真实目标群可见性待用户核对。正式通道仍false，10条PENDING历史任务前后不变。配置写入忽略的.env，所有报告不包含Webhook/key。证据见wecom-probe.json、wecom-development.json、wecom-backlog-before/after记录（初次盘点文件为wecom-backlog.json）。本轮未启动正式自动通知。
## 2026-10-31 正式企业微信通知已启用

真实群收件确认后，用户授权处理历史任务并启用。10条已核实的未尝试dev测试通知在锁保护事务中标SUPPRESSED，保留记录与消息并追加10条审计，未发送/未删除。现有166条已发布告警在正式消费组均已处理，无旧MQ消息遗漏；新验证告警发布消费后账本仍无未处理项。

正式.env开关true，项目自身RocketMQ与mysql后端后台启动，8080健康UP。V14元数据注释迁移成功，字段字典已同步。新签名验证告警走完整真实链路，通知SENT/attempts1；最终SUPPRESSED10、SENT1。后端生命周期脚本核对PID、创建时间字符串、Java路径和jar命令归属后才管理进程，不操作其他服务。

通知专项25项通过（Flow10/Sender5/Probe10），其中新增2项证明抑制不发/不重试/保留可查且新消息不受阻。共享业务库的合成告警smoke新增提前阻断，实际验证在任何消息创建前拒绝；H2/独立验证库路径不受影响。证据见[正式通知切换](verification/wecom-activation.json)。这次仅自动链路验收发送1条新验证消息，未补发旧通知。
## 2026-10-31 只读工具与统一Evidence

完成受控服务目录、指标/Trace/日志/健康/知识/部署协议，固定安全计划与统一账本；实际本机SELF的指标、健康、构建版本及原知识工具可用，真实Prometheus/OAP/Loki未接，不编造来源。Root报告绑定全部实际模型输入，撤回目标时整份隐藏；Session失败/取消/过期统一收尾RUNNING；tools=false保持旧报告契约。新增集成测试覆盖未引用输入撤回、取消后不新call、lease终止和无知识不调模型。

最终后端293项全通过，覆盖89.41%；前端42单测/17模拟浏览器通过，静态/类型/构建与覆盖率门禁通过。独立H2真实JVM/health/build-info、Embedding/Milvus、本地LLM和浏览器验收通过，输出PARTIAL正确反映Trace/日志未配和当前快照局限。目标禁用后隐藏原报告与观测，知识引用独立保持授权。首次浏览器验收仅提示文本断言不一致，统一“诊断输入证据”文案后完整重新验收通过。证据见tool-evidence-real-smoke.json、readonly-tools-development.json、tool-evidence-database.json。

真实MySQL已迁移V15/V16，项目33表279列24FK，全InnoDB注释齐全，字段字典同步。无活动诊断时更新本项目后端，登记oncall-alert-service/dev真实SELF健康目标，工具启用、正式企业微信仍启用；通知仍SENT1/SUPPRESSED10，无新增群消息。未实现自适应Graph/人审工单，本轮是I3工具与证据基础层。