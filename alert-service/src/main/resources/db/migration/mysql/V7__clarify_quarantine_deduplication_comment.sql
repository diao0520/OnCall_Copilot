-- Correct documentation only; V6 remains immutable after deployment.
ALTER TABLE `mq_quarantine`
  MODIFY COLUMN `consumer_group` varchar(80) COLLATE utf8mb4_bin NOT NULL COMMENT '隔离所属消费组；与message_key消息哈希组成隔离去重范围';
