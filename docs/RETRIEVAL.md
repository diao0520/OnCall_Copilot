# 可追溯检索与Hybrid RRF

> 2026-11-16 更新：当前新增 BM25/SPARSE，HYBRID 使用 BM25 + Dense RRF，向量不可用时 HYBRID 降级为 BM25_V1；DENSE 仍降级 KEYWORD_V1。下文没有 BM25、Hybrid 仅关键词、统一降级关键词等描述为历史边界，以 [Sparse/BM25](SPARSE-BM25.md) 为准；[57 条评测](RAG-EVALUATION.md)。

默认仅KEYWORD，向量适配器默认关闭。用户已选择先完成可配置代码、真实服务稍后接入，因此本轮没有加载真实模型或部署Milvus。

## 安全检索顺序

1. 按认证身份、SCOPE/OWNER、服务/环境、类型/组件及文档有效期进行SQL预过滤。
2. 仅当前active_version_id、CHUNKED、人工PUBLISHED且未删除/弃用的切片可作为候选。
3. 向量路径进一步要求同模型、修订、维度、集合的READY索引；最多1000个切片ID形成受限Milvus白名单，超限明确降级或503，不截断授权范围后伪装完整召回。
4. 对当前问题调用Embedding，使用COSINE向量查询。远端结果必须命中白名单、无重复并且分值有限。
5. 外部调用结束后再次核对文档当前权限、active版本、有效期和删除状态，阻止查询中途撤权或删除导致的正文回流。
6. 返回真实docId/versionId/chunkId/章节/行号并绑定retrievalSessionId。历史会话仅发起用户可读，读取时再次应用当前权限/版本和有效期。

向量调用不会把数据库事务保持到网络返回。远端内容和用户问题不能指定服务端点URL。请求时限、响应大小、密钥脱敏及集合格式约束见VECTOR-CONNECTORS.md。

## 策略与降级

POST /api/v1/knowledge/search在原字段之外支持strategy=KEYWORD/DENSE/HYBRID、allowFallback（默认true）。GET /knowledge/retrieval-capabilities只公开是否启用、支持策略及模型元数据，不返回端点或密钥。

| 请求 | 实际策略 | 排序 |
|---|---|---|
| KEYWORD | KEYWORD_V1 | 受限关键词命中数，最多200个候选 |
| DENSE | DENSE_V1 | COSINE结果顺序，最多40个向量候选 |
| HYBRID | HYBRID_RRF_V1 | k=60，score=sum(1/(60+rank)) |

Hybrid按chunkId去重并保留keywordRank/denseRank；同分以chunkId稳定排序，RRF分值不是概率或AI置信度。关键词为有界子串路径，当前没有BM25、分词器或重排模型。

未配置、无READY索引、候选超限或远端不可用时，allowFallback=true明确返回KEYWORD_V1、degraded=true和固定degradedReason，不伪装成Dense成功；allowFallback=false返回503。存在部分未索引切片时返回PARTIAL_VECTOR_INDEX标记，提醒向量覆盖不完整。无授权资料时不会向Milvus发送其他范围ID。DENSE路径没有凭空补齐未索引资料。

## 引用会话

kb_retrieval_session记录用户、策略、问题SHA256和24小时到期时间，不保存原始问题。kb_retrieval_hit绑定返回名次、文档版本、切片和路径排名，不复制正文。GET /knowledge/retrieval-sessions/{id}只允许原用户，过期或他人访问404；权限撤销、版本切换和删除后旧引用正文不会继续返回。每分钟短事务清理最多100个过期会话及其引用，数据量增长需后续运维容量治理。

## 索引版本

向量任务与Markdown版本状态分开：文档仍为CHUNKED，只有kb_vector_index为READY时代表该profile的全部切片向量远端写入确认。模型维度/修订/集合快照不可混用，同集合不能切换另一个profile；换模型应使用新集合并重新索引。数据库注册约束只对本项目库生效，部署必须为不同项目数据库使用独立集合，不能共用而绕过模型治理。

文档删除立即由SQL过滤不可检索，远端删除异步补偿；旧profile的物理清理需要相应profile配置的worker运行。在途upsert结束后再次检查删除状态并补偿，不把逻辑不可见误称物理已经删除。新版本向量失败不会降级已有旧版READY记录。

## 验证边界

VectorConnectorTest使用本机HTTP服务器验证真实JDK请求协议、超时/大小/跳转/错误脱敏和向量验证；VectorIndexFlowTest使用受控mock验证事务外远端调用、失败/租约/删除竞态；HybridRetrievalTest验证权限、排名、引用会话和明确降级。

scripts/vector-contract-smoke.mjs以真实MySQL运行应用，并显式启动本机Embedding/Milvus协议模拟器，用标注为CONTRACT_FIXTURE_NOT_A_REAL_MODEL的固定测试向量验证协议闭环。它不衡量语义质量、不证明真实Milvus版本兼容和实际模型效果。真实服务接入仍需配置.env并单独执行真实服务连通、维度和固定评测集验证。
