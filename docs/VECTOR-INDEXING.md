# 版本化向量索引任务

本模块为Markdown切片提供真实Embedding与Milvus适配后的索引生命周期。默认禁用；未配置真实服务时不会伪造向量，也不会将CHUNKED显示为向量READY。文档正文版本的切片状态和审核发布状态保持原有语义，向量状态保存在独立kb_vector_index表。

## 管理接口

POST /api/v1/knowledge/documents/{docId}/vector-index使用JSON {versionId, expectedVersion}，仅admin可创建任务，保留现有X-OnCall-Client:web校验。文档须未删除/弃用，版本须属于该文档、已CHUNKED且有非空切片。禁用向量时返回503，关键词路径仍可使用。

成功返回202 {indexId,docId,versionId,status,profileId}。同版本同配置已有PENDING/EMBEDDING/INDEXING/READY时复用任务ID，既有READY不重复远端调用；FAILED可通过显式请求重置并重试。expectedVersion过时返回409。首次登记或失败重试递增文档乐观锁版本；任务后台状态推进不伪装成正文版本变更。

GET /api/v1/knowledge/vector-indexes/{id}返回状态、模型、修订、维度、集合、切片数、尝试数和固定错误码，每次再次按文档当前作用域和OWNER权限鉴权。删除后的历史任务入口返回404，不泄露正文或配置密钥。

## 模型隔离

profileId为模型名称、显式修订、维度、集合名称的长度前缀SHA-256。kb_vector_profile以collection_name唯一绑定一个不可变配置，kb_vector_index以document_version_id+profile_id唯一。模型、修订或维度改变而复用集合会409拒绝，应使用新集合，避免同chunkId下覆盖不兼容向量。调用方仍须准确维护modelRevision；不能声称仅凭同模型字符串能够检测远端权重静默变更。

## 后台一致性

VectorIndexWorker可通过oncall.vector.worker-enabled=false关闭定时执行；dispatch供受控测试调用，仍要求vector.enabled。后台按当前配置profile认领，任务PENDING→EMBEDDING→INDEXING→READY；远端网络全部在数据库事务外。

每批Embedding返回后验证条数、维度、有限非零向量，再续租。全部Embedding成功后才写Milvus，按稳定chunkId upsert，全部批次完成后核对本地切片ID/哈希快照，在短事务内标READY。部分向量写入不会使本地状态READY，失败后显式重试可幂等覆盖同一版本向量。

短写事务统一kb_lock→document→index锁顺序。租约90秒，每个受限网络批次后续租；过期任务最多自动恢复3次，达到上限FAILED。所有阶段和最终提交均要求当前claimToken与未过期租约，陈旧worker不能覆盖新持有者。模型调用的实际费用无法数据库回滚，重试可能发生重复计费，本地upsert幂等不代表外部调用Exactly Once。

只有当前人工PUBLISHED的active版本、未删除/弃用/过期且授权的文档，才可由检索层选入候选；向量READY本身不会自动审核或发布文档。旧active版本在新版本构建/失败期间继续可用。

## 删除与补偿

文档逻辑删除立即通过检索和索引读取的二次过滤隐藏。后台将相关索引标DELETED；只对当前配置profile集合调用deleteVersion，不删除其他模型集合。远端删除失败保留DELETE_PENDING，并在后续dispatch重试。旧worker网络调用与删除可能交错，因此在远端写入返回后若文档已删除，会再次登记DELETE_PENDING并执行删除，覆盖“清理完成后旧写入才返回”的竞态；此分支有重入worker测试。物理清理仍是补偿语义，不承诺跨系统原子删除；权限与数据库active过滤是不能绕过的安全边界。切换配置后旧集合清理需恢复对应profile配置或后续运维清理工作。

## 数据迁移与验证

公共V10新增kb_vector_profile、kb_vector_index两表，22字段均有中文注释，新增3个外键，不修改已部署的V1～V9。MySQL沿用项目连接InnoDB与UTC会话，H2测试使用兼容DDL。

VectorIndexFlowTest使用实际数据库事务与Mock远端客户端，覆盖队列持久化、网络不持事务、全量成功READY、失败重试、模型集合冲突、权限/删除、过期租约、陈旧令牌、删除补偿和并发唯一任务。测试先写后实现，Maven由主代理统一执行；离线Mock不代表已连接真实模型或Milvus。真实连通结果需另行记录。
