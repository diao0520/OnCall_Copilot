# PDF / DOCX / TXT 入库

知识库支持 MD、TXT、PDF 和 DOCX。四种格式使用同一套权限、版本去重、异步切片、人工发布、向量索引和引用检索流程。

## 上传协议

`POST /api/v1/knowledge/documents` 和 `POST /api/v1/knowledge/documents/{id}/versions` 均接受 `multipart/form-data`：

- `file`：原始文件二进制，文件名最长 160 字符，不允许路径或连续两个点。
- `metadata`：`Content-Type: application/json`，沿用原 Upload 的 title、docType、service、environment、component、tags、versionRange、effectiveFrom、effectiveTo、visibility；新版本还须提供 expectedVersion。content、filename 可省略，服务端从文件提取、覆盖并验证。

旧版 `application/json` 接口继续接受 MD/TXT 文本；PDF/DOCX 必须使用真实二进制上传。前端工作台四种格式统一发送 multipart，浏览器自行生成 boundary。

```powershell
$metadata = '{"title":"恢复手册","docType":"RUNBOOK","service":"order-service","environment":"dev","visibility":"SCOPE"}'
# 把 metadata 保存为 UTF-8 metadata.json；使用现有登录会话令牌。
curl.exe -H "Authorization: Bearer $env:ONCALL_SESSION_TOKEN" -H "X-OnCall-Client: web" -F 'metadata=@metadata.json;type=application/json' -F 'file=@runbook.pdf' http://127.0.0.1:8080/api/v1/knowledge/documents
```

## 格式与限制

| 格式 | 文本提取 | 边界 |
| --- | --- | --- |
| MD / TXT | 严格 UTF-8，去除 BOM，统一换行 | 无效编码和非法控制字符拒绝 |
| PDF | Apache PDFBox 3.0.8 提取可见文本 | 最多 500 页；拒绝加密、禁止复制、无文本 PDF；扫描件需先 OCR |
| DOCX | 有界 ZIP 解包、安全 StAX 读取 word/document.xml | 保留段落、换行、制表符和表格单元格顺序；拒绝 DTD/外部实体 |

文件最多 10 MiB，multipart 请求最多 11 MiB；提取正文最多 512 KiB / 200000 字符。DOCX 最多 1000 个 ZIP 条目、每条目解压 4 MiB、总解压 20 MiB。不会执行宏、脚本、PDF 动作或外部链接。DOCX 提取范围为主文档正文和表格，不包含页眉页脚、文本框、图片 OCR 等版面内容。

入库仅保存提取正文及原文件名，不保存原始二进制。内容 SHA256 和重复判断基于提取后的规范化正文。引用的 startLine/endLine 指提取正文行号，不能视为原 PDF 页码或 Word 版面行号。文档的版本、权限和人工发布要求保持有效。

失败返回：非法文件名/格式 415；文件或正文超限 413；非法控制字符/元数据 400；解析失败、加密、无可提取文本 422。解析和验证在持久化前执行，失败不会创建半成品文档。

## 验证

```powershell
mvn -pl alert-service -am '-Doncall.build.directory=.build-rag' '-Dtest=DocumentTextExtractorTest,DocumentUploadFlowTest,KnowledgeFlowTest' '-Dsurefire.failIfNoSpecifiedTests=false' test
```

测试覆盖真实 PDF、DOCX、TXT 文件上传到持久化、切片、人工发布、BM25 检索、新版本，以及坏文件、XML 实体、ZIP 解压上限、非法编码、扫描 PDF、加密 PDF、权限和元数据校验。

稀疏检索见 [Sparse/BM25](SPARSE-BM25.md)，57 条固定评测见 [RAG 评测](RAG-EVALUATION.md)。

PDF 解析当前在应用进程内执行，文件、页数、正文大小有限制，但尚未提供独立进程的硬内存/CPU隔离；超高压缩比 PDF 的资源隔离仍是后续加固项。上传仅向管理员开放。
