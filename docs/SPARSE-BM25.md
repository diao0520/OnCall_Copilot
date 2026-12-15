# Sparse / BM25 检索

`POST /api/v1/knowledge/search` 的 `strategy` 支持 `BM25` 和别名 `SPARSE`，实际策略返回 `BM25_V1`。不依赖 Embedding 或 Milvus，即使 `allowFallback=false` 也可独立使用。`KEYWORD` 保持原有兼容行为；`HYBRID` 改为 BM25 与 Dense 通过 RRF 融合，实际策略仍为 `HYBRID_RRF_V1`。向量不可用且允许降级时，HYBRID 返回 `BM25_V1`，DENSE 保留 `KEYWORD_V1` 降级行为。

BM25 使用真实稀疏倒排词项频率、文档频率 IDF 与长度归一：`k1=1.2`、`b=0.75`，IDF 为 `ln(1 + (N-df+0.5)/(df+0.5))`。每个 chunk 作为一篇文档，文本由标题、章节标题及正文组成。采用 Unicode NFKC 和小写归一，保留英文标识符中的点、横线和下划线，汉字使用单字和相邻双字词项；重复查询词不重复加权。分数不是概率。

先以 SQL 筛选调用者授权范围、OWNER 可见性、已发布的 active 版本、有效期及受管复盘发布状态，再在整个可见语料上建立请求级内存倒排索引，避免未授权文档进入统计。不会像向量候选过滤那样截断到前 1000 个 chunk。返回前和读取历史检索会话时仍重新检查权限与版本。`keywordRank` 在 BM25 和 HYBRID 中表示稀疏检索排名，沿用原持久化字段。

当前实现每次请求构建内存索引，适合现有规模；它没有实现持久化稀疏索引、后台增量更新或 Milvus Sparse 向量列。大规模语料应另行测量内存和延迟，再选用持久化倒排引擎。

示例请求：

```json
{"query":"连接池耗尽 HikariPool","service":"order-service","environment":"dev","strategy":"BM25","limit":5,"allowFallback":false}
```

验证包括 BM25 公式数值、词频和稀有词影响、长度归一、中英混排、Unicode、确定性排序、权限及有效期、HYBRID 降级行为。标准 RAG 评测另见评测文档，检索指标不代表真实模型生成质量。
