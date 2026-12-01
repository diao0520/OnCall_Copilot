# I2 第一切片：Markdown知识库

> 2026-11-16 更新：当前已扩展 MD/PDF/DOCX/TXT 入库，原 Markdown 限制为历史边界；最新接口、解析范围和限制见 [多格式入库](DOCUMENT-INGESTION.md)。

本切片实现Markdown上传、版本、权限、异步切片、人工发布、失效过滤与可追溯关键词查询。未接入Embedding/Milvus，状态明确为CHUNKED而不是READY；indexKind=KEYWORD_V1、embeddingStatus=NOT_CONFIGURED。向量检索和Hybrid属于下一切片。

## 上传与元数据

POST /api/v1/knowledge/documents使用JSON上传，字段title、docType、service、environment、visibility、filename、content必填；component、tags、versionRange、effectiveFrom、effectiveTo可选。只接受无路径的.md文件名；正文最多200000字符且UTF-8不超过512KB，NUL拒绝。请求入口上限1MB。原始Markdown保存在数据库版本表，不拼接任意文件路径，不加载外链或执行文档命令。

所有写操作仅admin；operator只读其授权服务与环境。visibility=SCOPE按范围授权，OWNER仅所有者与admin。分页过滤在SQL中执行；详情、切片、任务及检索结果读取均再次授权。已删除文档在所有读取入口返回404，不通过旧切片或任务ID泄漏正文。

## 版本和人工审核

上传返回202 data={docId,versionId,taskId}。重复内容在同服务/环境活跃文档中拒绝409。POST /documents/{id}/versions显式提交新版本及expectedVersion，主题元数据（包括服务、环境、可见性、标签和有效期）不可在新版接口中改变，仅替换正文；变更返回409，已有运行任务时拒绝。新版上传和切片不会自动覆盖activeVersionId，旧发布版本保持可用。相同正文版本拒绝409。

后台任务为UPLOADED→PARSING→CHUNKING→CHUNKED，DRAFT默认不可正式检索。POST /documents/{id}/publish提交{versionId,expectedVersion}，仅允许已CHUNKED版本，人工审核后reviewStatus=PUBLISHED并原子切换activeVersionId。当前无向量索引，发布仅开启安全关键词路径。

同一文档的内容状态、审核状态及向量任务各自持久化。`DocumentStatus` 管理内容准备（`UPLOADED → PARSING → CHUNKING → CHUNKED`，失败可显式重试，租约回收可恢复到解析）；`KnowledgeReviewStatus` 管理 `DRAFT/PUBLISHED`；导入任务以 `IngestionTaskStatus` 单独记录认领、完成及取消。`VectorIndexStatus` 管理每个索引配置的 `PENDING → EMBEDDING → INDEXING → READY`，认领令牌与有效租约保护处理过程。删除状态沿用 `DELETED`，当 `error_code` 为 `DELETE_PENDING` 时仍需清理外部索引。复盘知识另要求审核及向量 `READY` 通过后才切换可检索版本。

DELETE /documents/{id}?expectedVersion=N立即逻辑删除、清空active并取消任务，不做物理清除。POST /documents/{id}/reindex {expectedVersion}仅重试最新FAILED版本；已成功切片版本不原地重写，要求显式上传新版，避免改变现有引用。该阶段原始正文和历史切片按权限保留，后续增加物理清理和保留策略。

## 任务与切片

KnowledgeWorker使用kb_lock专用短事务认领，不占用告警消费锁。解析在事务外，租约60秒，过期恢复最多3次；完成时令牌校验，全部切片和CHUNKED/SUCCEEDED状态在同事务提交。失败不产生部分有效切片，新任务不改变旧有效版本。删除后陈旧worker无法回写。

GET /knowledge/tasks/{taskId}轮询PENDING/PROCESSING/SUCCEEDED/FAILED/CANCELLED。oncall.knowledge.worker-enabled默认为true；自动测试可设false后显式dispatch。切片保存chunkId、versionId、chunkNo、sectionTitle、startLine/endLine、textContent、textSha256，编号从1，真实Markdown行号，不捏造页码。正文通过Vue文本显示，不能执行HTML或Shell/SQL。

## 数据与注释

V8新增kb_lock、kb_document、kb_document_version、kb_chunk_meta、kb_ingestion_task，所有新表/字段带中文注释。公共迁移使用MySQL/H2兼容语法，MySQL连接会话仍强制InnoDB和UTC。active/latest版本指针由同库短事务维护；正文版本/切片/任务有外键。Embedding模型与维度不填虚假默认值，后续接向量索引时另建模型/索引元数据和迁移。

待完成：PDF/DOCX解析、对象存储、独立知识管理角色、多服务/环境scope、Embedding/Milvus、向量索引发布与RRF评测、物理清除任务。当前不宣称满足完整FR-019向量READY验收。

## 关键词预览与验证

POST /knowledge/search要求明确service/environment，权限、删除、弃用、生效日期、active版本、CHUNKED和PUBLISHED均在数据库候选过滤中执行。查询最长500字符，按空白切出最多12个关键词，SQL参数化且转义百分号/下划线，最多200个稳定候选，再按命中词数排序返回1～20条（默认5）。这是有界关键词预览，不是BM25、Dense或Hybrid；得分不是置信度，候选上限可能影响大库召回，需后续全文/向量索引替换。中文当前按输入词直接子串匹配，不宣称已实现分词器。

切片按字符边界切分，目标1500字符、上限3000字符，最多200片，优先标题/段落/代码行；CRLF统一为LF并保留规范化正文行号。没有tokenizer，不把字符数写成token数，无向量ID和虚构页码。新建版本在审核发布前不替换旧active；已发布引用包含文档、版本、切片ID、标题及行号。切片读取再次检查当前权限。

本次103项后端测试通过，覆盖率87.02%；前端17单测/5浏览器测试通过。真实phpStudy MySQL上传→切片→草稿隔离→发布→新版切换→浏览器详情→删除不可检索已由scripts/knowledge-smoke.mjs验证。脚本临时进程、随机应用凭据、通知关闭；测试文档逻辑删除并保留可审计版本，不删除既有资料。

所有知识库短写事务采用kb_lock→document→version/task的统一锁顺序；纯文本解析发生在事务外。标签JSON序列化后也校验1500字符，防止转义扩张导致数据库截断。写权限仅admin是当前切片边界，不等同完整组织角色模型。

## I2向量适配扩展（2026-10-30）

后续代码已提供可配置Embedding/Milvus连接器、独立向量索引任务及Dense/Hybrid策略，详见[检索说明](RETRIEVAL.md)、[连接器](VECTOR-CONNECTORS.md)、[索引任务](VECTOR-INDEXING.md)。原文档切片/审核状态保持独立。按用户选择真实模型/Milvus仍未接入，默认关键词路径继续可用；不能把适配代码和本地契约测试当作真实语义效果验收。
