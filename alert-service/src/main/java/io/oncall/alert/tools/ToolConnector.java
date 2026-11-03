package io.oncall.alert.tools;

import io.oncall.alert.tools.ToolModels.*;

public interface ToolConnector {
  ToolOutcome execute(ServiceTarget target, ToolRequest request);
}
