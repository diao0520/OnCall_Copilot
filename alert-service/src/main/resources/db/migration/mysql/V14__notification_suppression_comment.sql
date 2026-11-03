-- Metadata-only forward migration. Existing types, nullability and collations are preserved.
-- Reversing this description requires a new migration; no notification rows are altered here.
ALTER TABLE `notification_task`
  MODIFY COLUMN `status` varchar(30) COLLATE utf8mb4_bin NOT NULL COMMENT 'PENDING待发/CLAIMED发送中/SENT确认/DELIVERY_UNCERTAIN送达未知/DLQ死信/SUPPRESSED已抑制；抑制及未知态不自动重发';

ALTER TABLE `reliability_audit`
  MODIFY COLUMN `action` varchar(80) COLLATE utf8mb4_bin NOT NULL COMMENT '审计动作：OUTBOX_REPLAY/NOTIFICATION_RETRY/BROKER_DLQ_REPLAY_TEST/NOTIFICATION_SUPPRESS';