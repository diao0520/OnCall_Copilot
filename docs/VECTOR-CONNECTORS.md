# Embedding 与 Milvus HTTP 连接器

本轮只实现真实协议适配与本地HTTP契约测试，默认oncall.vector.enabled=false。没有配置或服务不可用时不生成伪造向量，不自动访问模型，不产生付费模型调用。启用仅允许服务端运维配置固定端点；文档正文和用户请求不能传入外部URL。

## 配置与接口

配置类VectorProperties前缀oncall.vector，字段为enabled、embedding-endpoint、embedding-api-key、embedding-model、dimension、model-revision、milvus-endpoint、milvus-token、collection、timeout-seconds、batch-size、embedding-send-dimensions。默认关闭；启用时必须有非空模型名，维度1～4096，批次1～32，单请求时限1～15秒（默认10秒）。构造和toString不暴露密钥。

默认Embedding端点为本机Ollama的OpenAI兼容路径http://127.0.0.1:11434/v1/embeddings，但代码没有内置模型，也不会自动安装或下载。默认Milvus为http://127.0.0.1:19530。远程端点必须HTTPS，本机HTTP只允许localhost、127.0.0.1或IPv6 loopback；拒绝userinfo、query凭据和fragment。端点由可信部署人员配置，不把任意文档链接作为工具请求目标。

EmbeddingClient.embed(List<String>)发送model/input/encoding_format=float；只有embedding-send-dimensions=true时才发送dimensions，以兼容不接受该参数的服务。响应按index恢复输入顺序，严格检查索引完整性、重复、数量、浮点有限值、目标维度和非零范数，返回不可变二维List。空向量、错误维度、NaN/Infinity或无响应都会失败，绝不补零或改用哈希向量。

MilvusVectorStore提供Entry(chunkId,versionId,vector)、ScoredId(chunkId,score)，以及ensureCollection/upsert/search/deleteVersion。主键使用稳定chunkId，版本为动态version_id字段，向量字段vector，COSINE度量。模型和修订与集合绑定由上层MySQL索引元数据管理，连接器描述既有集合并核验VarChar主键、非autoId、FloatVector维度、COSINE索引和动态字段。不能在已有集合中静默改变维度。

## 权限与查询边界

search只接受上层数据库权限过滤后的UUID切片白名单，最多1000个，按id in [...]发送给Milvus；没有任何可读切片时直接空结果，不发请求。白名单表达式只由严格验证UUID构造，不能注入用户过滤表达式。响应中的每个id必须属于白名单且不得重复，分数须为有限数值，否则整次响应失败，不暴露异常范围内容。上层在引用读取时仍需再次鉴权，以防查询期间删除或撤权。

请求体和响应各不超过1MB，连接超时3秒，总请求时限覆盖响应体完成；禁止HTTP跳转。错误只抛固定VectorUnavailableException（BusinessException503），不回显提供方原始响应、请求正文、端点URL或凭据。上层可据此明确降级关键词检索，但不能把降级写成向量成功。

## Milvus REST v2 协议

使用/v2/vectordb/collections/has、/create、/describe，及/entities/upsert、/search、/delete。只有HTTP200且code整数0才成功。创建quick setup时指定idType=VarChar、autoID=false、primaryFieldName=id、vectorFieldName=vector、metricType=COSINE、params.max_length=64与dynamic字段。upsert结果校验upsertCount；search读取平铺data数组中的id/distance。所有网络调用在上层数据库长事务之外执行。

官方核对来源：[Milvus2.6 Create](https://milvus.io/api-reference/restful/v2.6.x/v2/Collection%20(v2)/Create.md)、[Describe](https://milvus.io/api-reference/restful/v2.6.x/v2/Collection%20(v2)/Describe.md)、[Search](https://milvus.io/api-reference/restful/v2.6.x/v2/Vector%20(v2)/Search.md)、[OpenAI官方SDK Embedding响应](https://github.com/openai/openai-python/blob/main/src/openai/types/create_embedding_response.py)。Milvus三页官方文档已实际读取。OpenAI文档页面在当前网络返回403，官方SDK源码请求也被网络重置；上列SDK链接供后续复核，当前按OpenAI兼容的input/model及data[index,embedding]协议实现并本地契约测试，不声称已完成OpenAI云端兼容性或调用验收。

## 验证范围

VectorConnectorTest采用JDK HttpServer真实本机HTTP收发，覆盖默认关闭、凭据脱敏、端点白名单、批次和输入限制、响应重排、维度开关、错误向量/索引、重定向、响应上限、响应体超时、集合创建/描述不匹配、upsert元数据、权限白名单、恶意ID及外部错误脱敏。本地fixture只用于测试，不被应用注册为Embedding实现。实际模型语义质量及真实Milvus兼容性仍需配置服务后执行验收。
