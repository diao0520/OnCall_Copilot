package io.oncall.alert.management;

import java.util.*;

public final class ActionPermissions {
  private ActionPermissions() {}

  public record Permission(String id, String label) {}

  public static final List<Permission> CATALOG =
      List.of(
          new Permission("incident:write", "处置事件与升级"),
          new Permission("note:write", "追加和更正事件备注"),
          new Permission("diagnosis:run", "启动、取消及反馈诊断"),
          new Permission("tool:run", "维护只读工具目标"),
          new Permission("knowledge:write", "维护知识库"),
          new Permission("ticket:request", "申请工单和复盘"),
          new Permission("ticket:approve", "审批工单和复盘"),
          new Permission("ticket:execute", "执行工单及恢复验证"),
          new Permission("ticket:assign", "分派工单"));

  public static Set<String> all() {
    return CATALOG.stream()
        .map(Permission::id)
        .collect(java.util.stream.Collectors.toUnmodifiableSet());
  }

  public static Set<String> defaults(String role) {
    if ("ADMIN".equals(role)) return all();
    if ("ONCALL".equals(role))
      return all().stream()
          .filter(p -> !Set.of("ticket:approve", "ticket:assign").contains(p))
          .collect(java.util.stream.Collectors.toUnmodifiableSet());
    return Set.of();
  }
}
