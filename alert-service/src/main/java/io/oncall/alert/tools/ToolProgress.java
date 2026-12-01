package io.oncall.alert.tools;

/** Reports an executed tool stage to the workflow that owns the diagnosis session. */
public interface ToolProgress {
  void record(String sessionId, String stage);
}
