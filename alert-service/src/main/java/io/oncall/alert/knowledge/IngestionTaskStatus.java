package io.oncall.alert.knowledge;

/** Worker delivery state stored in kb_ingestion_task.status. */
enum IngestionTaskStatus {
  PENDING,
  PROCESSING,
  SUCCEEDED,
  FAILED,
  CANCELLED
}
