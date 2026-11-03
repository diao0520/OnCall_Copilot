-- Correct documentation without changing the deployed V8 checksum.
ALTER TABLE kb_chunk_meta MODIFY COLUMN section_title VARCHAR(300) NOT NULL COMMENT '来源标题或章节；没有标题时标记为正文';
